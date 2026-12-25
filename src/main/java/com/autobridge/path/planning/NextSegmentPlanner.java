package com.autobridge.path.planning;

import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.search.AsyncPathSearch;
import com.autobridge.path.search.PathSearch;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
/**
 * 下一段预规划器（Baritone {@code PathingBehavior} “路径快走完时提前算下一段 + SplicedPath 拼接”的本地化实现）。
 *
 * <h2>做什么</h2>
 * <ol>
 *   <li>{@link #canStart} 满足时（当前路径剩余节点很少、目标稳定、没有别的搜索在跑、不在失败退避期），
 *       宿主在主线程把<b>已经构造好的</b> {@link PathSearch}（视图是 {@code CachedPathWorldView} 或
 *       {@code PathSnapshotWorldView} 这类不可变快照）交给 {@link #submit}，本类用自己独立的
 *       {@link AsyncPathSearch} 工作线程在后台推进——<b>不阻塞主线程、也不打断</b>主流程的异步/同步搜索；</li>
 *   <li>每 tick 由 {@link #tick(Goal)} 轮询完成情况：成功就把结果缓存成 {@link Segment}，
 *       失败/超时/取消则进入退避期（{@link #FAILURE_BACKOFF_MILLIS}），不会每 tick 重启；</li>
 *   <li>当前路径仍在执行（可安全取消）或刚走完时，宿主调用 {@link #ready()} 取缓存段并自行决定拼接
 *       （执行中实时拼接到末端 / 走完后从玩家所在节点续上；不吻合或重叠则丢弃）；</li>
 *   <li><b>陈旧保护</b>：预规划期间目标变了（{@link Goal#equals} 不等）→ 立刻丢弃；
 *       段的终点如果不满足（新的）目标且不是部分路径 → 也丢弃；
 *       段在缓存里超过 {@link #MAX_SEGMENT_AGE_MILLIS} 没被使用 → 丢弃。
 *       这样 FOLLOW 这类目标一直在动的任务不会拼上过期路径。</li>
 * </ol>
 *
 * <h2>线程契约</h2>
 * <ul>
 *   <li>所有方法都只在<b>主线程</b>调用（{@link AsyncPathSearch} 的内部线程由它自己管理）；</li>
 *   <li>{@link #reset()} 只做取消标记，不阻塞（不会 join 工作线程）；</li>
 *   <li>{@link #close()} 会 join 工作线程，<b>只应在非主线程/关服路径</b>调用；</li>
 *   <li>提交的 {@link PathSearch} 必须用不可变世界视图构造（后台线程会读它）。</li>
 * </ul>
 */
public final class NextSegmentPlanner implements AutoCloseable {

    /** 当前路径剩余节点数 &lt;= 该值时触发预规划（约 24 格，够后台搜索跑完）。 */
    public static final int TRIGGER_REMAINING_NODES = 24;

    /** 后台搜索的每片时间预算（与 {@link AsyncPathSearch#DEFAULT_SLICE_NANOS} 一致）。 */
    public static final long SLICE_NANOS = AsyncPathSearch.DEFAULT_SLICE_NANOS;

    /** 预规划结果在缓存里最长保留多久（毫秒）；超时未用掉就丢弃。 */
    public static final long MAX_SEGMENT_AGE_MILLIS = 3000L;

    /**
     * 单次预规划的最长运行时间下限（毫秒）；实际使用
     * {@code max(MAX_RUN_MILLIS, planAheadFailureTimeoutMS + 1000)}，保证外部兜底不会早于
     * 搜索自身的 plan-ahead 失败超时。
     */
    public static final long MAX_RUN_MILLIS = 3000L;

    /** 失败/取消/超时后的退避时间（毫秒），避免每 tick 重启。 */
    public static final long FAILURE_BACKOFF_MILLIS = 1500L;

    /** 目标保持不变多少 tick 才敢预规划（FOLLOW 这类一直在动的目标会被自然挡掉）。 */
    public static final int MIN_GOAL_STABLE_TICKS = 12;

