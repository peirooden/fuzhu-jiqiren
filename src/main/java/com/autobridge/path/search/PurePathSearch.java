package com.autobridge.path.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.cost.MovementWeights;
import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathNode;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.model.Goal;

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
 *   <tr><td>{@code PathFavoring}（偏好上一路径）</td>
 *       <td>它给代价打折扣，使启发式不再可采纳；属于权重补丁，不属于搜索算法</td></tr>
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
 * 全部移动语义（9 组方向），因为它们定义了「什么是合法的移动」：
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
            int m = Math.max(0, margin);
            int minX = Math.min(start.getX(), target.getX()) - m;
            int maxX = Math.max(start.getX(), target.getX()) + m;
            int minY = Math.min(start.getY(), target.getY()) - m;
            int maxY = Math.max(start.getY(), target.getY()) + m;
            int minZ = Math.min(start.getZ(), target.getZ()) - m;
            int maxZ = Math.max(start.getZ(), target.getZ()) + m;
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
            boolean greedyBestFirst) {

        /** 复制选项并替换走廊与节点上限（供走廊逐级放宽重试使用）。 */
        public Options withCorridor(Corridor newCorridor, int newMaxNodes) {
            return new Options(newMaxNodes, this.maxFallHeight, this.heuristicScale,
                    this.allowDiagonal, this.allowDiagonalVertical, this.allowPlace, this.allowBreak,
                    this.allowDownward, this.allowParkour, this.allowParkourAscend,
                    this.allowParkourPlace, this.allowExtremeParkour, this.allowClimb,
                    this.allowSwimming, this.canSprint, this.bounds, newCorridor, this.greedyBestFirst);
        }

        /**
         * 默认选项：与 {@code PathingConfig} 的默认值一致。
         */
        public static Options defaults() {
            return new Options(200_000, 3, 3.5D,
                    true, true, true, true, true,
                    true, true, false, false, true, true, true,
                    null, null, false);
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
                    context.options().allowSwimming() && context.canSprint(),
                    context.canSprint(),
                    null,
                    null,
                    false);
        }
    }

    // ================================================================
    // 常量
    // ================================================================

    /** 代价比较的容差：小于它视为「没有变优」，避免浮点误差引发无意义的重新入堆。 */
    private static final double EPSILON = 1.0E-4D;

    /** 对角步的距离系数。Minecraft 对角移动速度模长不变，所以跨 (1,1) 要走 √2 倍时间。 */
    private static final double SQRT_2 = Math.sqrt(2.0D);

    /** 三维对角（水平斜向 + 上下 1 格）水中移动的距离系数。 */
    private static final double SQRT_3 = Math.sqrt(3.0D);

    /** 疑似流水在水速基础上的额外惩罚，让路径尽量绕开瀑布边缘。 */
    private static final double FLOWING_WATER_PENALTY = ActionCosts.WATER_ONE_BLOCK_COST;

    /** 跑酷向上跳的最大水平距离（Baritone：最多 3 格且必须疾跑）。 */
    private static final int MAX_PARKOUR_ASCEND_DISTANCE = 3;

    /**
     * 走跳能跨过的最大<b>空隙格数</b>。
     *
     * <p>「1 格空隙」= 起跳格与落点格之间隔着 1 格空气，落点在 2 格外（{@code dist = 2}）。
     * 这与原版走跳极限 2.661 格一致：能跨 1 格，跨不了 2 格。
     */
    private static final int WALK_JUMP_MAX_GAP = 1;

    /**
     * 疾跑跳能跨过的最大<b>间隙格数</b>。
     *
     * <p>「3 格间隙」= 落点在 4 格外（{@code dist = 4}），对应原版疾跑跳极限 4.210 格。
     */
    private static final int SPRINT_JUMP_MAX_GAP = 3;

    /**
     * 极限跳（4 格间隙）的最大间隙格数。
     *
     * <p>落点在 5 格外。原版疾跑跳极限是 4.210 格，够不到 5 格 ——
     * 所以这一档<b>必须</b>配合助跑与特定条件，属于高风险的极限操作。
     *
     * <p>默认<b>不生成</b>：只有 {@code parkourWeight >= 8} 时才会启用，
     * 与执行层的门槛一致。
     */
    private static final int EXTREME_JUMP_MAX_GAP = 4;

    private static final int[] CARDINAL_DX = {1, -1, 0, 0};
    private static final int[] CARDINAL_DZ = {0, 0, 1, -1};
    private static final int[] DIAGONAL_DX = {1, 1, -1, -1};
    private static final int[] DIAGONAL_DZ = {1, -1, 1, -1};

    /** 放方块时可贴靠的方向：水平四方 + 下方（不含上方）。 */
    private static final int[] ANCHOR_DX = {0, 0, 1, -1, 0};
    private static final int[] ANCHOR_DY = {0, 0, 0, 0, -1};
    private static final int[] ANCHOR_DZ = {-1, 1, 0, 0, 0};

    private static final int NO_LANDING = Integer.MIN_VALUE;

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

    // ================================================================
    // 结果
    // ================================================================

    /** 搜索结果（与旧实现保持二进制兼容的公共接口）。 */
    public static final class Result {

        public final boolean success;
        public final boolean partial;
        public final List<BlockPos> positions;
        public final int nodesExpanded;
        public final String reason;
        private final double[] cumulativeCosts;

        public Result(boolean success, boolean partial, List<BlockPos> positions,
                      int nodesExpanded, String reason, double[] cumulativeCosts) {
            this.success = success;
            this.partial = partial;
            this.positions = positions == null ? List.of() : List.copyOf(positions);
            this.nodesExpanded = nodesExpanded;
            this.reason = reason == null ? "" : reason;
            this.cumulativeCosts = cumulativeCosts == null ? new double[0] : cumulativeCosts.clone();
        }

        public boolean isSuccess() { return this.success; }
        public boolean isPartial() { return this.partial; }
        public List<BlockPos> getPositions() { return this.positions; }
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
        if (world == null) throw new NullPointerException("world");
        if (start == null) throw new NullPointerException("start");
        if (goal == null) throw new NullPointerException("goal");

        this.world = world;
        this.goal = goal;
        this.opts = options == null ? Options.defaults() : options;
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

        // 注意：context 只在选项派生阶段使用；搜索本身不再读它，
        // 这样可以拿到「一次搜索一把开关」的确定性行为。
    }

    /** 便捷构造：从上下文派生选项。 */
    public PurePathSearch(PathWorldView world, BlockPos start, Goal goal,
                          int maxNodes, int maxFallHeight, CalculationContext context) {
        this(world, start, goal, Options.from(context, maxNodes, maxFallHeight), context);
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
        if (this.goal.isInGoal(this.startX, this.startY, this.startZ)) {
            this.state = State.SUCCESS;
            this.result = new Result(true, false,
                    List.of(new BlockPos(this.startX, this.startY, this.startZ)),
                    0, "起始位置已在目标内", new double[]{0.0D});
            return this.state;
        }
        if (!isColumnLoaded(this.startX, this.startZ)) {
            this.state = State.FAILED;
            this.result = new Result(false, false, List.of(), 0, "起始区块未加载", null);
            return this.state;
        }

        while (this.state == State.RUNNING) {
            if (System.nanoTime() >= deadlineNanos) {
                return State.RUNNING;
            }
            if (this.nodesExpanded >= this.opts.maxNodes()) {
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

            if (this.goal.isInGoal(current.x, current.y, current.z)) {
                this.state = State.SUCCESS;
                this.result = new Result(true, false, buildPath(current),
                        this.nodesExpanded, "已到达目标", buildCosts(current));
                break;
            }

            if (touchesUnloadedBorder(current.x, current.z)
                    && ++this.unloadedBorderNodes >= 16) {
                this.finish("到达未加载区块边界");
                break;
            }

            this.nodesExpanded++;
            trackBest(current);
            expand(current);
        }

        return this.state;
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
        final int x = current.x;
        final int y = current.y;
        final int z = current.z;

        expandCardinal(current, x, y, z);
        expandStepUp(current, x, y, z);
        expandDrop(current, x, y, z);
        expandDiagonal(current, x, y, z);
        expandDiagonalVertical(current, x, y, z);
        expandPillar(current, x, y, z);
        expandDown(current, x, y, z);
        expandSwimVertical(current, x, y, z);
        expandParkour(current, x, y, z);
        expandClimb(current, x, y, z);
    }

    /** 1) 同层直走：实地 / 水面 / 搭桥。 */
    private void expandCardinal(PathNode current, int x, int y, int z) {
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
            if (isSubmergedNode(nx, y, nz)) {
                continue; // 不规划水下格（即使贴着水底），避免消耗氧气
            }
            double support;
            if (this.world.isWalkableOn(nx, y - 1, nz)) {
                support = 0.0D;
            } else if (isSwimNode(nx, y, nz)) {
                support = 0.0D;
            } else if (canBridgeTo(current, nx, y, nz)) {
                double placeCost = placeCostAt(nx, y - 1, nz);
                if (placeCost <= 0.0D) {
                    continue;
                }
                support = placeCost;
            } else {
                continue;
            }
            relax(current, nx, y, nz, traverseCost(current, nx, y, nz, 1.0D) + clear + support);
        }
    }

    /**
     * 搭桥可行性的 <b>O(1)</b> 判定（这是性能关键）。
     *
     * <h3>要解决什么</h3>
     * A* 在<b>静态</b>世界视图上搜索：规划到第 N 格时，第 N-1 格那块「计划要放」的方块
     * 此刻仍是空气。如果严格要求目标格四周已有实地可贴，从第 3 格起就找不到贴面，
     * 搭桥分支被拒，搜索退化成原地垫塔 —— 这正是「在平台上原地起跳、不往前走」的原因。
     *
     * <h3>为什么不能再回溯</h3>
     * 上一版沿 {@code previous} 回溯最多 128 个祖先逐格查询，单次 relax 最坏 128 次世界查询，
     * 乘上几万节点就是千万级查询。这是超时的直接来源。
     *
     * <h3>本实现的做法</h3>
     * 只看当前节点自身，O(1)：
     * <ul>
     *   <li>目标格下方必须是可替换（能放东西）；</li>
     *   <li>且「自己脚下那块」已经实心，或是空气（= 前一步也靠搭桥，链条会自己接上）。</li>
     * </ul>
     * 链条的合法性由搜索本身保证：能在虚空中连续搭桥，说明每一格都满足这个条件，
     * 而起点必然是真实地面（否则第一个格子就不成立）。
     *
     * @return 是否允许在此架桥
     */
    private boolean canBridgeTo(PathNode current, int nx, int nY, int nz) {
        if (!this.opts.allowPlace()) {
            return false;
        }
        int floorY = nY - 1;
        if (floorY < this.bottomY) {
            return false;
        }
        if (!this.world.isReplaceable(nx, floorY, nz)) {
            return false;
        }
        // 已经贴着真实地形：直接成立
        if (hasPlacementAnchor(nx, floorY, nz)) {
            return true;
        }
        // 连续搭桥：自己脚下那块是实心，或它本身也是（即将被放下的）空气。
        int ownFloorY = current.y - 1;
        if (ownFloorY < this.bottomY) {
            return false;
        }
        return this.world.isWalkableOn(current.x, ownFloorY, current.z)
                || this.world.isReplaceable(current.x, ownFloorY, current.z);
    }

    /** 2) 上台阶 +1。 */
    private void expandStepUp(PathNode current, int x, int y, int z) {
        int ny = y + 1;
        if (!inWorldY(ny) || !inWorldY(y + 2)) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            int nx = x + CARDINAL_DX[i];
            int nz = z + CARDINAL_DZ[i];
            if (!isColumnLoaded(nx, nz)) {
                continue;
            }
            if (isSubmergedNode(nx, ny, nz)) {
                continue;
            }
            double headroom1 = passableCost(x, y + 1, z);
            double headroom2 = passableCost(x, y + 2, z);
            if (headroom1 < 0.0D || headroom2 < 0.0D) {
                continue;
            }
            double clear = clearanceCost(nx, ny, nz);
            if (clear < 0.0D) {
                continue;
            }
            double support;
            if (this.world.isWalkableOn(nx, y, nz)) {
                support = 0.0D;
            } else if (isSwimNode(nx, ny, nz)) {
                support = 0.0D;
            } else if (this.opts.allowPlace() && this.world.isReplaceable(nx, y, nz)
                    && this.world.isWalkableOn(nx, y - 1, nz)) {
                double placeCost = placeCostAt(nx, y, nz);
                if (placeCost <= 0.0D) {
                    continue;
                }
                support = placeCost;
            } else {
                continue;
            }
            boolean startSwim = isSwimNode(x, y, z);
            boolean targetSwim = isSwimNode(nx, ny, nz);
            double cost;
            if (startSwim && targetSwim) {
                cost = traverseCost(current, nx, ny, nz, SQRT_2)
                        + clear + support + headroom1 + headroom2;
            } else {
                cost = ActionCosts.WALK_ONE_BLOCK_COST
                        + ActionCosts.JUMP_ONE_BLOCK_COST
                        + this.jumpPenalty
                        + clear + support + headroom1 + headroom2;
            }
            relax(current, nx, ny, nz, cost);
        }
    }

    /** 3) 下落 / 下台阶。 */
    private void expandDrop(PathNode current, int x, int y, int z) {
        int fallLimit = maxFallLimit();
        if (fallLimit <= 0) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            int nx = x + CARDINAL_DX[i];
            int nz = z + CARDINAL_DZ[i];
            if (!isColumnLoaded(nx, nz)) {
                continue;
            }
            if (!this.world.isPassable(nx, y, nz) || !this.world.isPassable(nx, y + 1, nz)) {
                continue;
            }
            int landingY = findLandingY(nx, y, nz, fallLimit);
            if (landingY == NO_LANDING || isSubmergedNode(nx, landingY, nz)) {
                continue;
            }
            double fall = ActionCosts.fallCost(y - landingY);
            double cost = fall + ActionCosts.CENTER_AFTER_FALL_COST;
            if (fallLimit > this.opts.maxFallHeight() && this.context != null) {
                // 超出无伤下落上限，必须靠落地水桶：额外计一次水桶放置
                double bucket = this.context.placeBucketCost();
                if (!Double.isFinite(bucket) || bucket <= 0.0D || bucket >= ActionCosts.COST_INF) {
                    continue;
                }
                cost += bucket;
            }
            relax(current, nx, landingY, nz, cost);
        }
    }

    /** 4) 同层对角（陆地与水面均可斜向游泳；不规划水下格，两侧不穿角）。 */
    private void expandDiagonal(PathNode current, int x, int y, int z) {
        if (!this.opts.allowDiagonal()) {
            return;
        }
        boolean startOnClimbable = y - 1 >= this.bottomY && this.world.isClimbable(x, y - 1, z);
        if (startOnClimbable) {
            return;
        }
        boolean startSwim = isSwimNode(x, y, z);
        for (int i = 0; i < 4; i++) {
            int dx = DIAGONAL_DX[i];
            int dz = DIAGONAL_DZ[i];
            int nx = x + dx;
            int nz = z + dz;
            if (!isColumnLoaded(nx, nz) || !isColumnLoaded(x + dx, z) || !isColumnLoaded(x, z + dz)) {
                continue;
            }
            if (isSubmergedNode(nx, y, nz)) {
                continue; // 只允许水面斜游，不规划水下斜向格
            }
            // 两条直角边都要能通过：原版对角移动贴着格角，两侧都被堵时会卡住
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
            boolean targetSwim = isSwimNode(nx, y, nz);
            if (!this.world.isWalkableOn(nx, y - 1, nz) && !targetSwim) {
                continue;
            }
            if (y - 1 >= this.bottomY && this.world.isClimbable(nx, y - 1, nz)) {
                continue;
            }
            relax(current, nx, y, nz,
                    traverseCost(current, nx, y, nz, SQRT_2, startSwim) + clear);
        }
    }

    /** 5) 对角升降 ±1（支持从水中斜向浮出到水面/岸边，不主动规划水下斜向路径）。 */
    private void expandDiagonalVertical(PathNode current, int x, int y, int z) {
        if (!this.opts.allowDiagonal() || !this.opts.allowDiagonalVertical()) {
            return;
        }
        boolean startSwim = isSwimNode(x, y, z);
        boolean startWater = isWaterBodyNode(x, y, z);
        for (int i = 0; i < 4; i++) {
            int dx = DIAGONAL_DX[i];
            int dz = DIAGONAL_DZ[i];
            int nx = x + dx;
            int nz = z + dz;
            if (!isColumnLoaded(nx, nz) || !isColumnLoaded(x + dx, z) || !isColumnLoaded(x, z + dz)) {
                continue;
            }

            // 上升 +1
            boolean ascendSupport = this.world.isWalkableOn(nx, y, nz) && !this.world.isPassable(nx, y, nz);
            boolean ascendWater = this.opts.allowSwimming() && isSwimNode(nx, y + 1, nz);
            if (inWorldY(y + 2) && (ascendSupport || ascendWater)
                    && this.world.isPassable(x, y + 1, z) && this.world.isPassable(x, y + 2, z)
                    && this.world.isPassable(x + dx, y + 1, z) && this.world.isPassable(x + dx, y + 2, z)
                    && this.world.isPassable(x, y + 1, z + dz) && this.world.isPassable(x, y + 2, z + dz)) {
                double clear = clearanceCost(nx, y + 1, nz);
                if (clear >= 0.0D) {
                    double cost;
                    if (startWater && ascendWater) {
                        cost = traverseCost(current, nx, y + 1, nz, SQRT_3, true) + clear;
                    } else {
                        cost = ActionCosts.WALK_ONE_BLOCK_COST * SQRT_2
                                + ActionCosts.JUMP_ONE_BLOCK_COST
                                + this.jumpPenalty + clear;
                    }
                    relax(current, nx, y + 1, nz, cost);
                }
            }

            // 下降 -1（水中目标用游泳代价，落到实地才按坠落/下台阶计费）
            boolean descendWater = this.opts.allowSwimming() && isSwimNode(nx, y - 1, nz);
            boolean descendSupport = y - 2 >= this.bottomY && this.world.isWalkableOn(nx, y - 2, nz);
            if (inWorldY(y - 1)
                    && !isSubmergedNode(nx, y - 1, nz)
                    && this.world.isPassable(x + dx, y, z) && this.world.isPassable(x + dx, y + 1, z)
                    && this.world.isPassable(x, y, z + dz) && this.world.isPassable(x, y + 1, z + dz)
                    && (descendWater || descendSupport)) {
                double clear = clearanceCost(nx, y - 1, nz);
                if (clear >= 0.0D) {
                    double cost;
                    if (startSwim && descendWater) {
                        cost = traverseCost(current, nx, y - 1, nz, SQRT_3, true) + clear;
                    } else {
                        boolean startInWater = this.world.isWater(x, y, z);
                        double travel = traverseCost(current, nx, y - 1, nz, SQRT_2, startInWater);
                        cost = travel
                                + Math.max(ActionCosts.fallCost(1), ActionCosts.CENTER_AFTER_FALL_COST)
                                + clear;
                    }
                    relax(current, nx, y - 1, nz, cost);
                }
            }
        }
    }

    /** 6) 立柱上搭。 */
    private void expandPillar(PathNode current, int x, int y, int z) {
        if (!this.opts.allowPlace() || !inWorldY(y + 1) || y - 1 < this.bottomY) {
            return;
        }
        double clear = clearanceCost(x, y + 1, z);
        if (clear < 0.0D) {
            return;
        }
        if (!this.world.isReplaceable(x, y, z)) {
            return;
        }
        double placeCost = placeCostAt(x, y, z);
        if (placeCost <= 0.0D) {
            return;
        }
        boolean realSupport = this.world.isWalkableOn(x, y - 1, z);
        boolean airSupport = !realSupport
                && this.world.isFullyPassable(x, y - 1, z)
                && !this.world.isWater(x, y - 1, z);
        if (!realSupport && !airSupport) {
            return;
        }
        double cost = clear + placeCost
                + ActionCosts.JUMP_ONE_BLOCK_COST
                + this.jumpPenalty
                + ActionCosts.PILLAR_PENALTY;
        relax(current, x, y + 1, z, cost);
    }

    /** 7) 向下挖。 */
    private void expandDown(PathNode current, int x, int y, int z) {
        if (!this.opts.allowDownward() || !this.opts.allowBreak()) {
            return;
        }
        boolean wetHere = this.world.isWater(x, y, z) || this.world.isWater(x, y + 1, z);
        boolean wetBelow = this.world.isWater(x, y - 1, z) || this.world.isWater(x, y - 2, z);
        if (wetHere || wetBelow) {
            return; // 水下挖掉脚下方块会重新浮起，导致节点来回抖动
        }
        if (y - 2 < this.bottomY || !inWorldY(y - 1)) {
            return;
        }
        double clear = passableCost(x, y - 1, z);
        if (clear < 0.0D || !this.world.isWalkableOn(x, y - 2, z)) {
            return;
        }
        relax(current, x, y - 1, z, clear + ActionCosts.WALK_OFF_BLOCK_COST);
    }

    /**
     * 7b) 水中竖直上浮：只允许从水下向上浮回水面，不规划主动下潜或水下长距离游泳
     * （避免 A* 选出超过氧气条的深水路线的同时，仍能把水下起点的玩家带回水面）。
     */
    private void expandSwimVertical(PathNode current, int x, int y, int z) {
        if (!this.opts.allowSwimming() || !isWaterBodyNode(x, y, z)) {
            return;
        }
        if (inWorldY(y + 1) && isWaterBodyNode(x, y + 1, z)) {
            relax(current, x, y + 1, z, traverseCost(current, x, y + 1, z, 1.0D, true));
        }
    }

    /**
     * 8) 跑酷跳跃（含落点放置）。
     *
     * <h3>间隙规则（本方法的核心约束）</h3>
     * <table border="1">
     *   <caption>「间隙」= 起跳格与落点格之间隔的空气格数</caption>
     *   <tr><th>跳法</th><th>间隙</th><th>落点 dist</th><th>前置条件</th></tr>
     *   <tr><td>走跳</td><td>1 格</td><td>2</td><td>无</td></tr>
     *   <tr><td>疾跑跳</td><td>3 格</td><td>4</td><td>能疾跑</td></tr>
     *   <tr><td>4 格跳</td><td>4 格</td><td>5</td>
     *       <td>能疾跑 + 同方向平层助跑 + {@code parkourWeight >= 8}</td></tr>
     * </table>
     *
     * <p>间隙和原版极限对得上：走跳 2.661 格（够跨 1 格，不够跨 2 格）、
     * 疾跑跳 4.210 格（够跨 3 格）。
     *
     * <p><b>4 格跳默认不生成</b>：它必须同时满足「有助跑」与「跑酷权重 ≥ 8」，
     * 门槛与执行层的 {@code PathExecutor} 一致（那里会拒绝 {@code jumpDist >= 4}
     * 且权重不足的跳跃）。默认 {@code parkourWeight = 4}，所以默认配置下只会有
     * 走跳 1 格与疾跑跳 3 格两档。
     */
    private void expandParkour(PathNode current, int x, int y, int z) {
        if (!this.opts.allowParkour() || !inWorldY(y) || !inWorldY(y + 2)) {
            return;
        }
        if (!isParkourStartSuitable(x, y, z) || !this.world.isFullyPassable(x, y + 2, z)) {
            return;
        }

        // 能疾跑才允许 3 格间隙；否则只允许走跳的 1 格。
        int maxGap = this.opts.canSprint() ? SPRINT_JUMP_MAX_GAP : WALK_JUMP_MAX_GAP;
        // 4 格间隙是极限跳：需要额外开启（权重门槛由 Options 派生时已吸收）
        if (this.opts.allowExtremeParkour()) {
            maxGap = EXTREME_JUMP_MAX_GAP;
        }
        int maxDist = maxGap + 1;

        for (int i = 0; i < 4; i++) {
            int dx = CARDINAL_DX[i];
            int dz = CARDINAL_DZ[i];

            boolean straightRunUp = current.previous != null
                    && current.previous.y == y
                    && current.x - current.previous.x == dx
                    && current.z - current.previous.z == dz;

            int verifiedMaxJump = 1;
            for (int dist = 2; dist <= maxDist; dist++) {
                int gap = dist - 1;

                // 极限跳（4 格间隙）必须有同方向平层助跑，否则达不到那个距离。
                if (gap > SPRINT_JUMP_MAX_GAP && !straightRunUp) {
                    break;
                }

                int nx = x + dx * dist;
                int nz = z + dz * dist;
                if (!isColumnLoaded(nx, nz)) {
                    break;
                }
                if (!this.world.isFullyPassable(nx, y + 1, nz) || !this.world.isFullyPassable(nx, y + 2, nz)) {
                    break;
                }
                if (!isParkourGapRouteClear(x, y, z, dx, dz, dist)) {
                    break;
                }

                // 落点格脚下没有支撑 → 向上跳（落点高一格）
                if (!this.world.isFullyPassable(nx, y, nz)) {
                    if (gap <= WALK_JUMP_MAX_GAP) {
                        break; // 走跳跨不过带台阶的落点
                    }
                    if (dist <= MAX_PARKOUR_ASCEND_DISTANCE
                            && this.opts.allowParkourAscend()
                            && this.opts.canSprint()
                            && this.world.isWalkableOn(nx, y, nz)
                            && !this.world.isPassable(nx, y, nz)
                            && isParkourOvershootSafe(nx + dx, y + 1, nz + dz)) {
                        relax(current, nx, y + 1, nz,
                                ActionCosts.SPRINT_ONE_BLOCK_COST * dist
                                        + this.jumpPenalty
                                        + this.weights.parkourExtraCost(dist));
                    }
                    break;
                }

                // 平跳落点：支撑已存在
                if (this.world.isWalkableOn(nx, y - 1, nz)) {
                    double clear = clearanceCost(nx, y, nz);
                    if (clear == 0.0D && isParkourOvershootSafe(nx + dx, y, nz + dz)) {
                        double perBlock = gap > WALK_JUMP_MAX_GAP
                                ? ActionCosts.SPRINT_ONE_BLOCK_COST
                                : ActionCosts.WALK_ONE_BLOCK_COST;
                        relax(current, nx, y, nz,
                                perBlock * dist + this.jumpPenalty
                                        + this.weights.parkourExtraCost(dist));
                    }
                    break;
                }

                // 该列仍是净空的坑：记录已验证的最远跳跃距离
                verifiedMaxJump = dist;
            }

            // 落点放置：往近处找能贴靠放下支撑的落点。
            // 与上面的平跳走同一套间隙规则，避免放置分支绕过距离上限。
            int placeDistMax = Math.min(verifiedMaxJump, maxDist);
            if (this.opts.allowParkourPlace() && placeDistMax >= 2) {
                for (int dist = placeDistMax; dist >= 2; dist--) {
                    int gap = dist - 1;
                    if (gap > SPRINT_JUMP_MAX_GAP && !straightRunUp) {
                        continue; // 极限跳需要助跑
                    }
                    int nx = x + dx * dist;
                    int nz = z + dz * dist;
                    if (y - 1 < this.bottomY) {
                        continue;
                    }
                    if (!isParkourOvershootSafe(nx + dx, y, nz + dz)) {
                        continue;
                    }
                    if (!this.world.isReplaceable(nx, y - 1, nz)) {
                        continue;
                    }
                    if (!hasParkourPlaceAnchor(nx, y - 1, nz, dx, dz)) {
                        continue;
                    }
                    double placeCost = placeCostAt(nx, y - 1, nz);
                    if (placeCost <= 0.0D) {
                        continue;
                    }
                    double perBlock = gap > WALK_JUMP_MAX_GAP
                            ? ActionCosts.SPRINT_ONE_BLOCK_COST
                            : ActionCosts.WALK_ONE_BLOCK_COST;
                    relax(current, nx, y, nz,
                            perBlock * dist + placeCost + this.jumpPenalty
                                    + this.weights.parkourExtraCost(dist)
                                    + this.weights.parkourPlaceExtraCost());
                    break;
                }
            }
        }
    }

    /** 9) 攀爬。 */
    private void expandClimb(PathNode current, int x, int y, int z) {
        if (!this.opts.allowClimb() || !inWorldY(y) || !this.world.isClimbable(x, y, z)) {
            return;
        }
        if (inWorldY(y + 1) && this.world.isClimbable(x, y + 1, z)) {
            double clear = clearanceCost(x, y + 1, z);
            if (clear >= 0.0D) {
                relax(current, x, y + 1, z, clear + ActionCosts.CLIMB_ONE_BLOCK_COST);
            }
        }
        if (y - 1 >= this.bottomY && inWorldY(y - 1) && this.world.isClimbable(x, y - 1, z)) {
            double clear = clearanceCost(x, y - 1, z);
            if (clear >= 0.0D) {
                relax(current, x, y - 1, z, clear + ActionCosts.CLIMB_ONE_BLOCK_COST);
            }
        }
    }

    // ================================================================
    // 松弛
    // ================================================================

    /**
     * 用 {@code moveCost} 松弛邻居。
     *
     * <p>与旧实现的关键差异：<b>已展开（closed）的节点不再重新打开</b>。
     * 旧代码在节点出堆后仍会因代价变优而重新入堆，而主循环又不记录「已展开」，
     * 于是同一个格子会被反复展开几十次 —— 这是节点数爆炸的直接来源。
     */
    private void relax(PathNode current, int nx, int ny, int nz, double moveCost) {
        if (!inWorldY(ny)) {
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
        long key = pack(nx, ny, nz);
        if (this.closed.contains(key)) {
            return; // 已展开：不再更新，也不重新入堆
        }
        boolean currentWater = isWaterBodyNode(current.x, current.y, current.z);
        boolean targetWater = isWaterBodyNode(nx, ny, nz);
        double adjusted = moveCost;
        if (currentWater != targetWater) {
            adjusted += this.waterTransitionPenalty;
        }
        if (currentWater && targetWater) {
            adjusted += waterTurnPenalty(current, nx, ny, nz);
        }
        if (!Double.isFinite(adjusted) || adjusted <= 0.0D || adjusted >= ActionCosts.COST_INF) {
            return;
        }
        double tentative = current.cost + adjusted;
        if (!Double.isFinite(tentative) || tentative >= ActionCosts.COST_INF) {
            return;
        }

        PathNode neighbor = this.nodes.get(key);
        if (neighbor == null) {
            neighbor = new PathNode(nx, ny, nz, this.heuristicGoal);
            neighbor.cost = tentative;
            neighbor.previous = current;
            neighbor.combinedCost = priorityOf(tentative, neighbor);
            if (!Double.isFinite(neighbor.combinedCost)) {
                return;
            }
            this.nodes.put(key, neighbor);
            this.openSet.insert(neighbor);
            return;
        }

        if (tentative < neighbor.cost - EPSILON) {
            neighbor.cost = tentative;
            neighbor.previous = current;
            neighbor.combinedCost = priorityOf(tentative, neighbor);
            if (!Double.isFinite(neighbor.combinedCost)) {
                return;
            }
            if (neighbor.isOpen()) {
                this.openSet.update(neighbor);
            }
            // 不在开集且未 closed 的中间态不会出现：出堆即 closed。
        }
    }

    /** 开集优先键：Greedy Best-First 只看 h，否则标准 f = g + h。 */
    private double priorityOf(double g, PathNode node) {
        return this.opts.greedyBestFirst() ? node.estimatedCostToGoal : g + node.estimatedCostToGoal;
    }

    // ================================================================
    // 代价
    // ================================================================

    /**
     * 本次搜索允许的最大下落格数：基础值；若带上下文且可落地水桶，则放宽到水桶上限（取大）。
     */
    private int maxFallLimit() {
        int limit = this.opts.maxFallHeight();
        if (this.context != null && this.context.canWaterBucketFall()) {
            limit = Math.max(limit, this.context.maxFallHeightBucket());
        }
        return limit;
    }

    /**
     * 一步的水平移动代价（不含净空/放置/支撑）。
     *
     * <p>三档速度：水里按水速（额外加流水惩罚）、方向连续按疾跑速、其余按步速。
     *
     * <p><b>注意</b>：疾跑档依赖 {@code current.previous}，也就是「怎么来到当前格」。
     * 这让边代价与历史相关，严格来说破坏了 A* 的状态马尔可夫性。
     * 保留它是因为它真实反映了游戏物理（连续直行可以疾跑）；
     * 代价是启发式不再严格可采纳 —— 与 {@code heuristicScale > 1} 的取舍一致。
     */
    private double traverseCost(PathNode current, int nx, int y, int nz, double factor, boolean forceWater) {
        boolean water = forceWater || this.world.isWater(nx, y, nz) || this.world.isWater(nx, y + 1, nz);
        if (water) {
            double speed = this.context != null
                    ? this.context.waterWalkSpeed(this.opts.allowSwimming() && this.opts.canSprint())
                    : ((this.opts.allowSwimming() && this.opts.canSprint())
                            ? ActionCosts.SWIM_ONE_BLOCK_COST
                            : ActionCosts.WATER_ONE_BLOCK_COST);
            if (isLikelyFlowingWater(nx, y, nz) || isLikelyFlowingWater(nx, y + 1, nz)) {
                speed += FLOWING_WATER_PENALTY;
            }
            return speed * factor;
        }
        // 灵魂沙减速：把速度按 1/factor 放大（上下文给出减速倍率）
        double speedFactor = 1.0D;
        if (this.context != null && this.world.isSoulSand(nx, y - 1, nz)) {
            double soulSand = this.context.soulSandSpeedFactor();
            if (soulSand > 0.0D && soulSand < 1.0D) {
                speedFactor = 1.0D / soulSand;
            }
        }
        if (this.opts.canSprint() && current.previous != null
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
     * 寻路允许使用的游泳节点：只允许水面层（脚在水里、头在水面以上且可穿过）。
     * 不再生成任何水下格，避免规划出消耗氧气条的深水路线。
     */
    private boolean isSwimNode(int x, int y, int z) {
        if (!this.opts.allowSwimming() || !inWorldY(y) || !inWorldY(y + 1)) {
            return false;
        }
        return this.world.isWaterSurface(x, y, z)
                && this.world.isPassable(x, y, z)
                && this.world.isPassable(x, y + 1, z);
    }

    /** 任意水深的水体节点：仅用于水陆切换判定与“从水下上浮到水面”。 */
    private boolean isWaterBodyNode(int x, int y, int z) {
        if (!this.opts.allowSwimming() || !inWorldY(y) || !inWorldY(y + 1)) {
            return false;
        }
        return this.world.isWater(x, y, z)
                && this.world.isPassable(x, y, z)
                && this.world.isPassable(x, y + 1, z);
    }

    /** 全淹没水格（脚和头都在水里）：不允许作为普通寻路节点，只能用于从水下起点上浮。 */
    private boolean isSubmergedNode(int x, int y, int z) {
        if (!this.opts.allowSwimming() || !inWorldY(y) || !inWorldY(y + 1)) {
            return false;
        }
        return this.world.isWater(x, y, z) && this.world.isWater(x, y + 1, z);
    }

    /** 水中急转（>60°）的额外偏好惩罚；直行与 45° 斜向过渡不计。 */
    private double waterTurnPenalty(PathNode current, int nx, int ny, int nz) {
        if (current.previous == null || current.previous.y != current.y || ny != current.y) {
            return 0.0D;
        }
        int ax = current.x - current.previous.x;
        int az = current.z - current.previous.z;
        int bx = nx - current.x;
        int bz = nz - current.z;
        if ((ax == 0 && az == 0) || (bx == 0 && bz == 0)) {
            return 0.0D; // 竖直段不参与水平转向判断
        }
        double la = Math.sqrt((double) ax * ax + (double) az * az);
        double lb = Math.sqrt((double) bx * bx + (double) bz * bz);
        if (la < 1.0E-6D || lb < 1.0E-6D) {
            return 0.0D;
        }
        double dot = (ax * bx + az * bz) / (la * lb);
        return dot < 0.5D ? ActionCosts.WATER_TURN_PENALTY : 0.0D;
    }

    /** 该格作为脚/头空间能否通过的代价：可通 0；可挖则挖掘代价；否则 -1。 */
    private double passableCost(int x, int y, int z) {
        if (!inWorldY(y)) {
            return -1.0D;
        }
        if (this.world.isPassable(x, y, z)) {
            return 0.0D;
        }
        if (this.opts.allowBreak() && this.world.isBreakable(x, y, z)) {
            double cost = this.context != null
                    ? this.context.breakCostAt(this.world, x, y, z)
                    : this.world.getBreakCost(x, y, z);
            if (cost > 0.0D && cost < ActionCosts.COST_INF) {
                return cost;
            }
        }
        return -1.0D;
    }

    /** 脚 + 头两格的净空代价；任一不可通过返回 -1。 */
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
     * 在 (x, y, z) 放一个方块的代价；返回 {@code -1} 表示当前不允许在该处放置。
     *
     * <p>无上下文时用 {@code PLACE_BLOCK_COST + 权重附加}；有上下文时问它
     * （它会额外检查流体禁放、并区分无可用方块的情况）。
     */
    private double placeCostAt(int x, int y, int z) {
        if (!this.opts.allowPlace()) {
            return -1.0D;
        }
        double cost;
        if (this.context != null) {
            cost = this.context.costOfPlacingAt(this.world, x, y, z);
        } else {
            cost = ActionCosts.PLACE_BLOCK_COST + this.weights.placeExtraCost();
        }
        if (!Double.isFinite(cost) || cost <= 0.0D || cost >= ActionCosts.COST_INF) {
            return -1.0D;
        }
        return cost;
    }

    // ================================================================
    // 世界判定辅助
    // ================================================================

    private boolean inWorldY(int y) {
        return y >= this.bottomY && y < this.topYExclusive;
    }

    private boolean isColumnLoaded(int x, int z) {
        return this.world.isChunkLoaded(x >> 4, z >> 4);
    }

    private boolean touchesUnloadedBorder(int x, int z) {
        for (int i = 0; i < 4; i++) {
            if (!this.world.isChunkLoaded((x + CARDINAL_DX[i]) >> 4, (z + CARDINAL_DZ[i]) >> 4)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPlacementAnchor(int x, int y, int z) {
        if (!inWorldY(y)) {
            return false;
        }
        for (int i = 0; i < ANCHOR_DX.length; i++) {
            int ax = x + ANCHOR_DX[i];
            int ay = y + ANCHOR_DY[i];
            int az = z + ANCHOR_DZ[i];
            if (!inWorldY(ay) || !isColumnLoaded(ax, az)) {
                continue;
            }
            if (this.world.isWalkableOn(ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasParkourPlaceAnchor(int sx, int sy, int sz, int dx, int dz) {
        for (int i = 0; i < ANCHOR_DX.length; i++) {
            int ox = ANCHOR_DX[i];
            int oz = ANCHOR_DZ[i];
            if (ox == -dx && oz == -dz) {
                continue; // 来向反方向来不及转身
            }
            int ax = sx + ox;
            int ay = sy + ANCHOR_DY[i];
            int az = sz + oz;
            if (!inWorldY(ay) || !isColumnLoaded(ax, az)) {
                continue;
            }
            if (this.world.isWalkableOn(ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    private int findLandingY(int nx, int y, int nz, int maxFall) {
        int minScanY = Math.max(y - maxFall - 1, this.bottomY);
        for (int ky = y - 1; ky >= minScanY; ky--) {
            if (this.opts.allowSwimming() && this.world.isWaterSurface(nx, ky, nz)) {
                int fall = y - ky;
                if (fall < 1 || fall > maxFall) {
                    return NO_LANDING;
                }
                for (int cy = ky; cy <= y + 1; cy++) {
                    if (!this.world.isPassable(nx, cy, nz)) {
                        return NO_LANDING;
                    }
                }
                return ky;
            }
            if (!this.world.isWalkableOn(nx, ky, nz)) {
                continue;
            }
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

    private boolean isParkourStartSuitable(int x, int y, int z) {
        if (this.world.isWater(x, y, z) || this.world.isWater(x, y + 1, z)) {
            return false;
        }
        if (this.world.isClimbable(x, y, z)) {
            return false;
        }
        if (y - 1 >= this.bottomY) {
            if (this.world.isClimbable(x, y - 1, z)) {
                return false;
            }
            // 底部半砖/地毯/薄雪：起跳高度不足一格
            if (this.world.isWalkableOn(x, y - 1, z) && this.world.isPassable(x, y - 1, z)) {
                return false;
            }
        }
        return true;
    }

    private boolean isParkourOvershootSafe(int px, int py, int pz) {
        return !isAvoidWalkingInto(px, py, pz) && !isAvoidWalkingInto(px, py + 1, pz);
    }

    private boolean isAvoidWalkingInto(int x, int y, int z) {
        if (!inWorldY(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        if (this.world.isWater(x, y, z)) {
            return true;
        }
        return !this.world.isPassable(x, y, z) && !this.world.isWalkableOn(x, y, z);
    }

    private boolean isParkourGapRouteClear(int x, int y, int z, int dx, int dz, int dist) {
        for (int s = 1; s < dist; s++) {
            int ix = x + dx * s;
            int iz = z + dz * s;
            if (!isColumnLoaded(ix, iz)
                    || this.world.isWalkableOn(ix, y - 1, iz)
                    || !this.world.isFullyPassable(ix, y, iz)
                    || !this.world.isFullyPassable(ix, y + 1, iz)
                    || !this.world.isFullyPassable(ix, y + 2, iz)) {
                return false;
            }
        }
        return true;
    }

    private boolean isLikelyFlowingWater(int x, int y, int z) {
        if (!this.world.isWater(x, y, z)) {
            return false;
        }
        // 上方仍是水属于正常水下/淹没格，不按“疑似流动水”加惩罚；否则任意深度游泳会被重复计费。
        if (this.world.isWater(x, y + 1, z)) {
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

    // ================================================================
    // 收尾
    // ================================================================

    /**
     * 搜索被限制条件打断（节点上限 / 开放集耗尽 / 区块边界）。
     *
     * <p>有比起点更靠近目标的节点就返回<b>部分路径</b>，否则判失败。
     * 这条路径是真实可走的（由 A* 的 g 值保证），执行层可以直接跟。
     */
    private void finish(String reason) {
        PathNode best = this.bestNode;
        if (best != null && best != this.startNode && best.previous != null) {
            this.state = State.SUCCESS;
            this.result = new Result(true, true, buildPath(best), this.nodesExpanded,
                    reason + "，返回部分路径", buildCosts(best));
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