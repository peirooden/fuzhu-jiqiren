package com.autobridge.path.model;

import java.util.Objects;

/**
 * 目标为“某个点半径 {@code radius} 内的任意坐标”（3D 欧氏距离）。
 * 启发式 = {@code max(0, GoalBlock 启发式 - radius * WALK_ONE_BLOCK_COST)}，保证有限非负。
 */
public final class GoalNear implements Goal {

    private final int x;
    private final int y;
    private final int z;
    private final double radius;
    private final double radiusSq;

    /**
     * @param radius 允许的 3D 距离半径；负数 / NaN / 无穷大按 0 处理
     */
    public GoalNear(int x, int y, int z, double radius) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.radius = (Double.isFinite(radius) && radius > 0.0) ? radius : 0.0;
        this.radiusSq = this.radius * this.radius;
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

    public double getRadius() {
        return this.radius;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        double dx = (double) x - this.x;
        double dy = (double) y - this.y;
        double dz = (double) z - this.z;
        return dx * dx + dy * dy + dz * dz <= this.radiusSq;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        double base = GoalBlock.calculate((double) this.x - x, this.y - y, (double) this.z - z);
        double reduced = base - this.radius * ActionCosts.WALK_ONE_BLOCK_COST;
        if (!Double.isFinite(reduced) || reduced < 0.0) {
            return 0.0;
        }
        return reduced;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalNear other)) {
            return false;
        }
        return this.x == other.x
                && this.y == other.y
                && this.z == other.z
                && Double.compare(this.radius, other.radius) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.y, this.z, this.radius);
    }

    @Override
    public String toString() {
        return "GoalNear{x=" + this.x + ", y=" + this.y + ", z=" + this.z + ", radius=" + this.radius + "}";
    }
}
