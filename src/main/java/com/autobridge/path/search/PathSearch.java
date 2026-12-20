package com.autobridge.path.search;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.path.cost.CalculationContext;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.PathWorldView;

/**
 * A* 搜索的对外门面。
 *
 * <h2>本次重构做了什么</h2>
 * 原来的 {@code PathSearch} 是一个约 1700 行的单体类，里面混着 A* 本体、
 * Baritone 的各项特例、{@code PathFavoring}（偏好旧路径）、{@code MoveRiskMemory}
 * （跨搜索的失败记忆）、7 系数部分路径选择，以及 7 个逐层委托的构造器重载。
 *
 * <p>搜索实体现在搬到了 {@link PurePathSearch}，本类只做三件事：
 * <ol>
 *   <li>保留原有构造器签名与公共 API（{@link #step} / {@link #Status} / {@link #Result}），
 *       使 {@code PathController}、{@code AsyncPathSearch} 与执行层无需改动；</li>
 *   <li>把十几个构造参数翻译成一个 {@link PurePathSearch.Options}；</li>
 *   <li>对已被移除的能力给出明确说明，而不是留下静默失效的死参数。</li>
 * </ol>
 *
 * <h2>被移除的能力（有意为之）</h2>
 * <ul>
 *   <li><b>偏好上一路径</b>：给上一条路径打代价折扣，会让启发式不可采纳，
 *       并使搜索结果依赖历史。已移除，相关参数保留源码兼容但不再起作用。</li>
 *   <li><b>失败记忆</b>：{@code MoveRiskMemory} 在放置/跑酷失败时累加惩罚，
 *       使同一坐标的搜索结果随时间变化、无法复现。搜索不再读取它
 *       （执行层仍会记录，便于将来单独评估）。</li>
 *   <li><b>7 系数部分路径</b>：改为「已找到的、启发式最小的节点」，
 *       见 {@link PurePathSearch} 的 {@code trackBest}。</li>
 * </ul>
 */
public final class PathSearch {

    /** 搜索状态（保持旧签名）。 */
    public enum Status { RUNNING, SUCCESS, FAILED }

    /**
     * 搜索结果（转发到 {@link PurePathSearch.Result}）。
     *
     * <p>同时提供<b>字段</b>与<b>方法</b>两种访问方式：字段是为了兼容
     * {@code PathController} 等直接读 {@code result.success} 的调用方，
     * 方法是 {@link PurePathSearch.Result} 的原生接口。
     */
    public static final class Result {

        /** 是否成功（可能带部分路径，见 {@link #partial}）。 */
        public final boolean success;

        /** 是否只是部分路径（搜索被节点上限/区块边界打断）。 */
        public final boolean partial;

        /** 路径坐标，从起点开始。 */
        public final List<BlockPos> positions;

        /** 本次搜索已展开的节点数。 */
        public final int nodesExpanded;

        /** 结束原因（中文，便于显示）。 */
        public final String reason;

        private final PurePathSearch.Result inner;

        Result(PurePathSearch.Result inner) {
            this(inner, inner.getNodesExpanded());
        }

        Result(PurePathSearch.Result inner, int nodesExpanded) {
            this.inner = inner;
            this.success = inner.isSuccess();
            this.partial = inner.isPartial();
            this.positions = inner.getPositions();
            this.nodesExpanded = nodesExpanded;
            this.reason = inner.getReason();
        }

        public boolean isSuccess() { return this.success; }
        public boolean isPartial() { return this.partial; }
        public List<BlockPos> getPositions() { return this.positions; }
        public int getNodesExpanded() { return this.nodesExpanded; }
        public String getReason() { return this.reason; }
        public boolean hasCosts() { return this.inner.hasCosts(); }
        public double[] getCumulativeCosts() { return this.inner.getCumulativeCosts(); }
        public double cumulativeCostAt(int index) { return this.inner.cumulativeCostAt(index); }
        public double totalCost() { return this.inner.totalCost(); }

        @Override
        public String toString() { return this.inner.toString(); }
    }

    /** 走廊裁剪第一级：起终点连线两侧 24 格、竖直余量 8 格。 */
    private static final double CORRIDOR_WIDTH_NEAR = 24.0D;
    private static final int CORRIDOR_VERTICAL_NEAR = 8;

    /** 走廊裁剪第二级：放宽到两侧 56 格、竖直余量 16 格；仍失败则第三级不裁剪。 */
    private static final double CORRIDOR_WIDTH_WIDE = 56.0D;
    private static final int CORRIDOR_VERTICAL_WIDE = 16;

