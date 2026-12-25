package com.autobridge.path.search;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import net.minecraft.util.math.BlockPos;

/**
 * 把 {@link PathSearch} 放到一条专用后台线程上推进的封装：提交（submit）→ 后台按时间片循环
 * {@code search.step(deadline)} → 主线程轮询状态/结果，或直接取消并干净关闭。
 *
 * <h2>为什么这么做（对照 Baritone 的异步寻路）</h2>
 * <p>Baritone 的寻路是“主线程不阻塞”的经典实现：
 * {@code PathingBehavior} 把 {@code AbstractNodeCostSearch.calculate(primaryTimeout, failureTimeout)}
 * 丢到自己的 {@code ExecutorService}（默认单线程的工作线程）上跑，主线程每个 tick 只读
 * {@code isFinished()} / {@code bestPathSoFar()} 之类的状态，必要时调用 {@code cancel()}
 * 把 {@code cancelRequested} 标记置位让工作线程自己收尾（{@code calculate} 返回
 * {@code CANCELLATION}）。工作线程通过 {@code BlockStateInterface}（持有一份
 * {@code ClientChunkCache} 的线程安全副本）+ {@code CalculationContext} +
 * {@code PrecomputedData} 掩码表，做到<b>完全不在主线程碰世界也能查方块</b>，
 * 并且带 {@code primaryTimeout} / {@code failureTimeout} 两个超时保证结果一定会回来。
 *
 * <p>本类的骨架完全对应这套思路，但世界访问换成 {@link com.autobridge.path.view.PathSnapshotWorldView}：
 * <ul>
 *   <li><b>提交</b>：{@link #submit(PathSearch, long)} 把“已经用快照视图构造好的”{@code PathSearch}
 *       放进单槽任务队列并唤醒工作线程；同一时刻只允许一个搜索在跑（返回 {@code false} 表示忙）；</li>
 *   <li><b>推进</b>：工作线程循环调用 {@code search.step(now + sliceNanos)}，每片的时间预算默认
 *       2 ms（类似 Baritone 的 {@code primaryTimeout} 分片思想，只是粒度更细、主线程完全不受影响）；</li>
 *   <li><b>取消</b>：{@link #cancel()} 只是把 volatile/原子的取消标记置位，工作线程在下一次循环
 *       开头看到它就把状态置为 {@link State#CANCELLED} 收尾。因为一片最多 2 ms，
 *       取消延迟有界（不需要 {@code Thread.stop} 之类的危险手段）；</li>
 *   <li><b>状态/进度</b>：{@link #getState()}、{@link #isRunning()}、{@link #getProgress()}、
 *       {@link #getCompletion()} 都是无锁 volatile 读；{@link #waitForCompletion(long)} 只在
 *       非主线程的测试/工具场景使用；</li>
 *   <li><b>关闭</b>：{@link #close()} 置位关闭标记 + 取消 + {@code interrupt} + {@code join}，
 *       工作线程是 daemon，即使忘记关闭也不会阻止进程退出。</li>
 * </ul>
 *
 * <h2>线程契约（非常重要）</h2>
 * <ul>
 *   <li><b>任何线程</b>都可以调用 {@code submit/cancel/getState/getCompletion/getProgress/close}；</li>
 *   <li><b>工作线程只允许调用 {@link PathSearch} 与 {@link com.autobridge.path.model.PathWorldView}（即快照视图）的方法</b>：
 *       {@link PathSearch} 的每一步只读 {@code PathWorldView}，而 {@link com.autobridge.path.view.PathSnapshotWorldView}
 *       的查询只读自己内部的不可变数组，不访问 {@code ClientWorld}/{@code ChunkSection}/玩家。
 *       因此工作线程上<b>不会</b>有任何 Minecraft 客户端状态访问；</li>
 *   <li><b>提交前</b>必须在主线程完成两件事：捕获快照（{@link com.autobridge.path.view.PathSnapshotWorldView#capture}）
 *       和构造 / 传入 {@code Goal}。{@code PathSearch} 的构造本身只是纯计算，放在主线程或工作线程都安全，
 *       但通常就在捕获快照之后顺手构造；</li>
 *   <li><b>回调 {@link #setCompletionListener} 在工作线程上执行</b>：只应做标记、写 volatile 字段、
 *       或把结果投递到主线程队列（例如 {@code MinecraftClient.getInstance().execute(...)}），
 *       <b>禁止</b>在回调里直接访问世界/实体/渲染状态；</li>
 *   <li>{@link #getCompletion()} 返回的对象与其中的 {@code PathSearch.Result}（含不可变坐标列表）
 *       是不可变的；结果通过 volatile 字段发布，主线程读到即保证可见（happens-before）；</li>
 *   <li>{@link PathSearch} 实例是一次性的：搜索进入终态后不要再复用（下次搜索请新建）。</li>
 * </ul>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * // ---- 主线程 ----
 * PathSnapshotWorldView snapshot = PathSnapshotWorldView.capture(
 *         client.world, client.player, px, py, pz, 3, true);
 * PathSearch search = new PathSearch(snapshot, start, new GoalXZ(tx, tz),
 *         PurePathSearch.Options.defaults(), null, (BlockPos) null, false, 500L, 2000L);
 * asyncSearch.submit(search, 2_000_000L); // 2ms 一片，立刻返回
 *
 * // ---- 主线程每 tick 轮询（不要阻塞）----
 * AsyncPathSearch.Completion done = asyncSearch.getCompletion();
 * if (done != null) {
 *     if (done.isSuccess()) { usePath(done.result.positions); }
 *     else if (done.state == AsyncPathSearch.State.CANCELLED) { ... }
 * }
 *
 * // ---- 想换目标 / 玩家走远了 ----
 * asyncSearch.cancel();       // 后台线程最多一片（约 2ms）后进入 CANCELLED
 * // ... 等 getState() != RUNNING 之后再 submit 新的搜索
 *
 * // ---- 模组关闭 / 断线 ----
 * asyncSearch.close();
 * }</pre>
 */