    /** 预规划出来的一段路径（不可变，主线程持有）。 */
    public static final class Segment {

        /** 路径坐标（第 0 个是预规划的起点 = 当前路径的终点）。 */
        public final List<BlockPos> positions;

        /** 是否为部分路径。 */
        public final boolean partial;

        /** 预规划起点。 */
        public final BlockPos start;

        /** 预规划时的目标快照。 */
        public final Goal goal;

        /** 每个位置的累计估算代价（可空 → 长度 0）。 */
        public final double[] costs;

        /** 生成时刻（毫秒）。 */
        public final long createdAtMillis;

        /** 搜索展开的节点数。 */
        public final int nodesExpanded;

        /** 结束原因。 */
        public final String reason;

        Segment(List<BlockPos> positions, boolean partial, BlockPos start, Goal goal,
                double[] costs, long createdAtMillis, int nodesExpanded, String reason) {
            this.positions = positions;
            this.partial = partial;
            this.start = start;
            this.goal = goal;
            this.costs = costs == null ? new double[0] : costs;
            this.createdAtMillis = createdAtMillis;
            this.nodesExpanded = nodesExpanded;
            this.reason = reason == null ? "" : reason;
        }

        public BlockPos end() {
            return this.positions.isEmpty() ? null : this.positions.get(this.positions.size() - 1);
        }

        public int size() {
            return this.positions.size();
        }

        @Override
        public String toString() {
            return "Segment{start=" + (this.start == null ? "-" : this.start.toString())
                    + ", nodes=" + this.positions.size()
                    + ", partial=" + this.partial
                    + ", expanded=" + this.nodesExpanded
                    + ", reason='" + this.reason + "'}";
        }
    }

    /** 是否启用（想整体关掉预规划时改这里，不需要改配置/UI）。 */
    public static final boolean ENABLED = true;

    private AsyncPathSearch async;

    /** 目标稳定性跟踪。 */
    private Goal lastGoal;
    private int goalStableTicks;

    /** 退避截止时间（毫秒）。 */
    private long backoffUntilMillis = 0L;

    /** 后台搜索是否在飞。 */
    private boolean inFlight = false;
    private long runStartMillis = 0L;
    private Goal runningGoal;
    private BlockPos runningStart;

    /** 已算好但尚未被使用的段。 */
    private Segment ready;

    /** 最近一次失败原因（诊断）。 */
    private String lastFailure = "";

    /** 统计：提交/成功/丢弃次数（诊断用）。 */
    private int submitCount = 0;
    private int successCount = 0;
    private int discardCount = 0;

    // ---------------------------------------------------------------- 每 tick 轮询

    /**
     * 每 tick 调用：刷新目标稳定性、轮询后台结果、处理超时与陈旧段。
     *
     * @param currentGoal 当前任务目标（可空）
     */
    public void tick(Goal currentGoal) {
        long now = System.currentTimeMillis();
        // 1) 目标稳定性
        if (currentGoal == null) {
            this.lastGoal = null;
            this.goalStableTicks = 0;
        } else if (this.lastGoal == null || !this.lastGoal.equals(currentGoal)) {
            this.lastGoal = currentGoal;
            this.goalStableTicks = 0;
        } else if (this.goalStableTicks < 1_000_000) {
            this.goalStableTicks++;
        }

        // 2) 后台结果
        if (this.inFlight) {
            if (this.async == null) {
                this.inFlight = false;
            } else {
                AsyncPathSearch.Completion completion = this.async.getCompletion();
                if (completion != null) {
                    this.inFlight = false;
                    handleCompletion(completion, now);
                } else if (now - this.runStartMillis > maxRunMillis()) {
                    this.async.cancel();
                    this.inFlight = false;
                    this.runStartMillis = 0L;
                    this.backoffUntilMillis = now + FAILURE_BACKOFF_MILLIS;
                    this.lastFailure = "预规划超时";
                    discardCount++;
                }
            }
        }

        // 3) 陈旧段清理
        if (this.ready != null) {
            boolean expired = now - this.ready.createdAtMillis > MAX_SEGMENT_AGE_MILLIS;
            boolean goalStale = currentGoal == null || this.ready.goal == null || !this.ready.goal.equals(currentGoal);
            boolean endCannotSatisfy = !this.ready.partial && currentGoal != null
                    && this.ready.end() != null && !currentGoal.isInGoal(this.ready.end());
            if (expired || goalStale || endCannotSatisfy) {
                discard("预规划段失效（"
                        + (expired ? "过期" : (goalStale ? "目标变化" : "终点不再满足目标")) + "）");
            }
        }
    }

