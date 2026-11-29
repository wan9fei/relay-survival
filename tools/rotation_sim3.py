"""
最终方案搜索：在「最少驾驶优先」上加"同一躯体连任硬上限"，再比较不同的
新玩家入队插入位置。

目标：
  * 不公平度小（每人驾驶回合尽量平均）
  * 同一具躯体的连任回合数有硬上限（不会出现某人被钉在某一具躯体上）
  * 新人等待不要太久

用法： python tools/rotation_sim3.py
"""

import random
from statistics import mean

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
        self.run = [0] * TOTAL_PLAYERS        # 当前"同一躯体"连任回合数
        self.waited = []
        self.cursor = 0


def pick(order, index, t, scheme, st):
    n = len(order)
    runner = order[index]
    others = [order[(index + k) % n] for k in range(1, n)]
    ring = {u: i for i, u in enumerate(others)}
    out = [runner]
    used = {runner}

    cap = None
    if scheme.startswith("cap"):
        cap = int(scheme[3])

    for body in range(1, BODIES):
        cand = [u for u in others if u not in used]
        if not cand:
            out.append(None)
            continue
        if cap is not None:
            fresh = [u for u in cand
                     if not (st.last_body[u] == body and st.last_turn[u] == t - 1 and st.run[u] >= cap)]
            if fresh:
                cand = fresh
        best = min(cand, key=lambda u: (st.drive[u], -st.last_turn[u], ring[u]))
        out.append(best)
        used.add(best)
    return out


def simulate(scheme, insertion, seed):
    rng = random.Random(seed)
    order = list(range(INITIAL))
    joined = set(order)
    index = 0
    st = State()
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
            consecutive = (st.last_body[who] == body and st.last_turn[who] == t - 1)
            st.run[who] = st.run[who] + 1 if consecutive else 1
            max_run[who] = max(max_run[who], st.run[who])
            st.last_turn[who] = t
            st.last_body[who] = body
        for u in range(TOTAL_PLAYERS):
            if u in joined:
                continue
            if rng.random() < JOIN_PROB:
                joined.add(u)
                pending[u] = t
                if insertion == "append":
                    order.append(u)
                elif insertion == "after_index":
                    order.insert(index + 1, u)
                else:
                    order.insert(max(0, len(order) - 1), u)
        index = (index + 1) % len(order)

    values = [st.drive[u] for u in joined]
    spread = max(values) - min(values)
    unfair = spread / mean(values) if mean(values) else 0.0
    hog = max(max_run[u] for u in joined)
    worst_avg = mean(max_run[u] for u in joined)
    wait = mean(st.waited) if st.waited else 0.0
    return unfair, spread, hog, worst_avg, wait


def main():
    schemes = ["cap1", "cap2", "cap3", "cap4"]
    print(f"{'方案':<7}{'插入':<13}{'不公平度':>9}{'极差':>7}{'最长连任':>9}{'平均最长':>9}{'新人等待':>9}{'最坏连任':>9}")
    best = []
    for scheme in schemes:
        for insertion in ("append", "after_index", "front_of_tail"):
            res = [simulate(scheme, insertion, s) for s in range(SEEDS)]
            u = mean(r[0] for r in res)
            sp = mean(r[1] for r in res)
            h = mean(r[2] for r in res)
            ha = mean(r[3] for r in res)
            w = mean(r[4] for r in res)
            wh = max(r[2] for r in res)
            print(f"{scheme:<7}{insertion:<13}{u:>9.2f}{sp:>7.2f}{h:>9.2f}{ha:>9.2f}{w:>9.2f}{wh:>9}")
            best.append((h, u, wh, scheme, insertion))
    print()
    print("按「最长连任 → 不公平度」排序：")
    for h, u, wh, scheme, insertion in sorted(best)[:6]:
        print(f"  {scheme} + {insertion}: 最长连任 {h:.2f}（最坏 {wh}）, 不公平度 {u:.2f}")


if __name__ == "__main__":
    main()
