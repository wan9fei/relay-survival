package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 客户端 → 服务端：设置界面提交的设置。
 *
 * @param mode             模式：0=普通通关 1=挑战赛 2=感染模式
 * @param teams            挑战赛队伍数（2–4）
 * @param seconds          普通/通关队回合秒数
 * @param infectionSeconds 感染队回合秒数
 * @param infectionHealth  感染队最大生命值
 * @param scaleTasks       是否按回合时长缩放任务
 * @param startNow         true=保存后立刻开局，false=只保存
 * @param rewardTimeChance 完成任务"增加操作时长"的概率（%）
 * @param rewardItemChance 完成任务"获得随机奖励"的概率（%）
 * @param rewardExpire    奖励多少分钟未使用即失效
 * @param rewardCooldown  击杀感染者获得奖励的冷却（分钟）
 * @param rewardBonus     时长奖励每次给多少秒
 * @param respawnCfg      重生冷却四项打包（"基础秒数,x上限,衰减距离,通关者等待"）
 * @param respawnCfg      打包参数："基础秒数,x上限,衰减距离,通关者等待,躯体数,p,q,血量半径x,掉落半径x,掉落百分比y"
 */
public record RelaySetupApplyPayload(int mode, int teams, int seconds, int infectionSeconds,
                                     float infectionHealth, boolean scaleTasks, boolean startNow,
                                     int rewardTimeChance, int rewardItemChance, int rewardExpire,
                                     int rewardCooldown, int rewardBonus, String respawnCfg,
                                     boolean elytraReward)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelaySetupApplyPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "setup_apply"));

    public static final StreamCodec<ByteBuf, RelaySetupApplyPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::mode,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::teams,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::seconds,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::infectionSeconds,
            ByteBufCodecs.FLOAT, RelaySetupApplyPayload::infectionHealth,
            ByteBufCodecs.BOOL, RelaySetupApplyPayload::scaleTasks,
            ByteBufCodecs.BOOL, RelaySetupApplyPayload::startNow,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::rewardTimeChance,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::rewardItemChance,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::rewardExpire,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::rewardCooldown,
            ByteBufCodecs.VAR_INT, RelaySetupApplyPayload::rewardBonus,
            ByteBufCodecs.STRING_UTF8, RelaySetupApplyPayload::respawnCfg,
            ByteBufCodecs.BOOL, RelaySetupApplyPayload::elytraReward,
            RelaySetupApplyPayload::new);

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
