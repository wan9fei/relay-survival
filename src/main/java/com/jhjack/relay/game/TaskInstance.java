package com.jhjack.relay.game;

import com.jhjack.relay.task.TaskDefinition;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 一次任务派发的运行时状态。
 */
public final class TaskInstance {

    public final TaskDefinition def;
    /** 剩余时限（tick），结算型为 -1。 */
    public int remainingTicks;
    /** 下达时的总时限（tick），用于 HUD 进度条；结算型为 -1。 */
    public final int initialTicks;
    /** 任务开始点 / 触发点（用于距离类任务与交接点判定）。 */
    public Vec3 anchor;
    public ResourceKey<Level> anchorDim = Level.OVERWORLD;
    /** 通用计数（击杀数、破坏数、箭数……）。 */
    public int progress;
    /** 累计位移（乘船移动类任务）。 */
    public double accumulatedDistance;
    /** 约束型任务的"静止窗口"计时。 */
    public int quietTicks;
    public double quietDistance;
    /** 已结算，等待清理。 */
    public boolean resolved;
    /** 任务下达时的游戏刻。 */
    public long assignedGameTick;

    public TaskInstance(TaskDefinition def, int remainingTicks, long gameTick) {
        this.def = def;
        this.remainingTicks = remainingTicks;
        this.initialTicks = remainingTicks;
        this.assignedGameTick = gameTick;
    }

    /** 总时限（秒）；结算型返回 -1。 */
    public int totalSeconds() {
        return initialTicks < 0 ? -1 : initialTicks / 20;
    }

    public boolean isTimed() {
        return remainingTicks >= 0;
    }

    public int remainingSeconds() {
        return remainingTicks < 0 ? -1 : remainingTicks / 20;
    }

    public static ResourceKey<Level> overworldKey() {
        return ResourceKey.create(Registries.DIMENSION, net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "overworld"));
    }
}
