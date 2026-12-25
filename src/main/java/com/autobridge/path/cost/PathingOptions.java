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
        boolean allowSwimSprint,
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
        MovementWeights weights) {

    /** 与当前 PathingConfig 默认值一致的离线默认选项（所有关键移动都开启，岩浆块默认关闭）。 */
    public static PathingOptions defaults() {
        return new PathingOptions(
                true, true, true, true, true, true,
                true, true, true, true, true, true, true,
                true, true, true, false,
                3, 5,
                ActionCosts.PLACE_BLOCK_COST,
                PathingConfig.DEFAULT_BREAK_PENALTY,
                PathingConfig.DEFAULT_JUMP_PENALTY,
                PathingConfig.DEFAULT_HEURISTIC_WEIGHT,
                PathingConfig.DEFAULT_WATER_TRANSITION_PENALTY,
                MovementWeights.defaults());
    }

    /** 复制一份选项，仅覆盖“破坏方块额外惩罚”（tick/块）；用于挖矿搜索等独立代价场景。 */
    public PathingOptions withBreakBlockAdditionalPenalty(double penalty) {
        double safe = Double.isFinite(penalty) && penalty >= 0.0D ? penalty : 0.0D;
        if (Double.compare(safe, this.breakBlockAdditionalPenalty) == 0) {
            return this;
        }
        return new PathingOptions(
                allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak, allowDownward, allowOpenDoors,
                allowParkour, allowParkourPlace, allowParkourAscend, allowSprint, allowClimb, allowSwimming,
                allowSwimSprint, allowWaterBucketFall, allowPlaceInFluidsSource, allowPlaceInFluidsFlow,
                allowWalkOnMagmaBlocks,
                maxFallHeight, maxFallHeightBucket, placeBlockCost, safe, jumpPenalty, heuristicScale,
                waterTransitionPenalty, weights);
    }

    /** 复制一份选项，仅覆盖是否允许破坏方块（冒险模式等不可破坏场景用）。 */
    public PathingOptions withAllowBreak(boolean allowBreak) {
        if (allowBreak == this.allowBreak) {
            return this;
        }
        return new PathingOptions(
                allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak, allowDownward, allowOpenDoors,
                allowParkour, allowParkourPlace, allowParkourAscend, allowSprint, allowClimb, allowSwimming,
                allowSwimSprint, allowWaterBucketFall, allowPlaceInFluidsSource, allowPlaceInFluidsFlow,
                allowWalkOnMagmaBlocks,
                maxFallHeight, maxFallHeightBucket, placeBlockCost, breakBlockAdditionalPenalty, jumpPenalty,
                heuristicScale, waterTransitionPenalty, weights);
    }

    /** 复制一份选项，仅覆盖是否允许陆地/跑酷疾跑（挖矿独立开关用）。 */
    public PathingOptions withAllowSprint(boolean allowSprint) {
        if (allowSprint == this.allowSprint) {
            return this;
        }
        return new PathingOptions(
                allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak, allowDownward, allowOpenDoors,
                allowParkour, allowParkourPlace, allowParkourAscend, allowSprint, allowClimb, allowSwimming,
                allowSwimSprint, allowWaterBucketFall, allowPlaceInFluidsSource, allowPlaceInFluidsFlow,
                allowWalkOnMagmaBlocks,
                maxFallHeight, maxFallHeightBucket, placeBlockCost, breakBlockAdditionalPenalty, jumpPenalty,
                heuristicScale, waterTransitionPenalty, weights);
    }

    /** 复制一份选项，仅覆盖是否允许水中游泳疾跑（挖矿独立开关用）。 */
    public PathingOptions withAllowSwimSprint(boolean allowSwimSprint) {
        if (allowSwimSprint == this.allowSwimSprint) {
            return this;
        }
        return new PathingOptions(
                allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak, allowDownward, allowOpenDoors,
                allowParkour, allowParkourPlace, allowParkourAscend, allowSprint, allowClimb, allowSwimming,
                allowSwimSprint, allowWaterBucketFall, allowPlaceInFluidsSource, allowPlaceInFluidsFlow,
                allowWalkOnMagmaBlocks,
                maxFallHeight, maxFallHeightBucket, placeBlockCost, breakBlockAdditionalPenalty, jumpPenalty,
                heuristicScale, waterTransitionPenalty, weights);
    }

    /**
     * 建筑寻路专用覆盖：完全不使用普通寻路的跑酷/疾跑偏好，
     * 强制关闭疾跑、水中游泳疾跑、跑酷、跑酷上升与跑酷落点放置；
     * 破块惩罚、放置权重、跳跃惩罚、启发式倍率独立由建筑配置提供。
     */
    public PathingOptions withBuildProfile(boolean allowPlace, boolean allowBreak,
                                           double breakBlockAdditionalPenalty, double jumpPenalty,
                                           double heuristicScale, int placeWeight, int maxFallHeight) {
        MovementWeights buildWeights = new MovementWeights(0, placeWeight, 0);
        return new PathingOptions(
                allowDiagonal, allowDiagonalVertical,
                allowPlace, allowBreak, allowDownward, allowOpenDoors,
                false, false, false, false,
                allowClimb, allowSwimming, false,
                allowWaterBucketFall, allowPlaceInFluidsSource, allowPlaceInFluidsFlow,
                allowWalkOnMagmaBlocks,
                Math.max(0, maxFallHeight), maxFallHeightBucket, placeBlockCost,
                breakBlockAdditionalPenalty, jumpPenalty, heuristicScale,
                waterTransitionPenalty, buildWeights);
    }

    /** 从当前 {@link PathingConfig} 读取一份快照（主线程）。 */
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
                PathingConfig.allowSwimSprint,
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
                new MovementWeights(PathingConfig.parkourWeight,
                        PathingConfig.placeWeight,
                        PathingConfig.parkourPlaceWeight));
    }
}
