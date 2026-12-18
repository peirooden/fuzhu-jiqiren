package com.autobridge.path.model;

import java.util.Arrays;
import java.util.Objects;

import net.minecraft.util.math.BlockPos;

/**
 * “远离若干点”目标：所有给定点都至少在水平距离 {@code distance} 之外（可同时要求保持在某个 Y 高度）。
 *
 * <p>行为（设计参考 Baritone 的 {@code GoalRunAway}）：
 * <ul>
 *   <li>{@link #isInGoal(int, int, int)}：若指定了 {@code maintainY}，先要求 {@code y == maintainY}；
 *       然后要求对每个 {@code from} 点，水平（X/Z）距离平方 {@code >= distance²}（只看 X/Z，不看 Y）。</li>
 *   <li>{@link #heuristic(int, int, int)}：取“到所有 from 点的最小 {@link GoalXZ} 距离”再取负，
 *       所以离得越远启发式越大（越大越“接近”目标）。若指定了 {@code maintainY}，再按 Baritone 的配方
 *       混合 {@code -min * 0.6 + GoalYLevel.calculate(maintainY, y) * 1.5}，使高度也参与方向选择。</li>
 *   <li>{@link #heuristic()} 不重写（返回默认 0）：Baritone 在这里做了一次昂贵的三维包围盒扫描，
 *       当前项目不使用该附加代价，故省略。</li>
 * </ul>
 *
 * <p><b>与当前搜索器的配合注意：</b>启发式可以是负数，而 {@link PathNode} 会把负值夹到 0，
 * 因此在本项目的 A* 中“远离”的方向性会被削弱为近似均匀代价搜索（仍能找到满足条件的位置，
 * 只是可能绕一点路）。若只需要“远离到某个距离”，这通常足够；需要严格方向性时请自行构造带终点判定的目标
 * （例如 {@link GoalNear} / {@link GoalXZ}）。
 */
public final class GoalRunAway implements Goal {

    private final BlockPos[] from;

    /** 最小水平距离（已清洗：非负有限值）。 */
    private final double distance;

    private final double distanceSq;

    /** 需要保持的 Y 高度；{@code null} 表示不限制高度。 */
    private final Integer maintainY;

    /**
     * @param distance 最小水平距离；负数/NaN/无穷大按 0 处理
     * @param from     要远离的点，至少一个，不能含 {@code null}
     */
    public GoalRunAway(double distance, BlockPos... from) {
        this(distance, null, from);
    }

    /**
     * @param maintainY 需要保持的 Y 高度，{@code null} 表示不限
     */
    public GoalRunAway(double distance, Integer maintainY, BlockPos... from) {
        if (from == null || from.length == 0) {
            throw new IllegalArgumentException("Positions to run away from must not be empty");
        }
        BlockPos[] copy = from.clone();
        for (BlockPos pos : copy) {
            Objects.requireNonNull(pos, "from contains null");
        }
        this.from = copy;
        this.distance = (Double.isFinite(distance) && distance > 0.0) ? distance : 0.0;
        this.distanceSq = this.distance * this.distance;
        this.maintainY = maintainY;
    }

    /**
     * 最小水平距离（非负）。
     */
    public double getDistance() {
        return this.distance;
    }

    /**
     * 需要保持的 Y 高度；{@code null} 表示不限制。
     */
    public Integer getMaintainY() {
        return this.maintainY;
    }

    /**
     * 要远离的点（返回副本）。
     */
    public BlockPos[] getFrom() {
        return this.from.clone();
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        if (this.maintainY != null && this.maintainY != y) {
            return false;
        }
        for (BlockPos p : this.from) {
            int diffX = x - p.getX();
            int diffZ = z - p.getZ();
            double distSq = (double) diffX * diffX + (double) diffZ * diffZ;
            if (distSq < this.distanceSq) {
                return false;
            }
        }
        return true;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        double min = Double.POSITIVE_INFINITY;
        for (BlockPos p : this.from) {
            double h = GoalXZ.calculate(p.getX() - x, p.getZ() - z);
            if (h < min) {
                min = h;
            }
        }
        if (!Double.isFinite(min)) {
            return 0.0;
        }
        double result = -min;
        if (this.maintainY != null) {
            result = result * 0.6 + GoalYLevel.calculate(this.maintainY, y) * 1.5;
        }
        if (!Double.isFinite(result)) {
            return 0.0;
        }
        return result;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalRunAway other)) {
            return false;
        }
        return Double.compare(this.distance, other.distance) == 0
                && Arrays.equals(this.from, other.from)
                && Objects.equals(this.maintainY, other.maintainY);
    }

    @Override
    public int hashCode() {
        int hash = Arrays.hashCode(this.from);
        hash = hash * 1196803141 + Double.hashCode(this.distance);
        hash = hash * -2053788840 + Objects.hashCode(this.maintainY);
        return hash;
    }

    @Override
    public String toString() {
        if (this.maintainY != null) {
            return "GoalRunAway{distance=" + this.distance + ", maintainY=" + this.maintainY
                    + ", from=" + Arrays.toString(this.from) + "}";
        }
        return "GoalRunAway{distance=" + this.distance + ", from=" + Arrays.toString(this.from) + "}";
    }
}