public final class AsyncPathSearch implements AutoCloseable {

    /** 搜索线程的生命周期状态。 */
    public enum State {
        /** 尚未提交过任何搜索（或已关闭）。 */
        IDLE,
        /** 搜索正在后台线程推进。 */
        RUNNING,
        /** 搜索自行结束（{@link PathSearch.Status} 变为 SUCCESS 或 FAILED），结果见 {@link Completion#result}。 */
        COMPLETED,
        /** 被 {@link #cancel()} 或 {@link #close()} 取消。 */
        CANCELLED,
        /** 后台线程抛出异常（寻路代码 bug）。异常见 {@link Completion#failure}。 */
        FAILED
    }

    /** 进度快照（不可变，工作线程每片发布一次）。 */
    public static final class Progress {

        /** 已展开节点数（来自 {@link PathSearch#getNodesExpanded()}，只有工作线程写，主线程读副本）。 */
        public final int nodesExpanded;
        /** 距本次提交已过去的纳秒数。 */
        public final long elapsedNanos;
        /** 已经推进过的片数。 */
        public final long slices;
        /** 最近一片结束时 {@link PathSearch} 的状态。 */
        public final PathSearch.Status status;

        public Progress(int nodesExpanded, long elapsedNanos, long slices, PathSearch.Status status) {
            this.nodesExpanded = nodesExpanded;
            this.elapsedNanos = elapsedNanos;
            this.slices = slices;
            this.status = status == null ? PathSearch.Status.RUNNING : status;
        }

        @Override
        public String toString() {
            return "Progress{nodes=" + this.nodesExpanded
                    + ", slices=" + this.slices
                    + ", elapsedMs=" + (this.elapsedNanos / 1_000_000.0D)
                    + ", status=" + this.status + "}";
        }
    }

