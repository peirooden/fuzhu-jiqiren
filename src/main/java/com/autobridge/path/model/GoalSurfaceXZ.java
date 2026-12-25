package com.autobridge.path.model;

import java.util.Objects;

/**
 * 地表目标：只指定目标列 X/Z，到达时要求落点位于该列的真实地表脚位（而不是任意 Y）。
 *
 * <p>与 {@link GoalXZ} 的区别：
 * <ul>
 *   <li>{@link #getPreferredY()} 可带一个预测地表脚位（来自地图高度/旧估算），仅用于启发、
 *       走廊锚点与界面显示，不是硬性 Y 约束；</li>
 *   <li>在开启地表寻路的搜索里，{@code PurePathSearch} 会额外要求到达节点 Y 等于目标列的
 *       地表脚位 {@code surfaceFeetY(x, z)}，因此不会接受洞穴/空中节点。</li>
 * </ul>
 *
 * <p>{@link #isInGoal(int, int, int)} 本身只判断 X/Z，便于不依赖世界视图的通用目标查询；
 * 搜索期与到达期的地表 Y 校验由搜索视图/路径控制器负责。
 */
public final class GoalSurfaceXZ implements Goal {

    /** 未提供地表 Y 预测值时的哨兵（不要与合法 Y 混淆）。 */
    public static final int UNKNOWN_Y = Integer.MIN_VALUE;

    private final int x;
    private final int z;
    private final int preferredY;

    public GoalSurfaceXZ(int x, int z) {
        this(x, z, UNKNOWN_Y);
    }

    public GoalSurfaceXZ(int x, int z, int preferredY) {
        this.x = x;
        this.z = z;
        this.preferredY = preferredY;
    }

    public int getX() {
        return x;
    }

    public int getZ() {
        return z;
    }

    /** 预测的地表脚位 Y；未提供时返回 {@link #UNKNOWN_Y}。 */
    public int getPreferredY() {
        return preferredY;
    }

    public boolean hasPreferredY() {
        return preferredY != UNKNOWN_Y;
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return x == this.x && z == this.z;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        return GoalXZ.calculate((double) this.x - x, (double) this.z - z);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalSurfaceXZ other)) {
            return false;
        }
        return this.x == other.x && this.z == other.z && this.preferredY == other.preferredY;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.z, this.preferredY);
    }

    @Override
    public String toString() {
        return hasPreferredY()
                ? "GoalSurfaceXZ{x=" + x + ", z=" + z + ", preferredY=" + preferredY + "}"
                : "GoalSurfaceXZ{x=" + x + ", z=" + z + "}";
    }
}
