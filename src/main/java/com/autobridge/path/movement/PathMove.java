package com.autobridge.path.movement;

import java.util.List;

import net.minecraft.util.math.BlockPos;

/**
 * 一个寻路移动（路径段 {@code from -> to}）的不可变描述：类型、在路径里的下标、搜索时的估算代价、
 * 以及（按需展开的）合法站位集合。
 *
 * <p>它只描述“这一步是什么”，不负责执行；执行由 {@code PathExecutor} 按类型分派，
 * 校验由 {@code MovementLookahead} 用它做前瞻，疾跑由 {@code SprintPlanner} 用它看下一步。
 */
public final class PathMove {

    /** 估算代价未知时的取值。 */
    public static final double COST_UNKNOWN = Double.NaN;

    /** 起点（路径里 index-1 的节点；index==0 时为玩家所在格）。 */
    public final BlockPos from;

    /** 终点（路径里 index 的节点）。 */
    public final BlockPos to;

    /** 移动类型。 */
    public final PathMoveType type;

    /** 在路径列表里的下标（对应终点 {@link #to} 的位置）。 */
    public final int index;

    /**
     * 搜索时估算的这一步代价（近似 tick）；来自 {@code PathSearch.Result} 的累计代价差值，
     * 不知道时为 {@link #COST_UNKNOWN}（不会触发基于代价的前瞻重算）。
     */
    public final double estimatedCost;

    private List<BlockPos> validPositions;

    public PathMove(BlockPos from, BlockPos to, PathMoveType type, int index, double estimatedCost) {
        this.from = from;
        this.to = to;
        this.type = type == null ? PathMoveType.UNKNOWN : type;
        this.index = index;
        this.estimatedCost = estimatedCost;
    }

    /** 由世界状态分类出一个移动。 */
    public static PathMove classify(net.minecraft.world.World world, BlockPos from, BlockPos to,
                                    int index, double estimatedCost) {
        return new PathMove(from, to, PathMoveClassifier.classify(world, from, to), index, estimatedCost);
    }

    public int dx() {
        return this.to.getX() - this.from.getX();
    }

    public int dy() {
        return this.to.getY() - this.from.getY();
    }

    public int dz() {
        return this.to.getZ() - this.from.getZ();
    }

    /** 水平距离（格）。 */
    public double horizontalDistance() {
        return Math.hypot(this.dx(), this.dz());
    }

    /** 是否有已知的估算代价。 */
    public boolean hasEstimatedCost() {
        return !Double.isNaN(this.estimatedCost) && Double.isFinite(this.estimatedCost);
    }

    /** 合法站位（懒展开；等价于逐个 {@code MoveGeometry.isPositionOnSegment}）。 */
    public List<BlockPos> validPositions() {
        List<BlockPos> cached = this.validPositions;
        if (cached == null) {
            cached = MoveGeometry.validPositions(this.from, this.to);
            this.validPositions = cached;
        }
        return cached;
    }

    /** 该站位是否属于本移动的合法站位。 */
    public boolean isValidPosition(BlockPos pos) {
        return pos != null && MoveGeometry.isPositionOnSegment(this.from, this.to, pos);
    }

    @Override
    public String toString() {
        return "PathMove{" + this.type + " " + MoveGeometry.shortPos(this.from) + "->" + MoveGeometry.shortPos(this.to)
                + ", index=" + this.index
                + ", cost=" + (this.hasEstimatedCost() ? String.format("%.1f", this.estimatedCost) : "?") + "}";
    }
}
