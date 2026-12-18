package com.autobridge.path.cost;

import com.autobridge.path.model.ActionCosts;
/**
 * 寻路移动偏好权重（0..10）。
 *
 * <p>语义：0 = 完全禁用该移动；1..10 = 允许，数字越大越倾向使用。权重不改变移动是否物理可行，
 * 只通过额外代价影响 A* 的选择。三格空档（落点中心距离 4 格）属于极限跳，只有
 * {@link #parkour} 达到 {@link #MIN_EXTREME_PARKOUR_WEIGHT} 时才允许生成。
 */
public record MovementWeights(int parkour, int placeBlock, int parkourPlace) {

    /** 权重上限：数字越大越倾向使用。 */
    public static final int MAX_WEIGHT = 10;

    /** 三格空档（dist=4）要求的最低跑酷权重。 */
    public static final int MIN_EXTREME_PARKOUR_WEIGHT = 8;

    /** 每少 1 点跑酷权重附加的代价（tick）。 */
    public static final double PARKOUR_PENALTY_PER_WEIGHT = 1.5D;

    /** 每少 1 点搭方块权重附加的代价（tick）。 */
    public static final double PLACE_PENALTY_PER_WEIGHT = 4.0D;

    /** 三格空档的固定额外风险代价（tick）。 */
    public static final double EXTREME_PARKOUR_EXTRA_COST = 8.0D;

    /** 跑酷落点放置的固定额外风险代价（tick）。 */
    public static final double PARKOUR_PLACE_EXTRA_COST = 12.0D;

    /** 跑酷落点权重每少 1 点附加的代价（tick）。 */
    public static final double PARKOUR_PLACE_PENALTY_PER_WEIGHT = 6.0D;

    public MovementWeights {
        parkour = clamp(parkour);
        placeBlock = clamp(placeBlock);
        parkourPlace = clamp(parkourPlace);
    }

    /** 与 PathingConfig 默认值一致的兜底权重。 */
    public static MovementWeights defaults() {
        return new MovementWeights(4, 4, 0);
    }

    public static int clamp(int weight) {
        return Math.max(0, Math.min(MAX_WEIGHT, weight));
    }

    public boolean parkourEnabled() {
        return this.parkour > 0;
    }

    public boolean placeEnabled() {
        return this.placeBlock > 0;
    }

    public boolean parkourPlaceEnabled() {
        return this.parkourPlace > 0;
    }

    public boolean extremeParkourAllowed() {
        return this.parkour >= MIN_EXTREME_PARKOUR_WEIGHT;
    }

    /** 普通/向上跑酷的额外偏好代价；{@code distance} 为落点列中心距离。 */
    public double parkourExtraCost(int distance) {
        if (!parkourEnabled()) {
            return ActionCosts.COST_INF;
        }
        double cost = (MAX_WEIGHT - this.parkour) * PARKOUR_PENALTY_PER_WEIGHT;
        if (distance >= 4) {
            cost += EXTREME_PARKOUR_EXTRA_COST;
        }
        return cost;
    }

    /** 每次放置方块（含桥接、垫脚、跑酷落点）的额外偏好代价。 */
    public double placeExtraCost() {
        if (!placeEnabled()) {
            return ActionCosts.COST_INF;
        }
        return (MAX_WEIGHT - this.placeBlock) * PLACE_PENALTY_PER_WEIGHT;
    }

    /** 跑酷落点放置的额外偏好代价（在普通放置代价之外叠加）。 */
    public double parkourPlaceExtraCost() {
        if (!parkourPlaceEnabled()) {
            return ActionCosts.COST_INF;
        }
        return (MAX_WEIGHT - this.parkourPlace) * PARKOUR_PLACE_PENALTY_PER_WEIGHT
                + PARKOUR_PLACE_EXTRA_COST;
    }
}
