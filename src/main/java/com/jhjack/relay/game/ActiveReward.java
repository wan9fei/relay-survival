package com.jhjack.relay.game;

/**
 * 已经发到某名通关队成员身上的奖励实例（用掉即消失，到期也消失）。
 */
public final class ActiveReward {

    public final RewardDef def;
    /** 还能触发几次。 */
    public int uses;
    /** 过期时刻（{@link System#currentTimeMillis()} 基准）。 */
    public final long expireAtMillis;

    public ActiveReward(RewardDef def, long expireAtMillis) {
        this.def = def;
        this.uses = def.maxUses();
        this.expireAtMillis = expireAtMillis;
    }

    public boolean expired(long now) {
        return now >= expireAtMillis;
    }

    public int remainMinutes(long now) {
        return (int) Math.max(0, (expireAtMillis - now) / 60_000L);
    }

    /** HUD 上的显示文字（扭曲有 3 次，显示剩余次数）。 */
    public String hudText() {
        return uses > 1 ? def.shortName() + "×" + uses : def.shortName();
    }
}
