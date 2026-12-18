package com.autobridge.path.process;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalComposite;
import com.autobridge.path.model.GoalXZ;
import com.autobridge.path.model.GoalYLevel;
/**
 * 区域探索进程（Gap 4 / Gap 1 基础设施）：围绕一个探索中心，按 <b>曼哈顿（螺旋）距离</b> 由内向外寻找
 * 最近的未探索区块，并生成 {@link GoalComposite}（由若干 {@link GoalXZ} 组成）作为本 tick 的寻路目标。
 *
 * <p>设计参考 Baritone 的 {@code ExploreProcess}，但去掉了磁盘/线程/服务端依赖：
 * <ul>
 *   <li>“某区块是否已探索”由注入的 {@link ChunkExplorationView} 回答（{@code world} 包后续实现即可）；
 *       未知状态按“未探索”处理，除非打开 {@link #setSkipUnknownChunks(boolean)}；</li>
 *   <li>不做异步加载，没有 {@code UNKNOWN} 等待分支；</li>
 *   <li>不写磁盘、不启动线程、不访问 Minecraft 世界对象（只用 {@link BlockPos} 表示坐标）。</li>
 * </ul>
 *
 * <h2>算法</h2>
 * <ol>
 *   <li>探索中心是方块坐标 {@code (centerX, 0, centerZ)}，对应中心区块 {@code (centerX >> 4, centerZ >> 4)}；</li>
 *   <li>从“已完成的最大曼哈顿区块距离”{@link #getCompletedChunkDistance()} 开始，逐圈扫描
 *       {@code dist = 0, 1, 2, ...}：每圈遍历满足 {@code |dx| + |dz| == dist} 的全部区块
 *       （{@code dx} 从 {@code -dist} 到 {@code dist}，{@code dz = ±(dist - |dx|)}，
 *       与 Baritone 的螺旋顺序一致）；</li>
 *   <li>跳过已探索区块、跳过本会话里已判定“寻路失败”的区块（以及可选地跳过“未知”区块）；</li>
 *   <li>凑够 {@link #getBatchSize()}（默认 {@value #DEFAULT_BATCH_SIZE}）个目标后停止扫描；整圈没有候选时
 *       推进 {@code completedChunkDistance}，让下一 tick 从外一圈继续（避免每次都重新扫内圈）；</li>
 *   <li>每个目标区块取区块中心 {@code ((chunkX << 4) + 8, 0, (chunkZ << 4) + 8)} 生成
 *       {@link GoalXZ}；若设置了 {@link #setMaintainY(Integer)}，则用内部包装目标
 *       （{@code GoalXZ} + {@link GoalYLevel} 高度代价）尽量保持该 Y 高度；</li>
 *   <li>用 {@link GoalComposite} 合并本批目标（任意一个柱到达即算成功，启发式取最小，
 *       因此实际会走向最近的那个未探索区块）。目标集合与上一 tick 相同就复用缓存；
 *       不同则说明“有区块刚被探索完/失败被剔除”，此时才换目标（接入方据此触发重算）。</li>
 * </ol>
 *
 * <h2>终止与失败</h2>
 * <ul>
 *   <li>在 {@link #getMaxChunkDistance()}（默认 {@value #DEFAULT_MAX_CHUNK_DISTANCE} 圈）内找不到任何未探索
 *       区块 → 标记 {@link #isDone()}、清空目标、返回 {@code null}（管理器会把它移出活跃集）；</li>
 *   <li>{@code calcFailed}（本进程正在控制时寻路计算失败）→ 把当前批次的区块记入“失败集”，
 *       换下一批；累计失败次数达到 {@link #getMaxFailures()}（默认 {@value #DEFAULT_MAX_FAILURES}）时结束探索
 *       （对齐 Baritone 的“失败即停”，但允许若干次重试）；</li>
 *   <li>被抢占/外部停止 → {@link #onLostControl()} 复位（清空中心与缓存，恢复为未开始状态）。</li>
 * </ul>
 *
 * <h2>接入 PathController</h2>
 * <pre>{@code
 * // world 包实现对象可直接用方法引用适配（本接口是函数式接口）
 * ChunkExplorationView view = worldChunkView::isChunkExplored; // world 包的 ChunkExplorationView
 * ExploreProcess explore = new ExploreProcess(view);
 * explore.setMaintainY(player.getBlockY());   // 可选：尽量保持当前高度
 * explore.setBatchSize(16);
 * processManager.register(explore);
 *
 * // 启动：以玩家所在位置为中心
 * explore.explore(player.getBlockX(), player.getBlockZ());
 * // 每 tick：processManager.tick(ctx) 得到 PathingCommand，返回的 Goal 一定是 GoalComposite（或 null）
 * // 进度/状态：explore.getProgress()、explore.isActive()、explore.isDone()
 * // 用户停止：processManager.requestStop()（或 explore.cancel()）
 * }</pre>
 *
 * <p>线程约定：只在主线程使用；{@link ChunkExplorationView} 只被同步调用。
 */
