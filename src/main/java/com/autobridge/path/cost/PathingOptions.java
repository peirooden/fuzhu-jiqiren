package com.autobridge.path.cost;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.model.ActionCosts;
/**
 * 搜索开始时冻结的寻路配置快照（不可变）。与 {@link PathingConfig} 的字段一一对应，
 * 但只有值拷贝：搜索线程不会去读可变的静态配置。
 *
 * <p>{@link #fromConfig()} 只能在主线程（或配置已加载后）调用；离线/单测可直接用 record 构造器。
 */
public record PathingOptions(
        boolean allowDiagonal,
        boolean allowDiagonalVertical,
        boolean allowPlace,
        boolean allowBreak,
        boolean allowDownward,
        boolean allowOpenDoors,
        boolean allowParkour,
        boolean allowParkourPlace,
        boolean allowParkourAscend,
        boolean allowSprint,
        boolean allowClimb,
        boolean allowSwimming,
        boolean allowWaterBucketFall,
        boolean allowPlaceInFluidsSource,
        boolean allowPlaceInFluidsFlow,
        boolean allowWalkOnMagmaBlocks,
        int maxFallHeight,
        int maxFallHeightBucket,
        double placeBlockCost,
        double breakBlockAdditionalPenalty,
        double jumpPenalty,
        double heuristicScale,
        double waterTransitionPenalty,
        double soulSandSpeedFactor,
        MovementWeights weights) {

    /** 与当前 PathingConfig 默认值一致的离线默认选项（所有关键移动都开启，岩浆块/灵魂沙取保守值）。 */
    public static PathingOptions defaults() {
        return new PathingOptions(
                true, true, true, true, true, true,
                true, true, true, true, true, true,
                true, true, true, false,
                3, 5,
                ActionCosts.PLACE_BLOCK_COST,
                PathingConfig.DEFAULT_BREAK_PENALTY,
                PathingConfig.DEFAULT_JUMP_PENALTY,
                PathingConfig.DEFAULT_HEURISTIC_WEIGHT,
                PathingConfig.DEFAULT_WATER_TRANSITION_PENALTY,
                0.4D,
                MovementWeights.defaults());
    }

    /**
     * 从当前 {@link PathingConfig} 读取一份快照（主线程）。
     */
    public static PathingOptions fromConfig() {
        return new PathingOptions(
                PathingConfig.allowDiagonal,
                PathingConfig.allowDiagonalVertical,
                PathingConfig.allowPlace,
                PathingConfig.allowBreak,
                PathingConfig.allowDownward,
                PathingConfig.allowOpenDoors,
                PathingConfig.allowParkour,
                PathingConfig.allowParkourPlace,
                PathingConfig.allowParkourAscend,
                PathingConfig.allowSprint,
                PathingConfig.allowClimb,
                PathingConfig.allowSwimming,
                PathingConfig.allowWaterBucketFall,
                PathingConfig.allowPlaceInFluidsSource,
                PathingConfig.allowPlaceInFluidsFlow,
                PathingConfig.allowWalkOnMagmaBlocks,
                Math.max(0, PathingConfig.maxFallHeight),
                Math.max(0, PathingConfig.maxFallHeightBucket),
                ActionCosts.PLACE_BLOCK_COST,
                PathingConfig.breakBlockAdditionalPenalty,
                PathingConfig.jumpPenalty,
                PathingConfig.heuristicWeight,
                PathingConfig.waterTransitionPenalty,
                0.4D,
                new MovementWeights(PathingConfig.parkourWeight,
                        PathingConfig.placeWeight,
                        PathingConfig.parkourPlaceWeight));
    }
}
