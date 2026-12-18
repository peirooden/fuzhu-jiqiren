package com.autobridge.path.model;

import java.util.Objects;

/**
 * 目标为单个方块坐标：x、y、z 全部相等才成功。
 * 启发式为水平 octile 距离 + 高度差的组合估计。
 */
public final class GoalBlock implements Goal {

    private final int x;
    private final int y;
    private final int z;

    public GoalBlock(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public int getX() {
        return this.x;
    }

    public int getY() {
        return this.y;
    }

    public int getZ() {
        return this.z;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return x == this.x && y == this.y && z == this.z;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return calculate((double) this.x - x, this.y - y, (double) this.z - z);
    }

    /**
     * 组合启发式：水平 octile 代价 + 高度差代价。
     *
     * @param xDiff x 方向差值（目标 - 当前）
     * @param yDiff y 方向差值（目标 - 当前）
     * @param zDiff z 方向差值（目标 - 当前）
     */
    public static double calculate(double xDiff, int yDiff, double zDiff) {
        return GoalXZ.calculate(xDiff, zDiff) + GoalYLevel.calculateDelta(yDiff);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalBlock other)) {
            return false;
        }
        return this.x == other.x && this.y == other.y && this.z == other.z;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.y, this.z);
    }

    @Override
    public String toString() {
        return "GoalBlock{x=" + this.x + ", y=" + this.y + ", z=" + this.z + "}";
    }
}