public final class ExploreProcess implements PathProcess {

    /** 默认批量：一次寻路同时瞄准多少个未探索区块。 */
    public static final int DEFAULT_BATCH_SIZE = 10;

    /** 默认最大扫描半径（区块数，曼哈顿距离）。 */
    public static final int DEFAULT_MAX_CHUNK_DISTANCE = 512;

    /** 默认允许的寻路失败次数（单次探索会话内），超过后结束探索。 */
    public static final int DEFAULT_MAX_FAILURES = 3;

    private final ChunkExplorationView view;

    /** 探索中心（方块坐标，y 恒为 0）；{@code null} 表示未开始/已停止。 */
    private BlockPos origin;

    /** 已确认“整圈都已做过判断”的最大曼哈顿区块距离；下一 tick 从这里继续向外扫。 */
    private int completedChunkDistance;

    private int batchSize = DEFAULT_BATCH_SIZE;

    private int maxChunkDistance = DEFAULT_MAX_CHUNK_DISTANCE;

    private int maxFailures = DEFAULT_MAX_FAILURES;

    /** 需要保持的 Y 高度；{@code null} 表示纯 {@link GoalXZ}（不关心高度）。 */
    private Integer maintainY;

    /** 是否跳过“数据未知（未加载）”的区块；默认 {@code false}（未知按未探索处理）。 */
    private boolean skipUnknownChunks;

    /** 是否已经结束（全部探索完 / 失败次数用尽）。 */
    private boolean done;

    /** 本次会话已发生的寻路失败次数。 */
    private int failureCount;

    /** 本会话中已判定“寻路失败”的区块（打包的区块坐标）。 */
    private final Set<Long> failedChunks = new HashSet<>();

    /** 缓存的当前目标（{@link GoalComposite}）；没有时为 {@code null}。 */
    private Goal currentGoal;

    /** 缓存的本批目标区块中心（不可变列表）。 */
    private List<BlockPos> currentTargets = List.of();

    /**
     * @param view 区块探索状态视图（不能为 {@code null}）
     */
    public ExploreProcess(ChunkExplorationView view) {
        this.view = Objects.requireNonNull(view, "view");
    }

    // ---------------------------------------------------------------- 外部入口

    /**
     * 以给定方块坐标为中心开始探索（会重置进度、失败集与缓存）。
     */
    public void explore(int centerX, int centerZ) {
        this.origin = new BlockPos(centerX, 0, centerZ);
        this.completedChunkDistance = 0;
        this.done = false;
        this.failureCount = 0;
        this.failedChunks.clear();
        this.currentGoal = null;
        this.currentTargets = List.of();
    }

    /**
     * {@link #explore(int, int)} 的 {@link BlockPos} 便捷重载（只取 X/Z）。
     */
    public void explore(BlockPos center) {
        Objects.requireNonNull(center, "center");
        explore(center.getX(), center.getZ());
    }

    /**
     * 取消/停止探索：回到“未开始”状态（中心清空、进度清零、缓存清空）。
     */
    public void cancel() {
        this.origin = null;
        this.completedChunkDistance = 0;
        this.done = false;
        this.failureCount = 0;
        this.failedChunks.clear();
        this.currentGoal = null;
        this.currentTargets = List.of();
    }

