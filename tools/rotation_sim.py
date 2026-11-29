"""
感染者躯体「驾驶员轮换」策略仿真（离线分析用，不参与构建）。

目的：在"随时可能有新玩家加入感染队（追加进队列）"的情况下，比较几种
「躯体 → 驾驶员」选人方案，看谁能做到：
  1) 不出现某个人一直霸占某一具躯体；
  2) 每名玩家的驾驶回合数尽量平均。

模型与游戏内一致：
  * 一个回合 = 6 分钟（正赛配置），回合结束时队列指针 index 前进一位；
  * 0 号躯体的驾驶员 = 本轮接力者（order[index]）；
  * 其余躯体的驾驶员由各方案决定；
  * 新加入者按插入策略进入 order，从下一回合起可被安排。

用法： python tools/rotation_sim.py
"""

import random
from statistics import mean

TURN_MINUTES = 6
TOTAL_PLAYERS = 9     # 3 人开局 + 最多 6 人陆续加入
INITIAL = 2           # 正赛开局感染队 2 人
BODIES = 2            # 正赛 2 具躯体
TURNS = 60
JOIN_PROB = 0.12      # 每回合每名未加入玩家的加入概率（≈ 0.4 人/回合，贴近正赛）
SEEDS = 3000


def assign_body_drivers(order, index, bodies, scheme, state):
    """返回长度 = bodies 的列表，元素是玩家 id 或 None。"""
    n = len(order)
    runner = order[index]
    if scheme == "old":
        # v1.41.0 及以前：body i -> order[(index+i) % n]
        out = []
        for i in range(bodies):
            out.append(order[(index + i) % n] if i < n else None)
        return out
    if scheme == "crew":
        # v1.41.1：从 index 开始按顺序取在线的人
        crew = [order[(index + k) % n] for k in range(n)]
        return [crew[i] if i < len(crew) else None for i in range(bodies)]
    if scheme == "cursor":
        # v1.41.2：0 号 = 接力者，其余按持久游标在"剩余成员"里顺延
        others = [order[(index + k) % n] for k in range(1, n)]
        out = [runner]
        for i in range(1, bodies):
            out.append(others[(state["cursor"] + i - 1) % len(others)]
                       if (i - 1) < len(others) else None)
        state["cursor"] += 1
        return out
    if scheme == "least":
        # 最少驾驶者优先：先比累计驾驶回合，再比"多久没开车"，最后比环上距离
        others = [order[(index + k) % n] for k in range(1, n)]
        out = [runner]
        used = {runner}
        for _ in range(1, bodies):
            cand = [u for u in others if u not in used]
            if not cand:
                out.append(None)
                continue
            pick = min(cand, key=lambda u: (state["drive"][u],
                                            -state["last_turn"][u],
                                            others.index(u)))
            out.append(pick)
            used.add(pick)
        return out
    raise ValueError(scheme)


def simulate(scheme, insertion, seed, joins=None):
    rng = random.Random(seed)
    order = list(range(INITIAL))
    joined = set(order)
    index = 0
    drive = [0] * TOTAL_PLAYERS
    last_turn = [-1] * TOTAL_PLAYERS
    body_streak = [0] * TOTAL_PLAYERS      # 连续开同一具躯体的回合数
    max_streak = [0] * TOTAL_PLAYERS
    last_body = [None] * TOTAL_PLAYERS
    state = {"cursor": 0, "drive": drive, "last_turn": last_turn}

    for t in range(TURNS):
        drivers = assign_body_drivers(order, index, BODIES, scheme, state)
        for body_id, who in enumerate(drivers):
            if who is None:
                continue
            drive[who] += 1
            last_turn[who] = t
            body_streak[who] = body_streak[who] + 1 if last_body[who] == body_id else 1
            max_streak[who] = max(max_streak[who], body_streak[who])
            last_body[who] = body_id
        # 回合结束后：新玩家加入
        for u in range(TOTAL_PLAYERS):
            if u in joined:
                continue
            join_now = (u in joins[t]) if joins is not None else (rng.random() < JOIN_PROB)
            if join_now:
                joined.add(u)
                if insertion == "append":
                    order.append(u)
                elif insertion == "after_index":
                    order.insert(index + 1, u)
                elif insertion == "front_of_tail":
                    # 插到"队尾之前一位"：新人不至于永远排在最后
                    order.insert(len(order) - 1, u)
                else:
                    raise ValueError(insertion)
        # 指针前进
        index = (index + 1) % len(order)

    values = [drive[u] for u in joined]
    unfair = (max(values) - min(values)) / mean(values) if mean(values) else 0.0
    hog = max(max_streak[u] for u in joined)
    return unfair, hog, max(values) - min(values), values


def run_random(scheme, insertion):
    unfair, hogs, spreads = [], [], []
    for seed in range(SEEDS):
        u, h, s, _ = simulate(scheme, insertion, seed)
        unfair.append(u)
        hogs.append(h)
        spreads.append(s)
    return mean(unfair), mean(hogs), mean(spreads), max(hogs)


def run_real(scheme, insertion, joins):
    """按正赛日志的真实加入回合（每回合 6 分钟，20:23 起第 0 回合）。"""
    return simulate(scheme, insertion, seed=0, joins=joins)


if __name__ == "__main__":
    # 正赛日志里的真实加入时刻 → 回合号（20:23 起飞，回合长 6 分钟）
    real_joins = {t: set() for t in range(TURNS)}
    # 21:11:50 玩家C → 第 8 回合；21:32:16 玩家D → 11；21:37:47 玩家E → 12；
    # 21:47:00 玩家F → 13；21:53:40 玩家G → 15；22:05:21 玩家H → 17；
    # 22:16:06 JHJack → 18；22:27:11 玩家I → 19
    for turn, player in [(8, 2), (11, 3), (12, 4), (13, 5), (15, 6), (17, 7), (18, 8)]:
        real_joins[turn].add(player)

    print("=== 真实正赛加入序列（8 名玩家 / 2 具躯体 / 60 回合）===")
    print(f"{'方案':<8}{'插入':<14}{'不公平度':>10}{'最长霸占(回合)':>16}{'极差(回合)':>12}  明细")
    for scheme in ("old", "crew", "cursor", "least"):
        for insertion in ("append", "after_index"):
            u, h, s, values = run_real(scheme, insertion, real_joins)
            print(f"{scheme:<8}{insertion:<14}{u:>10.2f}{h:>16}{s:>12}  {values}")

    print()
    print("=== 随机加入（每回合每名未加入者 12% 概率，3000 次采样平均）===")
    print(f"{'方案':<8}{'插入':<14}{'平均不公平度':>14}{'平均最长霸占':>14}{'最坏霸占':>10}")
    for scheme in ("old", "crew", "cursor", "least"):
        for insertion in ("append", "after_index", "front_of_tail"):
            u, h, s, worst = run_random(scheme, insertion)
            print(f"{scheme:<8}{insertion:<14}{u:>14.2f}{h:>14.2f}{worst:>10}")
