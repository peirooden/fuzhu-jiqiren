package com.autobridge.path.model;

import java.util.Objects;

/**
 * 仅以 Y 高度为目标：到达目标高度层即算成功。
 * 启发式按“向上每格一次跳跃 / 向下按坠落代价表”估算，量级保守（不高估真实移动代价）。
 */
public final class GoalYLevel implements Goal {

    private final int level;

    public GoalYLevel(int level) {
        this.level = level;
    }

    public int getLevel() {
        return this.level;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return y == this.level;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return calculate(this.level, y);
    }

    /**
     * 从当前高度 {@code currentY} 到目标高度 {@code goalY} 的代价估计。
     */
    public static double calculate(int goalY, int currentY) {
        return calculateDelta(goalY - currentY);
    }

    /**
     * 高度差 {@code deltaY = goalY - currentY} 的代价估计（对齐 Baritone {@code GoalYLevel.calculate}）：
     * 上升按每格 {@link ActionCosts#JUMP_ONE_BLOCK_COST}；下降按“每格约 2 格坠落代价的一半”线性估算，
     * 不再用有上限的坠落表，保证目标远在深处时启发式每格都有垂直梯度（否则深层寻路会失去方向乱搜）。
     */
    public static double calculateDelta(int deltaY) {
        if (deltaY > 0) {
            return deltaY * ActionCosts.JUMP_ONE_BLOCK_COST;
        }
        if (deltaY < 0) {
            double fallTwo = ActionCosts.FALL_N_BLOCKS_COST.length > 2
                    ? ActionCosts.FALL_N_BLOCKS_COST[2]
                    : ActionCosts.WALK_ONE_BLOCK_COST;
            return (fallTwo / 2.0D) * (-deltaY);
        }
        return 0.0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalYLevel other)) {
            return false;
        }
        return this.level == other.level;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.level);
    }

    @Override
    public String toString() {
        return "GoalYLevel{level=" + this.level + "}";
    }
}
