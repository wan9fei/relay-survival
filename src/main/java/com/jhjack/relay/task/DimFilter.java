package com.jhjack.relay.task;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * 任务的维度适用范围：任务只在"能做得成"的维度里出现。
 */
public enum DimFilter {
    /** 任何维度都能出现。 */
    ANY("任意维度"),
    /** 主世界专属（下界、末地都不出现）。 */
    OVERWORLD_ONLY("仅主世界"),
    /** 不在末地出现（骷髅等末地没有的生物）。 */
    NOT_END("非末地"),
    /** 主世界与末地（末影龙前的空岛、y=140 之类；下界做不成）。 */
    OVERWORLD_AND_END("主世界与末地"),
    /** 仅下界出现（下界石英、荧石、金、烈焰人……）。 */
    NETHER_ONLY("仅下界"),
    /** 仅末地出现（末影珍珠、末影人相关）。 */
    END_ONLY("仅末地");

    private final String label;

    DimFilter(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean allows(ResourceKey<Level> dimension) {
        if (dimension == null) {
            return true;
        }
        boolean overworld = dimension.equals(Level.OVERWORLD);
        boolean nether = dimension.equals(Level.NETHER);
        boolean end = dimension.equals(Level.END);
        return switch (this) {
            case ANY -> true;
            case OVERWORLD_ONLY -> overworld;
            case NOT_END -> !end;
            case OVERWORLD_AND_END -> overworld || end;
            case NETHER_ONLY -> nether;
            case END_ONLY -> end;
        };
    }
}
