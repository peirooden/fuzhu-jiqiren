package com.autobridge.path.search;

import java.util.Collection;
import java.util.List;

import com.autobridge.path.cost.CalculationContext;

import net.minecraft.util.math.BlockPos;

/**
 * 挖矿专用轻量搜索选项（与普通寻路分开）：
 *
 * <ul>
 *   <li><b>快速搜索</b>：加权 A*（{@code f = g + W·h}，{@code g} 含挖掘/放置代价，权重使用挖矿页
 *       {@code MineConfig.miningSearchWeight}，默认 {@value #FAST_HEURISTIC_SCALE}，与通用寻路的
 *       {@code PathingConfig.heuristicWeight} 完全分开）、挖矿移动子集（保留搭桥/立柱，不跑酷，
 *       保留直走/台阶/下落/对角/挖穿/攀爬/游泳）、起终点连线包围盒外扩 {@value #FAST_BOX_MARGIN} 格、
 *       节点上限 {@value #FAST_MAX_NODES}；</li>
 *   <li><b>回退完整 A*</b>：恢复全部移动类型，权重同样使用挖矿页的 {@code miningSearchWeight}，
 *       包围盒扩大到外扩 {@value #FALLBACK_BOX_MARGIN} 格，节点上限沿用 {@code PathingConfig.maxSearchNodes}。</li>
 * </ul>
 */
public final class MiningSearchOptions {

    /** 快速搜索节点上限。 */
    public static final int FAST_MAX_NODES = 5000;

    /** 快速搜索默认启发式权重（加权 A* 的 W）。 */
    public static final double FAST_HEURISTIC_SCALE = 3.0D;

    /** 快速搜索裁剪盒：起终点连线四周外扩格数。 */
    public static final int FAST_BOX_MARGIN = 8;

    /** 回退完整 A* 裁剪盒：扩大到外扩格数。 */
    public static final int FALLBACK_BOX_MARGIN = 32;

    private MiningSearchOptions() {
    }

    /** 挖矿快速搜索：加权 A* + 移动子集（保留搭桥/立柱，不跑酷）+ 小包围盒 + 节点上限。 */
    public static PurePathSearch.Options fast(CalculationContext context, BlockPos start, BlockPos target,
                                              int maxFallHeight, double heuristicScale) {
        return fast(context, start, target == null ? List.of() : List.of(target), maxFallHeight, heuristicScale);
    }

    /** 挖矿快速搜索（GoalComposite 多候选目标版本）：包围盒覆盖起点与全部候选目标。 */
    public static PurePathSearch.Options fast(CalculationContext context, BlockPos start,
                                              Collection<BlockPos> targets,
                                              int maxFallHeight, double heuristicScale) {
        Basis b = Basis.of(context);
        PurePathSearch.Bounds bounds = PurePathSearch.Bounds.aroundTargets(start, targets, FAST_BOX_MARGIN);
        double weight = Double.isFinite(heuristicScale) && heuristicScale > 0.0D
                ? heuristicScale : FAST_HEURISTIC_SCALE;
        return new PurePathSearch.Options(
                FAST_MAX_NODES,
                maxFallHeight,
                weight,
                b.allowDiagonal,
                b.allowDiagonalVertical,
                b.allowPlace,          // 保留搭桥 / 立柱
                b.allowBreak,
                b.allowDownward,
                false,                 // 不跑酷
                false,
                false,
                false,
                b.allowClimb,
                b.allowSwimming,
                b.canSprint,
                bounds,
                null,
                false,                 // 加权 A*：f = g + W·h
                b.allowWalkOnMagmaBlocks,
                false,
                List.of());
    }

    /** 回退完整 A*：恢复完整移动类型，权重仍使用挖矿专用权重，包围盒扩大到 {@value #FALLBACK_BOX_MARGIN} 格。 */
    public static PurePathSearch.Options full(CalculationContext context, BlockPos start, BlockPos target,
                                              int maxSearchNodes, int maxFallHeight, double heuristicScale) {
        return full(context, start, target == null ? List.of() : List.of(target),
                maxSearchNodes, maxFallHeight, heuristicScale);
    }

    /** 回退完整 A*（GoalComposite 多候选目标版本）：包围盒覆盖起点与全部候选目标。 */
    public static PurePathSearch.Options full(CalculationContext context, BlockPos start,
                                              Collection<BlockPos> targets,
                                              int maxSearchNodes, int maxFallHeight, double heuristicScale) {
        PurePathSearch.Options base = PurePathSearch.Options.from(context, maxSearchNodes, maxFallHeight);
        PurePathSearch.Bounds bounds = PurePathSearch.Bounds.aroundTargets(start, targets, FALLBACK_BOX_MARGIN);
        double weight = Double.isFinite(heuristicScale) && heuristicScale > 0.0D
                ? heuristicScale : FAST_HEURISTIC_SCALE;
        return new PurePathSearch.Options(
                base.maxNodes(),
                base.maxFallHeight(),
                weight,
                base.allowDiagonal(),
                base.allowDiagonalVertical(),
                base.allowPlace(),
                base.allowBreak(),
                base.allowDownward(),
                base.allowParkour(),
                base.allowParkourAscend(),
                base.allowParkourPlace(),
                base.allowExtremeParkour(),
                base.allowClimb(),
                base.allowSwimming(),
                base.canSprint(),
                bounds,
                null,
                false,
                base.allowWalkOnMagmaBlocks(),
                false,
                base.previousPath());
    }

    private record Basis(boolean allowDiagonal, boolean allowDiagonalVertical, boolean allowPlace,
                         boolean allowBreak, boolean allowDownward, boolean allowClimb, boolean allowSwimming,
                         boolean canSprint, boolean allowWalkOnMagmaBlocks) {

        static Basis of(CalculationContext context) {
            if (context == null) {
                // 与 PurePathSearch.Options.defaults() 一致：默认不允许踩岩浆块。
                return new Basis(true, true, true, true, true, true, true, true, false);
            }
            boolean canSprint = context.canSprint();
            boolean canSwim = context.canSwim();
            return new Basis(
                    context.options().allowDiagonal(),
                    context.options().allowDiagonalVertical(),
                    context.options().allowPlace() && context.hasThrowaway()
                            && context.options().weights().placeEnabled(),
                    context.options().allowBreak(),
                    context.options().allowDownward(),
                    context.options().allowClimb(),
                    canSwim,
                    canSprint,
                    context.options().allowWalkOnMagmaBlocks());
        }
    }
}