    /** 一次搜索的最终结果（不可变）。 */
    public static final class Completion {

        /** 结束状态。 */
        public final State state;
        /**
         * 搜索产出的结果；仅当 {@link #state} 为 {@link State#COMPLETED} 时保证非空，
         * 取消/异常时可能为 {@code null} 也可能非空（取消恰好发生在搜索刚完成之后）。
         */
        public final PathSearch.Result result;
        /** 工作线程最后见到的 {@link PathSearch.Status}。 */
        public final PathSearch.Status lastStatus;
        /** 已展开节点数。 */
        public final int nodesExpanded;
        /** 推进过的片数。 */
        public final long slices;
        /** 从提交到结束的总耗时（纳秒）。 */
        public final long elapsedNanos;
        /** 异常信息摘要（仅 {@link State#FAILED} 时非空）。 */
        public final String error;
        /** 原始异常（仅 {@link State#FAILED} 时非空）。 */
        public final Throwable failure;

        public Completion(State state, PathSearch.Result result, PathSearch.Status lastStatus,
                          int nodesExpanded, long slices, long elapsedNanos,
                          String error, Throwable failure) {
            this.state = state;
            this.result = result;
            this.lastStatus = lastStatus == null ? PathSearch.Status.RUNNING : lastStatus;
            this.nodesExpanded = nodesExpanded;
            this.slices = slices;
            this.elapsedNanos = elapsedNanos;
            this.error = error == null ? "" : error;
            this.failure = failure;
        }

        /** 是否拿到了可用路径（含 {@code partial} 的部分路径）。 */
        public boolean isSuccess() {
            return this.result != null && this.result.success;
        }

        /** 是否为部分路径（开放集耗尽/节点上限/超时导致的提前收尾）。 */
        public boolean isPartial() {
            return this.result != null && this.result.partial;
        }

        public boolean isCancelled() {
            return this.state == State.CANCELLED;
        }

        public boolean isFailed() {
            return this.state == State.FAILED || this.lastStatus == PathSearch.Status.FAILED;
        }

        /** 路径方块坐标（没有结果时返回空列表）。 */
        public List<BlockPos> getPositions() {
            return this.result == null ? List.of() : this.result.positions;
        }

        @Override
        public String toString() {
            return "Completion{state=" + this.state
                    + ", lastStatus=" + this.lastStatus
                    + ", nodesExpanded=" + this.nodesExpanded
                    + ", slices=" + this.slices
                    + ", elapsedMs=" + (this.elapsedNanos / 1_000_000.0D)
                    + ", result=" + this.result
                    + (this.error.isEmpty() ? "" : ", error='" + this.error + "'")
                    + "}";
        }
    }

    // ------------------------------------------------------------------
    // 常量
    // ------------------------------------------------------------------

    /** 默认时间片：2 ms（和主线程 tick 预算同一量级，但完全跑在后台线程上）。 */
    public static final long DEFAULT_SLICE_NANOS = 2_000_000L;

    /** 时间片下限 0.25 ms：避免调用方传 0 导致 {@code step} 立刻返回、空转烧 CPU。 */
    public static final long MIN_SLICE_NANOS = 250_000L;

    /** 时间片上限 50 ms：避免一片内工作时间太长导致取消延迟变差。 */
    public static final long MAX_SLICE_NANOS = 50_000_000L;

    /** {@link #close()} 等待工作线程结束的上限（毫秒）。 */
    private static final long CLOSE_JOIN_MILLIS = 3_000L;

    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();

    // ------------------------------------------------------------------
    // 线程与共享状态
    // ------------------------------------------------------------------

    /** 监视器：{@code state} / {@code completion} 的写入、任务交接、{@link #waitForCompletion} 都在这把锁上。 */
    private final Object lock = new Object();

    private final Thread worker;

    /** 取消标记（volatile 读，热循环里每片读一次）。 */
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    /** 当前状态（volatile 读，写入都在 {@link #lock} 内完成）。 */
    private volatile State state = State.IDLE;

