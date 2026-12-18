package com.autobridge.path.model;

import java.util.Objects;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * “沿指定水平方向挖/走一条直线通道”目标：偏离轴线的横向位移与竖直位移代价极高，
 * 并且（在有终点模式下）越往前走代价越低（设计参考 Baritone 的 {@code GoalStrictDirection}）。
 *
 * <p>设起点 {@code (x, y, z)}，方向 {@code (dx, dz)}（只能是水平方向之一，每轴 ∈ {-1, 0, 1}，
 * 且不能是竖直方向）：
 * <ul>
 *   <li>{@code forward = (px - x) * dx + (pz - z) * dz}：沿期望方向前进的步数；</li>
 *   <li>{@code lateral = |(px - x) * dz| + |(pz - z) * dx|}：偏离直线的横向位移；</li>
 *   <li>{@code vertical = |py - y|}：偏离起点高度。</li>
 * </ul>
 *
 * <p>两种模式：
 * <ol>
 *   <li><b>无终点模式</b>（{@code maxDistance <= 0}，Baritone 兼容）：{@link #isInGoal(int, int, int)}
 *       恒为 {@code false}，Baritone 的公式是
 *       {@code -forward * 100 + lateral * 1000 + vertical * 1000}，依靠搜索器对“最远进展节点”的挑选
 *       来推进。但 {@link Goal} 约定启发式必须非负（{@link PathNode} 也会把负值夹到 0），
 *       所以本实现把结果夹到 {@code >= 0}：净效果变成“轴线上 0、偏离轴线每格 +1000”，
 *       <b>前进奖励消失</b>。因此在当前搜索器上该模式几乎不会产生可用的长通道路径，
 *       仅用于“让搜索尽量待在轴线上”的辅助约束；需要真正挖一条直线通道请用下面有终点模式。</li>
 *   <li><b>有终点模式</b>（{@code maxDistance > 0}，推荐的 AutoBridge 用法）：{@link #isInGoal(int, int, int)}
 *       在“沿方向前进 {@code maxDistance} 格且横向/竖直偏差为 0”时成立，启发式
 *       {@code h = (maxDistance - forward) * WALK_ONE_BLOCK_COST + lateral * 1000 + vertical * 1000}
 *       （夹到 {@code >= 0}）。这是一个有确定终点的合法 A* 目标：越靠近通道尽头代价越低，
 *       偏离轴线代价极高，从而让搜索沿着 {@code direction} 直线挖过去。</li>
 * </ol>
 *
 * <p>启发式的量纲是“近似 tick”：横向/竖直惩罚 {@code 1000} 远大于正常移动代价，因此任何绕行都不划算。
 */
public final class GoalStrictDirection implements Goal {

    /** 每沿期望方向前进一步，启发式减少的量（tick 量纲）。 */
    public static final double FORWARD_REWARD = 100.0;

    /** 每偏离直线一格（横向或竖直）的额外惩罚（tick 量纲，需远大于正常移动代价）。 */
    public static final double OFF_DIRECTION_PENALTY = 1000.0;

    private final int x;
    private final int y;
    private final int z;
    private final int dx;
    private final int dz;

    /** 通道长度（格）；{@code <= 0} 表示“无终点”的 Baritone 兼容模式。 */
    private final int maxDistance;

    /**
     * 无终点模式（Baritone 兼容）：{@link #isInGoal(int, int, int)} 恒为 false。
     *
     * @param origin    通道起点
     * @param direction 水平方向（不能是竖直方向）
     */
    public GoalStrictDirection(BlockPos origin, Direction direction) {
        this(origin, direction, 0);
    }

    /**
     * 有终点模式：到达“沿方向 {@code maxDistance} 格的方块”即算成功。
     *
     * @param origin      通道起点
     * @param direction   水平方向（不能是竖直方向）
     * @param maxDistance 通道长度（格）；{@code <= 0} 退化为无终点模式
     */
    public GoalStrictDirection(BlockPos origin, Direction direction, int maxDistance) {
        this(
                Objects.requireNonNull(origin, "origin").getX(),
                origin.getY(),
                origin.getZ(),
                dxOf(direction),
                dzOf(direction),
                maxDistance
        );
    }

    /**
     * 无终点的整数坐标构造。
     *
     * @param dx 期望方向在 X 轴的步进（-1/0/1）
     * @param dz 期望方向在 Z 轴的步进（-1/0/1）
     */
    public GoalStrictDirection(int x, int y, int z, int dx, int dz) {
        this(x, y, z, dx, dz, 0);
    }

    /**
     * 完整构造。
     *
     * @param maxDistance 通道长度（格）；{@code <= 0} 表示无终点模式
     * @throws IllegalArgumentException 方向为零向量（竖直方向或非法输入）
     */
    public GoalStrictDirection(int x, int y, int z, int dx, int dz, int maxDistance) {
        if (dx == 0 && dz == 0) {
            throw new IllegalArgumentException("direction must be horizontal and non-zero");
        }
        this.x = x;
        this.y = y;
        this.z = z;
        this.dx = dx;
        this.dz = dz;
        this.maxDistance = maxDistance;
    }

    private static int dxOf(Direction direction) {
        requireHorizontal(direction);
        return direction.getOffsetX();
    }

    private static int dzOf(Direction direction) {
        requireHorizontal(direction);
        return direction.getOffsetZ();
    }

    private static void requireHorizontal(Direction direction) {
        Objects.requireNonNull(direction, "direction");
        if (direction.getOffsetX() == 0 && direction.getOffsetZ() == 0) {
            throw new IllegalArgumentException("direction must be horizontal: " + direction);
        }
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

    public int getDx() {
        return this.dx;
    }

    public int getDz() {
        return this.dz;
    }

    /**
     * 通道长度（格）；{@code <= 0} 表示无终点模式。
     */
    public int getMaxDistance() {
        return this.maxDistance;
    }

    /**
     * 是否处于“有终点”模式。
     */
    public boolean hasEnd() {
        return this.maxDistance > 0;
    }

    /**
     * 有终点模式下：位于通道尽头（前进 {@code maxDistance} 格、横向 0、高度与原高度一致）时返回 {@code true}；
     * 无终点模式下恒为 {@code false}。
     */
    @Override
    public boolean isInGoal(int x, int y, int z) {
        if (this.maxDistance <= 0) {
            return false;
        }
        return this.lateral(x, z) == 0
                && y == this.y
                && (x - this.x) * this.dx + (z - this.z) * this.dz >= this.maxDistance;
    }

    /**
     * 方向性代价：越往前越小，横向/竖直偏移越大越大（详见类注释）。
     */
    @Override
    public double heuristic(int x, int y, int z) {
        int forward = (x - this.x) * this.dx + (z - this.z) * this.dz;
        int lateral = this.lateral(x, z);
        int vertical = Math.abs(y - this.y);

        double h;
        if (this.maxDistance > 0) {
            h = (double) (this.maxDistance - forward) * ActionCosts.WALK_ONE_BLOCK_COST;
        } else {
            h = -(double) forward * FORWARD_REWARD;
        }
        h += lateral * OFF_DIRECTION_PENALTY;
        h += vertical * OFF_DIRECTION_PENALTY;
        if (!Double.isFinite(h) || h < 0.0) {
            return 0.0;
        }
        return h;
    }

    private int lateral(int px, int pz) {
        return Math.abs((px - this.x) * this.dz) + Math.abs((pz - this.z) * this.dx);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalStrictDirection other)) {
            return false;
        }
        return this.x == other.x
                && this.y == other.y
                && this.z == other.z
                && this.dx == other.dx
                && this.dz == other.dz
                && this.maxDistance == other.maxDistance;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.y, this.z, this.dx, this.dz, this.maxDistance);
    }

    @Override
    public String toString() {
        return "GoalStrictDirection{x=" + this.x + ", y=" + this.y + ", z=" + this.z
                + ", dx=" + this.dx + ", dz=" + this.dz + ", maxDistance=" + this.maxDistance + "}";
    }
}
