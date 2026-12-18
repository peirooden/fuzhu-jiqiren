package com.autobridge.path.model;

import java.util.Objects;

/**
 * “回到主世界坐标轴/平面”目标：在指定高度（{@code axisHeight}）上，位于 X 轴、Z 轴或两条对角线
 * （{@code |x| == |z|}）之一即算到达（设计参考 Baritone 的 {@code GoalAxis}）。
 *
 * <p>判定：{@code y == axisHeight && (x == 0 || z == 0 || |x| == |z|)}，即四条在 {@code y = axisHeight}
 * 平面上过原点的直线（X 轴、Z 轴、两条 45° 对角线）。
 *
 * <p>启发式（近似 tick，非负有限）：
 * <ol>
 *   <li>水平：令 {@code x' = |x|}、{@code z' = |z|}、{@code diff = |x' - z'|}，则到最近一条轴线的
 *       水平距离为 {@code min(x', z', diff * √2 / 2)}（分别对应沿对角线外侧投到 Z 轴/X 轴、以及投到
 *       45° 对角线），再乘以每格疾跑代价（Baritone {@code costHeuristic} 默认 3.563，正好等于
 *       {@link ActionCosts#SPRINT_ONE_BLOCK_COST}）；</li>
 *   <li>竖直：{@link GoalYLevel#calculate(int, int)}（向上每格跳跃代价 / 向下坠落代价表）。</li>
 * </ol>
 *
 * <p>默认高度 {@value #DEFAULT_AXIS_HEIGHT} 对齐 Baritone 的 {@code axisHeight} 默认值；
 * 需要别的平面高度时用 {@link #GoalAxis(int)}。
 */
public final class GoalAxis implements Goal {

    /** 默认目标高度（对齐 Baritone {@code axisHeight} 默认值 120）。 */
    public static final int DEFAULT_AXIS_HEIGHT = 120;

    private static final double SQRT_2_OVER_2 = Math.sqrt(2.0) / 2.0;

    private final int axisHeight;

    public GoalAxis() {
        this(DEFAULT_AXIS_HEIGHT);
    }

    /**
     * @param axisHeight 目标平面高度（y）
     */
    public GoalAxis(int axisHeight) {
        this.axisHeight = axisHeight;
    }

    public int getAxisHeight() {
        return this.axisHeight;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return y == this.axisHeight && (x == 0 || z == 0 || Math.abs(x) == Math.abs(z));
    }

    @Override
    public double heuristic(int x0, int y, int z0) {
        int x = Math.abs(x0);
        int z = Math.abs(z0);

        int shrt = Math.min(x, z);
        int lng = Math.max(x, z);
        int diff = lng - shrt;

        double flatAxisDistance = Math.min(x, Math.min(z, diff * SQRT_2_OVER_2));

        double horizontal = flatAxisDistance * ActionCosts.SPRINT_ONE_BLOCK_COST;
        double vertical = GoalYLevel.calculate(this.axisHeight, y);
        double total = horizontal + vertical;
        if (!Double.isFinite(total) || total < 0.0) {
            return 0.0;
        }
        return total;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalAxis other)) {
            return false;
        }
        return this.axisHeight == other.axisHeight;
    }

    @Override
    public int hashCode() {
        return Objects.hash(GoalAxis.class, this.axisHeight);
    }

    @Override
    public String toString() {
        return "GoalAxis{axisHeight=" + this.axisHeight + "}";
    }
}
