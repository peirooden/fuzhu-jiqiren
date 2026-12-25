package com.autobridge.path.search;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.cost.MovementWeights;
import com.autobridge.path.movement.MoveOptions;
import com.autobridge.path.movement.MoveSink;
import com.autobridge.path.movement.Movement;
import com.autobridge.path.movement.MovementHelper;
import com.autobridge.path.movement.Moves;
import com.autobridge.path.movement.MutableMoveResult;
import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathNode;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalSurfaceXZ;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.util.math.BlockPos;

/**
 * 纯 A* 寻路搜索。
 *
 * <h2>设计</h2>
 * 这是一次彻底的清理重构：只保留 A* 本身，把所有历史和特例全部移除。
 *
 * <table border="1">
 *   <caption>移除项</caption>
 *   <tr><th>移除</th><th>原因</th></tr>
 *   <tr><td>{@code MoveRiskMemory}（失败记忆）</td>
 *       <td>跨搜索共享的可变状态，会让同一起点终点的搜索结果依赖于历史，无法复现</td></tr>
 *   <tr><td>7 系数部分路径终点选择</td>
 *       <td>每次 relax 都要更新 7 个候选，是纯开销；部分路径改为「已找到的最优节点」</td></tr>
 *   <tr><td>{@code canExtendBridgeFrom} 的 128 层回溯</td>
 *       <td>每次 relax 回溯最多 128 个祖先并逐格查询世界：单次搜索可达千万次查询</td></tr>
 *   <tr><td>7 个逐层委托的重载构造</td>
 *       <td>改为单一 {@link Options} 记录</td></tr>
 * </table>
 *
 * <h2>保留</h2>
 * <p>偏好上一路径（移植自 Soprano/Baritone {@code Favoring}）：在单次搜索的 {@link Options} 里传入
 * 上一路径坐标快照，落在该路径上的终点节点按 {@link #BACKTRACK_COST_FAVORING_COEFFICIENT} 打折；
 * 不读取任何全局可变状态，因此同一 {@link Options} 的搜索结果可复现。
 *
 * <p>全部移动语义（9 组方向），因为它们定义了「什么是合法的移动」：
 * <ol>
 *   <li>同层直走（含搭桥、挖穿、跨水面）</li>
 *   <li>上台阶 +1</li>
 *   <li>下落 / 下台阶（含落地水桶放宽）</li>
 *   <li>同层对角</li>
 *   <li>对角升降 ±1</li>
 *   <li>立柱上搭</li>
 *   <li>向下挖 / 水中竖直</li>
 *   <li>跑酷跳跃（含落点放置）</li>
 *   <li>攀爬</li>
 * </ol>
 *
 * <h2>closed set 的取舍</h2>
 * 节点一旦出堆就标记为已展开，代价再变优也不重新打开。
 * 标准 A* 在启发式可采纳且一致时「重开」永远无用；本实现用加权启发式
 * （{@link #heuristicScale}，由 {@code PathingOptions.heuristicScale} 提供，默认 3.5，见 {@link Options#heuristicScale()}），
 * 本来就不保证最优，所以放弃重开是正确的取舍 —— 它换掉了「同一格被反复展开」这个主要浪费源。
 */
public final class PurePathSearch {

    // ================================================================
    // 搜索选项：单一入口，取代原先 7 个逐层委托的构造器
    // ================================================================

    /**
     * 搜索空间裁剪盒（闭区间）：只允许展开盒内的节点。{@code null} 表示不裁剪。
     */
    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

        public Bounds {
            if (minX > maxX) {
                int t = minX;
                minX = maxX;
                maxX = t;
            }
            if (minY > maxY) {
                int t = minY;
                minY = maxY;
                maxY = t;
            }
            if (minZ > maxZ) {
                int t = minZ;
                minZ = maxZ;
                maxZ = t;
            }
        }

        /** 覆盖起点与目标的连线、四周各外扩 {@code margin} 格的盒子。 */
        public static Bounds around(BlockPos start, BlockPos target, int margin) {
            return aroundTargets(start, target == null ? List.of() : List.of(target), margin);
        }

        /**
         * 覆盖起点与全部目标的包围盒、四周各外扩 {@code margin} 格
         * （挖矿 GoalComposite 有多个候选矿点时使用）。
         */
        public static Bounds aroundTargets(BlockPos start, Collection<BlockPos> targets, int margin) {
            int m = Math.max(0, margin);
            if (start == null) {
                if (targets == null || targets.isEmpty()) {
                    return new Bounds(0, 0, 0, 0, 0, 0);
                }
                BlockPos first = targets.iterator().next();
                start = first;
            }
            int minX = start.getX() - m;
            int maxX = start.getX() + m;
            int minY = start.getY() - m;
            int maxY = start.getY() + m;
            int minZ = start.getZ() - m;
            int maxZ = start.getZ() + m;
            if (targets != null) {
                for (BlockPos target : targets) {
                    if (target == null) {
                        continue;
                    }
                    minX = Math.min(minX, target.getX() - m);
                    maxX = Math.max(maxX, target.getX() + m);
                    minY = Math.min(minY, target.getY() - m);
                    maxY = Math.max(maxY, target.getY() + m);
                    minZ = Math.min(minZ, target.getZ() - m);
                    maxZ = Math.max(maxZ, target.getZ() + m);
                }
            }
            return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        }