    private void handleCompletion(AsyncPathSearch.Completion completion, long now) {
        if (completion.isCancelled()) {
            this.lastFailure = "预规划已取消";
            this.backoffUntilMillis = now + FAILURE_BACKOFF_MILLIS;
            return;
        }
        PathSearch.Result result = completion.result;
        if (completion.isSuccess() && result != null && result.success && !result.positions.isEmpty()) {
            Goal goal = this.runningGoal;
            boolean stale = goal == null || this.lastGoal == null || !goal.equals(this.lastGoal);
            if (stale || (this.lastGoal != null && !result.partial && !this.lastGoal.isInGoal(result.positions.get(result.positions.size() - 1)))) {
                this.lastFailure = "预规划结果已过期";
                discardCount++;
                return;
            }
            this.ready = new Segment(List.copyOf(result.positions), result.partial, this.runningStart, goal,
                    result.getCumulativeCosts(), now, completion.nodesExpanded, result.reason);
            this.successCount++;
            this.lastFailure = "";
            return;
        }
        String reason = result == null ? "未知错误" : result.reason;
        this.lastFailure = "预规划失败：" + reason;
        this.backoffUntilMillis = now + FAILURE_BACKOFF_MILLIS;
        discardCount++;
    }

    /** 预规划搜索的自身超时预算来自 PathingConfig.planAhead*；这里只计算比它更长的外部兜底。 */
    private static long maxRunMillis() {
        long failureMs = PathingConfig.planAheadFailureTimeoutMS > 0L
                ? PathingConfig.planAheadFailureTimeoutMS
                : PathingConfig.DEFAULT_PLAN_AHEAD_FAILURE_TIMEOUT_MS;
        failureMs = Math.max(PathingConfig.MIN_PLAN_AHEAD_FAILURE_TIMEOUT_MS,
                Math.min(PathingConfig.MAX_PLAN_AHEAD_FAILURE_TIMEOUT_MS, failureMs));
        return Math.max(MAX_RUN_MILLIS, failureMs + 1000L);
    }

    // ---------------------------------------------------------------- 提交

