"""
最终对比（v1.41.3 选型）：old（1.41.0）/ cursor（1.41.2）/ cap1（候选：最少驾驶优先 + 同躯体不连任）
× 新玩家插入位置 append / after_index / middle。

指标：
  unfair      不公平度 = 极差 / 平均（驾驶回合数，越小越平均）
  body_streak 同一具躯体最长连任（回合）
  run_streak  连续上场最长回合（不分躯体）
  wait        新人平均等待回合数
  real        按正赛真实加入序列跑一遍的不公平度 / body_streak

用法： python tools/rotation_sim4.py
"""

import random
from statistics import mean

TOTAL_PLAYERS = 9
INITIAL = 2
BODIES = 2
TURNS = 60
JOIN_PROB = 0.12
SEEDS = 4000


class St:
    def __init__(self):
        self.drive = [0] * TOTAL_PLAYERS
        self.last_turn = [-1] * TOTAL_PLAYERS
        self.last_body = [-1] * TOTAL_PLAYERS
        self.body_run = [0] * TOTAL_PLAYERS
        self.run = [0] * TOTAL_PLAYERS
        self.cursor = 0
        self.waited = []


def pick(order, index, t, scheme, st):
    n = len(order)
    runner = order[index]
    others = [order[(index + k) % n] for k in range(1, n)]
    ring = {u: i for i, u in enumerate(others)}
    if scheme == "old":
        return [order[(index + i) % n] if i < n else None for i in range(BODIES)]
    if scheme == "cursor":
        out = [runner]
        for i in range(1, BODIES):
            out.append(others[(st.cursor + i - 1) % len(others)] if (i - 1) < len(others) else None)
        st.cursor += 1
        return out
    # cap1：最少驾驶优先 + 同一躯体禁止连任（没人可选时放开）
    out = [runner]
    used = {runner}
    for body in range(1, BODIES):
        cand = [u for u in others if u not in used]
        if not cand:
            out.append(None)
            continue
        fresh = [u for u in cand
                 if not (st.last_body[u] == body and st.last_turn[u] == t - 1 and st.body_run[u] >= 1)]
        pool = fresh if fresh else cand
        best = min(pool, key=lambda u: (st.drive[u], -st.last_turn[u], ring[u]))
        out.append(best)
        used.add(best)
    return out


def simulate(scheme, insertion, seed, joins=None):
    rng = random.Random(seed)
    order = list(range(INITIAL))
    joined = set(order)
    index = 0
    st = St()
    max_body = [0] * TOTAL_PLAYERS
    max_run = [0] * TOTAL_PLAYERS
    first_drive = {}
    pending = {}

    for t in range(TURNS):
        drivers = pick(order, index, t, scheme, st)
        for body, who in enumerate(drivers):
            if who is None:
                continue
            if who not in first_drive:
                first_drive[who] = t
                if who in pending:
                    st.waited.append(t - pending[who])
            st.drive[who] += 1
            same = (st.last_body[who] == body and st.last_turn[who] == t - 1)
            st.body_run[who] = st.body_run[who] + 1 if same else 1
            max_body[who] = max(max_body[who], st.body_run[who])
            any_run = (st.last_turn[who] == t - 1)
            st.run[who] = st.run[who] + 1 if any_run else 1
            max_run[who] = max(max_run[who], st.run[who])
            st.last_turn[who] = t
            st.last_body[who] = body
        for u in range(TOTAL_PLAYERS):
            if u in joined:
                continue
            joined_now = (u in joins[t]) if joins is not None else (rng.random() < JOIN_PROB)
            if joined_now:
                joined.add(u)
                pending[u] = t
                if insertion == "append":
                    order.append(u)
                elif insertion == "after_index":
                    order.insert(index + 1, u)
                else:
                    order.insert(len(order) // 2, u)
        index = (index + 1) % len(order)

    values = [st.drive[u] for u in joined]
    spread = max(values) - min(values)
    return (spread / mean(values) if mean(values) else 0.0,
            max(max_body[u] for u in joined),
            max(max_run[u] for u in joined),
            mean(st.waited) if st.waited else 0.0)


def main():
    real = {t: set() for t in range(TURNS)}
    for turn, player in [(8, 2), (11, 3), (12, 4), (13, 5), (15, 6), (17, 7), (18, 8)]:
        real[turn].add(player)

    print(f"{'方案':<7}{'插入':<13}{'不公平度':>9}{'同躯体连任':>11}{'连续上场':>9}{'新人等待':>9}")
    rows = []
    for scheme in ("old", "cursor", "cap1"):
        for insertion in ("append", "after_index", "middle"):
            res = [simulate(scheme, insertion, s) for s in range(SEEDS)]
            u = mean(r[0] for r in res)
            b = mean(r[1] for r in res)
            r = mean(r[2] for r in res)
            w = mean(r[3] for r in res)
            rows.append((u, b, scheme, insertion))
            print(f"{scheme:<7}{insertion:<13}{u:>9.2f}{b:>11.2f}{r:>9.2f}{w:>9.2f}")
    print()
    print("真实正赛加入序列（60 回合 / 8 人 / 2 躯体）：")
    for scheme in ("old", "cursor", "cap1"):
        for insertion in ("append", "after_index"):
            u, b, r, _ = simulate(scheme, insertion, 0, joins=real)
            print(f"  {scheme:<7}{insertion:<13} 不公平度 {u:.2f}  同躯体连任 {b}  连续上场 {r}")
    print()
    rows.sort()
    print("推荐：", rows[0][2], "+", rows[0][3])


if __name__ == "__main__":
    main()
