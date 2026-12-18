package com.autobridge.path.search;

import java.util.List;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.util.math.BlockPos;

/**
 * “偏好上一路径”的代价系数表（对照 Baritone 的 {@code Favoring} 思路移植）。
 *
 * <p>重算路径时把<b>上一条路径</b>上的坐标记成折扣系数（默认 {@link #DEFAULT_COEFFICIENT} = 0.5，即代价减半，
 * 与 Baritone 的 {@code backtrackCostFavoringCoefficient} 默认值一致），{@link PathSearch} 在松弛每个邻居时
 * 把该格的移动代价乘以这里的系数。系数小于 1 表示“奖励/折扣”（贴旧路线），大于 1 表示“惩罚”（尽量避开旧路线），
 * 等于 1 则整张表为空、不产生任何影响。
 *
 * <p>除上一路径上的**精确**坐标外，还会给“路径附近”的格子一个更弱的折扣（默认水平半径
 * {@link #DEFAULT_NEAR_RADIUS} = 1、垂直 ±1、权重 {@link #DEFAULT_NEAR_WEIGHT} = 0.35，即
 * {@code nearCoefficient = 1 + (coefficient - 1) * nearWeight}），让 A* 在旧路线旁边也能获得一点偏好，
 * 不至于因为一格之差（被临时挡住、走了半步）就完全失去折扣。精确坐标的折扣永远优先于近邻折扣。
 *
 * <p>另外记录上一路径的**序号**（从 0 开始，起点→终点递增），供 {@link PathSearch} 在搜索失败/超限时
 * 退回上一路径上“走得最远”的节点（Baritone 的 backtrack 语义）。
 *
 * <p>本类构造后只读、不可变；键使用 {@link PathSearch#pack(int, int, int)} 的位打包格式。非线程安全（与
 * {@link PathSearch} 一样只在主线程使用）。
 */
public final class PathFavoring {

    /** 上一路径节点的默认折扣系数（Baritone 默认值）。 */
    public static final double DEFAULT_COEFFICIENT = 0.5D;

    /** 允许的最小系数：小于等于 0 的系数会让移动代价变成 0，破坏 A* 的正权前提，这里夹到该下界。 */
    public static final double MIN_COEFFICIENT = 0.01D;

    /** 允许的最大系数（惩罚上限，避免代价被放大到 {@link com.autobridge.path.model.ActionCosts#COST_INF} 附近）。 */
    public static final double MAX_COEFFICIENT = 10.0D;

    /** 默认的近邻水平半径（格，切比雪夫距离）。 */
    public static final int DEFAULT_NEAR_RADIUS = 1;

    /** 近邻折扣相对精确折扣的权重：0 表示不奖励近邻，1 表示近邻与精确坐标同权。 */
    public static final double DEFAULT_NEAR_WEIGHT = 0.35D;

    /** 空表（无任何偏好）。 */
    private static final PathFavoring EMPTY = new PathFavoring();

    /** 打包坐标 → 代价系数；未命中返回 1.0（无折扣）。 */
    private final Long2DoubleOpenHashMap favorings;

    /** 仅上一路径精确坐标：打包坐标 → 该坐标在上一路径里的序号；未命中返回 -1。 */
    private final Long2IntOpenHashMap pathIndexes;

    private final double coefficient;
    private final int nearRadius;
    private final double nearCoefficient;

    private PathFavoring() {
        this.coefficient = 1.0D;
        this.nearRadius = 0;
        this.nearCoefficient = 1.0D;
        this.favorings = new Long2DoubleOpenHashMap();
        this.favorings.defaultReturnValue(1.0D);
        this.pathIndexes = new Long2IntOpenHashMap();
        this.pathIndexes.defaultReturnValue(-1);
    }

    /**
     * 用上一路径与折扣系数构造（近邻半径与权重使用默认值）。
     *
     * @param previousPath 上一路径坐标（起点 → 终点顺序；可为 {@code null}/空，表示无偏好）
     * @param coefficient  折扣系数：&lt; 1 折扣、&gt; 1 惩罚、= 1 关闭（非法值会按 {@link #sanitizeCoefficient} 夹取）
     */
    public PathFavoring(List<BlockPos> previousPath, double coefficient) {
        this(previousPath, coefficient, DEFAULT_NEAR_RADIUS, DEFAULT_NEAR_WEIGHT);
    }