    /**
     * 现在能不能启动一次预规划。
     *
     * @param currentGoal         当前目标
     * @param remainingNodes      当前路径还剩多少个节点
     * @param otherSearchInFlight 主流程是否正在搜索（同步在算 / 异步在飞）
     */
    public boolean canStart(Goal currentGoal, int remainingNodes, boolean otherSearchInFlight) {
        if (!ENABLED || currentGoal == null) {
            return false;
        }
        if (this.inFlight || this.ready != null || otherSearchInFlight) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now < this.backoffUntilMillis) {
            return false;
        }
        if (this.goalStableTicks < MIN_GOAL_STABLE_TICKS) {
            return false;
        }
        if (this.async != null && this.async.getState() == AsyncPathSearch.State.RUNNING) {
            return false; // 上一次取消还没收尾
        }
        return remainingNodes <= TRIGGER_REMAINING_NODES;
    }

    /**
     * 提交一次后台预规划。
     *
     * <p>宿主应使用 plan-ahead 时间预算构造 {@code search}
     * （{@code PathingConfig.planAheadPrimaryTimeoutMS / planAheadFailureTimeoutMS}）；
     * 本类只负责在后台线程推进并轮询结果。
     *
     * @param search 已构造好的搜索（必须用不可变世界视图 + 冻结上下文）
     * @param start  预规划起点（当前路径的终点）
     * @param goal   预规划目标（必须是当前目标的快照）
     * @return 是否成功提交
     */
    public boolean submit(PathSearch search, BlockPos start, Goal goal) {
        if (search == null || start == null || goal == null) {
            return false;
        }
        if (this.inFlight) {
            return false;
        }
        if (this.async == null) {
            this.async = new AsyncPathSearch("AutoBridge-NextSegment");
        }
        if (this.async.getState() == AsyncPathSearch.State.RUNNING) {
            return false;
        }
        if (!this.async.submit(search, SLICE_NANOS)) {
            return false;
        }
        this.inFlight = true;
        this.runStartMillis = System.currentTimeMillis();
        this.runningGoal = goal;
        this.runningStart = start;
        this.ready = null;
        this.lastFailure = "";
        this.submitCount++;
        return true;
    }

    // ---------------------------------------------------------------- 取用 / 丢弃

    /** 是否有已经算好、可用的下一段。 */
    public Segment ready() {
        return this.ready;
    }

    /**
     * 退避一段时间（毫秒）内不再让 {@link #canStart} 通过：宿主捕获不到缓存视图/覆盖不到目标时调用，
     * 避免每 tick 重复捕获。
     */
    public void defer(long millis) {
        long until = System.currentTimeMillis() + Math.max(0L, millis);
        if (until > this.backoffUntilMillis) {
            this.backoffUntilMillis = until;
        }
    }

    /** 取走并清空缓存段（宿主成功拼接后调用）。 */
    public Segment consume() {
        Segment seg = this.ready;
        this.ready = null;
        return seg;
    }

    /** 丢弃缓存段（起点不吻合、目标变了等）。 */
    public void discard(String reason) {
        if (this.ready != null) {
            this.discardCount++;
            this.lastFailure = reason == null ? "" : reason;
        }
        this.ready = null;
    }

    /** 后台是否正在算。 */
    public boolean isInFlight() {
        return this.inFlight;
    }

    /** 是否有段可拼（算好了或正在算都算“忙”）。 */
    public boolean isBusy() {
        return this.inFlight || this.ready != null;
    }

    /**
     * 复位：取消在飞的搜索、丢掉缓存段、清掉目标稳定性。
     * 只做取消标记，不阻塞主线程。
     */
    public void reset() {
        if (this.async != null && this.async.isRunning()) {
            this.async.cancel();
        }
        this.inFlight = false;
        this.runStartMillis = 0L;
        this.runningGoal = null;
        this.runningStart = null;
        this.ready = null;
        this.lastGoal = null;
        this.goalStableTicks = 0;
        this.backoffUntilMillis = 0L;
    }

    /** 切换世界/离线清理（同 {@link #reset()}，保留统计）。 */
    public void onWorldSwitch() {
        reset();
    }

    /**
     * 关闭：取消并 join 后台线程。会阻塞最多数秒，<b>不要在客户端主线程调用</b>。
     */
    @Override
    public void close() {
        reset();
        if (this.async != null) {
            this.async.close();
            this.async = null;
        }
    }

    /** 诊断字符串（用于 {@code [PathPreplan]} 日志）。 */
    public String describe() {
        return "preplan{inFlight=" + this.inFlight
                + ", ready=" + (this.ready == null ? "-" : this.ready.positions.size() + "节点")
                + ", goalStable=" + this.goalStableTicks
                + ", submit=" + this.submitCount
                + ", ok=" + this.successCount
                + ", discard=" + this.discardCount
                + (this.lastFailure.isEmpty() ? "" : ", lastFailure='" + this.lastFailure + "'")
                + "}";
    }
}
