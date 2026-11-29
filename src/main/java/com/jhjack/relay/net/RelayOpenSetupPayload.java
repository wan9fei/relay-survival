package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 服务端 → 客户端：要求打开"接力设置"界面，并带上服务端当前设置（让界面显示当前值）。
 *
 * @param mode             0=普通通关 1=挑战赛 2=感染模式
 * @param teams            挑战赛队伍数
 * @param seconds          普通/通关队回合秒数
 * @param infectionSeconds 感染队回合秒数
 * @param infectionHealth  感染队最大生命值
 * @param scaleTasks       是否按回合时长缩放任务
 * @param rewardTimeChance 完成任务"增加操作时长"的概率（%）
 * @param rewardItemChance 完成任务"获得随机奖励"的概率（%）
 * @param rewardExpire    奖励多少分钟未使用即失效
 * @param rewardCooldown  击杀感染者获得奖励的冷却（分钟）
 * @param rewardBonus     时长奖励每次给多少秒
 * @param respawnCfg      重生冷却四项打包（"基础秒数,x上限,衰减距离,通关者等待"）
 * @param respawnCfg      打包参数："基础秒数,x上限,衰减距离,通关者等待,躯体数,p,q,血量半径x,掉落半径x,掉落百分比y"
 */
public record RelayOpenSetupPayload(int mode, int teams, int seconds, int infectionSeconds,
                                    float infectionHealth, boolean scaleTasks,
                                    int rewardTimeChance, int rewardItemChance, int rewardExpire,
                                    int rewardCooldown, int rewardBonus, String respawnCfg,
                                    boolean elytraReward)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelayOpenSetupPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "open_setup"));

    public static final StreamCodec<ByteBuf, RelayOpenSetupPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::mode,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::teams,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::seconds,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::infectionSeconds,
            ByteBufCodecs.FLOAT, RelayOpenSetupPayload::infectionHealth,
            ByteBufCodecs.BOOL, RelayOpenSetupPayload::scaleTasks,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::rewardTimeChance,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::rewardItemChance,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::rewardExpire,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::rewardCooldown,
            ByteBufCodecs.VAR_INT, RelayOpenSetupPayload::rewardBonus,
            ByteBufCodecs.STRING_UTF8, RelayOpenSetupPayload::respawnCfg,
            ByteBufCodecs.BOOL, RelayOpenSetupPayload::elytraReward,
            RelayOpenSetupPayload::new);

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
