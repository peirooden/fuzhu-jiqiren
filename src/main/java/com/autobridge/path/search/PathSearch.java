package com.autobridge.path.search;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.PathWorldView;

/**
 * A* 搜索的对外门面。
 *
 * <p>搜索实体在 {@link PurePathSearch}，本类只负责：
 * <ol>
 *   <li>接收调用方给出的 {@link PurePathSearch.Options} 或从 {@code CalculationContext}
 *       派生开关，并应用起终点走廊裁剪（near 24 → wide 56 → 不裁剪 三级回退）与时间预算；</li>
 *   <li>对外提供稳定的 {@link #step} / {@link #Status} / {@link #Result} API，
 *       必要时在多个走廊阶段之间共享剩余节点数与时间预算；</li>
 *   <li>把 {@link PurePathSearch.Result} 包装为 {@link Result} 返回。</li>
 * </ol>
 *
 * <p>旧的逐层布尔构造器重载与跨搜索失败记忆（{@code MoveRiskMemory}）参数已移除；
 * 当前保留 {@code PathController} 实际使用的入口。偏好上一路径改为通过
 * {@link PurePathSearch.Options#previousPath()} 传入单次搜索的不可变快照（不读全局可变状态）。
 * 走廊裁剪开关由调用方显式传入（{@code corridorPruning}），本类不再读取任何全局配置开关。
 * 部分路径选择使用「已找到的、启发式最小的节点」（见 {@link PurePathSearch} 的 {@code trackBest}）。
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

        /** 路径边 Movement 对象（长度 = positions.size()-1；旧路径来源可能为空）。 */
        public final List<com.autobridge.path.movement.Movement> movements;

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
            this.movements = inner.getMovements();
            this.nodesExpanded = nodesExpanded;
            this.reason = inner.getReason();
        }

        public boolean isSuccess() { return this.success; }
        public boolean isPartial() { return this.partial; }
        public List<BlockPos> getPositions() { return this.positions; }
        public List<com.autobridge.path.movement.Movement> getMovements() { return this.movements; }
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
    /** 整个 PathSearch（含走廊各阶段）共享的时间预算与起始时刻。 */
    private final long searchStartNanos;
    private final long primaryTimeoutNanos;
    private final long failureTimeoutNanos;
    private PurePathSearch search;
    private int corridorStage;
    private int completedNodes;
    private int finalNodesExpanded;
    private PurePathSearch.Result bestPartialResult;
    private PurePathSearch.Result finalResult;
    private Status status = Status.RUNNING;

    // ================================================================
    // 构造
    // ================================================================

    /**
     * 带显式时间预算的 Options + 走廊目标构造器（挖矿专用的快速/完整 A* 使用）。
     *
     * @param corridorPruning 是否启用起终点走廊裁剪（调用方显式传入，本类不读全局配置）
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      PurePathSearch.Options options, CalculationContext context,
                      BlockPos corridorTarget, boolean corridorPruning,
                      long primaryTimeoutMs, long failureTimeoutMs) {
        this(world, start, goal, options, context, List.of(),
                corridorTarget, corridorPruning, primaryTimeoutMs, failureTimeoutMs);
    }

    /**
     * 带显式时间预算与上一路径偏好快照的 Options 构造器（挖矿专用的快速/完整 A* 使用）。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      PurePathSearch.Options options, CalculationContext context,
                      List<BlockPos> previousPath, BlockPos corridorTarget, boolean corridorPruning,
                      long primaryTimeoutMs, long failureTimeoutMs) {
        this(world, start, goal,
                applyPreviousPath(options, previousPath),
                context,
                corridorPruning ? buildCorridorStages(start, corridorTarget) : List.of(),
                explicitTimeoutNanos(primaryTimeoutMs, PathingConfig.DEFAULT_PRIMARY_TIMEOUT_MS),
                explicitTimeoutNanos(failureTimeoutMs, PathingConfig.DEFAULT_FAILURE_TIMEOUT_MS));
    }

    /**
     * 从上下文派生开关 + 显式时间预算构造器（普通寻路/建筑/预规划 plan-ahead 使用）。
     *
     * @param corridorPruning 是否启用起终点走廊裁剪（调用方显式传入，本类不读全局配置）
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context,
                      BlockPos corridorTarget, boolean corridorPruning,
                      long primaryTimeoutMs, long failureTimeoutMs) {
        this(world, start, goal, maxNodes, maxFallHeight, context, List.of(),
                corridorTarget, corridorPruning, primaryTimeoutMs, failureTimeoutMs, false);
    }

    /**
     * 从上下文派生开关 + 显式时间预算 + 上一路径偏好快照构造器（普通寻路/建筑/预规划使用）。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context,
                      List<BlockPos> previousPath, BlockPos corridorTarget, boolean corridorPruning,
                      long primaryTimeoutMs, long failureTimeoutMs) {
        this(world, start, goal, maxNodes, maxFallHeight, context, previousPath,
                corridorTarget, corridorPruning, primaryTimeoutMs, failureTimeoutMs, false);
    }

    /**
     * 带冻结地表寻路开关的完整构造器（地图“寻路到地表”使用）。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context,
                      List<BlockPos> previousPath, BlockPos corridorTarget, boolean corridorPruning,
                      long primaryTimeoutMs, long failureTimeoutMs, boolean surfaceNavigation) {
        this(world, start, goal,
                buildOptions(
                        context == null || context.options().allowDiagonal(),
                        context == null || context.options().allowDiagonalVertical(),
                        context == null || context.options().allowPlace(),
                        context == null || context.options().allowBreak(),
                        context == null || context.options().allowDownward(),
                        context == null || context.options().allowParkour(),
                        context == null || context.options().allowParkourAscend(),
                        context == null || context.options().allowClimb(),
                        context == null || context.canSwim(),
                        context != null && context.canSprint(),
                        maxNodes, maxFallHeight, context, previousPath, surfaceNavigation),
                context,
                corridorPruning ? buildCorridorStages(start, corridorTarget) : List.of(),
                explicitTimeoutNanos(primaryTimeoutMs, PathingConfig.DEFAULT_PRIMARY_TIMEOUT_MS),
                explicitTimeoutNanos(failureTimeoutMs, PathingConfig.DEFAULT_FAILURE_TIMEOUT_MS));
    }

    private static PurePathSearch.Options applyPreviousPath(PurePathSearch.Options options,
                                                             List<BlockPos> previousPath) {
        PurePathSearch.Options base = options == null ? PurePathSearch.Options.defaults() : options;
        if (previousPath == null || previousPath.isEmpty()) {
            return base;
        }
        return base.withPreviousPath(previousPath);
    }

    private PathSearch(PathWorldView world, BlockPos start, Goal goal,
                       PurePathSearch.Options baseOptions, CalculationContext context,
                       List<PurePathSearch.Corridor> corridorStages,
                       long primaryTimeoutNanos, long failureTimeoutNanos) {
        this.world = world;
        this.start = start;
        this.goal = goal;
        this.context = context;
        this.baseOptions = baseOptions;
        this.corridorStages = corridorStages == null ? List.of() : corridorStages;
        this.corridorStage = 0;
        this.searchStartNanos = System.nanoTime();
        this.primaryTimeoutNanos = Math.max(0L, primaryTimeoutNanos);
        this.failureTimeoutNanos = Math.max(0L, failureTimeoutNanos);
        PurePathSearch.Options firstOptions = this.corridorStages.isEmpty()
                ? baseOptions
                : baseOptions.withCorridor(this.corridorStages.get(0), baseOptions.maxNodes());
        this.search = new PurePathSearch(world, start, goal, firstOptions, context,
                this.primaryTimeoutNanos, this.failureTimeoutNanos);
    }

    private static long explicitTimeoutNanos(long timeoutMs, long fallbackMs) {
        long ms = timeoutMs > 0L ? timeoutMs : fallbackMs;
        ms = Math.max(1L, Math.min(600_000L, ms));
        return ms * 1_000_000L;
    }

    private static PurePathSearch.Options buildOptions(
            boolean allowDiagonal, boolean allowDiagonalVertical,
            boolean allowPlace, boolean allowBreak, boolean allowDownward,
            boolean allowParkour, boolean allowParkourAscend, boolean allowClimb,
            boolean allowSwimming, boolean canSprint,
            int maxNodes, int maxFallHeight, CalculationContext context,
            List<BlockPos> previousPath, boolean surfaceNavigation) {
        // 跑酷落点放置与极限跳依赖权重，无法从布尔参数推断，只能问上下文。
        boolean allowParkourPlace = context != null
                && context.options().allowParkourPlace()
                && context.options().weights().parkourPlaceEnabled()
                && context.options().weights().placeEnabled();
        boolean allowExtremeParkour = context != null
                && context.options().weights().extremeParkourAllowed();
        boolean allowWalkOnMagmaBlocks = context != null
                && context.options().allowWalkOnMagmaBlocks();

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
                false,
                allowWalkOnMagmaBlocks,
                surfaceNavigation,
                previousPath);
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

            long elapsed = System.nanoTime() - this.searchStartNanos;
            boolean timeBudgetExhausted = this.search.isTimedOut()
                    || elapsed >= this.failureTimeoutNanos;
            boolean retry = !timeBudgetExhausted
                    && result != null
                    && (result.isPartial() || !result.isSuccess())
                    && this.corridorStage + 1 < this.corridorStages.size();
            if (retry) {
                // maxNodes <= 0 表示关闭硬上限：走廊重试时继续传 0（不因节点上限被挡住）。
                int remainingNodes;
                if (this.baseOptions.maxNodes() <= 0) {
                    remainingNodes = 0;
                } else {
                    remainingNodes = this.baseOptions.maxNodes() - this.completedNodes;
                    if (remainingNodes <= 0) {
                        retry = false;
                    }
                }
                long remainingPrimary = Math.max(0L, this.primaryTimeoutNanos - elapsed);
                long remainingFailure = Math.max(0L, this.failureTimeoutNanos - elapsed);
                if (remainingFailure <= 0L) {
                    retry = false;
                }
                if (retry) {
                    this.corridorStage++;
                    PurePathSearch.Corridor nextCorridor = this.corridorStages.get(this.corridorStage);
                    // 新阶段继承整个 PathSearch 剩余的时间预算，而不是重新拿一份完整预算。
                    this.search = new PurePathSearch(this.world, this.start, this.goal,
                            this.baseOptions.withCorridor(nextCorridor, remainingNodes), this.context,
                            remainingPrimary, remainingFailure);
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