    private final PathWorldView world;
    private final BlockPos start;
    private final Goal goal;
    private final CalculationContext context;
    private final PurePathSearch.Options baseOptions;
    private final List<PurePathSearch.Corridor> corridorStages;
    private PurePathSearch search;
    private int corridorStage;
    private int completedNodes;
    private int finalNodesExpanded;
    private PurePathSearch.Result bestPartialResult;
    private PurePathSearch.Result finalResult;
    private Status status = Status.RUNNING;

    // ================================================================
    // 构造：保留旧签名的全部入口，全部转发到唯一的真正构造
    // ================================================================

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal) {
        this(world, start, goal, allowDiagonal, false, false, false,
                false, false, false, false, false, false, maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak) {
        this(world, start, goal, allowDiagonal, false, allowPlace, allowBreak,
                false, false, false, false, false, false, maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend) {
        this(world, start, goal, allowDiagonal, false, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, false, false, false,
                maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint) {
        this(world, start, goal, allowDiagonal, false, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, false, false, canSprint,
                maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb) {
        this(world, start, goal, allowDiagonal, false, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, allowClimb, false, canSprint,
                maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical) {
        this(world, start, goal, allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, allowClimb, false, canSprint,
                maxNodes, maxFallHeight, null);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming) {
        this(world, start, goal, allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, allowClimb, allowSwimming,
                canSprint, maxNodes, maxFallHeight, null);
    }

    /** 带上下文的 15 参构造。 */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, CalculationContext context) {
        this(world, start, goal, allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, allowClimb, allowSwimming,
                canSprint, maxNodes, maxFallHeight, context);
    }

    /** 直接使用调用方给定的搜索选项（挖矿专用快速搜索 / 回退完整 A* 使用）。 */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      PurePathSearch.Options options, CalculationContext context) {
        this(world, start, goal, options, context, List.of());
    }

    /** 从上下文直接派生全部开关（不做走廊裁剪，兼容旧调用）。 */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context) {
        this(world, start, goal, maxNodes, maxFallHeight, context, null);
    }

    /**
     * 从上下文派生全部开关，并在 {@code corridorTarget != null} 时启用起终点走廊裁剪：
     * 窄走廊（24 格）→ 宽走廊（56 格）→ 不裁剪 三级自动放宽。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context,
                      BlockPos corridorTarget) {
        this(world, start, goal,
                context == null || context.options().allowDiagonal(),
                context == null || context.options().allowDiagonalVertical(),
                context == null || context.options().allowPlace(),
                context == null || context.options().allowBreak(),
                context == null || context.options().allowDownward(),
                context == null || context.options().allowParkour(),
                context == null || context.options().allowParkourAscend(),
                context == null || context.options().allowClimb(),
                context == null || (context.options().allowSwimming() && context.canSprint()),
                context != null && context.canSprint(),
                maxNodes, maxFallHeight, context, corridorTarget);
    }

    /** 旧签名私有构造：不做走廊裁剪。 */
    private PathSearch(PathWorldView world, BlockPos start, Goal goal,
                       boolean allowDiagonal, boolean allowDiagonalVertical,
                       boolean allowPlace, boolean allowBreak, boolean allowDownward,
                       boolean allowParkour, boolean allowParkourAscend, boolean allowClimb,
                       boolean allowSwimming, boolean canSprint,
                       int maxNodes, int maxFallHeight, CalculationContext context) {
        this(world, start, goal, allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak,
                allowDownward, allowParkour, allowParkourAscend, allowClimb, allowSwimming,
                canSprint, maxNodes, maxFallHeight, context, null);
    }

    /**
     * 真正构造：把开关装进 {@link PurePathSearch.Options}，并建立走廊逐级放宽的阶段。
     */
    private PathSearch(PathWorldView world, BlockPos start, Goal goal,
                       boolean allowDiagonal, boolean allowDiagonalVertical,
                       boolean allowPlace, boolean allowBreak, boolean allowDownward,
                       boolean allowParkour, boolean allowParkourAscend, boolean allowClimb,
                       boolean allowSwimming, boolean canSprint,
                       int maxNodes, int maxFallHeight, CalculationContext context,
                       BlockPos corridorTarget) {
        this(world, start, goal,
                buildOptions(allowDiagonal, allowDiagonalVertical, allowPlace, allowBreak,
                        allowDownward, allowParkour, allowParkourAscend, allowClimb,
                        allowSwimming, canSprint, maxNodes, maxFallHeight, context),
                context, buildCorridorStages(start, corridorTarget));
    }

    private PathSearch(PathWorldView world, BlockPos start, Goal goal,
                       PurePathSearch.Options baseOptions, CalculationContext context,
                       List<PurePathSearch.Corridor> corridorStages) {
        this.world = world;
        this.start = start;
        this.goal = goal;
        this.context = context;
        this.baseOptions = baseOptions;
        this.corridorStages = corridorStages == null ? List.of() : corridorStages;
        this.corridorStage = 0;
        PurePathSearch.Options firstOptions = this.corridorStages.isEmpty()
                ? baseOptions
                : baseOptions.withCorridor(this.corridorStages.get(0), baseOptions.maxNodes());
        this.search = new PurePathSearch(world, start, goal, firstOptions, context);
    }

    private static PurePathSearch.Options buildOptions(
            boolean allowDiagonal, boolean allowDiagonalVertical,
            boolean allowPlace, boolean allowBreak, boolean allowDownward,
            boolean allowParkour, boolean allowParkourAscend, boolean allowClimb,
            boolean allowSwimming, boolean canSprint,
            int maxNodes, int maxFallHeight, CalculationContext context) {
        // 跑酷落点放置与极限跳依赖权重，无法从布尔参数推断，只能问上下文。
        boolean allowParkourPlace = context != null
                && context.options().allowParkourPlace()
                && context.options().weights().parkourPlaceEnabled()
                && context.options().weights().placeEnabled();
        boolean allowExtremeParkour = context != null
                && context.options().weights().extremeParkourAllowed();

        double heuristicScale = context != null ? context.options().heuristicScale() : 3.5D;
        if (!Double.isFinite(heuristicScale) || heuristicScale <= 0.0D) {
            heuristicScale = 3.5D;
        }
        return new PurePathSearch.Options(
                maxNodes,
                maxFallHeight,
                heuristicScale,
                allowDiagonal,
                allowDiagonalVertical,
                allowPlace,
                allowBreak,
                allowDownward,
                allowParkour,
                allowParkourAscend,
                allowParkourPlace,
                allowExtremeParkour,
                allowClimb,
                allowSwimming,
                canSprint,
                null,
                null,
                false);
    }

    private static List<PurePathSearch.Corridor> buildCorridorStages(BlockPos start, BlockPos corridorTarget) {
        if (start == null || corridorTarget == null) {
            return List.of();
        }
        ArrayList<PurePathSearch.Corridor> stages = new ArrayList<>(3);
        stages.add(PurePathSearch.Corridor.of(start, corridorTarget,
                CORRIDOR_WIDTH_NEAR, CORRIDOR_VERTICAL_NEAR));
        stages.add(PurePathSearch.Corridor.of(start, corridorTarget,
                CORRIDOR_WIDTH_WIDE, CORRIDOR_VERTICAL_WIDE));
        stages.add(null); // 第三级：不裁剪兜底
        return stages;
    }

    // ================================================================
    // 转发 API
    // ================================================================

    public Status step(long deadlineNanos) {
        if (this.status != Status.RUNNING) {
            return this.status;
        }
        while (true) {
            PurePathSearch.State innerState = this.search.step(deadlineNanos);
            if (innerState == PurePathSearch.State.RUNNING) {
                return Status.RUNNING;
            }
            PurePathSearch.Result result = this.search.getResult();
            this.completedNodes += this.search.getNodesExpanded();
            if (result != null && result.isSuccess() && result.isPartial()) {
                this.bestPartialResult = result;
            }

            boolean retry = result != null
                    && (result.isPartial() || !result.isSuccess())
                    && this.corridorStage + 1 < this.corridorStages.size();
            if (retry) {
                int remainingNodes = this.baseOptions.maxNodes() - this.completedNodes;
                if (remainingNodes > 0) {
                    this.corridorStage++;
                    PurePathSearch.Corridor nextCorridor = this.corridorStages.get(this.corridorStage);
                    this.search = new PurePathSearch(this.world, this.start, this.goal,
                            this.baseOptions.withCorridor(nextCorridor, remainingNodes), this.context);
                    if (System.nanoTime() >= deadlineNanos) {
                        return Status.RUNNING;
                    }
                    continue;
                }
            }

            PurePathSearch.Result out = result;
            if ((out == null || !out.isSuccess()) && this.bestPartialResult != null) {
                out = this.bestPartialResult;
            }
            this.finalResult = out;
            this.finalNodesExpanded = this.completedNodes;
            this.status = out != null && out.isSuccess() ? Status.SUCCESS : Status.FAILED;
            return this.status;
        }
    }

    public Result getResult() {
        if (this.finalResult != null) {
            return new Result(this.finalResult, this.finalNodesExpanded);
        }
        PurePathSearch.Result r = this.search == null ? null : this.search.getResult();
        return r == null ? null : new Result(r, this.getNodesExpanded());
    }

    public Status getStatus() {
        return this.status;
    }

    public int getNodesExpanded() {
        if (this.status == Status.RUNNING && this.search != null) {
            return this.completedNodes + this.search.getNodesExpanded();
        }
        return this.finalNodesExpanded;
    }
}