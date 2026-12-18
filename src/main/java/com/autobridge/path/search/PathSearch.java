package com.autobridge.path.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.cost.MovementWeights;
import com.autobridge.path.search.MoveRiskMemory;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.PathNode;
import com.autobridge.path.model.PathWorldView;
/**
 * 可在主线程分时间片推进的简化 A* 寻路。
 *
 * <p>在原有“安全步行（可挖/可放/可游泳/跑酷/攀爬）”的基础上移植了 Baritone（b1214）的若干思路：
 * <ul>
 *   <li><b>偏好上一路径</b>（{@link PathFavoring}）：重算时给上一条路径（及其近邻）一个可配置的代价折扣，
 *       让新路径尽量贴着旧路线走；</li>
 *   <li><b>多系数部分路径 / 退回上一路径</b>：搜索失败或触顶时，按多个“启发式权重系数”挑选最优节点，
 *       并在启用偏好时优先退回到上一路径上已到达的最远节点；</li>
 *   <li><b>跑酷细化</b>：落点“过冲安全”检查、起跳点限制（水中/攀爬物/低矮半砖）、落点支撑放置
 *       （{@code allowPlace} 时的 parkourPlace）；</li>
 *   <li><b>对角上下</b>：按 Baritone MovementDiagonal 补齐起跳/落下条件与代价；</li>
 *   <li><b>水面移动</b>：按 Baritone 的水速模型给游泳/涉水/疑似流水定价，并允许在水面上浮一级。</li>
 * </ul>
 *
 * <p>用法：
 * <pre>{@code
 * PathSearch search = new PathSearch(view, start, new GoalXZ(x, z), 5000, 3, true);
 * PathSearch.Status status;
 * do {
 *     status = search.step(System.nanoTime() + 2_000_000L); // 每次最多推进约 2ms
 * } while (status == PathSearch.Status.RUNNING);
 * PathSearch.Result result = search.getResult();
 * }</pre>
 *
 * <p>移动生成规则（所有候选都要满足：目标列区块已加载、y 在 [bottomY, bottomY+height) 内）：
 * <ol>
 *   <li>直走（4 向）：目标格脚/头可穿过，下方可站立（允许游泳时水面格也可、允许放置时补支撑），
 *       代价按步行/疾跑/游泳/涉水速度计；</li>
 *   <li>上台阶（4 向，+1 y）：当前头顶可穿过、目标两格高可穿过、目标脚下（当前层）可站立（或为更高的水面格），
 *       代价 步行 + 跳跃 + {@link ActionCosts#JUMP_PENALTY}；</li>
 *   <li>下落/下台阶（4 向）：相邻列当前层可进入，向下找到第一个可站立支撑（或水面格），落点在允许的下落高度内
 *       且落点到 y+1 之间全部可穿过，代价 走出边缘 + 坠落 N 格 + 落回中心；</li>
 *   <li>对角同层（仅 {@code allowDiagonal}）：两条直角边与目标格都满足通行要求，代价 基础速度 * √2；</li>
 *   <li>对角上下（仅 {@code allowDiagonalVertical}）：对角 +1 / -1 格，条件与代价对齐 Baritone；</li>
 *   <li>柱式上搭 / 向下挖掘 / 跑酷跳跃（含向上跳与落点放置）/ 攀爬。</li>
 * </ol>
 *
 * <p>终止：
 * <ul>
 *   <li>满足目标 → {@link Status#SUCCESS}（{@code partial == false}）；</li>
 *   <li>开放集耗尽 / 展开节点超过 {@code maxNodes} / 总耗时超过 8 秒 → 选取部分路径终点（见
 *       {@link #selectPartialEndpoint()}）：距起点大于 5 格时返回 {@link Status#SUCCESS}
 *       （{@code partial == true}），否则 {@link Status#FAILED}；</li>
 *   <li>到达本步 {@code deadlineNanos} → 保持 {@link Status#RUNNING}，下次调用继续。</li>
 * </ul>
 *
 * <p>本类不是线程安全的，只在主线程使用；除 {@link PathWorldView} 外不访问任何客户端/服务端状态。
 */
public final class PathSearch {

    /**
     * 搜索状态。
     */
    public enum Status {
        /** 尚未完成，可继续调用 {@link PathSearch#step(long)}。 */
        RUNNING,
        /** 完成（成功到达目标，或返回了“部分路径”）。 */
        SUCCESS,
        /** 失败，无可行路径。 */
        FAILED
    }

    /**
     * 搜索结果（不可变快照）。
     */
    public static final class Result {

        /** 是否得到可用路径（含 partial 的部分路径）。 */
        public final boolean success;

        /** 是否为部分路径（因开放集耗尽/节点上限/超时而提前结束）。 */
        public final boolean partial;

        /**
         * 路径方块坐标，从起点开始（第 0 个即传入的 start），不含起点之前的任何点。
         * 失败时为空列表。
         */
        public final List<BlockPos> positions;

        /** 本次搜索已展开的节点数。 */
        public final int nodesExpanded;

        /** 结束原因（中文，便于调试显示）。 */
        public final String reason;

        /**
         * 可选元数据：每个位置的<b>累计</b>估算代价（g 值，近似 tick），下标与 {@link #positions} 一一对应。
         * 没有该元数据时为空数组（长度 0）。供执行器的成本前瞻（{@code MovementLookahead}）比较
         * “搜索时的估算代价”与“现在真要做的事的代价”。
         */
        private final double[] cumulativeCosts;

        public Result(boolean success, boolean partial, List<BlockPos> positions, int nodesExpanded, String reason) {
            this(success, partial, positions, nodesExpanded, reason, null);
        }

        public Result(boolean success, boolean partial, List<BlockPos> positions, int nodesExpanded, String reason,
                      double[] cumulativeCosts) {
            this.success = success;
            this.partial = partial;
            this.positions = positions == null ? List.of() : List.copyOf(positions);
            this.nodesExpanded = nodesExpanded;
            this.reason = reason == null ? "" : reason;
            this.cumulativeCosts = cumulativeCosts == null ? new double[0] : cumulativeCosts.clone();
        }

        /** 是否有累计代价元数据。 */
        public boolean hasCosts() {
            return this.cumulativeCosts.length == this.positions.size() && this.cumulativeCosts.length > 0;
        }

        /** 累计代价元数据（返回副本；没有时为空数组）。 */
        public double[] getCumulativeCosts() {
            return this.cumulativeCosts.clone();
        }

        /** 第 {@code index} 个位置的累计代价；越界/未知返回 {@link Double#NaN}。 */
        public double cumulativeCostAt(int index) {
            if (index < 0 || index >= this.cumulativeCosts.length) {
                return Double.NaN;
            }
            return this.cumulativeCosts[index];
        }

        /** 第 {@code index} 步（{@code index-1 -> index}）的估算代价；未知返回 {@link Double#NaN}。 */
        public double moveCostAt(int index) {
            if (index < 1 || index >= this.cumulativeCosts.length) {
                return Double.NaN;
            }
            double now = this.cumulativeCosts[index];
            double prev = this.cumulativeCosts[index - 1];
            if (!Double.isFinite(now) || !Double.isFinite(prev)) {
                return Double.NaN;
            }
            return now - prev;
        }

        /** 整条路径的估算总代价；未知返回 {@link Double#NaN}。 */
        public double totalCost() {
            int last = this.cumulativeCosts.length - 1;
            if (last < 0) {
                return Double.NaN;
            }
            return this.cumulativeCosts[last];
        }

        public boolean isSuccess() {
            return this.success;
        }

        public boolean isPartial() {
            return this.partial;
        }

        public List<BlockPos> getPositions() {
            return this.positions;
        }

        public int getNodesExpanded() {
            return this.nodesExpanded;
        }

        public String getReason() {
            return this.reason;
        }

        @Override
        public String toString() {
            return "Result{success=" + this.success
                    + ", partial=" + this.partial
                    + ", positions=" + this.positions.size()
                    + ", nodesExpanded=" + this.nodesExpanded
                    + ", reason='" + this.reason + "'}";
        }
    }

    /** 整次搜索的总时间上限：8 秒（从构造开始算）。 */
    private static final long TOTAL_TIMEOUT_NANOS = 8_000L * 1_000_000L;

    /** 代价重新松弛的容差，避免浮点噪声导致反复重开节点（对齐 Baritone 的 minimumImprovement）。 */
    private static final double REASSIGN_EPSILON = 0.01D;

    /** 部分路径成立的最小“最优节点到起点”距离平方（> 5 格，对齐 Baritone 的 MIN_DIST_PATH）。 */
    private static final double PARTIAL_MIN_DISTANCE_SQ = 25.0D;