    /** 最近一次完成对象（未完成时为 {@code null}）。 */
    private volatile Completion completion;

    /** 最近一次进度快照。 */
    private volatile Progress progress = new Progress(0, 0L, 0L, PathSearch.Status.RUNNING);

    /** 完成回调（在工作线程上执行，见类文档的线程契约）；可为 {@code null}。 */
    private volatile Consumer<Completion> completionListener;

    // 以下字段只在 lock 保护下读写
    private boolean shutdown;
    private boolean hasPending;
    private PathSearch pendingSearch;
    private long pendingSliceNanos = DEFAULT_SLICE_NANOS;

    // ------------------------------------------------------------------
    // 构造 / 关闭
    // ------------------------------------------------------------------

    /** 用默认线程名（{@code AutoBridge-AsyncPathSearch-<n>}）创建工作线程。 */
    public AsyncPathSearch() {
        this(null);
    }

    /**
     * 创建工作线程并立即启动（daemon 线程，优先级比普通线程低一档，尽量不抢渲染线程的时间）。
     *
     * @param threadName 线程名；{@code null} 时自动生成
     */
    public AsyncPathSearch(String threadName) {
        String name = (threadName == null || threadName.isBlank())
                ? "AutoBridge-AsyncPathSearch-" + THREAD_SEQUENCE.incrementAndGet()
                : threadName;
        // 注意：所有字段都已在声明处初始化完毕，这里才创建并启动线程，避免 this 逃逸时看到半初始化状态。
        this.worker = new Thread(this::runWorker, name);
        this.worker.setDaemon(true);
        try {
            this.worker.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        } catch (SecurityException ignored) {
            // 无权限调整优先级：用默认优先级也能正常工作
        }
        this.worker.start();
    }

    /** 工作线程名。 */
    public String getThreadName() {
        return this.worker.getName();
    }

    /** 工作线程是否仍存活（{@link #close()} 之后为 {@code false}）。 */
    public boolean isWorkerAlive() {
        return this.worker.isAlive();
    }

