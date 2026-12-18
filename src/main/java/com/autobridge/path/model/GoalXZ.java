package com.autobridge.path.model;

import java.util.Objects;

/**
 * 仅以 X/Z 为目标：到达目标所在柱（任意 y）即算成功。
 * 启发式使用 8 向 octile 距离乘以步行一格代价。
 */
public final class GoalXZ implements Goal {

    private static final double SQRT_2 = Math.sqrt(2.0);

    private final int x;
    private final int z;

    public GoalXZ(int x, int z) {
        this.x = x;
        this.z = z;
    }

    public int getX() {
        return x;
    }

    public int getZ() {
        return z;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return x == this.x && z == this.z;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return calculate((double) this.x - x, (double) this.z - z);
    }

    /**
     * 8 向（含对角）距离：对角段走 {@code min(|dx|,|dz|)} 步，剩余直线段走差值步，
     * 再乘以步行一格代价。
     */
    public static double calculate(double xDiff, double zDiff) {
        double absX = Math.abs(xDiff);
        double absZ = Math.abs(zDiff);
        double diagonal = Math.min(absX, absZ);
        double straight = Math.max(absX, absZ) - diagonal;
        return (diagonal * SQRT_2 + straight) * ActionCosts.WALK_ONE_BLOCK_COST;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalXZ other)) {
            return false;
        }
        return this.x == other.x && this.z == other.z;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.z);
    }

    @Override
    public String toString() {
        return "GoalXZ{x=" + this.x + ", z=" + this.z + "}";
    }
}
