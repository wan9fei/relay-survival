"""
候选方案对比：在"随时随机有人加入感染队"的情况下，选出**既公平又不霸占**的
「躯体 → 驾驶员」调度策略。

指标：
  * 不公平度 = (最多驾驶回合 - 最少驾驶回合) / 平均驾驶回合   → 越小越公平
  * 最长同躯体连任 = 同一玩家连续开同一具躯体的最大回合数      → 越小越不"霸占"
  * 等待 = 新加入的玩家平均要等多少个回合才第一次上车

用法： python tools/rotation_sim2.py
"""

import random
from statistics import mean

TURN_MINUTES = 6
TOTAL_PLAYERS = 9
INITIAL = 2
BODIES = 2
TURNS = 60
JOIN_PROB = 0.12
SEEDS = 4000


class State:
    def __init__(self):
        self.drive = [0] * TOTAL_PLAYERS
        self.last_turn = [-1] * TOTAL_PLAYERS
        self.last_body = [-1] * TOTAL_PLAYERS
        self.cursor = 0
        self.waited = []          # 每个新加入者的等待回合数

    def key(self, u, ringpos):
        return (self.drive[u], -self.last_turn[u], ringpos)


def pick_drivers(order, index, t, scheme, st):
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

    # 以下都是"最少驾驶优先"家族（0 号躯体固定给接力者）
    out = [runner]
    used = {runner}
    for body in range(1, BODIES):
        cand = [u for u in others if u not in used]
        if not cand:
            out.append(None)
            continue
        ordered = sorted(cand, key=lambda u: st.key(u, ring[u]))
        best = ordered[0]
        if scheme.startswith("least_anti"):
            tol = int(scheme[-1])
            just_had_it = (st.last_body[best] == body and st.last_turn[best] == t - 1)
            if just_had_it:
                for u in ordered[1:]:
                    same = (st.last_body[u] == body and st.last_turn[u] == t - 1)
                    if not same and st.drive[u] <= st.drive[best] + tol:
                        best = u
                        break
        out.append(best)
        used.add(best)
    return out


def simulate(scheme, insertion, seed):
    rng = random.Random(seed)
    order = list(range(INITIAL))
    joined = set(order)
    index = 0
    st = State()
    streak = [0] * TOTAL_PLAYERS
    max_streak = [0] * TOTAL_PLAYERS
    first_drive = {}
    pending_join = {}

    for t in range(TURNS):
        drivers = pick_drivers(order, index, t, scheme, st)
        for body, who in enumerate(drivers):
            if who is None:
                continue
            if who not in first_drive:
                first_drive[who] = t
                if who in pending_join:
                    st.waited.append(t - pending_join[who])
            st.drive[who] += 1
            st.last_turn[who] = t
            streak[who] = streak[who] + 1 if st.last_body[who] == body else 1
            max_streak[who] = max(max_streak[who], streak[who])
            st.last_body[who] = body
        for u in range(TOTAL_PLAYERS):
            if u in joined:
                continue
            if rng.random() < JOIN_PROB:
                joined.add(u)
                pending_join[u] = t
                if insertion == "append":
                    order.append(u)
                elif insertion == "after_index":
                    order.insert(index + 1, u)
                else:  # front_of_tail
                    order.insert(max(0, len(order) - 1), u)
        index = (index + 1) % len(order)

    values = [st.drive[u] for u in joined]
    unfair = (max(values) - min(values)) / mean(values) if mean(values) else 0.0
    hog = max(max_streak[u] for u in joined)
    wait = mean(st.waited) if st.waited else 0.0
    return unfair, hog, wait


def main():
    schemes = ["old", "cursor", "least_anti1", "least_anti2", "least_anti3"]
    print(f"{'方案':<12}{'插入':<13}{'不公平度':>9}{'最长连任':>9}{'新人等待':>9}")
    rows = []
    for scheme in schemes:
        for insertion in ("append", "after_index", "front_of_tail"):
            res = [simulate(scheme, insertion, s) for s in range(SEEDS)]
            u = mean(r[0] for r in res)
            h = mean(r[1] for r in res)
            w = mean(r[2] for r in res)
            worst_h = max(r[1] for r in res)
            rows.append((u, worst_h, scheme, insertion))
            print(f"{scheme:<12}{insertion:<13}{u:>9.2f}{h:>9.2f}{w:>9.2f}   (最坏连任 {worst_h})")
    print()
    rows.sort(key=lambda r: (r[0], r[1]))
    print("按「不公平度 → 最坏连任」排序的前 5 名：")
    for u, h, scheme, insertion in rows[:5]:
        print(f"  {scheme} + {insertion}: 不公平度 {u:.2f}, 最坏连任 {h}")


if __name__ == "__main__":
    main()
