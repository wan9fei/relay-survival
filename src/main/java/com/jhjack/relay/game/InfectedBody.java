package com.jhjack.relay.game;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * 一具「感染者躯体」（v1.35.0 重构版）。
 *
 * <h2>归属关系</h2>
 * <ul>
 *   <li><b>躯体拥有</b>：位置/维度、状态效果、末影箱、朝向、死亡冷却、死亡位置与复活落点；</li>
 *   <li><b>玩家拥有</b>：物品栏（轮换时物品栏跟着玩家走，不跟着躯体走）；</li>
 *   <li>操纵者按"环转"轮换：观战者 → 躯体 A，A 的操纵者 → 躯体 B，B 的操纵者 → 观战。</li>
 * </ul>
 */
public final class InfectedBody {

    /** 躯体编号（0 起）。 */
    public final int id;
    /** 当前操纵它的玩家；null = 无人操纵。 */
    public UUID controller;
    /** 躯体保存的**完整状态**（物品栏/装备/末影箱/位置/效果/重生点/骑乘/经验/血量）。 */
    public RelayRuntime.CharacterSnapshot state;
    /** 死亡冷却剩余 tick（0 = 可上人）。 */
    public int deathTicksLeft;
    /** 本次死亡冷却总秒数（HUD 进度条用）。 */
    public int deathTotalSeconds;
    /** 最后一次死亡的玩家名字（HUD 左半边显示）。 */
    public String lastDeadName = "";

    public InfectedBody(int id) {
        this.id = id;
    }

    public boolean isDead() {
        return deathTicksLeft > 0;
    }

    public String deathLabel() {
        return lastDeadName == null || lastDeadName.isEmpty() ? "感染者" : lastDeadName;
    }

    @Override
    public String toString() {
        return "躯体#" + id + "{controller=" + controller + ", dead=" + isDead()
                + ", pos=" + (state == null ? "?" : state.pos()) + "}";
    }
}