    /**
     * 关闭：置关闭标记 + 取消正在跑的搜索 + 唤醒/打断工作线程 + 等它退出。
     * 幂等，可重复调用；关闭后 {@link #submit} 一律返回 {@code false}。
     */
    @Override
    public void close() {
        synchronized (this.lock) {
            if (this.shutdown) {
                return;
            }
            this.shutdown = true;
            this.cancelRequested.set(true);
            this.lock.notifyAll();
        }
        this.worker.interrupt();
        try {
            this.worker.join(CLOSE_JOIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** {@link #close()} 的别名（习惯 {@code shutdown()} 命名的调用方）。 */
    public void shutdown() {
        close();
    }

    // ------------------------------------------------------------------
    // 提交 / 取消
    // ------------------------------------------------------------------

    /**
     * 用默认时间片（{@link #DEFAULT_SLICE_NANOS}）提交一次搜索。
     *
     * @see #submit(PathSearch, long)
     */
    public boolean submit(PathSearch search) {
        return submit(search, DEFAULT_SLICE_NANOS);
    }

    /**
     * 提交一次搜索：把已构造好的 {@code PathSearch} 交给后台线程推进，<b>立即返回，不阻塞调用方</b>。
     *
     * <p>同一时刻只允许一个搜索在跑：若已有搜索正在推进（{@link #getState()} 为
     * {@link State#RUNNING}）、已有一个排队未被取走，或已经 {@link #close()}，则返回 {@code false}
     * 且不改变任何状态。上一次搜索结束后可以再次提交（会清掉上一次的 {@link #getCompletion()}）。
     *
     * @param search      待推进的搜索（非空；建议用 {@link com.autobridge.path.view.PathSnapshotWorldView} 构造，
     *                    但任何 {@link com.autobridge.path.model.PathWorldView} 实现都可以——只是若用 {@code ClientPathWorldView}，
     *                    后台线程就会去读客户端世界，违反线程契约）
     * @param sliceNanos  每片的时间预算（纳秒），会被夹到 [{@link #MIN_SLICE_NANOS}, {@link #MAX_SLICE_NANOS}]
     * @return 是否成功提交
     */
    public boolean submit(PathSearch search, long sliceNanos) {
        if (search == null) {
            throw new NullPointerException("search");
        }
        final long slice = Math.max(MIN_SLICE_NANOS, Math.min(MAX_SLICE_NANOS, sliceNanos));
        synchronized (this.lock) {
            if (this.shutdown || this.hasPending || this.state == State.RUNNING) {
                return false;
            }
            this.pendingSearch = search;
            this.pendingSliceNanos = slice;
            this.hasPending = true;
            // 提交新任务时重置取消标记（上一次的标记已经不会再被读取，见 runWorker/execute 的时序）。
            this.cancelRequested.set(false);
            this.completion = null;
            this.progress = new Progress(0, 0L, 0L, PathSearch.Status.RUNNING);
            this.state = State.RUNNING;
            this.lock.notifyAll();
        }
        return true;
    }

    /**
     * 请求取消正在进行的搜索。
     *
     * <p>只是置位取消标记并唤醒等待者，<b>不阻塞</b>：后台线程在下一次循环开头（最多一片，
     * 默认约 2 ms）就会把状态置为 {@link State#CANCELLED} 并发布 {@link Completion}。
     * 调用方应轮询 {@link #getState()} 确认已经退出后再提交新的搜索。
     *
     * @return 当前有搜索在跑（或已排队）时返回 {@code true}
     */
    public boolean cancel() {
        boolean wasBusy;
        synchronized (this.lock) {
            wasBusy = this.hasPending || this.state == State.RUNNING;
        }
        this.cancelRequested.set(true);
        // 打断 wait：若工作线程正在 lock.wait()（没有任务），interrupt 会让它进入 catch 分支；
        // 我们在 catch 里判断 shutdown，避免误杀。这里只在有任务时才打断。
        if (wasBusy) {
            this.worker.interrupt();
        }
        synchronized (this.lock) {
            this.lock.notifyAll();
        }
        return wasBusy;
    }

    // ------------------------------------------------------------------
    // 查询（任意线程，全部无锁）
    // ------------------------------------------------------------------

    public State getState() {
        return this.state;
    }

    public boolean isRunning() {
        return this.state == State.RUNNING;
    }

    /** 最近一次完成对象；当前搜索还没结束时返回 {@code null}。 */
    public Completion getCompletion() {
        return this.completion;
    }

    /** 最近一次进度快照（永远不会返回 {@code null}）。 */
    public Progress getProgress() {
        return this.progress;
    }

    /** 设置完成回调；在<b>工作线程</b>上执行，线程契约见类文档。传 {@code null} 表示取消回调。 */
    public void setCompletionListener(Consumer<Completion> listener) {
        this.completionListener = listener;
    }

    /**
     * 阻塞等待搜索结束（或超时）。
     *
     * <p><b>不要在客户端主线程上调用</b>：会卡住整个渲染/网络线程。仅用于测试、工具线程或
     * 独立的集成脚本；游戏内请用 {@link #getCompletion()} / {@link #getState()} 轮询。
     *
     * @param timeoutMillis 最长等待毫秒数（{@code <= 0} 表示只看当前状态，不等待）
     * @return 结束对象；超时仍未结束返回 {@code null}
     */
    public Completion waitForCompletion(long timeoutMillis) {
        final long deadlineNanos = System.nanoTime() + Math.max(0L, timeoutMillis) * 1_000_000L;
        synchronized (this.lock) {
            while (this.completion == null && this.state != State.IDLE) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return null;
                }
                long millis = remainingNanos / 1_000_000L;
                int nanos = (int) (remainingNanos % 1_000_000L);
                try {
                    this.lock.wait(millis, nanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return this.completion;
                }
            }
            return this.completion;
        }
    }

    // ------------------------------------------------------------------
    // 工作线程
    // ------------------------------------------------------------------

    /** 工作线程主循环：等任务 → 执行 → 再等任务，直到被关闭。 */
    private void runWorker() {
        for (;;) {
            final PathSearch search;
            final long sliceNanos;
            synchronized (this.lock) {
                while (!this.hasPending && !this.shutdown) {
                    try {
                        this.lock.wait();
                    } catch (InterruptedException e) {
                        if (this.shutdown) {
                            return; // 关闭时被打断：直接退出
                        }
                        // 其它来源的中断（例如 cancel() 恰好打断了空闲等待）：忽略并继续等任务
                    }
                }
                if (this.shutdown && !this.hasPending) {
                    return;
                }
                search = this.pendingSearch;
                sliceNanos = this.pendingSliceNanos;
                this.pendingSearch = null;
                this.hasPending = false;
            }
            if (search != null) {
                execute(search, sliceNanos);
            }
        }
    }

    /**
     * 在后台线程上推进一个搜索直到结束、被取消或抛异常，然后发布结果。
     *
     * <p>线程契约：本方法运行在工作线程上，只调用 {@code PathSearch}/{@code PathWorldView}
     * 的快照接口，绝不访问客户端世界。
     */
    private void execute(PathSearch search, long sliceNanos) {
        final long startNanos = System.nanoTime();
        State endState = State.CANCELLED;
        PathSearch.Status lastStatus = PathSearch.Status.RUNNING;
        PathSearch.Result result = null;
        Throwable failure = null;
        int nodesExpanded = 0;
        long slices = 0L;

        try {
            for (;;) {
                // 取消检查放在每片开头：取消延迟 <= 一片的时间预算。
                if (this.cancelRequested.get() || Thread.currentThread().isInterrupted()) {
                    // 清掉中断标记，避免影响下一次任务。
                    Thread.interrupted();
                    endState = State.CANCELLED;
                    break;
                }
                final long deadline = System.nanoTime() + sliceNanos;
                lastStatus = search.step(deadline);
                slices++;
                nodesExpanded = search.getNodesExpanded();
                this.progress = new Progress(nodesExpanded, System.nanoTime() - startNanos, slices, lastStatus);
                if (lastStatus != PathSearch.Status.RUNNING) {
                    endState = State.COMPLETED;
                    break;
                }
            }
            result = safeResult(search);
        } catch (Throwable t) {
            // 寻路代码抛异常（不应发生）：不要弄死工作线程，把异常包装成结果交回调用方。
            endState = State.FAILED;
            failure = t;
            try {
                result = search.getResult();
            } catch (Throwable ignored) {
                result = null;
            }
        }

        final long elapsedNanos = System.nanoTime() - startNanos;
        final String error = failure == null
                ? ""
                : failure.getClass().getSimpleName() + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
        final Completion done = new Completion(endState, result, lastStatus, nodesExpanded, slices,
                elapsedNanos, error, failure);

        synchronized (this.lock) {
            this.state = endState;
            this.completion = done;
            this.progress = new Progress(nodesExpanded, elapsedNanos, slices, lastStatus);
            this.lock.notifyAll();
        }

        // 回调在工作线程上执行：必须自己保证不碰客户端状态（见类文档）。
        final Consumer<Completion> listener = this.completionListener;
        if (listener != null) {
            try {
                listener.accept(done);
            } catch (Throwable ignored) {
                // 回调抛异常不能影响工作线程
            }
        }
    }

    /** 读取 {@link PathSearch#getResult()}，防御性吞掉异常（仅工作线程调用，同线程读无竞争）。 */
    private static PathSearch.Result safeResult(PathSearch search) {
        try {
            return search.getResult();
        } catch (Throwable t) {
            return null;
        }
    }
}