    /**
     * 展开到未加载区块边界后，最多再展开多少个边界节点就提前收尾返回部分路径。
     * 对应 Baritone 的 {@code pathingMaxChunkBorderFetch}：远目标不要求一次算完整条路线，
     * 先走到当前已加载/已缓存区域的边缘，走到后区块加载再继续下一段。
     */
    private static final int MAX_UNLOADED_BORDER_NODES = 16;

    private static final double SQRT_2 = Math.sqrt(2.0D);

    /** 允许挖/放后的加权 A* 启发式倍率（加快搜索、避免在目标外扩散过广）。 */
    private static final double ENHANCED_HEURISTIC_SCALE = 2.0D;

    /**
     * 部分路径的“多系数”评估权重：分数为 {@code h + cost / coefficient}。
     * 系数越小越偏向“离目标近”的节点，越大越偏向“已走代价低”的节点；取值与 Baritone 的
     * {@code COEFFICIENTS} 一致。这些系数只用于挑选部分路径终点，不影响开放集的排序
     * （开放集仍按 {@code cost + h}）。
     */
    private static final double[] COEFFICIENTS = {1.5D, 2.0D, 2.5D, 3.0D, 4.0D, 5.0D, 10.0D};

    private static final double[] INVERSE_COEFFICIENTS = new double[COEFFICIENTS.length];

    static {
        for (int i = 0; i < COEFFICIENTS.length; i++) {
            INVERSE_COEFFICIENTS[i] = 1.0D / COEFFICIENTS[i];
        }
    }

    /** 跑酷向上跳（落点高一格）的最大水平距离（Baritone：{@code i <= 3} 且必须疾跑）。 */
    private static final int MAX_PARKOUR_ASCEND_DISTANCE = 3;

    /** 疑似流水（瀑布/高层来水/悬空水）在水速代价上的额外惩罚：尽量绕开流水。 */
    private static final double FLOWING_WATER_PENALTY = ActionCosts.WATER_ONE_BLOCK_COST;

    private static final int[] CARDINAL_DX = {1, -1, 0, 0};
    private static final int[] CARDINAL_DZ = {0, 0, 1, -1};
    private static final int[] DIAGONAL_DX = {1, 1, -1, -1};
    private static final int[] DIAGONAL_DZ = {1, -1, 1, -1};

    /** 跑酷落点放方块时的贴靠方向：水平四方 + 下方（对齐 Baritone 的“除上方以外的所有方向”）。 */
    private static final int[] PLACE_AGAINST_DX = {0, 0, 1, -1, 0};
    private static final int[] PLACE_AGAINST_DY = {0, 0, 0, 0, -1};
    private static final int[] PLACE_AGAINST_DZ = {-1, 1, 0, 0, 0};

    private static final int NO_LANDING = Integer.MIN_VALUE;

    private final PathWorldView world;
    private final Goal goal;
    private final Goal heuristicGoal;
    private final int maxNodes;
    private final int maxFallHeight;
    private final boolean allowDiagonal;
    private final boolean allowPlace;
    private final boolean allowBreak;
    private final boolean allowDownward;
    private final boolean allowParkour;
    private final boolean allowParkourAscend;
    private final boolean allowParkourPlace;
    private final MovementWeights weights;
    private final boolean canSprint;
    private final boolean allowClimb;
    private final boolean allowDiagonalVertical;
    private final boolean allowSwimming;

    /** “偏好上一路径”的代价系数表；{@code null} 表示不启用。 */
    private final PathFavoring favoring;

    /**
     * 可选的冻结代价上下文（玩家/库存/附魔/配置）。{@code null} 表示旧行为：
     * 放置恒按 {@link ActionCosts#PLACE_BLOCK_COST}、挖掘代价完全取自 {@link PathWorldView#getBreakCost}、
     * 疾跑/游泳/放置/挖掘等只看构造参数传入的布尔开关。
     */
    private final CalculationContext context;

    private final BlockPos start;
    private final int startX;
    private final int startY;
    private final int startZ;

    private final int bottomY;
    private final int topYExclusive;

    private final long startTimeNanos;

    /** 位打包坐标 -> 节点。 */
    private final HashMap<Long, PathNode> nodes = new HashMap<>();
    private final BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();

    private final PathNode startNode;

    /** 每个系数下“得分最优”的节点（用于部分路径终点选择，对齐 Baritone 的 bestSoFar）。 */
    private final PathNode[] bestSoFar = new PathNode[COEFFICIENTS.length];
    private final double[] bestHeuristicSoFar = new double[COEFFICIENTS.length];
    private PathNode bestEffortNode;
    private double bestEffortScore = Double.POSITIVE_INFINITY;

    private int nodesExpanded;
    private int unloadedBorderNodes;
    private Status status = Status.RUNNING;
    private Result result;