        public boolean contains(int x, int y, int z) {
            return x >= this.minX && x <= this.maxX
                    && y >= this.minY && y <= this.maxY
                    && z >= this.minZ && z <= this.maxZ;
        }
    }

    /**
     * 线段走廊裁剪：节点在水平面上必须落在起点—终点连线两侧 {@code width} 格内，
     * 竖直方向限制在起终点高度带外扩 {@code verticalMargin} 格内。
     * 对角/长距离路径不会像矩形包围盒那样把整个对角矩形都纳入搜索。
     */
    public record Corridor(int startX, int startZ, int goalX, int goalZ,
                           int minY, int maxY, double width) {

        public static Corridor of(BlockPos start, BlockPos goal, double width, int verticalMargin) {
            int margin = Math.max(0, verticalMargin);
            int minY = Math.min(start.getY(), goal.getY()) - margin;
            int maxY = Math.max(start.getY(), goal.getY()) + margin;
            return new Corridor(start.getX(), start.getZ(), goal.getX(), goal.getZ(),
                    minY, maxY, Math.max(0.0D, width));
        }

        public boolean contains(int x, int y, int z) {
            if (y < this.minY || y > this.maxY) {
                return false;
            }
            double px = x + 0.5D;
            double pz = z + 0.5D;
            double sx = this.startX + 0.5D;
            double sz = this.startZ + 0.5D;
            double gx = this.goalX + 0.5D;
            double gz = this.goalZ + 0.5D;
            double dx = gx - sx;
            double dz = gz - sz;
            double len2 = dx * dx + dz * dz;
            double t = len2 < 1.0E-9D ? 0.0D : ((px - sx) * dx + (pz - sz) * dz) / len2;
            t = Math.max(0.0D, Math.min(1.0D, t));
            double cx = sx + dx * t;
            double cz = sz + dz * t;
            double ex = px - cx;
            double ez = pz - cz;
            return ex * ex + ez * ez <= this.width * this.width;
        }
    }

    /**
     * 一次搜索的全部选项。
     *
     * <p>所有「是否允许某类移动」的开关都在这里；调用方构造一个实例即可，
     * 不再需要匹配构造器重载。
     */
    public record Options(
            /** 可选硬安全上限：{@code <= 0} 表示禁用；正常终止由时间预算负责。 */
            int maxNodes,
            int maxFallHeight,
            /** 加权启发式倍率。1.0 = 标准 A*（可采纳）；&gt;1 更快但不保证最优。 */
            double heuristicScale,
            boolean allowDiagonal,
            boolean allowDiagonalVertical,
            boolean allowPlace,
            boolean allowBreak,
            boolean allowDownward,
            boolean allowParkour,
            boolean allowParkourAscend,
            boolean allowParkourPlace,
            /** 是否允许 4 格间隙的极限跳（需要 {@code parkourWeight >= 8}）。 */
            boolean allowExtremeParkour,
            boolean allowClimb,
            boolean allowSwimming,
            boolean canSprint,
            /** 搜索空间裁剪盒；{@code null} 表示不裁剪。 */
            Bounds bounds,
            /** 起终点走廊裁剪；{@code null} 表示不裁剪。 */
            Corridor corridor,
            /** Greedy Best-First：只按启发式 h 排序（忽略已走代价 g），节点更少但不保证最短。 */
            boolean greedyBestFirst,
            /**
             * 冻结的岩浆块可站立选项：结构视图仍把岩浆块视为危险方块，
             * 这里为 {@code true} 时才允许把岩浆块当作可踩支撑（与执行期 MoveOptions 同一快照）。
             */
            boolean allowWalkOnMagmaBlocks,
            /**
             * 地表寻路约束：所有展开节点必须位于列地表脚位及以上（拒绝洞穴/地下/室内被覆盖层），
             * 且到达 {@link GoalSurfaceXZ} 时必须恰好落在目标列的地表脚位；起点的 9x9 邻域
             * 作为“脱困区”豁免，方便玩家从洞穴/屋内走出到地表。
             */
            boolean surfaceNavigation,
            /**
             * 上一路径坐标快照（可空/空列表表示不偏好）：落在这些坐标上的终点节点按
             * {@link PurePathSearch#BACKTRACK_COST_FAVORING_COEFFICIENT} 打折，移植自 Soprano/Baritone {@code Favoring}。
             */
            List<BlockPos> previousPath) {

        public Options {
            previousPath = previousPath == null ? List.of() : List.copyOf(previousPath);
        }

        /** 复制选项并替换走廊与节点上限（供走廊逐级放宽重试使用）。 */
        public Options withCorridor(Corridor newCorridor, int newMaxNodes) {
            return new Options(newMaxNodes, this.maxFallHeight, this.heuristicScale,
                    this.allowDiagonal, this.allowDiagonalVertical, this.allowPlace, this.allowBreak,
                    this.allowDownward, this.allowParkour, this.allowParkourAscend,
                    this.allowParkourPlace, this.allowExtremeParkour, this.allowClimb,
                    this.allowSwimming, this.canSprint, this.bounds, newCorridor, this.greedyBestFirst,
                    this.allowWalkOnMagmaBlocks, this.surfaceNavigation, this.previousPath);
        }

        /** 复制选项并替换偏好用的上一路径快照（{@code null}/空列表表示不偏好）。 */
        public Options withPreviousPath(List<BlockPos> newPreviousPath) {
            List<BlockPos> normalized = newPreviousPath == null ? List.of() : List.copyOf(newPreviousPath);
            if (normalized.equals(this.previousPath)) {
                return this;
            }
            return new Options(this.maxNodes, this.maxFallHeight, this.heuristicScale,
                    this.allowDiagonal, this.allowDiagonalVertical, this.allowPlace, this.allowBreak,
                    this.allowDownward, this.allowParkour, this.allowParkourAscend,
                    this.allowParkourPlace, this.allowExtremeParkour, this.allowClimb,
                    this.allowSwimming, this.canSprint, this.bounds, this.corridor, this.greedyBestFirst,
                    this.allowWalkOnMagmaBlocks, this.surfaceNavigation, normalized);
        }

        /** 复制选项并设置地表寻路开关。 */
        public Options withSurfaceNavigation(boolean surfaceNavigation) {
            if (this.surfaceNavigation == surfaceNavigation) {
                return this;
            }
            return new Options(this.maxNodes, this.maxFallHeight, this.heuristicScale,
                    this.allowDiagonal, this.allowDiagonalVertical, this.allowPlace, this.allowBreak,
                    this.allowDownward, this.allowParkour, this.allowParkourAscend,
                    this.allowParkourPlace, this.allowExtremeParkour, this.allowClimb,
                    this.allowSwimming, this.canSprint, this.bounds, this.corridor, this.greedyBestFirst,
                    this.allowWalkOnMagmaBlocks, surfaceNavigation, this.previousPath);
        }

        /**
         * 默认选项：与 {@code PathingConfig} 的默认值一致。
         *
         * <p>岩浆块可站立默认关闭（{@code false}，与 {@code PathingConfig.allowWalkOnMagmaBlocks} 的默认值一致）；
         * 需要开启时由调用方从冻结上下文派生（见 {@link #from}）或显式设置。
         */
        public static Options defaults() {
            return new Options(200_000, 3, 3.5D,
                    true, true, true, true, true,
                    true, true, false, false, true, true, true,
                    null, null, false, false, false, List.of());
        }

        /** 从冻结上下文派生全部开关（上下文为 {@code null} 时退化为 {@link #defaults()}）。 */
        public static Options from(CalculationContext context, int maxNodes, int maxFallHeight) {
            if (context == null) {
                return defaults();
            }
            MovementWeights w = context.options().weights();
            double heuristicScale = context.options().heuristicScale();
            if (!Double.isFinite(heuristicScale) || heuristicScale <= 0.0D) {
                heuristicScale = Options.defaults().heuristicScale();
            }
            return new Options(
                    maxNodes,
                    maxFallHeight,
                    heuristicScale,
                    context.options().allowDiagonal(),
                    context.options().allowDiagonalVertical(),
                    context.options().allowPlace() && context.hasThrowaway() && w.placeEnabled(),
                    context.options().allowBreak(),
                    context.options().allowDownward(),
                    context.options().allowParkour() && w.parkourEnabled(),
                    context.options().allowParkourAscend() && w.parkourEnabled(),
                    context.options().allowParkourPlace() && w.parkourPlaceEnabled() && w.placeEnabled(),
                    w.extremeParkourAllowed(),
                    context.options().allowClimb(),
                    context.canSwim(),
                    context.canSprint(),
                    null,
                    null,
                    false,
                    context.options().allowWalkOnMagmaBlocks(),
                    false,
                    List.of());
        }
    }

    // ================================================================
    // 常量
    // ================================================================

    /** 代价比较的容差：小于它视为「没有变优」，避免浮点误差引发无意义的重新入堆。 */
    private static final double EPSILON = 1.0E-4D;

    /**
     * 上一路径偏好系数（移植自 Soprano/Baritone {@code backtrackCostFavoringCoefficient}，默认 0.5）：
     * 终点落在上一路径上的边，其移动代价乘以该系数。与 Soprano 一致，系数为 1 时完全跳过偏好。
     */
    public static final double BACKTRACK_COST_FAVORING_COEFFICIENT = 0.5D;

    /** 与 Soprano/Baritone 一致：找到离起点超过 5 格的路径后，主超时开始生效。 */
    private static final double MIN_DIST_PATH = 5.0D;
    private static final double MIN_DIST_PATH_SQ = MIN_DIST_PATH * MIN_DIST_PATH;

    /** 超时检查间隔（节点数）：每 64 个展开节点检查一次，避免每节点读时钟的开销。 */
    private static final int TIME_CHECK_INTERVAL_MASK = 63;

    // ================================================================
    // 状态
    // ================================================================

    public enum Status { RUNNING, SUCCESS, FAILED }

    /** 搜索状态：可由调用方反复 {@link PurePathSearch#step(long)} 推进。 */
    public enum State { RUNNING, SUCCESS, FAILED }

    private final PathWorldView world;
    private final Goal goal;
    private final Goal heuristicGoal;
    private final Options opts;

    /**
     * 冻结的代价上下文（工具、饥饿、水桶、灵魂沙、水流）。
     *
     * <p>它<b>只作为只读的代价来源</b>，不参与「哪些移动可用」的判定 ——
     * 那些开关已经在构造时被吸收进 {@link Options} 了。
     * 这样「一次搜索一把开关」的确定性得以保持，同时保留真实的代价细节。
     */
    private final CalculationContext context;

    /** 放置偏好权重（权重越低，每放一块的额外代价越高）。 */
    private final MovementWeights weights;

    /** 跳跃额外偏好惩罚（tick/次），来自冻结的寻路配置。 */
    private final double jumpPenalty;

    /** 水陆切换额外偏好惩罚（tick/次）。 */
    private final double waterTransitionPenalty;

    /** 一次搜索冻结的移动开关/权重快照；{@link Moves}/{@link MovementHelper} 只读它。 */
    private final MoveOptions moveOptions;

    /** 是否启用冻结的地表寻路约束（节点必须位于列地表脚位及以上）。 */
    private final boolean surfaceNavigation;

    /** 上一路径坐标 → 偏好系数（默认 1.0 = 不偏好）。 */
    private final Long2DoubleOpenHashMap favorings = new Long2DoubleOpenHashMap();

    /** 每个节点只查一次偏好系数（NaN 表示尚未缓存），避免同一邻居被多条边反复查表。 */
    private final Long2DoubleOpenHashMap favorCache = new Long2DoubleOpenHashMap();

    /** 是否存在非空上一路径偏好；为空时松弛热路径完全跳过偏好分支。 */
    private final boolean hasFavoring;

    /** 邻居定价复用的结果对象（搜索热路径不分配 Movement 对象）。 */
    private final MutableMoveResult moveResult = new MutableMoveResult();

    /** 全部候选边生成器，顺序决定等价代价时的平局选择。 */
    private static final Moves[] MOVES = Moves.values();

    /** 当前正在展开的节点；只在单线程搜索循环内使用，供 MoveSink 回调读取。 */
    private PathNode expandingCurrent;

    private final MoveSink moveSink = new MoveSink() {
        @Override
        public void accept(Moves kind, MutableMoveResult res) {
            relaxEdge(PurePathSearch.this.expandingCurrent, kind, res.x, res.y, res.z, res.cost);
        }
    };

    private final int startX;
    private final int startY;
    private final int startZ;

    private final int bottomY;
    private final int topYExclusive;

    /** 已展开的格子（closed set）：出堆即加入，之后不再展开。 */
    private final LongOpenHashSet closed = new LongOpenHashSet();

    /** 已生成的节点（开集 + 闭集）。用 fastutil 避免 {@code Long} 装箱。 */
    private final Long2ObjectOpenHashMap<PathNode> nodes = new Long2ObjectOpenHashMap<>();

    private final BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();

    private final PathNode startNode;

    /** 已找到的、离目标最近的节点：搜索失败时用它产出部分路径。 */
    private PathNode bestNode;

    private int nodesExpanded;
    private int unloadedBorderNodes;
    private State state = State.RUNNING;
    private Result result;

    /** 搜索起始时刻（{@link System#nanoTime()}），用于主/失败时间预算。 */
    private final long searchStartNanos;

    /** 主超时（纳秒）：一旦 {@link #failing} 为 false（已找到 >5 格进展）即生效。 */
    private final long primaryTimeoutNanos;

    /** 失败超时（纳秒）：搜索的绝对时间上限。 */
    private final long failureTimeoutNanos;

    /** 未加载区块边界节点计数上限（构造时从 PathingConfig 冻结）。 */
    private final int maxChunkBorderFetch;

    /** 是否仍处于「尚未找到 >5 格有效进展」的失败探测阶段（语义对齐 Soprano AStarPathFinder）。 */
    private boolean failing = true;

    /** 是否因时间预算耗尽而结束。 */
    private boolean timedOut = false;

    // ================================================================
    // 结果
    // ================================================================

    /** 搜索结果（与旧实现保持二进制兼容的公共接口）。 */
    public static final class Result {

        public final boolean success;
        public final boolean partial;
        public final List<BlockPos> positions;
        /** 路径边对象：长度 = positions.size()-1（起终点相同的退化路径为空）。 */
        public final List<Movement> movements;
        public final int nodesExpanded;
        public final String reason;
        private final double[] cumulativeCosts;

        public Result(boolean success, boolean partial, List<BlockPos> positions,
                      int nodesExpanded, String reason, double[] cumulativeCosts) {
            this(success, partial, positions, nodesExpanded, reason, cumulativeCosts, List.of());
        }

        public Result(boolean success, boolean partial, List<BlockPos> positions,
                      int nodesExpanded, String reason, double[] cumulativeCosts,
                      List<Movement> movements) {
            this.success = success;
            this.partial = partial;
            this.positions = positions == null ? List.of() : List.copyOf(positions);
            this.movements = movements == null ? List.of() : List.copyOf(movements);
            this.nodesExpanded = nodesExpanded;
            this.reason = reason == null ? "" : reason;
            this.cumulativeCosts = cumulativeCosts == null ? new double[0] : cumulativeCosts.clone();
        }

        public boolean isSuccess() { return this.success; }
        public boolean isPartial() { return this.partial; }
        public List<BlockPos> getPositions() { return this.positions; }
        public List<Movement> getMovements() { return this.movements; }
        public int getNodesExpanded() { return this.nodesExpanded; }
        public String getReason() { return this.reason; }

        public boolean hasCosts() {
            return this.cumulativeCosts.length == this.positions.size() && this.cumulativeCosts.length > 0;
        }

        public double[] getCumulativeCosts() { return this.cumulativeCosts.clone(); }

        public double cumulativeCostAt(int index) {
            if (index < 0 || index >= this.cumulativeCosts.length) {
                return Double.NaN;
            }
            return this.cumulativeCosts[index];
        }

        public double totalCost() {
            int last = this.cumulativeCosts.length - 1;
            return last < 0 ? Double.NaN : this.cumulativeCosts[last];
        }

        @Override
        public String toString() {
            return "Result{success=" + this.success + ", partial=" + this.partial
                    + ", points=" + this.positions.size()
                    + ", nodes=" + this.nodesExpanded + ", reason=" + this.reason + "}";
        }
    }

    // ================================================================
    // 构造
    // ================================================================

    public PurePathSearch(PathWorldView world, BlockPos start, Goal goal,
                          Options options, CalculationContext context) {
        this(world, start, goal, options, context,
                millisToNanos(clampTimeoutMs(PathingConfig.primaryTimeoutMS,
                        PathingConfig.DEFAULT_PRIMARY_TIMEOUT_MS,
                        PathingConfig.MIN_PRIMARY_TIMEOUT_MS,
                        PathingConfig.MAX_PRIMARY_TIMEOUT_MS)),
                millisToNanos(clampTimeoutMs(PathingConfig.failureTimeoutMS,
                        PathingConfig.DEFAULT_FAILURE_TIMEOUT_MS,
                        PathingConfig.MIN_FAILURE_TIMEOUT_MS,
                        PathingConfig.MAX_FAILURE_TIMEOUT_MS)));
    }

    /**
     * 使用调用方给定的时间预算构造搜索。
     *
     * @param primaryTimeoutNanos  主超时（纳秒）：已找到离起点 &gt;5 格的有效进展后生效
     * @param failureTimeoutNanos  失败超时（纳秒）：绝对时间上限
     */
    public PurePathSearch(PathWorldView world, BlockPos start, Goal goal,
                          Options options, CalculationContext context,
                          long primaryTimeoutNanos, long failureTimeoutNanos) {
        if (world == null) throw new NullPointerException("world");
        if (start == null) throw new NullPointerException("start");
        if (goal == null) throw new NullPointerException("goal");

        this.world = world;
        this.goal = goal;
        this.opts = options == null ? Options.defaults() : options;
        this.surfaceNavigation = this.opts.surfaceNavigation();
        this.searchStartNanos = System.nanoTime();
        this.primaryTimeoutNanos = Math.max(0L, primaryTimeoutNanos);
        this.failureTimeoutNanos = Math.max(0L, failureTimeoutNanos);
        this.maxChunkBorderFetch = Math.max(PathingConfig.MIN_CHUNK_BORDER_FETCH,
                Math.min(PathingConfig.MAX_CHUNK_BORDER_FETCH, PathingConfig.pathingMaxChunkBorderFetch));
        this.context = context;
        this.weights = context != null ? context.options().weights() : MovementWeights.defaults();
        double configuredJumpPenalty = context != null ? context.jumpPenalty() : ActionCosts.JUMP_PENALTY;
        this.jumpPenalty = Double.isFinite(configuredJumpPenalty) && configuredJumpPenalty >= 0.0D
                ? configuredJumpPenalty
                : ActionCosts.JUMP_PENALTY;
        double configuredWaterTransition = context != null
                ? context.options().waterTransitionPenalty()
                : ActionCosts.WATER_TRANSITION_PENALTY_DEFAULT;
        this.waterTransitionPenalty = Double.isFinite(configuredWaterTransition)
                && configuredWaterTransition >= 0.0D
                ? configuredWaterTransition
                : ActionCosts.WATER_TRANSITION_PENALTY_DEFAULT;
        this.moveOptions = new MoveOptions(
                this.opts.allowDiagonal(),
                this.opts.allowDiagonalVertical(),
                this.opts.allowPlace(),
                this.opts.allowBreak(),
                this.opts.allowDownward(),
                this.opts.allowParkour(),
                this.opts.allowParkourAscend(),
                this.opts.allowParkourPlace(),
                this.opts.allowExtremeParkour(),
                this.opts.allowClimb(),
                this.opts.allowSwimming(),
                this.opts.canSprint(),
                this.opts.maxFallHeight(),
                this.jumpPenalty,
                this.waterTransitionPenalty,
                this.weights,
                this.opts.allowWalkOnMagmaBlocks());

        // 偏好上一路径（Soprano Favoring）：只使用本次搜索 Options 里冻结的路径快照，
        // 不读写任何全局可变状态；系数为 1 或路径为空时禁用。
        this.favorings.defaultReturnValue(1.0D);
        this.favorCache.defaultReturnValue(Double.NaN);
        List<BlockPos> previousPath = this.opts.previousPath();
        if (BACKTRACK_COST_FAVORING_COEFFICIENT != 1.0D
                && previousPath != null && !previousPath.isEmpty()) {
            for (BlockPos pos : previousPath) {
                if (pos != null) {
                    this.favorings.put(pack(pos.getX(), pos.getY(), pos.getZ()),
                            BACKTRACK_COST_FAVORING_COEFFICIENT);
                }
            }
        }
        this.hasFavoring = !this.favorings.isEmpty();

        // 加权启发式：搭桥/挖方时每步真实代价远高于「走路」，纯步速启发式无法引导，
        // 因此放大倍数让 f 值产生区分度。倍率 > 1 时不再保证最优，这是有意的取舍。
        this.heuristicGoal = (this.opts.allowPlace() || this.opts.allowBreak())
                ? new ScaledGoal(goal, this.opts.heuristicScale())
                : goal;

        this.startX = start.getX();
        this.startY = start.getY();
        this.startZ = start.getZ();

        this.bottomY = world.getBottomY();
        this.topYExclusive = this.bottomY + world.getHeight();

        this.startNode = new PathNode(this.startX, this.startY, this.startZ, this.heuristicGoal);
        this.startNode.cost = 0.0D;
        this.startNode.combinedCost = this.startNode.estimatedCostToGoal;
        this.startNode.previous = null;
        this.nodes.put(pack(this.startX, this.startY, this.startZ), this.startNode);
        this.openSet.insert(this.startNode);
        this.bestNode = this.startNode;

        // 注意：context 除用于构造时的选项派生外，还会在 expand 时传给 Moves，
        // 并在 relaxEdge 中用于叠加 FailedMoves/SwimStalls 惩罚（搜索开始时已冻结快照）。
    }

    /** 便捷构造：从上下文派生选项。 */
    public PurePathSearch(PathWorldView world, BlockPos start, Goal goal,
                          int maxNodes, int maxFallHeight, CalculationContext context) {
        this(world, start, goal, Options.from(context, maxNodes, maxFallHeight), context);
    }

    private static long clampTimeoutMs(long timeoutMs, long fallbackMs, long minMs, long maxMs) {
        long value = timeoutMs > 0L ? timeoutMs : fallbackMs;
        return Math.max(minMs, Math.min(maxMs, value));
    }

    private static long millisToNanos(long millis) {
        long clamped = Math.max(0L, Math.min(Long.MAX_VALUE / 1_000_000L, millis));
        return clamped * 1_000_000L;
    }

    // ================================================================
    // 主循环
    // ================================================================

    /**
     * 推进搜索直到本步时间预算用尽或搜索结束。
     *
     * @param deadlineNanos 本步截止时刻（{@link System#nanoTime()} 基准）
     */
    public State step(long deadlineNanos) {
        if (this.state != State.RUNNING) {
            return this.state;
        }

        // 起点本身就在目标内
        if (this.isGoalNode(this.startX, this.startY, this.startZ)) {
            this.state = State.SUCCESS;
            this.result = new Result(true, false,
                    List.of(new BlockPos(this.startX, this.startY, this.startZ)),
                    0, "起始位置已在目标内", new double[]{0.0D});
            return this.state;
        }
        if (!MovementHelper.isColumnLoaded(this.world, this.startX, this.startZ)) {
            this.state = State.FAILED;
            this.result = new Result(false, false, List.of(), 0, "起始区块未加载", null);
            return this.state;
        }

        // 每次 step 进入时也检查一次整体时间预算：即使本次时间片已过，超时也应直接收尾而不是继续 RUNNING。
        long entryNow = System.nanoTime();
        if (this.isTimedOut(entryNow)) {
            this.finishTimeout();
            return this.state;
        }
        if (entryNow >= deadlineNanos) {
            return State.RUNNING;
        }

        while (this.state == State.RUNNING) {
            if ((this.nodesExpanded & TIME_CHECK_INTERVAL_MASK) == 0) {
                long now = System.nanoTime();
                if (this.isTimedOut(now)) {
                    this.finishTimeout();
                    break;
                }
            }
            if (System.nanoTime() >= deadlineNanos) {
                return State.RUNNING;
            }
            // 节点上限仅作可选硬安全上限：<= 0 表示禁用，正常由时间预算终止。
            if (this.opts.maxNodes() > 0 && this.nodesExpanded >= this.opts.maxNodes()) {
                this.finish("超出节点上限");
                break;
            }

            PathNode current = this.openSet.removeLowest();
            if (current == null) {
                this.finish("开放集耗尽");
                break;
            }

            long key = pack(current.x, current.y, current.z);

            // closed set：出堆即标记。已展开过的节点不再展开 —— 这是本重构的核心改动。
            if (!this.closed.add(key)) {
                continue;
            }

            if (this.isGoalNode(current.x, current.y, current.z)) {
                this.state = State.SUCCESS;
                this.result = new Result(true, false, buildPath(current),
                        this.nodesExpanded, "已到达目标", buildCosts(current), buildMovements(current));
                break;
            }

            if (MovementHelper.touchesUnloadedBorder(this.world, current.x, current.z)
                    && ++this.unloadedBorderNodes >= this.maxChunkBorderFetch) {
                this.finish("到达未加载区块边界（达到抓取上限 " + this.maxChunkBorderFetch + "）");
                break;
            }

            this.nodesExpanded++;
            trackBest(current);
            expand(current);
        }

        return this.state;
    }

    /** 时间预算是否已耗尽：失败超时总是生效；主超时仅在已取得 &gt;5 格有效进展（{@code !failing}）后生效。 */
    private boolean isTimedOut(long nowNanos) {
        long elapsed = nowNanos - this.searchStartNanos;
        return elapsed >= this.failureTimeoutNanos
                || (!this.failing && elapsed >= this.primaryTimeoutNanos);
    }

    /** 以「规划超时」结束：finish() 会在存在 bestNode 时返回部分路径，否则 FAILED。 */
    private void finishTimeout() {
        this.timedOut = true;
        this.finish("规划超时");
    }

    /** 邻居成功创建或变优时更新距离进展标记（对齐 Soprano：离起点平方距离 &gt; 25 即不再处于 failing）。 */
    private void noteProgress(PathNode neighbor) {
        if (!this.failing) {
            return;
        }
        long dx = neighbor.x - this.startX;
        long dy = neighbor.y - this.startY;
        long dz = neighbor.z - this.startZ;
        if ((double) (dx * dx + dy * dy + dz * dz) > MIN_DIST_PATH_SQ) {
            this.failing = false;
        }
    }

    /**
     * 记录「离目标最近」的节点，供搜索失败时产出部分路径。
     *
     * <p>取代原先的 7 系数机制：只比较 h，不做 7 次乘法。
     */
    private void trackBest(PathNode node) {
        if (node == this.startNode) {
            return;
        }
        if (node.previous == null) {
            return;
        }
        if (node.estimatedCostToGoal < this.bestNode.estimatedCostToGoal - EPSILON) {
            this.bestNode = node;
        }
    }

    // ================================================================
    // 展开：9 组方向
    // ================================================================

    private void expand(PathNode current) {
        this.expandingCurrent = current;
        for (Moves kind : MOVES) {
            this.moveResult.reset();
            kind.apply(this.world, this.moveOptions, this.context, current, this.moveResult, this.moveSink);
        }
        this.expandingCurrent = null;
    }

    // ================================================================
    // 松弛
    // ================================================================

    /** 起点脱困豁免半径（切比雪夫格数）：允许从洞穴/屋内/树下先走到附近的地表节点。 */
    private static final int SURFACE_START_GRACE_RADIUS = 4;

    /**
     * 地表模式的节点过滤：节点 Y 必须位于该列地表脚位及以上（洞穴/矿洞/被屋顶覆盖的室内
     * 节点都低于上方支撑面，因此被拒绝）；起点周围 9x9 列豁免，便于从洞穴/屋内走出。
     */
    private boolean isSurfaceNodeAllowed(int x, int y, int z) {
        if (Math.abs(x - this.startX) <= SURFACE_START_GRACE_RADIUS
                && Math.abs(z - this.startZ) <= SURFACE_START_GRACE_RADIUS) {
            return true;
        }
        int surface = this.world.surfaceFeetY(x, z);
        return surface != PathWorldView.SURFACE_UNKNOWN && y >= surface;
    }

    /**
     * 目标判定：普通目标沿用 {@code goal.isInGoal}；地表目标额外要求落点恰好位于目标列的
     * 地表脚位（而不是同列洞穴或空中桥面）。
     */
    private boolean isGoalNode(int x, int y, int z) {
        if (!this.goal.isInGoal(x, y, z)) {
            return false;
        }
        if (this.surfaceNavigation && this.goal instanceof GoalSurfaceXZ) {
            int surface = this.world.surfaceFeetY(x, z);
            return surface != PathWorldView.SURFACE_UNKNOWN && y == surface;
        }
        return true;
    }

    /**
     * 用一条候选边的代价松弛邻居。
     *
     * <p>与旧实现的关键差异：<b>已展开（closed）的节点不再重新打开</b>。
     * 旧代码在节点出堆后仍会因代价变优而重新入堆，而主循环又不记录「已展开」，
     * 于是同一个格子会被反复展开几十次 —— 这是节点数爆炸的直接来源。
     */
    private void relaxEdge(PathNode current, Moves kind, int nx, int ny, int nz, double moveCost) {
        if (!MovementHelper.inWorldY(this.world, ny)) {
            return;
        }
        // 节点表示「脚所在的标准站位格」：可踩的低矮方块自身不能作为脚格，避免与上方标准节点形成双节点。
        // 只拒绝“既是低矮可踩、自身又可通过”的方块（台阶/地毯/薄雪）；普通实心方块（如矿石/石头）
        // 可被挖掘进入，必须保留为合法节点，否则挖矿目标的 GoalBlock / GoalTwoBlocks 永远不可达。
        if ((this.world.isWalkableOn(nx, ny, nz) && this.world.isPassable(nx, ny, nz))
                || (this.opts.allowWalkOnMagmaBlocks() && this.world.isMagmaBlock(nx, ny, nz))) {
            return;
        }
        if (!MovementHelper.doorStepAllowed(this.world, current, nx, ny, nz)) {
            return;
        }
        if (!Double.isFinite(moveCost) || moveCost <= 0.0D || moveCost >= ActionCosts.COST_INF) {
            return;
        }
        if (this.opts.bounds() != null && !this.opts.bounds().contains(nx, ny, nz)) {
            return; // 裁剪盒外：不展开
        }
        if (this.opts.corridor() != null && !this.opts.corridor().contains(nx, ny, nz)) {
            return; // 起终点走廊外：不加入搜索
        }
        if (this.surfaceNavigation && !this.isSurfaceNodeAllowed(nx, ny, nz)) {
            return; // 地表模式：拒绝地下/洞穴/被覆盖层内部节点
        }
        long key = pack(nx, ny, nz);
        if (this.closed.contains(key)) {
            return; // 已展开：不再更新，也不重新入堆
        }
        boolean currentWater = MovementHelper.isWaterBodyNode(this.world, this.moveOptions,
                current.x, current.y, current.z);
        boolean targetWater = MovementHelper.isWaterBodyNode(this.world, this.moveOptions, nx, ny, nz);
        double adjusted = moveCost;
        if (currentWater != targetWater) {
            adjusted = saturatedAdd(adjusted, this.waterTransitionPenalty);
        }
        if (currentWater && targetWater) {
            adjusted = saturatedAdd(adjusted, MovementHelper.waterTurnPenalty(current, nx, ny, nz));
        }
        if (this.context != null) {
            // 执行反馈偏好只加在 A* 边代价上（快照在搜索开始时冻结，单次搜索保持确定性）；
            // 与 Soprano AStarPathFinder 一致，SwimStalls/FailedMoves 的惩罚在移动定价之后叠加。
            adjusted = saturatedAdd(adjusted,
                    this.context.moveFailurePenalty(current.x, current.y, current.z, nx, ny, nz));
        }
        if (!Double.isFinite(adjusted) || adjusted <= 0.0D || adjusted >= ActionCosts.COST_INF) {
            return;
        }
        if (this.hasFavoring) {
            // 与 Soprano AStarPathFinder 一致：偏好折扣在移动惩罚之后、任何固定资产惩罚之前乘上，
            // 并且只按“终点格”查一次/缓存一次（偏好只关心走到哪里，不关心从哪来）。
            double favor = this.favorCache.get(key);
            if (Double.isNaN(favor)) {
                favor = this.favorings.get(key);
                this.favorCache.put(key, favor);
            }
            if (favor != 1.0D) {
                adjusted *= favor;
            }
        }
        if (!Double.isFinite(adjusted) || adjusted <= 0.0D || adjusted >= ActionCosts.COST_INF) {
            return;
        }
        double tentative = saturatedAdd(current.cost, adjusted);
        if (!Double.isFinite(tentative) || tentative >= ActionCosts.COST_INF) {
            return;
        }

        PathNode neighbor = this.nodes.get(key);
        if (neighbor == null) {
            neighbor = new PathNode(nx, ny, nz, this.heuristicGoal);
            neighbor.cost = tentative;
            neighbor.previous = current;
            neighbor.moveOrdinal = kind.ordinal();
            neighbor.combinedCost = priorityOf(tentative, neighbor);
            if (!Double.isFinite(neighbor.combinedCost)) {
                return;
            }
            this.nodes.put(key, neighbor);
            this.openSet.insert(neighbor);
            this.noteProgress(neighbor);
            return;
        }

        if (tentative < neighbor.cost - EPSILON) {
            neighbor.cost = tentative;
            neighbor.previous = current;
            neighbor.moveOrdinal = kind.ordinal();
            neighbor.combinedCost = priorityOf(tentative, neighbor);
            if (!Double.isFinite(neighbor.combinedCost)) {
                return;
            }
            if (neighbor.isOpen()) {
                this.openSet.update(neighbor);
            }
            // 不在开集且未 closed 的中间态不会出现：出堆即 closed。
            this.noteProgress(neighbor);
        }
    }
    /** 开集优先键：Greedy Best-First 只看 h，否则标准 f = g + h。 */
    private double priorityOf(double g, PathNode node) {
        double h = node.estimatedCostToGoal;
        if (this.opts.greedyBestFirst()) {
            return h;
        }
        if (!Double.isFinite(g) || !Double.isFinite(h)) {
            return Double.POSITIVE_INFINITY;
        }
        return saturatedAdd(g, h);
    }

    /**
     * 饱和加法：任一输入非有限/溢出/和达到 {@link ActionCosts#COST_INF} 时返回 {@link ActionCosts#COST_INF}，
     * 防止失败/卡住等大惩罚相加溢出成负数或 Infinity 后绕过松弛检查。
     */
    private static double saturatedAdd(double a, double b) {
        if (!Double.isFinite(a) || !Double.isFinite(b)) {
            return ActionCosts.COST_INF;
        }
        double sum = a + b;
        if (!Double.isFinite(sum) || sum >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return sum < 0.0D ? 0.0D : sum;
    }

    // ================================================================
    // 收尾
    // ================================================================

    private void finish(String reason) {
        PathNode best = this.bestNode;
        if (best != null && best != this.startNode && best.previous != null) {
            this.state = State.SUCCESS;
            this.result = new Result(true, true, buildPath(best), this.nodesExpanded,
                    reason + "，返回部分路径", buildCosts(best), buildMovements(best));
        } else {
            this.state = State.FAILED;
            this.result = new Result(false, false, List.of(), this.nodesExpanded, reason, null);
        }
    }

    private List<BlockPos> buildPath(PathNode end) {
        ArrayList<BlockPos> path = new ArrayList<>();
        for (PathNode node = end; node != null; node = node.previous) {
            path.add(new BlockPos(node.x, node.y, node.z));
        }
        Collections.reverse(path);
        return path;
    }

    /**
     * 沿搜索树把最终路径还原为 Movement 对象列表（与 {@link #buildPath} 等长减一）。
     * 每条边的类型取搜索时胜出的 {@link PathNode#moveOrdinal}；边代价取累计 g 差值
     * （包含水陆切换/转向等 A* 偏好惩罚）。
     */
    private List<Movement> buildMovements(PathNode end) {
        ArrayList<Movement> edges = new ArrayList<>();
        Moves[] kinds = MOVES;
        for (PathNode node = end; node != null && node.previous != null; node = node.previous) {
            PathNode prev = node.previous;
            int ordinal = node.moveOrdinal;
            if (ordinal < 0 || ordinal >= kinds.length) {
                continue; // 不应发生；起点/重建异常时不伪造边
            }
            BlockPos from = new BlockPos(prev.x, prev.y, prev.z);
            BlockPos to = new BlockPos(node.x, node.y, node.z);
            Movement movement = kinds[ordinal].createMovement(from, to);
            double edgeCost = node.cost - prev.cost;
            if (Double.isFinite(edgeCost)) {
                movement.overrideCost(edgeCost);
            }
            edges.add(movement);
        }
        Collections.reverse(edges);
        return edges;
    }

    private double[] buildCosts(PathNode end) {
        ArrayList<Double> costs = new ArrayList<>();
        for (PathNode node = end; node != null; node = node.previous) {
            costs.add(Double.isFinite(node.cost) ? node.cost : Double.NaN);
        }
        Collections.reverse(costs);
        double[] out = new double[costs.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = costs.get(i);
        }
        return out;
    }

    // ================================================================
    // 查询接口
    // ================================================================

    public State getState() { return this.state; }
    public Status getStatus() {
        return switch (this.state) {
            case RUNNING -> Status.RUNNING;
            case SUCCESS -> Status.SUCCESS;
            case FAILED -> Status.FAILED;
        };
    }
    public Result getResult() { return this.result; }
    public int getNodesExpanded() { return this.nodesExpanded; }
    public boolean isDone() { return this.state != State.RUNNING; }

    /** 是否因时间预算耗尽而结束（用于 PathSearch 判断不要继续重试走廊阶段）。 */
    public boolean isTimedOut() { return this.timedOut; }

    /** 主/失败超时预算（纳秒，诊断/测试用）。 */
    public long getPrimaryTimeoutNanos() { return this.primaryTimeoutNanos; }
    public long getFailureTimeoutNanos() { return this.failureTimeoutNanos; }

    /** 坐标位打包：x 占 bit 38..63，z 占 bit 12..37，y 占 bit 0..11。 */
    static long pack(int x, int y, int z) {
        return (((long) (x & 0x3FFFFFF)) << 38)
                | (((long) (z & 0x3FFFFFF)) << 12)
                | (y & 0xFFF);
    }

    /** 加权启发式包装：把基础启发式乘以倍率。 */
    private static final class ScaledGoal implements Goal {

        private final Goal base;
        private final double scale;

        ScaledGoal(Goal base, double scale) {
            this.base = base;
            this.scale = scale;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return this.base.isInGoal(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            double h = this.base.heuristic(x, y, z);
            if (!Double.isFinite(h) || h < 0.0D) {
                h = 0.0D;
            }
            double scaled = h * this.scale;
            return Double.isFinite(scaled) ? scaled : h;
        }
    }
}