    /**
     * 重置进度但保留探索中心/配置：相当于重新开始一次探索。
     */
    public void reset() {
        if (this.origin == null) {
            return;
        }
        explore(this.origin.getX(), this.origin.getZ());
    }

    // ---------------------------------------------------------------- 配置

    /**
     * 设置一次寻路瞄准的未探索区块数量（最少 1，默认 {@value #DEFAULT_BATCH_SIZE}）。
     * 实际数量可能略多于该值（同一圈凑到足够数量后即停止扫描）。
     */
    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(1, batchSize);
    }

    /** 批量大小。 */
    public int getBatchSize() {
        return this.batchSize;
    }

    /**
     * 设置最大扫描半径（区块数，曼哈顿距离，最少 1，默认 {@value #DEFAULT_MAX_CHUNK_DISTANCE}）。
     * 半径内全部已探索时探索结束。
     */
    public void setMaxChunkDistance(int maxChunkDistance) {
        this.maxChunkDistance = Math.max(1, maxChunkDistance);
    }

    /** 最大扫描半径（区块数）。 */
    public int getMaxChunkDistance() {
        return this.maxChunkDistance;
    }

    /**
     * 寻路计算失败时，把当前批次记为不可达并换下一批；累计失败达到该次数则结束探索。
     * 默认 {@value #DEFAULT_MAX_FAILURES}（每次 {@link #explore} 重新计数）。
     */
    public void setMaxFailures(int maxFailures) {
        this.maxFailures = Math.max(1, maxFailures);
    }

    /** 允许的寻路失败次数。 */
    public int getMaxFailures() {
        return this.maxFailures;
    }

    /**
     * 设置“尽量保持的 Y 高度”。{@code null} 表示只用 {@link GoalXZ}（不关心高度）。
     * 注意：保持在某个 Y 只是<b>代价偏好</b>，到达判定仍然只看 X/Z（与 Baritone 的
     * {@code exploreMaintainY} 语义一致）。
     */
    public void setMaintainY(Integer maintainY) {
        this.maintainY = maintainY;
        this.currentGoal = null; // 目标构造变化：下一 tick 重算
    }

    /** 需要保持的 Y 高度；{@code null} 表示不限制。 */
    public Integer getMaintainY() {
        return this.maintainY;
    }

    /**
     * 是否跳过“数据未知”的区块（{@link ChunkExplorationView#isChunkKnown(int, int)} 返回 {@code false}）。
     * 默认 {@code false}：未知按未探索处理（会向它寻路）。
     */
    public void setSkipUnknownChunks(boolean skipUnknownChunks) {
        this.skipUnknownChunks = skipUnknownChunks;
        this.currentGoal = null;
    }

    /** 是否跳过未知区块。 */
    public boolean isSkipUnknownChunks() {
        return this.skipUnknownChunks;
    }

    // ---------------------------------------------------------------- 查询

    /** 探索中心（方块坐标，y 为 0）；未开始时为 {@code null}。 */
    public BlockPos getOrigin() {
        return this.origin;
    }

    /** 已确认整圈都探索完的最大曼哈顿区块距离（进度指标）。 */
    public int getCompletedChunkDistance() {
        return this.completedChunkDistance;
    }

    /** 缓存的当前目标（{@link GoalComposite}）；没有时为 {@code null}。 */
    public Goal getCurrentGoal() {
        return this.currentGoal;
    }

    /** 缓存的本批目标区块中心（不可变列表，按扫描顺序）。 */
    public List<BlockPos> getCurrentTargets() {
        return this.currentTargets;
    }

    /** 本次会话累计的寻路失败次数。 */
    public int getFailureCount() {
        return this.failureCount;
    }

    /**
     * 是否已结束（半径内全部探索完，或失败次数用尽）。结束后 {@link #isActive()} 为 {@code false}。
     */
    public boolean isDone() {
        return this.done;
    }

    /**
     * 进度快照（不可变）。
     */
    public Progress getProgress() {
        return new Progress(this.origin, this.completedChunkDistance, this.done,
                this.failureCount, this.currentTargets.size());
    }

    // ---------------------------------------------------------------- PathProcess

    @Override
    public boolean isActive() {
        return this.origin != null && !this.done;
    }

    @Override
    public String displayName() {
        if (this.origin == null) {
            return "探索（未激活）";
        }
        String center = "(" + this.origin.getX() + ", " + this.origin.getZ() + ")";
        if (this.done) {
            return "探索完成 " + center + "（已扫半径 " + this.completedChunkDistance + " 区块）";
        }
        return "探索 " + center + "（已扫半径 " + this.completedChunkDistance
                + " 区块，待探索 " + this.currentTargets.size() + "，失败 " + this.failureCount + "）";
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (this.origin == null || this.done) {
            return null;
        }
        if (calcFailed) {
            this.onCalcFailed();
            if (this.done) {
                return new PathingCommand(null, PathingCommandType.CANCEL);
            }
        }

        List<BlockPos> targets = this.computeBatch();
        if (targets.isEmpty()) {
            // 扫描半径内已经没有未探索区块：探索完成
            this.finish();
            return new PathingCommand(null, PathingCommandType.CANCEL);
        }

        Goal goal = this.buildGoal(targets);
        if (this.currentGoal == null || !this.currentGoal.equals(goal)) {
            this.currentGoal = goal;
            this.currentTargets = List.copyOf(targets);
        }
        return new PathingCommand(this.currentGoal, PathingCommandType.FORCE_REVALIDATE_GOAL_AND_PATH);
    }

    @Override
    public void onLostControl() {
        // 被抢占/外部停止：复位到“未开始”状态（保留配置）
        this.origin = null;
        this.completedChunkDistance = 0;
        this.done = false;
        this.failureCount = 0;
        this.failedChunks.clear();
        this.currentGoal = null;
        this.currentTargets = List.of();
    }

    // ---------------------------------------------------------------- 内部实现

    /**
     * 寻路计算失败：把当前批次记为不可达，必要时结束探索。
     */
    private void onCalcFailed() {
        this.failureCount++;
        for (BlockPos center : this.currentTargets) {
            this.failedChunks.add(chunkKey(center.getX() >> 4, center.getZ() >> 4));
        }
        this.currentGoal = null;
        this.currentTargets = List.of();
        if (this.failureCount >= this.maxFailures) {
            this.finish();
        }
    }

    /**
     * 结束探索（保留中心以便回显）。
     */
    private void finish() {
        this.done = true;
        this.currentGoal = null;
        this.currentTargets = List.of();
    }

    /**
     * 按曼哈顿（螺旋）距离扫描最近的未探索区块，返回本批目标区块中心（可能为空：半径内全部已探索）。
     * 扫描过程中若整圈没有候选，会推进 {@link #completedChunkDistance}，避免下次重复扫内圈。
     */
    private List<BlockPos> computeBatch() {
        int centerChunkX = this.origin.getX() >> 4;
        int centerChunkZ = this.origin.getZ() >> 4;
        List<BlockPos> centers = new ArrayList<>(this.batchSize);

        for (int dist = this.completedChunkDistance; dist <= this.maxChunkDistance; dist++) {
            int before = centers.size();
            for (int dx = -dist; dx <= dist; dx++) {
                int zAbs = dist - Math.abs(dx);
                for (int mult = 0; mult < 2; mult++) {
                    if (mult == 1 && zAbs == 0) {
                        continue; // dz == 0 时两种符号重合，避免重复
                    }
                    int dz = mult == 0 ? -zAbs : zAbs;
                    int chunkX = centerChunkX + dx;
                    int chunkZ = centerChunkZ + dz;
                    if (!this.isCandidate(chunkX, chunkZ)) {
                        continue;
                    }
                    centers.add(new BlockPos((chunkX << 4) + 8, 0, (chunkZ << 4) + 8));
                    if (centers.size() >= this.batchSize) {
                        // 凑够批量：completedChunkDistance 保持不变，下一 tick 从同一圈继续
                        return centers;
                    }
                }
            }
            if (centers.size() == before) {
                // 整圈没有任何候选（都探索完/失败/跳过）：下一 tick 直接尝试外一圈
                this.completedChunkDistance = dist + 1;
            }
        }
        return centers;
    }

    /**
     * 该区块是否值得作为探索目标。
     */
    private boolean isCandidate(int chunkX, int chunkZ) {
        if (this.failedChunks.contains(chunkKey(chunkX, chunkZ))) {
            return false;
        }
        if (this.view.isChunkExplored(chunkX, chunkZ)) {
            return false;
        }
        return !(this.skipUnknownChunks && !this.view.isChunkKnown(chunkX, chunkZ));
    }

    /**
     * 用缓存的本批目标构造 {@link GoalComposite} of {@link GoalXZ}（可选保持 Y）。
     */
    private Goal buildGoal(List<BlockPos> targets) {
        Goal[] goals = new Goal[targets.size()];
        for (int i = 0; i < goals.length; i++) {
            BlockPos center = targets.get(i);
            GoalXZ xz = new GoalXZ(center.getX(), center.getZ());
            goals[i] = this.maintainY == null ? xz : new MaintainYGoalXZ(xz, this.maintainY);
        }
        return new GoalComposite(goals);
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX & 0xFFFFFFFFL) << 32 | ((long) chunkZ & 0xFFFFFFFFL);
    }

    // ---------------------------------------------------------------- 内部类型

    /**
     * {@code GoalXZ} + “尽量保持 Y 高度”的包装目标（对应 Baritone 里匿名子类化的
     * {@code new GoalXZ(x, z) { heuristic = super.heuristic + GoalYLevel.calculate(maintainY, y) }}；
     * 本项目的 {@link GoalXZ} 是 {@code final}，故用组合包装）。
     *
     * <p>到达判定只看 X/Z（{@code delegate.isInGoal}）；高度只是代价偏好，不会让目标变得不可达。
     */
    private static final class MaintainYGoalXZ implements Goal {

        private final GoalXZ delegate;
        private final int maintainY;

        MaintainYGoalXZ(GoalXZ delegate, int maintainY) {
            this.delegate = delegate;
            this.maintainY = maintainY;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return this.delegate.isInGoal(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            double h = this.delegate.heuristic(x, y, z) + GoalYLevel.calculate(this.maintainY, y);
            if (!Double.isFinite(h) || h < 0.0) {
                return 0.0;
            }
            return h;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MaintainYGoalXZ other)) {
                return false;
            }
            return this.maintainY == other.maintainY && this.delegate.equals(other.delegate);
        }

        @Override
        public int hashCode() {
            return this.delegate.hashCode() * 31 + this.maintainY;
        }

        @Override
        public String toString() {
            return "GoalXZ@" + this.maintainY + "{" + this.delegate + "}";
        }
    }

    /**
     * 探索进度快照（不可变）。
     */
    public static final class Progress {

        private final BlockPos origin;
        private final int completedChunkDistance;
        private final boolean done;
        private final int failureCount;
        private final int pendingTargets;

        Progress(BlockPos origin, int completedChunkDistance, boolean done, int failureCount, int pendingTargets) {
            this.origin = origin;
            this.completedChunkDistance = completedChunkDistance;
            this.done = done;
            this.failureCount = failureCount;
            this.pendingTargets = pendingTargets;
        }

        /** 探索中心（{@code null} 表示未开始）。 */
        public BlockPos getOrigin() {
            return this.origin;
        }

        /** 已确认整圈探索完的最大曼哈顿区块距离。 */
        public int getCompletedChunkDistance() {
            return this.completedChunkDistance;
        }

        /** 是否已结束。 */
        public boolean isDone() {
            return this.done;
        }

        /** 已发生的寻路失败次数。 */
        public int getFailureCount() {
            return this.failureCount;
        }

        /** 当前批次待探索的目标区块数量。 */
        public int getPendingTargets() {
            return this.pendingTargets;
        }

        @Override
        public String toString() {
            return "ExploreProgress{origin=" + this.origin
                    + ", completedChunkDistance=" + this.completedChunkDistance
                    + ", done=" + this.done
                    + ", failureCount=" + this.failureCount
                    + ", pendingTargets=" + this.pendingTargets + "}";
        }
    }
}