    /**
     * @param world          只读世界视图（主线程）
     * @param start          起点（会复制为不可变坐标，脚所在的那一格）
     * @param goal           寻路目标
     * @param maxNodes       节点展开上限（< 1 会被夹到 1；判定条件为“已展开节点数 > maxNodes”，
     *                       因此实际最多展开 maxNodes + 1 个节点）
     * @param maxFallHeight  允许的最大下落格数（0 表示不产生任何下落移动）
     * @param allowDiagonal  是否允许同层对角移动
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal, false, false);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, false, false, false, false);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend, false);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, false);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, false);
    }

    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, false);
    }

    /**
     * 15 参构造（既有最新签名）：不启用“偏好上一路径”。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, allowSwimming, (PathFavoring) null);
    }

    /**
     * 完整构造（16 参）：附带一个已构建好的“偏好上一路径”系数表。
     *
     * @param favoring 偏好系数表；{@code null} 或空表等价于不启用
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, PathFavoring favoring) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, allowSwimming, favoring, null);
    }

    /**
     * 带冻结代价上下文的完整构造：在 16 参基础上附加 {@link CalculationContext}。
     *
     * <p>上下文存在时：
     * <ul>
     *   <li>传入的开关会再与上下文中的对应开关“与”一次（显式关闭的开关仍然关闭）；</li>
     *   <li>放置支撑/立柱/跑酷落点放置会检查 {@link CalculationContext#costOfPlacingAt}，
     *       没有可放置方块（{@link CalculationContext#hasThrowaway()} 为假）时不会规划出放置路径；</li>
     *   <li>挖掘代价改由 {@link CalculationContext#breakCostAt(PathWorldView, int, int, int)} 判定；</li>
     *   <li>下落允许用落地水桶把最大下落高度放宽到 {@link CalculationContext#maxFallHeightBucket()}
     *       （并额外计入 {@link CalculationContext#placeBucketCost()}）；</li>
     *   <li>水中移动耗时与灵魂沙减速取自上下文。</li>
     * </ul>
     *
     * @param context 冻结上下文；{@code null} 等价于旧行为
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, PathFavoring favoring, CalculationContext context) {
        if (world == null) {
            throw new NullPointerException("world");
        }
        if (start == null) {
            throw new NullPointerException("start");
        }
        if (goal == null) {
            throw new NullPointerException("goal");
        }
        this.world = world;
        this.goal = goal;
        this.context = context;
        this.weights = context != null ? context.options().weights() : MovementWeights.defaults();
        this.allowPlace = allowPlace && (context == null
                || (context.options().allowPlace() && context.hasThrowaway()))
                && this.weights.placeEnabled();
        this.allowBreak = allowBreak && (context == null || context.options().allowBreak());
        this.allowDownward = allowDownward && (context == null || context.options().allowDownward());
        this.allowParkour = allowParkour && (context == null || context.options().allowParkour())
                && this.weights.parkourEnabled();
        this.allowParkourAscend = allowParkourAscend
                && (context == null || context.options().allowParkourAscend())
                && this.weights.parkourEnabled();
        this.allowParkourPlace = context != null && context.options().allowParkourPlace()
                && this.weights.parkourPlaceEnabled() && this.weights.placeEnabled();
        this.canSprint = canSprint && (context == null || context.canSprint());
        this.allowClimb = allowClimb && (context == null || context.options().allowClimb());
        this.allowDiagonalVertical = allowDiagonalVertical
                && (context == null || context.options().allowDiagonalVertical());
        this.allowSwimming = allowSwimming && (context == null || context.options().allowSwimming());
        this.favoring = (favoring == null || favoring.isEmpty()) ? null : favoring;
        this.heuristicGoal = (this.allowPlace || this.allowBreak)
                ? new ScaledGoal(goal, ENHANCED_HEURISTIC_SCALE)
                : goal;
        this.start = new BlockPos(start.getX(), start.getY(), start.getZ());
        this.startX = this.start.getX();
        this.startY = this.start.getY();
        this.startZ = this.start.getZ();
        this.maxNodes = Math.max(1, maxNodes);
        this.maxFallHeight = Math.max(0, maxFallHeight);
        this.allowDiagonal = allowDiagonal && (context == null || context.options().allowDiagonal());
        this.bottomY = world.getBottomY();
        this.topYExclusive = this.bottomY + world.getHeight();
        this.startTimeNanos = System.nanoTime();

        this.startNode = new PathNode(this.startX, this.startY, this.startZ, this.heuristicGoal);
        this.startNode.cost = 0.0D;
        this.startNode.combinedCost = this.startNode.estimatedCostToGoal;
        this.startNode.previous = null;
        this.nodes.put(pack(this.startX, this.startY, this.startZ), this.startNode);
        this.openSet.insert(this.startNode);
        for (int i = 0; i < COEFFICIENTS.length; i++) {
            this.bestSoFar[i] = this.startNode;
            this.bestHeuristicSoFar[i] = this.startNode.estimatedCostToGoal;
        }
    }

    /**
     * 带冻结代价上下文的 15 参构造（不启用“偏好上一路径”）。上下文中的开关决定各移动类型是否可用。
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, CalculationContext context) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, allowSwimming,
                (PathFavoring) null, context);
    }

    /**
     * 从上下文直接派生全部移动开关的便捷构造（配合 {@link CalculationContext#capture} 使用）。
     *
     * @param context 冻结上下文（非空；所有开关与疾跑/游泳能力都从它读取）
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context,
                      PathFavoring favoring) {
        this(world, start, goal, maxNodes, maxFallHeight,
                context.options().allowDiagonal(),
                context.options().allowPlace(),
                context.options().allowBreak(),
                context.options().allowDownward(),
                context.options().allowParkour(),
                context.options().allowParkourAscend(),
                context.canSprint(),
                context.options().allowClimb(),
                context.options().allowDiagonalVertical(),
                context.options().allowSwimming() && context.canSprint(),
                favoring, context);
    }

    /** 从上下文直接派生全部移动开关的便捷构造（不启用“偏好上一路径”）。 */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, CalculationContext context) {
        this(world, start, goal, maxNodes, maxFallHeight, context, (PathFavoring) null);
    }

    /**
     * 16 参构造 + 上一路径与折扣系数（近邻半径/权重使用 {@link PathFavoring} 的默认值）。
     *
     * @param previousPath        上一路径坐标（起点 → 终点顺序；可为 {@code null}/空）
     * @param favoringCoefficient 折扣系数（默认 {@link PathFavoring#DEFAULT_COEFFICIENT}）
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, List<BlockPos> previousPath, double favoringCoefficient) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, allowSwimming,
                new PathFavoring(previousPath, favoringCoefficient));
    }

    /**
     * 17 参构造：上一路径、折扣系数、近邻水平半径（近邻权重用 {@link PathFavoring#DEFAULT_NEAR_WEIGHT}）。
     *
     * @param nearRadius 近邻水平半径（格；0 表示只折扣上一路径的精确坐标）
     */
    public PathSearch(PathWorldView world, BlockPos start, Goal goal,
                      int maxNodes, int maxFallHeight, boolean allowDiagonal,
                      boolean allowPlace, boolean allowBreak,
                      boolean allowDownward, boolean allowParkour, boolean allowParkourAscend,
                      boolean canSprint, boolean allowClimb, boolean allowDiagonalVertical,
                      boolean allowSwimming, List<BlockPos> previousPath, double favoringCoefficient,
                      int nearRadius) {
        this(world, start, goal, maxNodes, maxFallHeight, allowDiagonal,
                allowPlace, allowBreak, allowDownward, allowParkour, allowParkourAscend,
                canSprint, allowClimb, allowDiagonalVertical, allowSwimming,
                new PathFavoring(previousPath, favoringCoefficient, nearRadius, PathFavoring.DEFAULT_NEAR_WEIGHT));
    }

    /**
     * 推进搜索直到本步时间用尽或搜索结束。
     *
     * @param deadlineNanos 本步截止时间（{@link System#nanoTime()} 时间基准）；到达即返回 {@link Status#RUNNING}
     * @return 当前状态：RUNNING 表示可继续调用，SUCCESS/FAILED 表示已结束
     */
    public Status step(long deadlineNanos) {
        if (this.status != Status.RUNNING) {
            return this.status;
        }

        // 起点本身就已经满足目标：直接成功（只含起点）。
        if (this.goal.isInGoal(this.startX, this.startY, this.startZ)) {
            this.status = Status.SUCCESS;
            this.result = new Result(true, false, List.of(this.start), 0, "起始位置已在目标内", new double[]{0.0D});
            return this.status;
        }

        if (!isColumnLoaded(this.startX, this.startZ)) {
            this.status = Status.FAILED;
            this.result = new Result(false, false, Collections.emptyList(), 0, "起始区块未加载");
            return this.status;
        }

        while (this.status == Status.RUNNING) {
            long now = System.nanoTime();

            // 总时间上限（从构造开始算）优先判断，保证调用方即使传入已过期的 deadline 也能结束。
            if (now - this.startTimeNanos > TOTAL_TIMEOUT_NANOS) {
                finishByLimit("搜索超时");
                break;
            }
            if (now >= deadlineNanos) {
                return Status.RUNNING;
            }
            if (this.nodesExpanded > this.maxNodes) {
                finishByLimit("超出节点上限");
                break;
            }

            PathNode current = this.openSet.removeLowest();
            if (current == null) {
                finishByLimit("无路径");
                break;
            }

            if (this.goal.isInGoal(current.x, current.y, current.z)) {
                // 到达目标：不再展开该节点，nodesExpanded 只统计真正展开过的节点。
                this.status = Status.SUCCESS;
                this.result = new Result(true, false, buildPath(current), this.nodesExpanded, "已到达目标",
                        buildCosts(current));
                break;
            }
            if (touchesUnloadedBorder(current.x, current.z)
                    && ++this.unloadedBorderNodes >= MAX_UNLOADED_BORDER_NODES) {
                finishByLimit("到达未加载区块边界");
                break;
            }
            this.nodesExpanded++;
            expand(current);
        }
        return this.status;
    }

    /**
     * 搜索完成时返回最终结果；尚未完成时返回 {@code null}。
     */
    public Result getResult() {
        return this.result;
    }

    /**
     * 当前状态（未调用过 {@link #step(long)} 时为 {@link Status#RUNNING}）。
     */
    public Status getStatus() {
        return this.status;
    }

    /**
     * 已展开的节点数。
     */
    public int getNodesExpanded() {
        return this.nodesExpanded;
    }

    /**
     * 起点（构造时传入坐标的不可变副本）。
     */
    public BlockPos getStart() {
        return this.start;
    }

    public Goal getGoal() {
        return this.goal;
    }

    /**
     * 本搜索使用的“偏好上一路径”系数表；未启用时返回 {@code null}。
     */
    public PathFavoring getFavoring() {
        return this.favoring;
    }

    /**
     * 本搜索使用的冻结代价上下文；旧构造未提供时返回 {@code null}。
     */
    public CalculationContext getContext() {
        return this.context;
    }

    // ------------------------------------------------------------------
    // 邻接展开
    // ------------------------------------------------------------------

    private void expand(PathNode current) {
        final int x = current.x;
        final int y = current.y;
        final int z = current.z;

        // 1) 同层直走（允许挖穿挡路方块 / 桥接放置支撑 / 允许游泳时跨水面）
        for (int i = 0; i < 4; i++) {
            int nx = x + CARDINAL_DX[i];
            int nz = z + CARDINAL_DZ[i];
            if (!isColumnLoaded(nx, nz)) {
                continue;
            }
            double clear = clearanceCost(nx, y, nz);
            if (clear < 0.0D) {
                continue;
            }
            double support;
            if (world.isWalkableOn(nx, y - 1, nz)) {
                support = 0.0D;
            } else if (allowSwimming && world.isWaterSurface(nx, y, nz)) {
                // 水面格：允许游泳时不需要水底支撑（可跨深水）。
                support = 0.0D;
            } else if (allowPlace && y - 1 >= bottomY && world.isReplaceable(nx, y - 1, nz)) {
                double placeCost = placeCostAt(nx, y - 1, nz);
                if (placeCost <= 0.0D || !hasPlacementAnchor(nx, y - 1, nz)) {
                    continue;
                }
                support = placeCost;
            } else {
                continue;
            }
            double travel = traverseCost(current, nx, y, nz, 1.0D);
            relax(current, nx, y, nz, travel + clear + support);
        }

        // 2) 上台阶 +1（含 挖/放；允许游泳时更高的水面格也可作为落点 = 水中上浮一级）；
        //    从水面格跳到相邻高一格的陆地也是这条（目标是陆地支撑面）。
        for (int i = 0; i < 4; i++) {
            int nx = x + CARDINAL_DX[i];
            int nz = z + CARDINAL_DZ[i];
            int ny = y + 1;
            if (!isColumnLoaded(nx, nz) || !inWorldY(ny)) {
                continue;
            }
            double headroom = passableCost(x, y + 1, z);
            double headroom2 = passableCost(x, y + 2, z);
            if (headroom < 0.0D || headroom2 < 0.0D) {
                continue; // 当前列头顶/跳跃空间要可穿过或可挖
            }
            double clear = clearanceCost(nx, ny, nz);
            if (clear < 0.0D) {
                continue;
            }
            double support;
            if (world.isWalkableOn(nx, y, nz)) {
                support = 0.0D;
            } else if (allowSwimming && world.isWaterSurface(nx, ny, nz)) {
                // 目标格是更高的水面：允许从水面/水中上浮一级。
                support = 0.0D;
            } else if (allowPlace && world.isReplaceable(nx, y, nz) && world.isWalkableOn(nx, y - 1, nz)) {
                double placeCost = placeCostAt(nx, y, nz);
                if (placeCost <= 0.0D) {
                    continue;
                }
                support = placeCost;
            } else {
                continue;
            }
            double cost = ActionCosts.WALK_ONE_BLOCK_COST
                    + ActionCosts.JUMP_ONE_BLOCK_COST
                    + ActionCosts.JUMP_PENALTY
                    + clear + support + headroom + headroom2;
            relax(current, nx, ny, nz, cost);
        }

        // 3) 下落 / 下台阶（落点可以是支撑面，也可以是水面格）
        final int fallLimit = currentFallLimit();
        if (fallLimit > 0) {
            for (int i = 0; i < 4; i++) {
                int nx = x + CARDINAL_DX[i];
                int nz = z + CARDINAL_DZ[i];
                if (!isColumnLoaded(nx, nz)) {
                    continue;
                }
                if (!this.world.isPassable(nx, y, nz) || !this.world.isPassable(nx, y + 1, nz)) {
                    continue; // 相邻列当前层进不去
                }
                int landingY = findLandingY(nx, y, nz, fallLimit);
                if (landingY == NO_LANDING) {
                    continue;
                }
                int fall = y - landingY;
                double cost = ActionCosts.WALK_OFF_BLOCK_COST
                        + ActionCosts.fallCost(fall)
                        + ActionCosts.CENTER_AFTER_FALL_COST;
                if (this.context != null && fall > this.maxFallHeight && this.context.canWaterBucketFall()) {
                    // 超过普通最大下落高度但用落地水桶抵消：额外计入放水桶代价（对应 Baritone MovementFall）
                    cost += this.context.placeBucketCost();
                }
                relax(current, nx, landingY, nz, cost);
            }
        }

        // 4) 同层对角（仅开启时）
        final boolean startOnClimbable = y - 1 >= bottomY && world.isClimbable(x, y - 1, z);
        if (this.allowDiagonal) {
            for (int i = 0; i < 4; i++) {
                int dx = DIAGONAL_DX[i];
                int dz = DIAGONAL_DZ[i];
                int nx = x + dx;
                int nz = z + dz;
                // 水中不走斜向：斜角贴海带/石壁时 0.6 宽碰撞箱容易卡在格角，改为四向正交移动
                if (world.isWater(x, y, z) || world.isWater(nx, y, nz)) {
                    continue;
                }
                if (!isColumnLoaded(nx, nz)
                        || !isColumnLoaded(x + dx, z)
                        || !isColumnLoaded(x, z + dz)) {
                    continue;
                }
                if (startOnClimbable) {
                    continue; // 站在梯子/藤蔓上“贴角”会变成攀爬（Baritone MovementDiagonal）
                }
                // 两条直角边都要能通过（保守：不允许贴角/穿角）
                if (!this.world.isPassable(x + dx, y, z) || !this.world.isPassable(x + dx, y + 1, z)) {
                    continue;
                }
                if (!this.world.isPassable(x, y, z + dz) || !this.world.isPassable(x, y + 1, z + dz)) {
                    continue;
                }
                double clear = clearanceCost(nx, y, nz);
                if (clear < 0.0D) {
                    continue;
                }
                if (!this.world.isWalkableOn(nx, y - 1, nz)
                        && !(allowSwimming && this.world.isWaterSurface(nx, y, nz))) {
                    continue;
                }
                // 目标格下方是可攀爬方块时不走对角（Baritone：会变成攀爬而不是横移）
                if (y - 1 >= bottomY && this.world.isClimbable(nx, y - 1, nz)) {
                    continue;
                }
                // 起始格含水时不疾跑、按水速计价（Baritone MovementDiagonal 的 water 分支）。
                boolean startInWater = this.world.isWater(x, y, z);
                double travel = traverseCost(current, nx, y, nz, SQRT_2, startInWater);
                relax(current, nx, y, nz, travel + clear);
            }

            // 5) 斜向上下：对角上升 1 格 / 下降 1 格
            if (allowDiagonalVertical) {
                for (int i = 0; i < 4; i++) {
                    int dx = DIAGONAL_DX[i];
                    int dz = DIAGONAL_DZ[i];
                    int nx = x + dx;
                    int nz = z + dz;
                    if (!isColumnLoaded(nx, nz)
                            || !isColumnLoaded(x + dx, z)
                            || !isColumnLoaded(x, z + dz)) {
                        continue;
                    }
                    // 对角上升 +1：
                    //  - 目标下方是实心支撑（不能是低矮可穿方块），或允许游泳时目标是更高的水面格；
                    //  - 两条侧边列与起跳列头顶（y+1/y+2）必须全部净空。
                    boolean ascendSupport = world.isWalkableOn(nx, y, nz) && !world.isPassable(nx, y, nz);
                    boolean ascendWaterSurface = allowSwimming && world.isWaterSurface(nx, y + 1, nz);
                    if (inWorldY(y + 2)
                            && (ascendSupport || ascendWaterSurface)
                            && world.isPassable(x, y + 1, z)
                            && world.isPassable(x, y + 2, z)
                            && world.isPassable(x + dx, y + 1, z)
                            && world.isPassable(x + dx, y + 2, z)
                            && world.isPassable(x, y + 1, z + dz)
                            && world.isPassable(x, y + 2, z + dz)) {
                        double clear = clearanceCost(nx, y + 1, nz);
                        if (clear >= 0.0D) {
                            double cost = ActionCosts.WALK_ONE_BLOCK_COST * SQRT_2
                                    + ActionCosts.JUMP_ONE_BLOCK_COST
                                    + ActionCosts.JUMP_PENALTY + clear;
                            relax(current, nx, y + 1, nz, cost);
                        }
                    }
                    // 对角下降 -1：
                    //  - 目标层的上一格与两条侧边可通过，目标下方两格处有真实支撑（Baritone canWalkOn(dest, y-2)）；
                    //  - 代价 = 基础速度（含水中）* √2 + max(下落 1 格代价, 落地回中心代价)。
                    if (y - 2 >= bottomY && inWorldY(y - 1)
                            && world.isPassable(x + dx, y, z)
                            && world.isPassable(x + dx, y + 1, z)
                            && world.isPassable(x, y, z + dz)
                            && world.isPassable(x, y + 1, z + dz)
                            && world.isWalkableOn(nx, y - 2, nz)) {
                        double clear = clearanceCost(nx, y - 1, nz);
                        if (clear >= 0.0D) {
                            boolean startInWater = world.isWater(x, y, z);
                            double travel = traverseCost(current, nx, y, nz, SQRT_2, startInWater);
                            double cost = travel
                                    + Math.max(ActionCosts.fallCost(1), ActionCosts.CENTER_AFTER_FALL_COST);
                            relax(current, nx, y - 1, nz, cost + clear);
                        }
                    }
                }
            }
        }

        // 6) pillar up: place a block under current feet while jumping
        //    连续上搭时，脚下这一格在静态世界视图里仍是空气（由上一格立柱虚拟放置），
        //    不能要求 isWalkableOn；对齐 Baritone MovementPillar：脚下可站或为空气都允许。
        if (allowPlace && inWorldY(y + 1) && y - 1 >= bottomY) {
            double clear = clearanceCost(x, y + 1, z);
            double placeCost = placeCostAt(x, y, z);
            boolean realSupport = world.isWalkableOn(x, y - 1, z);
            boolean airSupport = !realSupport && world.isFullyPassable(x, y - 1, z)
                    && !world.isWater(x, y - 1, z);
            if (clear >= 0.0D && placeCost > 0.0D && world.isReplaceable(x, y, z)
                    && (realSupport || airSupport)) {
                double cost = clear
                        + placeCost
                        + ActionCosts.JUMP_ONE_BLOCK_COST
                        + ActionCosts.JUMP_PENALTY
                        + ActionCosts.PILLAR_PENALTY
                        + (airSupport ? 0.1D : 0.0D);
                relax(current, x, y + 1, z, cost);
            }
        }

        // 7) dig down: break the cell under feet and drop one level
        //    水中/含水格不生成向下挖：水下挖掉脚下方块后角色会重新浮回水面，导致路径节点反复回退。
        boolean wetHere = world.isWater(x, y, z) || world.isWater(x, y + 1, z);
        boolean wetBelow = world.isWater(x, y - 1, z) || world.isWater(x, y - 2, z);
        if (allowDownward && allowBreak && !wetHere && !wetBelow
                && y - 2 >= bottomY && inWorldY(y - 1)) {
            // 目的格的头顶格就是当前脚所在格，路径已保证其可通行，不能按静态世界重复计费。
            double clear = passableCost(x, y - 1, z);
            if (clear >= 0.0D && world.isWalkableOn(x, y - 2, z)) {
                relax(current, x, y - 1, z, clear + ActionCosts.WALK_OFF_BLOCK_COST);
            }
        }

        // 7b) 水中竖直下潜/上浮：目标格必须是纯水且可通行（与“水下挖实心方块”严格区分）
        if (allowSwimming) {
            if (inWorldY(y - 1) && world.isWater(x, y - 1, z) && world.isPassable(x, y - 1, z)) {
                double cost = traverseCost(current, x, y - 1, z, 1.0D, true);
                relax(current, x, y - 1, z, cost);
            }
            if (inWorldY(y + 1) && world.isWater(x, y + 1, z) && world.isPassable(x, y + 1, z)) {
                double cost = traverseCost(current, x, y + 1, z, 1.0D, true);
                relax(current, x, y + 1, z, cost);
            }
        }

        // 8) 跑酷跳跃（严格按原版跳跃极限：走跳 2.661 格、疾跑跳 4.210 格）
        //    - 起跳点：不能在水里 / 梯子上 / 低矮半砖上（Baritone MovementParkour）；
        //    - 落点过冲安全：落地后惯性会走进去的两格不能是 avoidWalkingInto；
        //    - 向上跑酷：最多 3 格且必须疾跑（Baritone allowParkourAscend）；
        //    - 落点放置：allowPlace 时在已验证的最远跳跃距离内贴靠放置落点支撑（Baritone parkourPlace）。
        if (allowParkour && inWorldY(y) && inWorldY(y + 2)
                && isParkourStartSuitable(x, y, z)
                && world.isFullyPassable(x, y + 2, z)) {
            double maxJumpDistance = canSprint
                    ? ActionCosts.SPRINT_JUMP_MAX_DISTANCE
                    : ActionCosts.WALK_JUMP_MAX_DISTANCE;
            int maxDist = (int) Math.floor(maxJumpDistance + 1.0E-9D);
            for (int i = 0; i < 4; i++) {
                int dx = CARDINAL_DX[i];
                int dz = CARDINAL_DZ[i];
                boolean straightRunUp = current.previous != null
                        && current.previous.y == y
                        && current.x - current.previous.x == dx
                        && current.z - current.previous.z == dz;
                // 已验证“纯空列”的最远距离（Baritone verifiedMaxJump），供落点放置用。
                int verifiedMaxJump = 1;
                for (int dist = 2; dist <= maxDist; dist++) {
                    double horizontalDistance = dist;
                    if (horizontalDistance > maxJumpDistance) {
                        break;
                    }
                    if (dist >= 3 && !straightRunUp) {
                        break; // 疾跑跳需要同方向平层前一步作为助跑
                    }
                    if (dist >= 4 && !this.weights.extremeParkourAllowed()) {
                        break; // 三格空档只在跑酷权重 >= 8 时允许
                    }
                    int nx = x + dx * dist;
                    int nz = z + dz * dist;
                    double parkourExtra = this.weights.parkourExtraCost(dist);
                    if (!Double.isFinite(parkourExtra) || parkourExtra >= ActionCosts.COST_INF) {
                        break;
                    }
                    if (!isColumnLoaded(nx, nz)) {
                        break;
                    }
                    // 落点头顶/上方两格必须净空（这一列挡住的更远列也到不了）。
                    if (!world.isFullyPassable(nx, y + 1, nz)
                            || !world.isFullyPassable(nx, y + 2, nz)) {
                        break;
                    }
                    // 中间列必须是净空的“坑”（能站在中间列就不是跳，是走）。
                    if (!isParkourGapRouteClear(x, y, z, dx, dz, dist)) {
                        break;
                    }
                    if (!world.isFullyPassable(nx, y, nz)) {
                        // 目标格被高一格的实心方块占据：向上跑酷跳（落点 y+1，需疾跑，最多 3 格）。
                        if (dist <= MAX_PARKOUR_ASCEND_DISTANCE
                                && allowParkourAscend && canSprint
                                && world.isWalkableOn(nx, y, nz)
                                && !world.isPassable(nx, y, nz)
                                && isParkourOvershootSafe(nx + dx, y + 1, nz + dz)) {
                            double risk = MoveRiskMemory.parkourPenalty(new BlockPos(x, y, z),
                                    new BlockPos(nx, y + 1, nz));
                            if (!Double.isFinite(risk) || risk >= ActionCosts.COST_INF) {
                                break;
                            }
                            double cost = ActionCosts.SPRINT_ONE_BLOCK_COST * horizontalDistance
                                    + ActionCosts.JUMP_PENALTY + parkourExtra + risk;
                            relax(current, nx, y + 1, nz, cost);
                        }
                        break;
                    }
                    if (world.isWalkableOn(nx, y - 1, nz)) {
                        // 平跳落点：支撑已存在、落点无需挖掘/无阻挡（clearance == 0）、过冲安全。
                        double clear = clearanceCost(nx, y, nz);
                        if (clear == 0.0D && isParkourOvershootSafe(nx + dx, y, nz + dz)) {
                            double risk = MoveRiskMemory.parkourPenalty(new BlockPos(x, y, z),
                                    new BlockPos(nx, y, nz));
                            if (!Double.isFinite(risk) || risk >= ActionCosts.COST_INF) {
                                break;
                            }
                            boolean needsSprint = horizontalDistance > ActionCosts.WALK_JUMP_MAX_DISTANCE;
                            double perBlock = needsSprint
                                    ? ActionCosts.SPRINT_ONE_BLOCK_COST
                                    : ActionCosts.WALK_ONE_BLOCK_COST;
                            double cost = perBlock * horizontalDistance + ActionCosts.JUMP_PENALTY
                                    + parkourExtra + risk;
                            relax(current, nx, y, nz, cost);
                        }
                        break;
                    }
                    // 该列仍是净空的坑：记录已验证的最远跳跃距离。
                    verifiedMaxJump = dist;
                }

                // 跑酷落点放置（Baritone parkourPlace）：从最远距离往近处找可贴靠放置的落点支撑。
                if (this.allowParkourPlace && verifiedMaxJump >= 2) {
                    double parkourPlaceExtra = this.weights.parkourPlaceExtraCost();
                    if (!Double.isFinite(parkourPlaceExtra) || parkourPlaceExtra >= ActionCosts.COST_INF) {
                        continue;
                    }
                    for (int dist = verifiedMaxJump; dist >= 2; dist--) {
                        int nx = x + dx * dist;
                        int nz = z + dz * dist;
                        if (y - 1 < bottomY) {
                            continue;
                        }
                        if (!isParkourOvershootSafe(nx + dx, y, nz + dz)) {
                            continue;
                        }
                        if (!world.isReplaceable(nx, y - 1, nz)) {
                            continue; // 落点下方已有方块（该走平跳分支）或不可替换
                        }
                        if (!hasParkourPlaceAnchor(nx, y - 1, nz, dx, dz)) {
                            continue;
                        }
                        double placeCost = placeCostAt(nx, y - 1, nz);
                        if (placeCost <= 0.0D) {
                            continue; // 上下文不允许放置（例如没有可放置方块）
                        }
                        double risk = MoveRiskMemory.parkourPenalty(new BlockPos(x, y, z),
                                new BlockPos(nx, y, nz));
                        if (!Double.isFinite(risk) || risk >= ActionCosts.COST_INF) {
                            continue;
                        }
                        double parkourExtra = this.weights.parkourExtraCost(dist);
                        if (!Double.isFinite(parkourExtra) || parkourExtra >= ActionCosts.COST_INF) {
                            continue;
                        }
                        boolean needsSprint = dist > ActionCosts.WALK_JUMP_MAX_DISTANCE;
                        double perBlock = needsSprint
                                ? ActionCosts.SPRINT_ONE_BLOCK_COST
                                : ActionCosts.WALK_ONE_BLOCK_COST;
                        double cost = perBlock * dist
                                + placeCost
                                + ActionCosts.JUMP_PENALTY
                                + parkourExtra
                                + parkourPlaceExtra
                                + risk;
                        relax(current, nx, y, nz, cost);
                        break;
                    }
                }
            }
        }

        // 9) climb ladders/vines/scaffolding vertically
        if (allowClimb && inWorldY(y) && world.isClimbable(x, y, z)) {
            if (inWorldY(y + 1) && world.isClimbable(x, y + 1, z)) {
                double clear = clearanceCost(x, y + 1, z);
                if (clear >= 0.0D) {
                    relax(current, x, y + 1, z, clear + ActionCosts.CLIMB_ONE_BLOCK_COST);
                }
            }
            if (y - 1 >= bottomY && inWorldY(y - 1) && world.isClimbable(x, y - 1, z)) {
                double clear = clearanceCost(x, y - 1, z);
                if (clear >= 0.0D) {
                    relax(current, x, y - 1, z, clear + ActionCosts.CLIMB_ONE_BLOCK_COST);
                }
            }
        }
    }

    /**
     * 跑酷起跳点是否合适（对齐 Baritone MovementParkour）：
     * 不能从水中起跳（脚/头格含水），不能站在梯子/藤蔓/脚手架或低矮可踩支撑（底部半砖等）上起跳。
     */
    private boolean isParkourStartSuitable(int x, int y, int z) {
        if (world.isWater(x, y, z) || world.isWater(x, y + 1, z)) {
            return false; // 水里起不了跳
        }
        if (world.isClimbable(x, y, z)) {
            return false;
        }
        if (y - 1 >= bottomY) {
            if (world.isClimbable(x, y - 1, z)) {
                return false; // 站在梯子/藤蔓上按跳跃会变成攀爬
            }
            if (isLowStandingSupport(x, y - 1, z)) {
                return false; // 底部半砖/地毯/薄雪：起跳高度不足，跳不满一格
            }
        }
        return true;
    }

    /**
     * 低矮但仍可站立的支撑（底部半砖、地毯、薄雪层）：同一格同时 {@code isPassable} 与 {@code isWalkableOn}。
     *
     * <p>{@link PathWorldView} 没有碰撞盒高度信息，无法把“底部半砖（0.5 格高）”与“地毯/薄雪”区分开，
     * 这里统一按 Baritone 的 bottom slab 处理（保守：宁可走普通台阶，也不要跳不过去）。
     */
    private boolean isLowStandingSupport(int x, int y, int z) {
        return world.isWalkableOn(x, y, z) && world.isPassable(x, y, z);
    }

    /**
     * 跑酷落点的“过冲安全”检查（Baritone {@code checkOvershootSafety}）：
     * 落地后惯性还会往前走进去的两格（脚所在层与头所在层）不能是“走进去会受伤/被冲走”的方块。
     */
    private boolean isParkourOvershootSafe(int px, int y, int pz) {
        return !isAvoidWalkingInto(px, y, pz) && !isAvoidWalkingInto(px, y + 1, pz);
    }

    /**
     * 近似 Baritone 的 {@code MovementHelper.avoidWalkingInto}。
     *
     * <p>只读视图能直接判断的危险只有水（河流/瀑布会把人冲走）；其余危险方块（火、仙人掌、甜浆果丛、蜘蛛网、
     * 气泡柱、岩浆块、细雪、末地传送门等）在视图里表现为“既不可穿过、也不可站立”，这里统一按危险处理
     * （会顺带把栅栏/墙/玻璃板这类同样“不可穿不可站”的非满格方块也算作不宜走进去，属保守近似）。
     * 越界或未加载的列按“安全”处理，避免因为区块边界而拒绝本来可行的跳跃。
     */
    private boolean isAvoidWalkingInto(int x, int y, int z) {
        if (!inWorldY(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        if (world.isWater(x, y, z)) {
            return true;
        }
        return !world.isPassable(x, y, z) && !world.isWalkableOn(x, y, z);
    }

    /**
     * 跑酷跳跃的中间列校验：从起点列到落点列之间的每一列都必须是净空的“坑”，
     * 即不能有可站立支撑（否则是走不是跳），且 y..y+2 三格全部完全可穿过。
     */
    private boolean isParkourGapRouteClear(int x, int y, int z, int dx, int dz, int dist) {
        for (int s = 1; s < dist; s++) {
            int ix = x + dx * s;
            int iz = z + dz * s;
            if (!isColumnLoaded(ix, iz)
                    || world.isWalkableOn(ix, y - 1, iz)
                    || !world.isFullyPassable(ix, y, iz)
                    || !world.isFullyPassable(ix, y + 1, iz)
                    || !world.isFullyPassable(ix, y + 2, iz)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 跑酷落点放置（Baritone {@code parkourPlace}）：检查落点支撑格 (sx, sy, sz) 能否贴着某个已有实心方块放置。
     *
     * <p>可选贴靠方向是水平四方与下方（不含上方），并排除“来向的反方向”（Baritone：跳过去时来不及转身贴靠）。
     * 视图里没有 {@code canPlaceAgainst}，用 {@link PathWorldView#isWalkableOn}（满面的支撑方块）近似“能贴面放置的实心方块”。
     *
     * @param dx 跳跃方向（x 分量，-1/0/1）
     * @param dz 跳跃方向（z 分量，-1/0/1）
     */
    private boolean hasPlacementAnchor(int x, int y, int z) {
        if (!inWorldY(y)) {
            return false;
        }
        for (int i = 0; i < PLACE_AGAINST_DX.length; i++) {
            int ax = x + PLACE_AGAINST_DX[i];
            int ay = y + PLACE_AGAINST_DY[i];
            int az = z + PLACE_AGAINST_DZ[i];
            if (!inWorldY(ay) || !isColumnLoaded(ax, az)) {
                continue;
            }
            if (world.isWalkableOn(ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasParkourPlaceAnchor(int sx, int sy, int sz, int dx, int dz) {
        for (int i = 0; i < PLACE_AGAINST_DX.length; i++) {
            int ox = PLACE_AGAINST_DX[i];
            int oz = PLACE_AGAINST_DZ[i];
            if (ox == -dx && oz == -dz) {
                continue; // 来向反方向：来不及转身贴靠
            }
            int ax = sx + ox;
            int ay = sy + PLACE_AGAINST_DY[i];
            int az = sz + oz;
            if (!inWorldY(ay) || !isColumnLoaded(ax, az)) {
                continue;
            }
            if (world.isWalkableOn(ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 本次搜索允许的最大下落格数：默认 {@link #maxFallHeight}；带上下文且可落地水桶时放宽到
     * {@link CalculationContext#maxFallHeightBucket()}（两者取大）。
     */
    private int currentFallLimit() {
        int limit = this.maxFallHeight;
        if (this.context != null && this.context.canWaterBucketFall()) {
            limit = Math.max(limit, this.context.maxFallHeightBucket());
        }
        return limit;
    }

    /**
     * 从当前层 y 向下在 (nx, *, nz) 列里找落点：找到第一个可站立的支撑块（ky），落点为 ky + 1；
     * 允许游泳时，水面格（{@code isWaterSurface}）也可以直接作为落点（落点 y 即该水格）。
     * 只接受 1..maxFall 的下落，且落点到 y+1 之间必须全部可穿过。
     *
     * @param maxFall 本次允许的最大下落格数（可因落地水桶放宽）
     * @return 落点 y；找不到合法落点返回 {@link #NO_LANDING}
     */
    private int findLandingY(int nx, int y, int nz, int maxFall) {
        // 允许下落 maxFall 格 => 支撑块最低在 y - maxFall - 1
        int minScanY = Math.max(y - maxFall - 1, this.bottomY);
        for (int ky = y - 1; ky >= minScanY; ky--) {
            if (allowSwimming && this.world.isWaterSurface(nx, ky, nz)) {
                int landingY = ky;
                int fall = y - landingY;
                if (fall < 1 || fall > maxFall) {
                    return NO_LANDING;
                }
                for (int cy = landingY; cy <= y + 1; cy++) {
                    if (!this.world.isPassable(nx, cy, nz)) {
                        return NO_LANDING;
                    }
                }
                return landingY;
            }
            if (!this.world.isWalkableOn(nx, ky, nz)) {
                continue;
            }
            // 遇到第一个支撑块后无论是否可用都不再往下找，避免“穿过”支撑块。
            int landingY = ky + 1;
            int fall = y - landingY;
            if (fall < 1 || fall > maxFall) {
                return NO_LANDING;
            }
            for (int cy = landingY; cy <= y + 1; cy++) {
                if (!this.world.isPassable(nx, cy, nz)) {
                    return NO_LANDING;
                }
            }
            return landingY;
        }
        return NO_LANDING;
    }

    /**
     * 同层直走 / 对角的每格基础代价（不含净空/挖掘/放置/支撑代价）。
     *
     * <p>对齐 Baritone 的移动代价模型：
     * <ul>
     *   <li>目标脚/头格含水 → 用“水速”：允许游泳且可疾跑时 {@link ActionCosts#SWIM_ONE_BLOCK_COST}
     *       （速泳比水底行走快，对应 Baritone 的 {@code waterWalkSpeed = min(wade, swim)}），
     *       否则 {@link ActionCosts#WATER_ONE_BLOCK_COST}（涉水/水底行走）；水中不享受疾跑倍率；</li>
     *   <li>疑似流水（瀑布/高层来水/悬空水）再加 {@link #FLOWING_WATER_PENALTY}，尽量绕开；</li>
     *   <li>非水：与上一步方向基本一致（点积 &gt; 0.7）的直线路段按疾跑速度估算，否则按步行速度
     *       （与执行器 isStraightAhead 的疾跑策略对应）。</li>
     * </ul>
     *
     * @param forceWater 额外把“起始格在水中”也算作水中移动（对角下降/平移用，对齐 Baritone 的
     *                   {@code isWater(startState) || isWater(destInto)}）
     */
    private double traverseCost(PathNode current, int nx, int y, int nz, double factor, boolean forceWater) {
        boolean water = forceWater || world.isWater(nx, y, nz) || world.isWater(nx, y + 1, nz);
        if (water) {
            double speed = this.context != null
                    ? this.context.waterWalkSpeed(allowSwimming && canSprint)
                    : ((allowSwimming && canSprint)
                            ? ActionCosts.SWIM_ONE_BLOCK_COST
                            : ActionCosts.WATER_ONE_BLOCK_COST);
            if (isLikelyFlowingWater(nx, y, nz) || isLikelyFlowingWater(nx, y + 1, nz)) {
                speed += FLOWING_WATER_PENALTY;
            }
            return speed * factor;
        }
        // 灵魂沙减速（上下文提供倍率；快照/缓存视图没有该信息时默认 false）
        double speedFactor = 1.0D;
        if (this.context != null && world.isSoulSand(nx, y - 1, nz)) {
            double soulSand = this.context.soulSandSpeedFactor();
            if (soulSand > 0.0D && soulSand < 1.0D) {
                speedFactor = 1.0D / soulSand;
            }
        }
        if (canSprint && current.previous != null
                && current.previous.y == current.y && y == current.y) {
            int ax = current.x - current.previous.x;
            int az = current.z - current.previous.z;
            int bx = nx - current.x;
            int bz = nz - current.z;
            double la = Math.sqrt((double) ax * ax + (double) az * az);
            double lb = Math.sqrt((double) bx * bx + (double) bz * bz);
            if (la > 1.0E-6D && lb > 1.0E-6D) {
                double dot = (ax * bx + az * bz) / (la * lb);
                if (dot > 0.7D) {
                    return ActionCosts.SPRINT_ONE_BLOCK_COST * factor * speedFactor;
                }
            }
        }
        return ActionCosts.WALK_ONE_BLOCK_COST * factor * speedFactor;
    }

    private double traverseCost(PathNode current, int nx, int y, int nz, double factor) {
        return traverseCost(current, nx, y, nz, factor, false);
    }

    /**
     * 近似判断水格是否“疑似流水”。
     *
     * <p>{@link PathWorldView} 只提供 {@link PathWorldView#isWater(int, int, int)}（没有流速/液面高度，
     * 无法真正判断 Baritone 的 {@code isFlowing}），这里用两条保守的结构特征推断：
     * <ol>
     *   <li>正下方是“可穿过但不是水”的格子（水悬空 → 会向下流，瀑布/流水边缘）；</li>
     *   <li>水平相邻列的正上方（y+1）还有水（从更高一层流下来）。</li>
     * </ol>
     * 判定为疑似流水的格子只是加 {@link #FLOWING_WATER_PENALTY} 的额外代价（不禁止），尽量绕开即可。
     */
    private boolean isLikelyFlowingWater(int x, int y, int z) {
        if (!this.world.isWater(x, y, z)) {
            return false;
        }
        if (inWorldY(y - 1) && this.world.isPassable(x, y - 1, z) && !this.world.isWater(x, y - 1, z)) {
            return true;
        }
        if (!inWorldY(y + 1)) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            int ax = x + CARDINAL_DX[i];
            int az = z + CARDINAL_DZ[i];
            if (isColumnLoaded(ax, az) && this.world.isWater(ax, y + 1, az)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 该格作为脚/头空间能否“通过”的代价：可通过返回 0；允许挖掘且可破坏返回挖掘代价；否则返回 -1。
     *
     * <p>水与空气同样返回 0：水的额外代价统一在 {@link #traverseCost} 里按水速计价，
     * 避免同一格被“净空代价 + 水速代价”重复计费（对齐 Baritone 用 waterWalkSpeed 替换倍率的做法）。
     */
    private double passableCost(int x, int y, int z) {
        if (!inWorldY(y)) {
            return -1.0D;
        }
        if (world.isPassable(x, y, z)) {
            return 0.0D;
        }
        if (allowBreak && world.isBreakable(x, y, z)) {
            double cost = this.context != null
                    ? this.context.breakCostAt(world, x, y, z)
                    : world.getBreakCost(x, y, z);
            if (cost > 0.0D && cost < ActionCosts.COST_INF) {
                return cost;
            }
        }
        return -1.0D;
    }

    /** Cost to clear feet cell (x,y,z) and head cell (x,y+1,z); -1 if impossible. */
    private double clearanceCost(int x, int y, int z) {
        double feet = passableCost(x, y, z);
        if (feet < 0.0D) {
            return -1.0D;
        }
        double head = passableCost(x, y + 1, z);
        if (head < 0.0D) {
            return -1.0D;
        }
        return feet + head;
    }

    /**
     * 在 (x, y, z) 放一个方块的 A* 代价；返回 {@code -1} 表示当前上下文不允许在该位置放置。
     *
     * <p>无上下文（旧构造）时恒为 {@link ActionCosts#PLACE_BLOCK_COST}，与原行为一致；
     * 有上下文时查询 {@link CalculationContext#costOfPlacingAt(PathWorldView, int, int, int)}
     * （无可用方块 / 流体禁放分别返回 {@link ActionCosts#COST_INF}）。
     */
    private double placeCostAt(int x, int y, int z) {
        double cost;
        if (this.context == null) {
            cost = ActionCosts.PLACE_BLOCK_COST + this.weights.placeExtraCost();
        } else {
            cost = this.context.costOfPlacingAt(this.world, x, y, z);
        }
        if (!Double.isFinite(cost) || cost <= 0.0D || cost >= ActionCosts.COST_INF) {
            return -1.0D;
        }
        double risk = MoveRiskMemory.placePenalty(new BlockPos(x, y, z));
        if (!Double.isFinite(risk) || risk >= ActionCosts.COST_INF) {
            return -1.0D;
        }
        double total = cost + risk;
        if (!Double.isFinite(total) || total <= 0.0D || total >= ActionCosts.COST_INF) {
            return -1.0D;
        }
        return total;
    }

    /**
     * 尝试用 {@code moveCost} 的代价把 (nx, ny, nz) 作为 {@code current} 的邻居松弛。
     *
     * <p>启用“偏好上一路径”时，落点格的系数会乘到移动代价上（只看到达的位置、不看从哪来，对齐 Baritone）。
     * 系数 &lt; 1 的折扣会让启发式不再严格可采纳（Baritone 同样如此），这是有意为之的“贴旧路线”加权。
     */
    private void relax(PathNode current, int nx, int ny, int nz, double moveCost) {
        if (!inWorldY(ny)) {
            return;
        }
        if (!Double.isFinite(moveCost) || moveCost <= 0.0D || moveCost >= ActionCosts.COST_INF) {
            return;
        }
        long key = pack(nx, ny, nz);
        double favor = this.favoring == null ? 1.0D : this.favoring.favor(key);
        double scaled = moveCost * favor;
        if (!Double.isFinite(scaled) || scaled <= 0.0D || scaled >= ActionCosts.COST_INF) {
            return;
        }
        double tentative = current.cost + scaled;
        if (!Double.isFinite(tentative) || tentative >= ActionCosts.COST_INF) {
            return;
        }

        PathNode neighbor = this.nodes.get(key);
        if (neighbor == null) {
            neighbor = new PathNode(nx, ny, nz, this.heuristicGoal);
            double combined = tentative + neighbor.estimatedCostToGoal;
            if (!Double.isFinite(combined)) {
                return;
            }
            neighbor.cost = tentative;
            neighbor.previous = current;
            neighbor.combinedCost = combined;
            this.nodes.put(key, neighbor);
            this.openSet.insert(neighbor);
            updateBestSoFar(neighbor);
            return;
        }

        if (tentative < neighbor.cost - REASSIGN_EPSILON) {
            double combined = tentative + neighbor.estimatedCostToGoal;
            if (!Double.isFinite(combined)) {
                return;
            }
            neighbor.previous = current;
            neighbor.cost = tentative;
            neighbor.combinedCost = combined;
            if (neighbor.isOpen()) {
                this.openSet.update(neighbor);
            } else {
                // 已被展开过的节点代价变优：重新入堆（启发式非一致时可能发生）
                this.openSet.insert(neighbor);
            }
            updateBestSoFar(neighbor);
        }
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private boolean inWorldY(int y) {
        return y >= this.bottomY && y < this.topYExclusive;
    }

    private boolean isColumnLoaded(int x, int z) {
        return this.world.isChunkLoaded(x >> 4, z >> 4);
    }

    /** 当前节点是否紧邻至少一个未加载/未缓存区块列（用于远目标在区块边界收尾）。 */
    private boolean touchesUnloadedBorder(int x, int z) {
        for (int i = 0; i < 4; i++) {
            if (!this.world.isChunkLoaded((x + CARDINAL_DX[i]) >> 4, (z + CARDINAL_DZ[i]) >> 4)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 多系数最佳节点跟踪（Baritone {@code bestHeuristicSoFar}）：每次某节点的代价被松弛变优时，
     * 按 {@code h + cost / coefficient} 更新各系数下的最优节点。这些节点只在搜索失败/触顶时用于挑选
     * 部分路径终点，不影响搜索顺序（开放集仍按 {@code cost + h} 排序）。
     */
    private void updateBestSoFar(PathNode node) {
        for (int i = 0; i < COEFFICIENTS.length; i++) {
            double score = node.estimatedCostToGoal + node.cost * INVERSE_COEFFICIENTS[i];
            if (Double.isFinite(score) && this.bestHeuristicSoFar[i] - score > REASSIGN_EPSILON) {
                this.bestHeuristicSoFar[i] = score;
                this.bestSoFar[i] = node;
            }
        }
        if (Double.isFinite(node.combinedCost) && startDistanceSq(node) > PARTIAL_MIN_DISTANCE_SQ
                && node.combinedCost < this.bestEffortScore) {
            this.bestEffortScore = node.combinedCost;
            this.bestEffortNode = node;
        }
    }

    private double startDistanceSq(PathNode node) {
        double dx = node.x - this.startX;
        double dy = node.y - this.startY;
        double dz = node.z - this.startZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 开放集耗尽 / 节点上限 / 超时：有合格的部分路径终点就返回部分路径，否则判失败。
     */
    private void finishByLimit(String reason) {
        PathNode best = selectPartialEndpoint();
        if (best != null) {
            this.status = Status.SUCCESS;
            this.result = new Result(true, true, buildPath(best), this.nodesExpanded, reason + "，返回部分路径",
                    buildCosts(best));
        } else {
            this.status = Status.FAILED;
            this.result = new Result(false, false, Collections.emptyList(), this.nodesExpanded, reason);
        }
    }

    /**
     * 选取部分路径的终点（对齐 Baritone 的 {@code bestSoFar} + backtrack 思路）：
     * <ol>
     *   <li>按多系数 {@code h + cost / coefficient} 从系数 1.5 遍历到 10，取第一个“距起点 &gt; 5 格”的候选；
     *       若某个系数的最优节点正好落在上一路径上，直接采用它（沿旧路线）；</li>
     *   <li>若没有任何候选落在上一路径上，则退回“上一路径上本次已到达的最远节点”（序号最大者），
     *       但要求它不比已选候选离目标更远（启发式不更大），避免目标已移动时把部分路径拉回旧路线。</li>
     * </ol>
     *
     * <p>未启用“偏好上一路径”时只按多系数选节点（系数 2 即旧版的 {@code h + cost * 0.5}）。
     *
     * @return 可用终点；没有合格节点时返回 {@code null}
     */
    private PathNode selectPartialEndpoint() {
        PathNode fallback = null;
        for (int i = 0; i < COEFFICIENTS.length; i++) {
            PathNode candidate = this.bestSoFar[i];
            if (candidate == null || candidate == this.startNode
                    || startDistanceSq(candidate) <= PARTIAL_MIN_DISTANCE_SQ) {
                continue;
            }
            if (this.favoring != null
                    && this.favoring.previousPathIndex(pack(candidate.x, candidate.y, candidate.z)) >= 0) {
                return candidate;
            }
            if (fallback == null) {
                fallback = candidate;
            }
        }
        if (this.favoring != null) {
            PathNode backtrack = findBacktrackNode();
            if (backtrack != null && (fallback == null
                    || backtrack.estimatedCostToGoal <= fallback.estimatedCostToGoal + REASSIGN_EPSILON)) {
                return backtrack;
            }
        }
        return fallback != null ? fallback : this.bestEffortNode;
    }

    /**
     * 在本次搜索已到达（代价有限）的节点里，找上一路径序号最大的那个——即沿旧路线走得最远的节点。
     * 这就是 Baritone 式的“退回上一路径”终点：即使重算失败，也能沿已知可行的旧路线继续前进/退回。
     *
     * @return 上一路径上的节点；没有时返回 {@code null}
     */
    private PathNode findBacktrackNode() {
        PathNode best = null;
        int bestIndex = -1;
        for (PathNode node : this.nodes.values()) {
            if (!Double.isFinite(node.cost) || node.cost >= ActionCosts.COST_INF) {
                continue;
            }
            int index = this.favoring.previousPathIndex(pack(node.x, node.y, node.z));
            if (index <= bestIndex) {
                continue;
            }
            if (startDistanceSq(node) <= PARTIAL_MIN_DISTANCE_SQ) {
                continue;
            }
            bestIndex = index;
            best = node;
        }
        return best;
    }

    /**
     * 沿 {@code previous} 回溯得到从起点到 {@code end} 的路径（第 0 个保证是起点）。
     */
    private List<BlockPos> buildPath(PathNode end) {
        ArrayList<BlockPos> path = new ArrayList<>();
        for (PathNode node = end; node != null; node = node.previous) {
            path.add(new BlockPos(node.x, node.y, node.z));
        }
        Collections.reverse(path);
        if (path.isEmpty() || !this.start.equals(path.get(0))) {
            // 正常情况下所有节点都以 startNode 为根；此处仅作防御性修正。
            path.add(0, this.start);
        }
        return path;
    }

    /**
     * 与 {@link #buildPath(PathNode)} 同序的<b>累计代价</b>元数据（g 值）：下标与路径坐标一一对应，
     * 第 0 项恒为 0（防御性补的起点）。未知代价的节点写 {@code NaN}。
     *
     * <p>这是给执行器的可选元数据（成本前瞻用），不参与搜索本身；{@link Result} 里是私有副本，
     * 拿不到/长度不匹配时执行器会自动跳过基于代价的前瞻检查。
     */
    private double[] buildCosts(PathNode end) {
        ArrayList<Double> costs = new ArrayList<>();
        int count = 0;
        for (PathNode node = end; node != null; node = node.previous) {
            costs.add(Double.isFinite(node.cost) ? node.cost : Double.NaN);
            count++;
        }
        Collections.reverse(costs);
        int expected = count;
        List<BlockPos> positions = buildPath(end);
        if (positions.size() != expected) {
            // 防御性补了起点：累计代价相应在头部补一个 0
            costs.add(0, 0.0D);
        }
        double[] out = new double[costs.size()];
        for (int i = 0; i < out.length; i++) {
            Double v = costs.get(i);
            out[i] = v == null ? Double.NaN : v;
        }
        return out;
    }

    /**
     * 坐标位打包（无碰撞）：x 占 26 位（bit 38..63），z 占 26 位（bit 12..37），y 占 12 位（bit 0..11）。
     */
    static long pack(int x, int y, int z) {
        return (((long) (x & 0x3FFFFFF)) << 38)
                | (((long) (z & 0x3FFFFFF)) << 12)
                | (y & 0xFFF);
    }

    /** Weighted heuristic wrapper used only when dig/place moves are enabled. */
    private static final class ScaledGoal implements Goal {

        private final Goal base;
        private final double scale;

        ScaledGoal(Goal base, double scale) {
            this.base = base;
            this.scale = scale;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return base.isInGoal(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            double h = base.heuristic(x, y, z);
            if (!Double.isFinite(h) || h < 0.0D) {
                h = 0.0D;
            }
            double scaled = h * this.scale;
            return Double.isFinite(scaled) ? scaled : h;
        }
    }
}
