package com.autobridge.path.model;

import net.minecraft.util.math.BlockPos;

/**
 * 寻路目标：判断某个方块坐标是否“已到达”，并给出到目标的启发式代价估计（单位近似 tick）。
 *
 * <p>启发式应当是可采纳的（不高估真实代价），否则 A* 可能错过最优解；本包内所有实现都按
 * {@link ActionCosts} 的常量做了保守估计。返回值必须是有限的非负数（不能是 {@code NaN} 或负数），
 * {@link com.autobridge.path.search.PathSearch} 也会在构造节点时做一次兜底清洗。
 */
public interface Goal {

    /**
     * 该整数方块坐标是否已满足目标。
     */
    boolean isInGoal(int x, int y, int z);

    /**
     * 从给定坐标到目标的启发式代价估计（近似 tick，非负有限值）。
     */
    double heuristic(int x, int y, int z);

    /**
     * {@link #isInGoal(int, int, int)} 的 {@link BlockPos} 便捷重载。
     */
    default boolean isInGoal(BlockPos pos) {
        return isInGoal(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * {@link #heuristic(int, int, int)} 的 {@link BlockPos} 便捷重载。
     */
    default double heuristic(BlockPos pos) {
        return heuristic(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * 目标本身的固定附加代价；默认 0。
     */
    default double heuristic() {
        return 0;
    }
}