    /**
     * 完整构造。
     *
     * @param previousPath 上一路径坐标（起点 → 终点顺序；可为 {@code null}/空）
     * @param coefficient  折扣系数（&lt; 1 折扣、&gt; 1 惩罚、= 1 关闭）
     * @param nearRadius   近邻水平半径（格，0 表示只折扣精确路径坐标；上限 4）
     * @param nearWeight   近邻权重（0..1；0 表示不奖励近邻，1 表示与精确坐标同权）
     */
    public PathFavoring(List<BlockPos> previousPath, double coefficient, int nearRadius, double nearWeight) {
        this.coefficient = sanitizeCoefficient(coefficient);
        this.nearRadius = Math.max(0, Math.min(4, nearRadius));
        double weight = Double.isFinite(nearWeight) ? Math.max(0.0D, Math.min(1.0D, nearWeight)) : DEFAULT_NEAR_WEIGHT;
        this.nearCoefficient = 1.0D + (this.coefficient - 1.0D) * weight;
        this.favorings = new Long2DoubleOpenHashMap();
        this.favorings.defaultReturnValue(1.0D);
        this.pathIndexes = new Long2IntOpenHashMap();
        this.pathIndexes.defaultReturnValue(-1);

        if (previousPath == null || previousPath.isEmpty() || this.coefficient == 1.0D) {
            return;
        }
        int index = 0;
        for (BlockPos pos : previousPath) {
            if (pos != null) {
                long key = PathSearch.pack(pos.getX(), pos.getY(), pos.getZ());
                this.favorings.put(key, this.coefficient);
                // 路径若重复经过同一坐标，保留更靠后的序号（“走得更远”）。
                this.pathIndexes.put(key, index);
            }
            index++;
        }
        if (this.nearRadius <= 0 || this.nearCoefficient == 1.0D) {
            return;
        }
        // 第二遍写入近邻折扣；已存在的精确路径坐标保持强折扣不被覆盖。
        for (BlockPos pos : previousPath) {
            if (pos == null) {
                continue;
            }
            for (int dx = -this.nearRadius; dx <= this.nearRadius; dx++) {
                for (int dz = -this.nearRadius; dz <= this.nearRadius; dz++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        if (dx == 0 && dz == 0 && dy == 0) {
                            continue;
                        }
                        long key = PathSearch.pack(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                        if (!this.favorings.containsKey(key)) {
                            this.favorings.put(key, this.nearCoefficient);
                        }
                    }
                }
            }
        }
    }

    /**
     * 空偏好表（等价于不启用“偏好上一路径”）。
     */
    public static PathFavoring empty() {
        return EMPTY;
    }

    /**
     * 把系数夹到合法范围：非有限值回落到默认值，过小/过大分别夹到
     * {@link #MIN_COEFFICIENT}/{@link #MAX_COEFFICIENT}。
     */
    public static double sanitizeCoefficient(double coefficient) {
        if (!Double.isFinite(coefficient)) {
            return DEFAULT_COEFFICIENT;
        }
        if (coefficient > MAX_COEFFICIENT) {
            return MAX_COEFFICIENT;
        }
        if (coefficient < MIN_COEFFICIENT) {
            return MIN_COEFFICIENT;
        }
        return coefficient;
    }

    public boolean isEmpty() {
        return this.favorings.isEmpty();
    }

    /**
     * 表内条目数（精确路径坐标 + 近邻坐标；启用近邻时远大于路径长度）。
     */
    public int size() {
        return this.favorings.size();
    }

    /**
     * 上一路径节点使用的（精确）折扣系数。
     */
    public double getCoefficient() {
        return this.coefficient;
    }

    public int getNearRadius() {
        return this.nearRadius;
    }

    public double getNearCoefficient() {
        return this.nearCoefficient;
    }

    /**
     * 某个打包坐标的代价系数（未命中返回 1.0）。
     */
    public double favor(long packedKey) {
        return this.favorings.get(packedKey);
    }

    /**
     * {@link #favor(long)} 的坐标重载。
     */
    public double favor(int x, int y, int z) {
        return this.favorings.get(PathSearch.pack(x, y, z));
    }

    /**
     * 某个打包坐标如果正好在上一路径上，返回它在上一路径里的序号（0 起）；否则返回 -1。
     * 近邻坐标不算“在上一路径上”。
     */
    public int previousPathIndex(long packedKey) {
        return this.pathIndexes.get(packedKey);
    }

    @Override
    public String toString() {
        return "PathFavoring{coefficient=" + this.coefficient
                + ", nearRadius=" + this.nearRadius
                + ", nearCoefficient=" + this.nearCoefficient
                + ", entries=" + this.favorings.size()
                + ", pathNodes=" + this.pathIndexes.size()
                + "}";
    }
}
