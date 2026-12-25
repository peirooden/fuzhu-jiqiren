package com.autobridge.path;

import com.autobridge.api.ScreenOpener;
import com.autobridge.api.Services;
import com.autobridge.build.BuildBlueprint;
import com.autobridge.build.BuildController;
import com.autobridge.build.BuildPathingConfig;
import com.autobridge.build.BuildProcess;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.food.AutoEat;
import com.autobridge.mining.MineArea;
import com.autobridge.mining.MineConfig;
import com.autobridge.mining.MineController;
import com.autobridge.mining.MineFilter;
import com.autobridge.mining.MineProcess;
import com.autobridge.supply.CraftingRecipeIndex;
import com.autobridge.supply.SupplyConfig;
import com.autobridge.supply.SupplyController;
import com.autobridge.supply.SupplyProcess;
import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.movement.ExecutionState;
import com.autobridge.path.movement.MoveGeometry;
import com.autobridge.path.movement.FailedMoves;
import com.autobridge.path.movement.Movement;
import com.autobridge.path.movement.SwimStalls;
import com.autobridge.path.movement.MovementHost;
import com.autobridge.path.movement.PathExecutor;
import com.autobridge.path.movement.SprintPlanner;
import com.autobridge.path.planning.NextSegmentPlanner;
import com.autobridge.path.process.CustomGoalProcess;
import com.autobridge.path.process.ExploreProcess;
import com.autobridge.path.process.FollowProcess;
import com.autobridge.path.process.GotoProcess;
import com.autobridge.path.process.PathingCommand;
import com.autobridge.path.process.PathingCommandType;
import com.autobridge.path.process.PathTickContext;
import com.autobridge.path.process.ProcessManager;
import com.autobridge.path.world.CachedPathWorldView;
import com.autobridge.path.world.WorldCacheService;
import com.autobridge.core.KeyBindings;
import com.autobridge.core.OwnScreen;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalSurfaceXZ;
import com.autobridge.path.model.GoalXZ;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.model.SurfaceNavigation;
import com.autobridge.path.search.AsyncPathSearch;
import com.autobridge.path.search.MiningSearchOptions;
import com.autobridge.path.search.PurePathSearch;
import com.autobridge.path.view.ClientPathWorldView;
import com.autobridge.path.search.PathSearch;
import com.autobridge.path.view.PathSnapshotWorldView;
import com.autobridge.util.Log;
/**
 * 寻路任务状态机：前往（准星/坐标）、跟随实体与区域探索。
 *
 * <p>本类只负责<b>任务 / 规划 / 搜索</b>：
 * <ul>
 *   <li>对外公共 API（{@code startGoto / startFollowEntity / startExplore / stop / setPaused /
 *       getCurrentPath / getPathIndex / ...}）；</li>
 *   <li>ProcessManager + Explore/Follow/Goto 进程协作（{@link PathTickContext}）；</li>
 *   <li>同步分片搜索 / 异步快照搜索 / 世界缓存视图 / {@link CalculationContext}；</li>
 *   <li>局部重算与“已走前缀”保留（{@code pendingPrefix}）、以及下一段预规划（{@link NextSegmentPlanner}：
 *       执行中可安全拼接时实时接上，走完时兜底拼接）。</li>
 * </ul>
 * <b>执行阶段</b>（走/跑酷/攀爬/游泳/下落/开门/挖掘/放置/立柱/垫脚、偏离与卡住判定、疾跑决策）
 * 已经迁到 {@code com.autobridge.path.movement} 包：{@link PathExecutor} 负责执行、
 * {@link ExecutionState} 存放全部执行期状态、{@code MovementLookahead}/{@code SprintPlanner}/
 * {@code FallOverride} 负责前瞻与疾跑。本类通过 {@link MovementHost} 把任务态喂给执行器。
 *
 * <p>移动通过 {@code InputArbiter} 输出世界空间方向，不写 {@code Input}，也不碰玩家朝向/相机。
 */
public final class PathController implements com.autobridge.api.PathingService {

    public static final PathController INSTANCE = new PathController();

    /** 局部重算次数上限（超过就放弃任务）。 */
    private static final int MAX_LOCAL_REPLANS = 6;

    /** 连续没有任何推进就再次触发局部重算的次数上限（避免“重算→立刻重算”的死循环）。 */
    private static final int MAX_REPLAN_STREAK = 2;

    /** 预规划拿不到缓存视图/覆盖不到目标时的退避（毫秒），避免每 tick 重复捕获。 */
    private static final long PREPLAN_CAPTURE_BACKOFF_MILLIS = 400L;

    /**
     * 外部安全兜底超时余量：搜索本身由 {@code PathingConfig.failureTimeoutMS} 终止，
     * 这里只比 failureTimeout 多留一段时间，防止搜索实现 bug 导致主线程/异步状态卡死。
     */
    private static final long SEARCH_TIMEOUT_MARGIN_NANOS = 1_500_000_000L;

    /** 挖掘任务外部兜底下限（2.5 秒；若 failureTimeout + margin 更大则取更大值）。 */
    private static final long MINING_SEARCH_TIMEOUT_NANOS = 2_500_000_000L;

    private enum TaskType {
        NONE, GOTO, FOLLOW, EXPLORE, MINE, SUPPLY, BUILD
    }

    private TaskType task = TaskType.NONE;

    private Goal goal;

    /** 当前 GOTO 任务是否启用“地表模式”（所有节点限制在地表、目标落在真实地表）。 */
    private boolean surfaceNavigation;

    private String taskLabel = "-";

    private String statusText = "";

    private PathSearch search;

    private List<BlockPos> path;

    /** 当前路径每个位置的累计估算代价（来自搜索结果的元数据；拼接/未知时为 {@code null}）。 */
    private double[] pathCosts;

    /** 当前路径每一步对应的 Movement 对象（长度 = path.size()-1；旧路径来源为空，执行器回退分类）。 */
    private List<Movement> pathMovements = List.of();

    /** 局部重算时保留的已完成路径前缀（用于界面/路径预览不闪断）。 */
    private List<BlockPos> pendingPrefix;

    /**
     * 局部重算清掉当前路径后，留作下一次搜索“偏好上一路径”的不可变快照
     * （移植 Soprano Favoring：只作为单次搜索输入，不做全局可变记忆）。
     */
    private List<BlockPos> previousPathForFavoring;

    /** 后台线程 + 世界快照异步寻路（Baritone 异步搜索思路）。 */
    private AsyncPathSearch asyncSearch;
    private boolean asyncSearchInFlight = false;
    /** 当前同步搜索对象及其开始时刻（搜索对象变化时重新计时）。 */
    private PathSearch timedSearch;
    private long searchStartNanos = 0L;
    /** 当前异步搜索开始时刻（0 表示没有在飞的异步搜索）。 */
    private long asyncSearchStartNanos = 0L;
    /** 挖矿搜索阶段：false = 挖矿专用快速搜索（Greedy+子集+小包围盒），true = 回退完整 A*。 */
    private boolean miningFallbackSearch = false;
    /** 挖矿搜索阶段对应的目标锚点；目标变化时自动回到快速搜索。 */
    private BlockPos miningSearchGoalAnchor;
    private boolean asyncCanFallback = false;
    private boolean asyncFallbackMode = false;
    private PathSnapshotWorldView activeSnapshot;

    /** 地表目标解析失败后的下次重试时间（避免每 tick 重复扫描目标附近列）。 */
    private long nextSurfaceResolveAtMillis;

    private int followCooldown = 0;

    /** 最近一次搜索已展开的节点数（HUD/状态文案用）。 */
    private int nodesExpanded = 0;

    private boolean partialPath = false;

    private int followTargetId = -1;

    /** 寻路失败后的自动重试状态（保持任务不退出，周期性重新规划）。 */
    private long nextRetryAtMillis = 0L;
    private int retryAttempt = 0;
    private String retryReason = "";

    /** 长时间停留在同一动作（瞄准/拆除/开箱/移动等）的看门狗。 */
    private static final int LONG_ACTION_STUCK_TICKS = 200;
    private String lastActionSignature = "";
    private int stuckActionTicks = 0;
    private long lastStuckActionMillis = 0L;
    private double stuckAnchorX;
    private double stuckAnchorY;
    private double stuckAnchorZ;
    private boolean stuckAnchorValid = false;

    private boolean paused = false;

    /** 寻路任务是否自己开启了相机分离（避免结束寻路时误关大陀螺/搭路的分离）。 */
    private boolean pathOwnsCameraSplit = false;

    // ---------------------------------------------------------------- 执行器 / 预规划（Gap 5）

    /** 交给执行器的“任务/路径态”窄接口实现（内部类，不对外暴露）。 */
    private final ExecutorHost executorHost = new ExecutorHost();

    /** 执行器：走/跑酷/攀爬/游泳/下落/开门/挖掘/放置/立柱/垫脚 + 前瞻 + 疾跑。 */
    private final PathExecutor executor = new PathExecutor(this.executorHost);

    /** 下一段预规划器（路径快走完时后台提前算下一段；执行中可安全拼接时实时接上，走完时兜底拼接）。 */
    private final NextSegmentPlanner planner = new NextSegmentPlanner();

    /** 当前路径安装时冻结的代价上下文（前瞻成本校验用；可为 {@code null}）。 */
    private CalculationContext executionContext;

    /** 执行失败边记忆（主线程写；捕获搜索上下文时拍快照进 A* 代价）。 */
    private final FailedMoves failedMoves = new FailedMoves();

    /** 游泳卡住边记忆（同上）。 */
    private final SwimStalls swimStalls = new SwimStalls();

    // ---------------------------------------------------------------- ProcessManager / 缓存集成（Gap 1~4）

    private final ProcessManager processManager = new ProcessManager();
    private final GotoProcess gotoProcess;
    private final CustomGoalProcess customGoalProcess;
    private final FollowProcess followProcess;
    private final ExploreProcess exploreProcess;
    private final MineController mineController = new MineController();
    private final MineProcess mineProcess = new MineProcess(this.mineController);
    private final SupplyController supplyController = new SupplyController();
    private final SupplyProcess supplyProcess = new SupplyProcess(this.supplyController);
    private final BuildController buildController = new BuildController();
    private final BuildProcess buildProcess = new BuildProcess(this.buildController);

    /** 上一次同步/异步寻路计算是否失败（下一 tick 交给 ProcessManager 的 calcFailed）。 */
    private boolean calcFailedLastTick = false;

    /** 最近一次寻路失败原因（用于失败命令的停止文案）。 */
    private String lastSearchFailure = "";

    /** 本次同步搜索是否用了 CachedPathWorldView（失败时回退实时视图）。 */
    private boolean syncSearchUsedCacheView = false;

    /** 下一次同步/异步搜索跳过缓存视图（缓存视图失败后回退旧快照/实时路径）。 */
    private boolean skipCacheViewForNextSearch = false;

    /** 本次异步搜索是否用了 CachedPathWorldView。 */
    private boolean asyncUsedCacheView = false;

    /** 缓存视图异步搜索失败后，跳过缓存直接回退世界快照。 */
    private boolean asyncCacheFallback = false;

    private PathController() {
        this.gotoProcess = new GotoProcess();
        this.customGoalProcess = new CustomGoalProcess();
        this.followProcess = new FollowProcess(PathingConfig.followRadius);
        this.followProcess.setAbortOnCalcFailed(true);
        this.exploreProcess = new ExploreProcess((chunkX, chunkZ) ->
                WorldCacheService.getInstance().isChunkExplored(chunkX, chunkZ));
        this.processManager.register(this.gotoProcess);
        this.processManager.register(this.customGoalProcess);
        this.processManager.register(this.followProcess);
        this.processManager.register(this.exploreProcess);
        this.processManager.register(this.mineProcess);
        this.processManager.register(this.supplyProcess);
        this.processManager.register(this.buildProcess);
    }

    // ---------------------------------------------------------------- public API (UI / integration)

    public boolean isBusy() {
        return task != TaskType.NONE;
    }

    public String getStatusText() {
        String text = statusText == null ? "" : statusText;
        if (text.isEmpty() && task != TaskType.NONE) {
            try {
                if (task == TaskType.EXPLORE) {
                    ExploreProcess.Progress progress = exploreProcess.getProgress();
                    if (progress != null && progress.getOrigin() != null) {
                        return "区域探索中（已扫半径 " + progress.getCompletedChunkDistance()
                                + " 区块，待探索 " + progress.getPendingTargets() + "）";
                    }
                }
                String display = processManager.getDisplayName();
                if (display != null && !display.isEmpty()) {
                    return display;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return text;
    }

    public String getTaskLabel() {
        if (task == TaskType.EXPLORE) {
            try {
                ExploreProcess.Progress progress = exploreProcess.getProgress();
                if (progress != null && progress.getOrigin() != null) {
                    String base = "区域探索（已扫半径 " + progress.getCompletedChunkDistance() + " 区块";
                    if (progress.isDone()) {
                        base += " · 完成";
                    } else if (progress.getPendingTargets() > 0) {
                        base += " · 待探索 " + progress.getPendingTargets();
                    }
                    if (progress.getFailureCount() > 0) {
                        base += " · 失败 " + progress.getFailureCount();
                    }
                    return base + "）";
                }
            } catch (RuntimeException ignored) {
            }
            return "区域探索";
        }
        if (task == TaskType.MINE) {
            try {
                MineController.Progress p = this.mineController.getProgress();
                if (p != null && p.area() != null) {
                    StringBuilder sb = new StringBuilder("区域挖掘（已挖 ").append(p.mined())
                            .append(" · 发现 ").append(p.discovered());
                    if (p.scanning()) {
                        sb.append(" · 扫描 ").append(Math.round(p.scanProgress() * 100.0D)).append("%");
                    }
                    if (p.failures() > 0) {
                        sb.append(" · 失败 ").append(p.failures());
                    }
                    return sb.append("）").toString();
                }
            } catch (RuntimeException ignored) {
            }
            return "区域挖掘";
        }
        if (task == TaskType.SUPPLY) {
            return "自动补给 · " + supplyController.displayName();
        }
        if (task == TaskType.BUILD) {
            return buildController.displayName();
        }
        try {
            String display = processManager.getDisplayName();
            if (display != null && !display.isEmpty()) {
                return display;
            }
        } catch (RuntimeException ignored) {
        }
        return taskLabel == null || taskLabel.isEmpty() ? "-" : taskLabel;
    }

    public List<BlockPos> getCurrentPath() {
        return path;
    }

    public int getPathIndex() {
        return executor.state().pathIndex;
    }

    public Goal getCurrentGoal() {
        return goal;
    }

    public int getNodesExpanded() {
        return nodesExpanded;
    }

    public boolean isFollowing() {
        return task == TaskType.FOLLOW;
    }

    public boolean isExploring() {
        return task == TaskType.EXPLORE;
    }

    public boolean isMining() {
        return task == TaskType.MINE;
    }

    public MineController.Progress getMiningProgress() {
        return this.mineController.getProgress();
    }

    public List<BlockPos> getMiningCandidateBlocks() {
        if (task != TaskType.MINE) {
            return List.of();
        }
        return this.mineController.candidateBlocks();
    }

    public boolean isSupplying() {
        return task == TaskType.SUPPLY;
    }

    public boolean isBuilding() {
        return task == TaskType.BUILD;
    }

    public BuildController buildController() {
        return this.buildController;
    }

    /** 交给建筑施工执行器接管任务；快照由 BuildManager 扫描 Litematica 投影得到。 */
    public boolean startBuild(MinecraftClient client, BuildBlueprint.Snapshot snapshot) {
        if (client == null || client.player == null || client.world == null) {
            statusText = "当前没有玩家";
            return false;
        }
        if (snapshot == null || (snapshot.targets().isEmpty()
                && (snapshot.airCells() == null || snapshot.airCells().isEmpty()))) {
            statusText = "投影里没有可施工的方块";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        resetAll(client, "");
        task = TaskType.BUILD;
        taskLabel = "建筑施工";
        statusText = "准备建筑施工...";
        if (!this.buildController.start(client, client.player, snapshot)) {
            String reason = this.buildController.statusText();
            stop(reason == null || reason.isEmpty() ? "无法开始建筑施工" : reason);
            return false;
        }
        statusText = this.buildController.statusText();
        return true;
    }

    public boolean startSupply() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        SupplyConfig.load();
        List<SupplyConfig.SupplyChest> chests = SupplyConfig.chestsInDimension(client.world.getRegistryKey().getValue());
        List<SupplyConfig.SupplyItem> wishes = new ArrayList<>(SupplyConfig.ITEMS);
        resetAll(client, "");
        if (!this.supplyController.start(client, client.player, wishes, chests)) {
            statusText = this.supplyController.statusText().isEmpty() ? "无法开始自动补给" : this.supplyController.statusText();
            return false;
        }
        task = TaskType.SUPPLY;
        taskLabel = "自动补给";
        statusText = "准备自动补给...";
        CraftingRecipeIndex.invalidate();
        return true;
    }

    public boolean isPartialPath() {
        return partialPath;
    }

    public boolean isForcedJump() {
        return executor.state().forcedJump;
    }

    public boolean isPaused() {
        return paused;
    }

    public int getFollowTargetId() {
        return followTargetId;
    }

    public void setPaused(boolean value) {
        if (task == TaskType.NONE) {
            paused = false;
            return;
        }
        if (paused == value) {
            if (!value && task == TaskType.BUILD && buildController.isActive() && buildController.isPaused()) {
                // 施工控制器自身处于缺料/永久 GivenUp 暂停时 PathController.paused 可能为 false，
                // 手动 resume 仍需恢复 BuildController 并清冷却/等待后重新评估。
                buildController.resume();
                statusText = buildController.statusText();
                nextRetryAtMillis = 0L;
            }
            return;
        }
        paused = value;
        MinecraftClient client = MinecraftClient.getInstance();
        if (paused) {
            stopExecutionActions(client);
            this.mineController.cancelAction();
            InputArbiter.clearMovement();
            if (task == TaskType.BUILD && buildController.isActive()) {
                buildController.pause();
                statusText = buildController.statusText();
            }
        } else {
            if (task == TaskType.BUILD && buildController.isActive()) {
                // 恢复时清缺料暂停/GivenUp/卡点与等待并重新评估（BuildController.resume）。
                buildController.resume();
                statusText = buildController.statusText();
            } else if (statusText == null || statusText.startsWith("施工已暂停")
                    || statusText.startsWith("AI 控制已暂停")) {
                statusText = "已恢复";
            }
            nextRetryAtMillis = 0L;
        }
    }

    public boolean togglePaused() {
        setPaused(!paused);
        return paused;
    }

    public boolean startGoto(BlockPos target) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (target == null) {
            statusText = "无效的目标位置";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        resetAll(client, "");
        task = TaskType.GOTO;
        surfaceNavigation = false;
        try {
            gotoProcess.setTarget(target, 0.0);
            goal = gotoProcess.getGoal();
        } catch (RuntimeException e) {
            stop("无法启动前往任务");
            return false;
        }
        taskLabel = "前往 (" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ")";
        statusText = "准备前往";
        return true;
    }

    /**
     * 地图“寻路到地表”：目标只保留 X/Z + 预测地表脚位，搜索期强制节点位于地表，
     * 目标区块加载后再解析为真实可站立地表落点（忽略树叶/原木等植被，不把树冠当目标）。
     *
     * @param x 目标方块 X
     * @param z 目标方块 Z
     * @param predictedFeetY 地图预测的地表脚位 Y；未知时传 {@link GoalSurfaceXZ#UNKNOWN_Y}
     */
    public boolean startSurfaceGoto(int x, int z, int predictedFeetY) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        final ClientWorld world = client.world;
        final boolean surfaceEnabled = PathingConfig.surfaceNavigation
                && world.getRegistryKey() == World.OVERWORLD;
        if (!surfaceEnabled) {
            int fallbackY = predictedFeetY == GoalSurfaceXZ.UNKNOWN_Y
                    ? client.player.getBlockY() : predictedFeetY;
            return startGoto(new BlockPos(x, fallbackY, z));
        }
        BlockPos resolved = null;
        if (world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
            resolved = SurfaceNavigation.resolveTarget(world, x, z,
                    PathingConfig.allowOpenDoors, PathingConfig.allowSwimming);
            if (resolved == null) {
                statusText = "目标附近没有可站立的表面落点";
                return false;
            }
        }
        resetAll(client, "");
        task = TaskType.GOTO;
        surfaceNavigation = true;
        try {
            if (resolved != null) {
                gotoProcess.setSurfaceTarget(resolved);
                goal = gotoProcess.getGoal();
                taskLabel = "前往地表 (" + resolved.getX() + ", " + resolved.getY() + ", " + resolved.getZ() + ")";
            } else {
                gotoProcess.goToSurface(x, z, predictedFeetY);
                goal = gotoProcess.getGoal();
                taskLabel = predictedFeetY == GoalSurfaceXZ.UNKNOWN_Y
                        ? "前往地表 (" + x + ", ?, " + z + ")"
                        : "前往地表 (" + x + ", " + predictedFeetY + ", " + z + ")";
            }
        } catch (RuntimeException e) {
            stop("无法启动地表前往任务");
            return false;
        }
        statusText = "准备前往地表";
        return true;
    }

    public boolean startFollowEntity(Entity entity) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (entity == null || !entity.isAlive() || entity == client.player) {
            statusText = "无效的跟随目标";
            return false;
        }
        if (entity.getWorld() != client.world) {
            statusText = "目标不在当前世界";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        resetAll(client, "");
        task = TaskType.FOLLOW;
        followTargetId = entity.getId();
        try {
            followProcess.setRadius(PathingConfig.followRadius);
            followProcess.setAbortOnCalcFailed(true);
            int entityId = entity.getId();
            followProcess.followEntity(entityId, () -> followTargetPos(entityId));
        } catch (RuntimeException e) {
            stop("无法启动跟随任务");
            return false;
        }
        taskLabel = "跟随 " + entity.getName().getString();
        statusText = "准备跟随";
        return true;
    }

    /**
     * 以给定方块坐标为中心开始区域探索（探索未访问区块）。
     */
    public boolean startExplore(int centerX, int centerZ) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        resetAll(client, "");
        task = TaskType.EXPLORE;
        taskLabel = "区域探索";
        statusText = "准备探索区域...";
        try {
            exploreProcess.setMaintainY(client.player.getBlockY());
            exploreProcess.explore(centerX, centerZ);
        } catch (RuntimeException e) {
            stop("无法开始区域探索");
            return false;
        }
        return true;
    }

    /**
     * {@link #startExplore(int, int)} 的坐标便捷重载（只取 X/Z）。
     */
    public boolean startExplore(BlockPos center) {
        if (center == null) {
            statusText = "无效的探索中心";
            return false;
        }
        return startExplore(center.getX(), center.getZ());
    }

    /**
     * 以 {@code center} 为中心开始区域挖掘：水平半径 {@code radiusXZ}、整列世界高度（对齐 Baritone
     * 扫描已加载区块的完整竖向范围），按 {@code filter} 过滤目标，{@code collectDrops} 决定是否拾取掉落物。
     */
    public boolean startMining(BlockPos center, int radiusXZ, MineFilter filter, boolean collectDrops) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (!client.player.canModifyBlocks()) {
            statusText = "当前游戏模式无法破坏方块（冒险/旁观模式），无法开始区域挖掘";
            return false;
        }
        if (!PathingConfig.allowBreak) {
            statusText = "寻路配置已禁止自动破坏方块（allowBreak=false），无法开始区域挖掘";
            return false;
        }
        if (center == null) {
            statusText = "无效的挖掘中心";
            return false;
        }
        MineFilter effectiveFilter = filter == null ? MineFilter.of(MineFilter.Mode.ORES) : filter;
        if (effectiveFilter.mode() == MineFilter.Mode.ORES
                && (effectiveFilter.ores() == null || effectiveFilter.ores().isEmpty())) {
            statusText = "没有选择要挖的矿石";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        int bottom = client.world.getBottomY();
        int topExclusive = bottom + client.world.getHeight();
        int effectiveRadius = MineConfig.clamp(radiusXZ, MineConfig.MIN_RADIUS, MineConfig.MAX_RADIUS);
        MineArea area = MineArea.fullHeight(center, effectiveRadius, bottom, topExclusive);
        if (area.volume() <= 0L) {
            statusText = "无效的挖掘范围";
            return false;
        }
        try {
            WorldCacheService.getInstance().invalidateAround(center.getX(), center.getZ(), radiusXZ / 16 + 2);
        } catch (RuntimeException ignored) {
        }
        resetAll(client, "");
        task = TaskType.MINE;
        taskLabel = "区域挖掘";
        statusText = "准备区域挖掘...";
        try {
            this.mineController.start(client.world, area, effectiveFilter, collectDrops);
        } catch (RuntimeException e) {
            stop("无法开始区域挖掘");
            return false;
        }
        return true;
    }

    private static BlockPos followTargetPos(int entityId) {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null) {
                return null;
            }
            Entity target = client.world.getEntityById(entityId);
            if (target == null || !target.isAlive() || target.getWorld() != client.world) {
                return null;
            }
            return target.getBlockPos();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public void stop(String reason) {
        resetAll(MinecraftClient.getInstance(), reason == null ? "" : reason);
    }

    // ---------------------------------------------------------------- tick

    public void tickStart(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) {
            resetAll(client, "无玩家或世界");
            return;
        }
        if (FreeCamera.isActive()) {
            if (task != TaskType.NONE) {
                stop("自由相机选点中");
            }
            executor.releaseJump(client);
            InputArbiter.clearMovement();
            return;
        }
        if (client.currentScreen == null) {
            handleKeys(client, player);
        }
        if (task == TaskType.SUPPLY && supplyController.isFinished()) {
            stop(supplyController.finishMessage());
            return;
        }
        if (client.currentScreen != null && !(client.currentScreen instanceof OwnScreen)) {
            if (task == TaskType.SUPPLY && supplyController.tickScreen(client, player, client.currentScreen)) {
                executor.releaseJump(client);
                InputArbiter.setMovement(0.0F, 0.0F);
                InputArbiter.setSprinting(false);
                statusText = supplyController.statusText();
                return;
            }
            if (task == TaskType.BUILD && buildController.tickScreen(client, player, client.currentScreen)) {
                executor.releaseJump(client);
                InputArbiter.setMovement(0.0F, 0.0F);
                InputArbiter.setSprinting(false);
                statusText = buildController.statusText();
                return;
            }
            // 外部界面打开：暂停任务（保留状态），释放本 tick 的控制
            stopExecutionActions(client);
            this.mineController.cancelAction();
            InputArbiter.clearMovement();
            return;
        }
        if (paused) {
            stopExecutionActions(client);
            this.mineController.cancelAction();
            executor.releaseJump(client);
            InputArbiter.clearMovement();
            return;
        }
        if (nextRetryAtMillis > 0L) {
            long now = System.currentTimeMillis();
            if (task == TaskType.BUILD && buildController.isWaiting()) {
                // 施工控制器已有自己的 tick 等待计时器；不要让寻路重试暂停冻结它。
                nextRetryAtMillis = 0L;
                statusText = buildController.statusText();
            } else if (task == TaskType.MINE) {
                // 挖矿进程需要持续 tickSession 扫描/竖挖/刷新目标；重试退避不冻结它。
                nextRetryAtMillis = 0L;
                statusText = "重新尝试寻路...";
            } else if (now < nextRetryAtMillis) {
                stopExecutionActions(client);
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                InputArbiter.setSprinting(false);
                long remainSec = Math.max(1L, (nextRetryAtMillis - now + 999L) / 1000L);
                statusText = "寻路失败（" + retryReason + "），" + remainSec
                        + " 秒后自动重试（第 " + retryAttempt + " 次）";
                return;
            } else {
                nextRetryAtMillis = 0L;
                statusText = "重新尝试寻路...";
            }
        }
        boolean supplyLocal = task == TaskType.SUPPLY && supplyController.isLocalBusy();
        boolean buildLocal = task == TaskType.BUILD && buildController.isSupplyLocalBusy();
        boolean eatAllowed = client.currentScreen == null && player.isOnGround() && !player.isTouchingWater()
                && !supplyLocal && !buildLocal
                && !(task == TaskType.BUILD && buildController.isWorking())
                && (task == TaskType.NONE || isSafeToCancel());
        if (AutoEat.INSTANCE.tick(client, player, eatAllowed)) {
            executor.releaseJump(client);
            InputArbiter.setMovement(0.0F, 0.0F);
            InputArbiter.setSprinting(false);
            return;
        }
        if (supplyLocal) {
            executor.releaseJump(client);
            InputArbiter.setMovement(0.0F, 0.0F);
            InputArbiter.setSprinting(false);
            supplyController.tickLocal(client, player);
            statusText = supplyController.statusText();
            if (supplyController.isFinished()) {
                stop(supplyController.finishMessage());
            }
            return;
        }
        if (buildLocal) {
            executor.releaseJump(client);
            InputArbiter.setMovement(0.0F, 0.0F);
            InputArbiter.setSprinting(false);
            buildController.tickLocal(client, player);
            statusText = buildController.statusText();
            if (buildController.isFinished()) {
                stop(buildController.finishMessage());
            }
            return;
        }
        if (task == TaskType.NONE) {
            if ("无玩家或世界".equals(statusText)) {
                statusText = "";
            }
            executor.releaseJump(client);
            InputArbiter.clearMovement();
            return;
        }
        if (Services.isBridging()) {
            stop("搭路接管中，已停止寻路");
            return;
        }
        if (!player.isAlive()) {
            stop("玩家已死亡");
            return;
        }
        if (followCooldown > 0) {
            followCooldown--;
        }
        if (player.getAbilities().flying && !player.isSpectator()) {
            player.getAbilities().flying = false;
        }
        tickTask(client, player);
        if (task == TaskType.SUPPLY && supplyController.isFinished()) {
            stop(supplyController.finishMessage());
        }
    }

    // ---------------------------------------------------------------- keys

    private void handleKeys(MinecraftClient client, ClientPlayerEntity player) {
        while (KeyBindings.panel != null && KeyBindings.panel.wasPressed()) {
            Screen screen = ScreenOpener.createPathingPanel(0);
                    if (screen != null) {
                        client.setScreen(screen);
                    }
        }
        if (client.currentScreen != null) {
            return;
        }
        while (KeyBindings.stop != null && KeyBindings.stop.wasPressed()) {
            if (task != TaskType.NONE) {
                stop("已停止");
                notifyPlayer(player, "寻路已停止");
            } else {
                statusText = "当前没有寻路任务";
            }
        }
        while (KeyBindings.gotoCrosshair != null && KeyBindings.gotoCrosshair.wasPressed()) {
            doGotoCrosshair(client, player);
        }
        while (KeyBindings.followCrosshair != null && KeyBindings.followCrosshair.wasPressed()) {
            doFollowCrosshair(client, player);
        }
    }

    private void doGotoCrosshair(MinecraftClient client, ClientPlayerEntity player) {
        HitResult target = client.crosshairTarget;
        if (target instanceof BlockHitResult hit) {
            BlockPos targetPos = hit.getBlockPos().offset(hit.getSide());
            if (startGoto(targetPos)) {
                notifyPlayer(player, "开始前往 (" + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + ")");
            } else {
                notifyPlayer(player, statusText);
            }
        } else {
            statusText = "准星没有指向方块";
            notifyPlayer(player, statusText);
        }
    }

    private void doFollowCrosshair(MinecraftClient client, ClientPlayerEntity player) {
        Entity entity = client.targetedEntity;
        if (entity == null || !entity.isAlive() || entity == client.player) {
            statusText = "准星没有指向可跟随的实体";
            notifyPlayer(player, statusText);
            return;
        }
        if (startFollowEntity(entity)) {
            notifyPlayer(player, "开始跟随 " + entity.getName().getString());
        } else {
            notifyPlayer(player, statusText);
        }
    }

    private static void notifyPlayer(ClientPlayerEntity player, String message) {
        if (player != null && message != null && !message.isEmpty()) {
            player.sendMessage(Text.literal(message), true);
        }
    }

    // ---------------------------------------------------------------- task logic

    private void tickTask(MinecraftClient client, ClientPlayerEntity player) {
        if (tickLongActionWatchdog(client, player)) {
            return;
        }
        ensurePathCameraSplit(player);

        // 1) 任务级预处理：保留原有“目标丢失 / 无目标”的停止语义
        if (task == TaskType.FOLLOW) {
            Entity target = client.world.getEntityById(followTargetId);
            if (target == null || !target.isAlive() || target.getWorld() != client.world) {
                stop("跟随目标丢失");
                return;
            }
            taskLabel = "跟随 " + target.getName().getString();
            try {
                followProcess.setRadius(PathingConfig.followRadius);
            } catch (RuntimeException ignored) {
            }
        } else if (task == TaskType.GOTO && goal == null) {
            stop("无目标");
            return;
        } else if (task == TaskType.MINE) {
            syncMiningSearchPhase();
            try {
                this.mineController.tickSession(client, player, isSafeToCancel());
                statusText = this.mineController.statusText();
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Mining] session tick failed: {}", e.toString());
            }
        } else if (task == TaskType.BUILD) {
            try {
                this.buildController.tickSession(client, player, isSafeToCancel());
                statusText = this.buildController.statusText();
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Build] session tick failed: {}", e.toString());
                stop("建筑施工异常");
                return;
            }
            if (this.buildController.isFinished()) {
                String msg = this.buildController.finishMessage();
                stop(msg == null || msg.isEmpty() ? "建筑施工完成" : msg);
                return;
            }
            // 本地施工/拆除/盆栽交互期间不能保留旧的寻路路径，否则切回 PATHING 后旧路径和旧 goal
            // 会误触发到达或继续执行，造成“原地拆除→施工中→换站位→回到原地”的死循环。
            if (this.buildController.isWorking()
                    && (path != null || search != null || asyncSearchInFlight)) {
                clearPathAndSearch(client);
            }
        }

        // 地表目标接近已加载区块后自动校准到真实地表落点
        if (task == TaskType.GOTO) {
            updateSurfaceGoal(client);
        }

        // 2) 交给 ProcessManager 决定本 tick 的目标/命令
        boolean calcFailed = calcFailedLastTick;
        calcFailedLastTick = false;
        if (task == TaskType.BUILD) {
            // 把本次搜索失败对应的站位一并交给施工控制器，避免目标/站位刚好切换时把迟到失败
            // 错误地算到新站位头上。
            this.buildController.notePendingPathFailure(calcFailed ? anchorOf(goal) : null);
        }
        if (calcFailed && (task == TaskType.GOTO || task == TaskType.FOLLOW)) {
            // 单一目标任务的寻路失败不结束任务：保持目标并周期重试，直到到达或手动停止。
            scheduleRetry(client, player, lastSearchFailure);
            return;
        }
        PathingCommand command;
        try {
            command = processManager.tick(new PathTickContext(
                    calcFailed, isSafeToCancel(), goal, currentPathDest(), player.getBlockPos()));
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] process manager tick failed: {}", e.toString());
            command = null;
        }
        if (task == TaskType.SUPPLY && supplyController.isFinished()) {
            stop(supplyController.finishMessage());
            return;
        }
        if (command == null) {
            handleNoProcessCommand();
            return;
        }
        boolean continueTick;
        try {
            continueTick = applyPathingCommand(client, player, command, calcFailed);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] path command handling failed: {}", e.toString());
            stop("路径命令处理失败");
            return;
        }
        if (!continueTick) {
            return;
        }
        updateTaskLabelFromProcess();
        if (task == TaskType.MINE) {
            syncMiningSearchPhase();
        }

        if (goal == null) {
            stop("无目标");
            return;
        }

        // 3) 到达判定（探索到达单个目标后不停止，等待 ProcessManager 下一批目标）
        if (atGoal(player)) {
            if (task == TaskType.GOTO) {
                stop("已到达目的地");
            } else if (task == TaskType.EXPLORE) {
                handleExploreArrival(client, player);
            } else if (task == TaskType.MINE) {
                handleMineArrival(client, player);
            } else if (task == TaskType.SUPPLY) {
                handleSupplyArrival(client, player);
            } else if (task == TaskType.BUILD) {
                handleBuildArrival(client, player);
            } else {
                search = null;
                path = null;
                pathMovements = List.of();
                pathCosts = null;
                executionContext = null;
                previousPathForFavoring = null;
                executor.state().pathIndex = 0;
                partialPath = false;
                planner.reset();
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                statusText = "跟随中（已到达范围内）";
            }
            return;
        }

        if (path == null && search == null && !asyncSearchInFlight) {
            if (Services.isBridging()) {
                stop("搭路接管中，已停止寻路");
                return;
            }
            if (task == TaskType.MINE || !tryStartDirectPillar(client, player)) {
                boolean asyncStarted;
                try {
                    asyncStarted = tryStartAsyncSearch(client, player);
                } catch (RuntimeException e) {
                    Log.LOGGER.warn("[PathAsync] start failed: {}", e.toString());
                    asyncStarted = false;
                }
                if (asyncStarted) {
                    return;
                }
                CalculationContext context = captureCalculationContext(client, player);
                Goal searchGoal = effectiveSearchGoal(client.world, player, goal);
                PathSearch newSearch = createSyncSearch(client, player, searchGoal, context);
                if (newSearch == null) {
                    calcFailedLastTick = true;
                    lastSearchFailure = "无法创建世界视图";
                    statusText = failurePrefix() + lastSearchFailure;
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                search = newSearch;
                if (task == TaskType.FOLLOW) {
                    followCooldown = Math.max(1, PathingConfig.followReplanCooldownTicks);
                }
                executor.state().stuckTicks = 0;
                executor.state().lastPos = MoveGeometry.pathPos(client.world, player);
                executor.state().ticksAway = 0;
                executor.state().backtracks = 0;
                executor.state().resetSegmentClock();
                executor.state().segmentIndex = -1;
                statusText = syncSearchUsedCacheView ? "计算路径（缓存视图）..." : "计算路径...";
                if (task == TaskType.BUILD) {
                    Log.LOGGER.info("[BuildSearch] start mode={} target={} stand={} goal={} expanded=0 timeoutMs={} player={}",
                            syncSearchUsedCacheView ? "sync-cache" : "sync-live", buildTargetText(), buildStandText(),
                            searchGoal, searchTimeoutMillis(), MoveGeometry.shortPos(player.getBlockPos()));
                }
            }
        }

        if (search != null) {
            if (this.timedSearch != search) {
                this.timedSearch = search;
                this.searchStartNanos = System.nanoTime();
            }
            long syncTimeoutNanos = searchTimeoutNanos();
            if (System.nanoTime() - this.searchStartNanos > syncTimeoutNanos) {
                String reason = "搜索超时";
                if (task == TaskType.BUILD) {
                    Log.LOGGER.info("[BuildSearch] timeout mode={} target={} stand={} expanded={} timeoutMs={} player={}",
                            syncSearchUsedCacheView ? "sync-cache" : "sync-live", buildTargetText(), buildStandText(),
                            nodesExpanded, syncTimeoutNanos / 1_000_000L, MoveGeometry.shortPos(player.getBlockPos()));
                }
                search = null;
                this.timedSearch = null;
                this.searchStartNanos = 0L;
                if (syncSearchUsedCacheView && task != TaskType.MINE) {
                    syncSearchUsedCacheView = false;
                    skipCacheViewForNextSearch = true;
                    Log.LOGGER.info("[PathView] cached sync search timeout -> retry with live view");
                    statusText = "缓存视图" + reason + "，改用实时世界视图...";
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                if (fallbackMiningSearch(player, null, reason)) {
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                skipCacheViewForNextSearch = false;
                calcFailedLastTick = true;
                lastSearchFailure = reason;
                statusText = failurePrefix() + reason;
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            long budgetNanos = (long) (Math.max(0.1D, PathingConfig.searchBudgetMs) * 1_000_000.0D);
            PathSearch.Status state = search.step(System.nanoTime() + budgetNanos);
            nodesExpanded = search.getNodesExpanded();
            if (state == PathSearch.Status.RUNNING) {
                statusText = "计算路径... 已展开 " + nodesExpanded + " 节点";
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            PathSearch.Result result = search.getResult();
            search = null;
            if (result == null || !result.success || result.positions.isEmpty()) {
                String reason = (result == null) ? "未知错误" : result.reason;
                if (task == TaskType.BUILD) {
                    Log.LOGGER.info("[BuildSearch] failed mode={} reason={} target={} stand={} expanded={} timeoutMs={} player={}",
                            syncSearchUsedCacheView ? "sync-cache" : "sync-live", reason,
                            buildTargetText(), buildStandText(),
                            result == null ? nodesExpanded : result.nodesExpanded, searchTimeoutMillis(),
                            MoveGeometry.shortPos(player.getBlockPos()));
                }
                if (syncSearchUsedCacheView) {
                    syncSearchUsedCacheView = false;
                    skipCacheViewForNextSearch = true;
                    Log.LOGGER.info("[PathView] cached sync search failed: reason={}, retry with live view", reason);
                    statusText = "缓存视图搜索失败（" + reason + "），改用实时世界视图...";
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                if (fallbackMiningSearch(player, result, reason)) {
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                skipCacheViewForNextSearch = false;
                calcFailedLastTick = true;
                lastSearchFailure = reason;
                statusText = failurePrefix() + reason;
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            if (task == TaskType.MINE && !this.miningFallbackSearch && result.partial
                    && fallbackMiningSearch(player, result, result.reason)) {
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            if (isMiningPartialDeadEnd(player, result)) {
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            skipCacheViewForNextSearch = false;
            syncSearchUsedCacheView = false;
            List<BlockPos> newPositions = result.positions;
            List<BlockPos> newPath = newPositions;
            int newIndex = 1;
            if (pendingPrefix != null && !pendingPrefix.isEmpty()
                    && newPositions.get(0).equals(pendingPrefix.get(pendingPrefix.size() - 1))) {
                newPath = new ArrayList<>(pendingPrefix);
                if (newPositions.size() > 1) {
                    newPath.addAll(newPositions.subList(1, newPositions.size()));
                }
                newIndex = pendingPrefix.size();
            }
            boolean spliced = newPath != newPositions;
            pendingPrefix = null;
            previousPathForFavoring = null;
            activeSnapshot = null;
            path = newPath;
            pathMovements = (!spliced && result.movements.size() == newPath.size() - 1)
                    ? result.movements : List.of();
            pathCosts = spliced ? null : cumulativeCostsOf(result, newPath.size());
            executionContext = captureCalculationContext(client, player);
            partialPath = result.partial;
            resetRetryBackoff();
            executor.onNewPath(newIndex, MoveGeometry.pathPos(client.world, player));
            statusText = partialPath ? ("沿部分路径前进（" + result.reason + "）") : "沿路径前进";
        }

        if (asyncSearchInFlight) {
            if (this.asyncSearchStartNanos == 0L) {
                this.asyncSearchStartNanos = System.nanoTime();
            }
            AsyncPathSearch.Completion completion = asyncSearch == null ? null : asyncSearch.getCompletion();
            if (completion == null) {
                long asyncTimeoutNanos = searchTimeoutNanos();
                if (System.nanoTime() - this.asyncSearchStartNanos > asyncTimeoutNanos) {
                    if (task == TaskType.BUILD) {
                        AsyncPathSearch.Progress timeoutProgress = asyncSearch == null ? null : asyncSearch.getProgress();
                        Log.LOGGER.info("[BuildSearch] timeout mode={} target={} stand={} expanded={} timeoutMs={} player={}",
                                asyncUsedCacheView ? "async-cache" : "async-snapshot",
                                buildTargetText(), buildStandText(),
                                timeoutProgress == null ? nodesExpanded : timeoutProgress.nodesExpanded,
                                asyncTimeoutNanos / 1_000_000L, MoveGeometry.shortPos(player.getBlockPos()));
                    }
                    if (asyncSearch != null) {
                        asyncSearch.cancel();
                    }
                    asyncSearchInFlight = false;
                    this.asyncSearchStartNanos = 0L;
                    activeSnapshot = null;
                    asyncCanFallback = false;
                    asyncUsedCacheView = false;
                    if (fallbackMiningSearch(player, null, "搜索超时")) {
                        executor.releaseJump(client);
                        InputArbiter.clearMovement();
                        return;
                    }
                    calcFailedLastTick = true;
                    lastSearchFailure = "搜索超时";
                    statusText = failurePrefix() + lastSearchFailure;
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                AsyncPathSearch.Progress progress = asyncSearch == null ? null : asyncSearch.getProgress();
                if (progress != null) {
                    nodesExpanded = progress.nodesExpanded;
                }
                statusText = "异步计算路径... 已展开 " + nodesExpanded + " 节点";
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            asyncSearchInFlight = false;
            this.asyncSearchStartNanos = 0L;
            activeSnapshot = null;
            boolean usedCache = asyncUsedCacheView;
            asyncUsedCacheView = false;
            if (completion.isCancelled()) {
                if (task == TaskType.BUILD) {
                    Log.LOGGER.info("[BuildSearch] aborted mode={} reason=cancelled target={} stand={} expanded={} timeoutMs={} player={}",
                            usedCache ? "async-cache" : "async-snapshot", buildTargetText(), buildStandText(),
                            completion.nodesExpanded, searchTimeoutMillis(), MoveGeometry.shortPos(player.getBlockPos()));
                }
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
            PathSearch.Result result = completion.result;
            if (completion.isSuccess() && result != null && result.success && !result.positions.isEmpty()) {
                if (task == TaskType.MINE && !this.miningFallbackSearch && result.partial
                        && fallbackMiningSearch(player, result, result.reason)) {
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                if (isMiningPartialDeadEnd(player, result)) {
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                skipCacheViewForNextSearch = false;
                List<BlockPos> newPositions = result.positions;
                List<BlockPos> newPath = newPositions;
                int newIndex = 1;
                if (pendingPrefix != null && !pendingPrefix.isEmpty()
                        && newPositions.get(0).equals(pendingPrefix.get(pendingPrefix.size() - 1))) {
                    newPath = new ArrayList<>(pendingPrefix);
                    if (newPositions.size() > 1) {
                        newPath.addAll(newPositions.subList(1, newPositions.size()));
                    }
                    newIndex = pendingPrefix.size();
                }
                boolean spliced = newPath != newPositions;
                pendingPrefix = null;
                previousPathForFavoring = null;
                activeSnapshot = null;
                path = newPath;
                pathMovements = (!spliced && result.movements.size() == newPath.size() - 1)
                        ? result.movements : List.of();
                pathCosts = spliced ? null : cumulativeCostsOf(result, newPath.size());
                executionContext = captureCalculationContext(client, player);
                partialPath = result.partial;
                resetRetryBackoff();
                executor.onNewPath(newIndex, MoveGeometry.pathPos(client.world, player));
                asyncCanFallback = false;
                nodesExpanded = completion.nodesExpanded;
                statusText = partialPath ? ("沿部分路径前进（" + result.reason + "）") : "沿路径前进";
            } else {
                String reason = result == null ? "异步搜索失败" : result.reason;
                if (task == TaskType.BUILD) {
                    Log.LOGGER.info("[BuildSearch] failed mode={} reason={} target={} stand={} expanded={} timeoutMs={} player={}",
                            usedCache ? "async-cache" : "async-snapshot", reason, buildTargetText(), buildStandText(),
                            completion.nodesExpanded, searchTimeoutMillis(), MoveGeometry.shortPos(player.getBlockPos()));
                }
                if (asyncCanFallback) {
                    asyncCanFallback = false;
                    if (usedCache) {
                        asyncCacheFallback = true;
                        skipCacheViewForNextSearch = true;
                        Log.LOGGER.info("[PathAsync] cache view failed: reason={} error={} nodes={} -> snapshot fallback",
                                reason, completion.error, completion.nodesExpanded);
                        statusText = "缓存视图异步搜索失败（" + reason + "），改用世界快照...";
                        executor.releaseJump(client);
                        InputArbiter.clearMovement();
                        return;
                    }
                    asyncFallbackMode = true;
                    Log.LOGGER.info("[PathAsync] failed: reason={} error={} nodes={}",
                            reason, completion.error, completion.nodesExpanded);
                    statusText = "异步快照搜索失败（" + reason + "），改用主线程计算...";
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                if (fallbackMiningSearch(player, result, reason)) {
                    executor.releaseJump(client);
                    InputArbiter.clearMovement();
                    return;
                }
                calcFailedLastTick = true;
                lastSearchFailure = reason;
                statusText = failurePrefix() + reason;
                executor.releaseJump(client);
                InputArbiter.clearMovement();
                return;
            }
        }

        if (path == null || path.isEmpty()) {
            executor.releaseJump(client);
            InputArbiter.clearMovement();
            return;
        }

        // 4) 执行（走/跑酷/攀爬/游泳/下落/开门/挖掘/放置/立柱/垫脚）——委托 movement 包
        tickPreplan(client, player);
        // Soprano Baritone PathingBehavior：当前路径还在执行时也能把预规划好的下一段接上，
        // 只要执行器处于可安全取消的状态（暂停已在 tickStart 提前返回）；挖矿同样适用，
        // NextSegmentPlanner 会按 Goal.equals 校验目标，矿点列表变化会自动丢弃旧段。
        trySpliceLive(client, player);
        executor.execute(client, player);

        // 5) 路径刚被走完：优先拼接预规划好的下一段，避免“从玩家位置重新搜一遍”
        if (path == null && task != TaskType.NONE && !atGoal(player)) {
            trySplicePreplanned(client, player);
        }
    }

    /** 当前任务的单次寻路搜索外部安全兜底时长（真正终止由搜索内部时间预算负责）。 */
    private long searchTimeoutNanos() {
        long failureSafetyNanos = failureTimeoutMs() * 1_000_000L + SEARCH_TIMEOUT_MARGIN_NANOS;
        if (task == TaskType.MINE) {
            return Math.max(MINING_SEARCH_TIMEOUT_NANOS, failureSafetyNanos);
        }
        if (task == TaskType.BUILD) {
            // 内部 A* 已使用 searchTimeoutMs 作为 failure 预算并会返回 best-so-far 部分路径；
            // 外部兜底多留 500ms，避免抢在内部超时前强杀导致丢失部分路径。
            int timeoutMs = BuildPathingConfig.searchTimeoutMs > 0
                    ? BuildPathingConfig.searchTimeoutMs : BuildPathingConfig.DEFAULT_SEARCH_TIMEOUT_MS;
            timeoutMs = Math.max(BuildPathingConfig.MIN_SEARCH_TIMEOUT_MS,
                    Math.min(BuildPathingConfig.MAX_SEARCH_TIMEOUT_MS, timeoutMs));
            return ((long) timeoutMs + 500L) * 1_000_000L;
        }
        return failureSafetyNanos;
    }

    private static long buildTimeoutMsBuiltin() {
        int timeoutMs = BuildPathingConfig.searchTimeoutMs > 0
                ? BuildPathingConfig.searchTimeoutMs : BuildPathingConfig.DEFAULT_SEARCH_TIMEOUT_MS;
        return Math.max(BuildPathingConfig.MIN_SEARCH_TIMEOUT_MS,
                Math.min(BuildPathingConfig.MAX_SEARCH_TIMEOUT_MS, timeoutMs));
    }

    /** 普通搜索主超时（毫秒，按 PathingConfig 合法范围夹紧）。 */
    private static long primaryTimeoutMs() {
        long ms = PathingConfig.primaryTimeoutMS > 0L
                ? PathingConfig.primaryTimeoutMS : PathingConfig.DEFAULT_PRIMARY_TIMEOUT_MS;
        return Math.max(PathingConfig.MIN_PRIMARY_TIMEOUT_MS,
                Math.min(PathingConfig.MAX_PRIMARY_TIMEOUT_MS, ms));
    }

    /** 普通搜索失败超时（毫秒）。 */
    private static long failureTimeoutMs() {
        long ms = PathingConfig.failureTimeoutMS > 0L
                ? PathingConfig.failureTimeoutMS : PathingConfig.DEFAULT_FAILURE_TIMEOUT_MS;
        return Math.max(PathingConfig.MIN_FAILURE_TIMEOUT_MS,
                Math.min(PathingConfig.MAX_FAILURE_TIMEOUT_MS, ms));
    }

    /** 预规划（plan ahead）主超时（毫秒）。 */
    private static long planAheadPrimaryTimeoutMs() {
        long ms = PathingConfig.planAheadPrimaryTimeoutMS > 0L
                ? PathingConfig.planAheadPrimaryTimeoutMS
                : PathingConfig.DEFAULT_PLAN_AHEAD_PRIMARY_TIMEOUT_MS;
        return Math.max(PathingConfig.MIN_PLAN_AHEAD_PRIMARY_TIMEOUT_MS,
                Math.min(PathingConfig.MAX_PLAN_AHEAD_PRIMARY_TIMEOUT_MS, ms));
    }

    /** 预规划（plan ahead）失败超时（毫秒）。 */
    private static long planAheadFailureTimeoutMs() {
        long ms = PathingConfig.planAheadFailureTimeoutMS > 0L
                ? PathingConfig.planAheadFailureTimeoutMS
                : PathingConfig.DEFAULT_PLAN_AHEAD_FAILURE_TIMEOUT_MS;
        return Math.max(PathingConfig.MIN_PLAN_AHEAD_FAILURE_TIMEOUT_MS,
                Math.min(PathingConfig.MAX_PLAN_AHEAD_FAILURE_TIMEOUT_MS, ms));
    }

    private boolean isBuildSearchActive() {
        return task == TaskType.BUILD && (search != null || asyncSearchInFlight);
    }

    private String buildSearchMode() {
        if (search != null) {
            return syncSearchUsedCacheView ? "sync-cache" : "sync-live";
        }
        if (asyncSearchInFlight) {
            return asyncUsedCacheView ? "async-cache" : "async-snapshot";
        }
        return "none";
    }

    private String buildTargetText() {
        try {
            BlockPos pos = buildController.activeTargetPos();
            return pos == null ? "-" : MoveGeometry.shortPos(pos);
        } catch (RuntimeException e) {
            return "-";
        }
    }

    private String buildStandText() {
        try {
            BlockPos pos = buildController.activeStandPos();
            return pos == null ? "-" : MoveGeometry.shortPos(pos);
        } catch (RuntimeException e) {
            return "-";
        }
    }

    private long searchTimeoutMillis() {
        if (task == TaskType.BUILD) {
            return buildTimeoutMsBuiltin();
        }
        return searchTimeoutNanos() / 1_000_000L;
    }

    private void logBuildSearchAbort(String reason, ClientPlayerEntity player) {
        if (task != TaskType.BUILD || (search == null && !asyncSearchInFlight)) {
            return;
        }
        String mode = buildSearchMode();
        int nodes = nodesExpanded;
        if (asyncSearchInFlight && asyncSearch != null) {
            AsyncPathSearch.Progress progress = asyncSearch.getProgress();
            if (progress != null) {
                nodes = progress.nodesExpanded;
            }
        }
        Log.LOGGER.info("[BuildSearch] abort reason={} mode={} target={} stand={} expanded={} timeoutMs={} player={}",
                reason == null || reason.isBlank() ? "-" : reason, mode, buildTargetText(), buildStandText(),
                nodes, searchTimeoutMillis(), player == null ? "-" : MoveGeometry.shortPos(player.getBlockPos()));
    }

    /** 挖矿目标变化时回到快速搜索阶段（快速失败后才升级到完整 A*）。 */
    private void syncMiningSearchPhase() {
        List<BlockPos> anchors = anchorsOf(goal);
        if (anchors.isEmpty()) {
            return;
        }
        // Baritone MineProcess 每次刷新 GoalComposite；这里只要之前的主目标仍在目标集合中，
        // 就保留“已回退完整 A*”状态，避免列表轻微增删导致反复重置搜索阶段。
        if (this.miningSearchGoalAnchor == null || !anchors.contains(this.miningSearchGoalAnchor)) {
            this.miningSearchGoalAnchor = anchors.get(0).toImmutable();
            this.miningFallbackSearch = false;
            this.planner.reset();
        }
    }

    /**
     * 挖矿快速搜索失败 / 超时 / 只得到部分路径时，切换一次到完整 A*（完整移动类型 + 扩大包围盒）。
     *
     * @return {@code true} 表示已接管：调用方直接返回，下一 tick 用完整 A* 重新搜索
     */
    private boolean fallbackMiningSearch(ClientPlayerEntity player, PathSearch.Result result, String reason) {
        if (task != TaskType.MINE || this.miningFallbackSearch) {
            return false;
        }
        this.miningFallbackSearch = true;
        List<BlockPos> anchors = anchorsOf(goal);
        this.miningSearchGoalAnchor = anchors.isEmpty() ? null : anchors.get(0).toImmutable();
        this.search = null;
        this.timedSearch = null;
        this.searchStartNanos = 0L;
        this.asyncSearchInFlight = false;
        this.asyncSearchStartNanos = 0L;
        this.asyncCanFallback = false;
        this.asyncUsedCacheView = false;
        this.activeSnapshot = null;
        this.partialPath = false;
        this.planner.reset();
        Log.LOGGER.info("[MiningSearch] fast search -> full A* fallback: reason={} nodes={} partial={} player={}",
                reason, result == null ? -1 : result.nodesExpanded, result != null && result.partial,
                player == null ? "-" : MoveGeometry.shortPos(player.getBlockPos()));
        statusText = "挖掘快速搜索未通（" + reason + "），回退完整 A*...";
        return true;
    }

    /**
     * 区域挖掘中搜索只返回 1~2 个节点的部分路径：说明最近的已知目标被不可破坏方块完全封死，
     * 继续执行只会原地反复搜索。按寻路失败处理（拉黑最近目标并换下一个）。
     */
    private boolean isMiningPartialDeadEnd(ClientPlayerEntity player, PathSearch.Result result) {
        if (task != TaskType.MINE || result == null || !result.partial || player == null
                || !this.miningFallbackSearch || result.positions.size() > 1) {
            return false;
        }
        this.mineController.onPathFailed(player.getBlockPos());
        statusText = this.mineController.statusText();
        return true;
    }

    private boolean isSafeToCancel() {
        return executor.state().isSafeToCancel();
    }

    private BlockPos currentPathDest() {
        if (path != null && !path.isEmpty()) {
            return path.get(path.size() - 1);
        }
        return null;
    }

    private CalculationContext captureCalculationContext(MinecraftClient client, ClientPlayerEntity player) {
        try {
            CalculationContext captured = CalculationContext.capture(client.world, player, this::isThrowawayAllowed);
            CalculationContext context = applyTaskRuntimeOptions(captured, client.world);
            if (context != null && client.world != null) {
                long now = System.currentTimeMillis();
                context = context.withMoveFeedback(
                        this.failedMoves.snapshot(client.world, now),
                        this.swimStalls.snapshot(client.world, now));
            }
            return context;
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] CalculationContext capture failed: {}", e.toString());
            return null;
        }
    }

    /**
     * 按当前任务给冻结上下文叠加上下文级规则：
     * - MINE：独立破块惩罚/疾跑/游泳疾跑；
     * - BUILD：蓝图已正确完成的方块加入不可挖保护集合。
     * 缓存视图返回的上下文也必须经过这里，否则异步缓存搜索不会带上保护规则。
     */
    private CalculationContext applyTaskRuntimeOptions(CalculationContext context, ClientWorld world) {
        if (context == null) {
            return null;
        }
        if (task == TaskType.MINE) {
            return context
                    .withBreakBlockAdditionalPenalty(MineConfig.breakBlockAdditionalPenalty)
                    .withAllowSprint(MineConfig.allowSprint)
                    .withAllowSwimSprint(MineConfig.allowSwimSprint);
        }
        if (task == TaskType.BUILD) {
            // 建筑寻路独立档案：禁止疾跑/游泳疾跑/跑酷，并使用独立破块惩罚、放置/跳跃权重与启发式；
            // 清理临时方块时优先纯走路寻路（不规划额外挖块/搭桥），只有缺现成站位的垫柱方案才允许放置，
            // 避免清理阶段越规划越多的临时方块、以及无支撑立柱/搭桥路径造成反复重算。
            boolean cleaning = buildController.isCleaningUp();
            boolean cleanupScaffold = cleaning && buildController.cleanupNeedsScaffoldPath();
            boolean allowPlace = BuildPathingConfig.allowPlace && (!cleaning || cleanupScaffold);
            boolean allowBreak = BuildPathingConfig.allowBreak && !cleaning;
            int placeWeight = allowPlace ? BuildPathingConfig.placeWeight : 0;
            com.autobridge.path.cost.PathingOptions options = context.options().withBuildProfile(
                    allowPlace,
                    allowBreak,
                    BuildPathingConfig.breakBlockAdditionalPenalty,
                    BuildPathingConfig.jumpPenalty,
                    BuildPathingConfig.heuristicWeight,
                    placeWeight,
                    BuildPathingConfig.maxFallHeight);
            com.autobridge.build.BuilderCalculationContext builderContext =
                    buildController.builderCalculationContext();
            return context.withOptions(options).withBuilderRules(builderContext);
        }
        return context;
    }

    private CalculationContext applyMiningRuntimeOptions(CalculationContext context) {
        if (context == null || task != TaskType.MINE) {
            return context;
        }
        return context
                .withBreakBlockAdditionalPenalty(MineConfig.breakBlockAdditionalPenalty)
                .withAllowSprint(MineConfig.allowSprint)
                .withAllowSwimSprint(MineConfig.allowSwimSprint);
    }

    /**
     * 挖矿任务中，当前选中的资源类目标掉落物（原木/沙子/圆石/甘蔗/竹子）不能当搭路/垫脚方块，
     * 否则会刚捡起来就当成台阶放下，随后又被扫描成新目标挖掉，形成“放原木→挖原木”的死循环。
     * 其他任务与普通可放置方块不受影响。
     */
    /** 供建筑施工账本判断 detour 格是否仍在当前活动路径上（路径节点脚/头/跳跃三格覆盖）。 */
    public boolean isPositionOnActivePath(BlockPos pos) {
        if (pos == null || path == null || path.isEmpty()) {
            return false;
        }
        for (BlockPos node : path) {
            if (node != null && node.getX() == pos.getX() && node.getZ() == pos.getZ()
                    && pos.getY() >= node.getY() && pos.getY() <= node.getY() + 2) {
                return true;
            }
        }
        return false;
    }

    private boolean isThrowawayAllowed(ItemStack stack) {
        if (!PathBlockRules.isBridgePlaceable(stack)) {
            return false;
        }
        if (task == TaskType.MINE) {
            MineFilter activeFilter = this.mineController.filter();
            if (activeFilter != null && activeFilter.isReachResourceDrop(stack)) {
                return false;
            }
        }
        return true;
    }

    /** 由搜索结果取出“每个位置的累计代价”元数据；长度不匹配/拿不到时返回 {@code null}（前瞻自动降级）。 */
    private static double[] cumulativeCostsOf(PathSearch.Result result, int pathSize) {
        try {
            double[] costs = result.getCumulativeCosts();
            if (costs != null && costs.length == pathSize) {
                return costs;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private String failurePrefix() {
        if (task == TaskType.FOLLOW) {
            return "寻找跟随路径失败：";
        }
        if (task == TaskType.EXPLORE) {
            return "探索失败：";
        }
        if (task == TaskType.MINE) {
            return "挖掘寻路失败：";
        }
        return "无法到达：";
    }

    private boolean stopTask(String reason) {
        stop(reason);
        return false;
    }

    private void handleNoProcessCommand() {
        try {
            if (task == TaskType.EXPLORE) {
                if (exploreProcess.isDone()) {
                    stop(exploreDoneMessage());
                } else {
                    stop("探索结束");
                }
            } else if (task == TaskType.FOLLOW) {
                stop("跟随目标丢失");
            } else if (task == TaskType.GOTO) {
                stop("无目标");
            } else if (task == TaskType.MINE) {
                stop(mineDoneMessage());
            } else if (task == TaskType.BUILD) {
                stop(buildController.finishMessage().isEmpty() ? "建筑施工结束" : buildController.finishMessage());
            } else {
                stop("任务结束");
            }
        } catch (RuntimeException e) {
            stop("任务结束");
        }
    }

    private String exploreDoneMessage() {
        try {
            int dist = exploreProcess.getCompletedChunkDistance();
            int failures = exploreProcess.getFailureCount();
            if (failures > 0) {
                return "探索结束（失败 " + failures + " 次，已扫半径 " + dist + " 区块）";
            }
            return "探索完成（已扫半径 " + dist + " 区块）";
        } catch (RuntimeException e) {
            return "探索完成";
        }
    }

    private String mineDoneMessage() {
        try {
            MineController.Progress p = this.mineController.getProgress();
            if (p != null) {
                if (p.mined() > 0 && p.failures() > 0) {
                    return "挖掘结束（已挖 " + p.mined() + " 个，失败 " + p.failures() + " 次）";
                }
                if (p.mined() > 0) {
                    return "挖掘完成（已挖 " + p.mined() + " 个）";
                }
                if (p.failures() > 0) {
                    return "挖掘结束（失败 " + p.failures() + " 次）";
                }
            }
        } catch (RuntimeException ignored) {
        }
        return "挖掘结束";
    }

    private void resetStuckAction() {
        lastActionSignature = "";
        stuckActionTicks = 0;
        lastStuckActionMillis = 0L;
        stuckAnchorValid = false;
    }

    /**
     * 长时间停留在同一个动作（瞄准放置面、拆除、开箱、沿路径移动等）时中断当前动作并安排重试。
     * 动作签名同时包含脚部位置、状态文本与任务进度；正常移动/施工推进都会自然重置计时。
     */
    private boolean tickLongActionWatchdog(MinecraftClient client, ClientPlayerEntity player) {
        if (task == TaskType.NONE || paused || client == null || player == null
                || client.world == null || client.currentScreen != null
                || !player.isAlive()
                || player.isTouchingWater() || player.isInLava()
                || Services.isBridging()) {
            resetStuckAction();
            return false;
        }
        if (task == TaskType.BUILD && buildController.isWaiting()) {
            // 施工控制器正在内部冷却/重评估等待：由 BuildController 的 tick 计时器负责重试，
            // 看门狗不累计也不触发 PathRetry（避免 10~30s 停顿与重试风暴）。
            resetStuckAction();
            return false;
        }
        if (task == TaskType.BUILD && isBuildSearchActive()) {
            // 主动搜索（同步分片/异步快照）期间节点数持续增长，但施工状态/目标/站位签名不变；
            // 搜索本身由 searchTimeoutNanos() 限时，不能按“长时间停留同一动作”被看门狗反复打断。
            resetStuckAction();
            return false;
        }
        long nowMillis = System.currentTimeMillis();
        if (lastStuckActionMillis > 0L && nowMillis - lastStuckActionMillis > 400L) {
            // 界面/暂停/补给子流程期间 tickTask 没有连续运行：重新开始计时，避免恢复后误判。
            resetStuckAction();
        }
        lastStuckActionMillis = nowMillis;
        String signature = currentActionSignature(player);
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        boolean moved = false;
        if (stuckAnchorValid) {
            double mdx = px - stuckAnchorX;
            double mdz = pz - stuckAnchorZ;
            moved = mdx * mdx + mdz * mdz > 0.64D || Math.abs(py - stuckAnchorY) > 1.5D;
        }
        if (!signature.equals(lastActionSignature) || moved || !stuckAnchorValid) {
            lastActionSignature = signature;
            stuckActionTicks = 0;
            stuckAnchorX = px;
            stuckAnchorY = py;
            stuckAnchorZ = pz;
            stuckAnchorValid = true;
        } else {
            stuckActionTicks++;
        }
        int watchdogTicks = (task == TaskType.BUILD && buildController.isCleaningUp())
                ? 100 : LONG_ACTION_STUCK_TICKS;
        if (stuckActionTicks < watchdogTicks) {
            return false;
        }
        String shortStatus = statusText == null ? "" : statusText.replace('\n', ' ');
        if (shortStatus.length() > 70) {
            shortStatus = shortStatus.substring(0, 70);
        }
        String reason = "长时间停留在动作：" + shortStatus;
        Log.LOGGER.info("[Watchdog] long-action task={} ticks={} player={} status={}",
                task, stuckActionTicks, MoveGeometry.shortPos(player.getBlockPos()), shortStatus);
        resetStuckAction();
        if (task == TaskType.BUILD) {
            try {
                if (buildController.isWorking()) {
                    buildController.interruptStuckAction(client, player, "动作过久");
                }
                // PATHING 状态由下面的 scheduleRetry -> buildController.onPathFailed 统一处理一次，避免重复换站位。
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Watchdog] interrupt stuck action failed: {}", e.toString());
            }
        } else if (task == TaskType.MINE) {
            try {
                mineController.cancelAction();
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Watchdog] interrupt stuck action failed: {}", e.toString());
            }
        }
        scheduleRetry(client, player, reason);
        return true;
    }

    private String currentActionSignature(ClientPlayerEntity player) {
        StringBuilder sb = new StringBuilder(96);
        sb.append(task.name());
        if (task == TaskType.BUILD) {
            try {
                BuildController.Progress p = buildController.progress();
                sb.append('|').append(p.state())
                        .append('|').append(p.placed())
                        .append('|').append(p.broken())
                        .append('|').append(p.alreadyOk())
                        .append('|').append(p.skipped())
                        .append('|').append(p.target() == null ? "-" : p.target().toShortString());
            } catch (RuntimeException ignored) {
            }
        } else {
            sb.append('|').append(statusText == null ? "" : statusText);
        }
        if (task == TaskType.MINE) {
            try {
                sb.append('|').append(mineController.mined())
                        .append('|').append(mineController.discovered());
            } catch (RuntimeException ignored) {
            }
        }
        return sb.toString();
    }

    private void scheduleRetry(MinecraftClient client, ClientPlayerEntity player, String reason) {
        if (task == TaskType.NONE) {
            return;
        }
        resetStuckAction();
        if (task == TaskType.BUILD) {
            String abortReason = reason == null || reason.isBlank()
                    ? (lastSearchFailure == null || lastSearchFailure.isBlank() ? "路径不可达" : lastSearchFailure)
                    : reason;
            logBuildSearchAbort(abortReason, player);
        }
        if (task == TaskType.BUILD && player != null) {
            // 建筑在局部重算/执行器卡住后先让施工控制器换站位或换目标，
            // 避免对同一个不可达站位周期性重复打包快照与搜索。
            try {
                this.buildController.onPathFailed(player.getBlockPos());
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Build] onPathFailed from retry failed: {}", e.toString());
            }
        }
        if (asyncSearch != null && asyncSearch.isRunning()) {
            asyncSearch.cancel();
        }
        asyncSearchInFlight = false;
        asyncSearchStartNanos = 0L;
        activeSnapshot = null;
        search = null;
        timedSearch = null;
        searchStartNanos = 0L;
        path = null;
        pathMovements = List.of();
        pathCosts = null;
        executionContext = null;
        pendingPrefix = null;
        previousPathForFavoring = null;
        partialPath = false;
        planner.reset();
        stopExecutionActions(client);
        executor.releaseJump(client);
        InputArbiter.clearMovement();
        InputArbiter.setSprinting(false);
        SmoothAim.releasePrecise();
        ExecutionState st = executor.state();
        st.localReplans = 0;
        st.replanStreak = 0;
        st.pathIndex = 0;
        st.segmentIndex = -1;
        st.phase = ExecutionState.Phase.IDLE;
        st.stuckTicks = 0;
        st.lastPos = null;
        st.stuckAnchorValid = false;
        st.ticksAway = 0;
        st.backtracks = 0;
        st.resetSegmentClock();
        calcFailedLastTick = false;
        String r = reason == null || reason.isBlank()
                ? (lastSearchFailure == null || lastSearchFailure.isBlank() ? "路径不可达" : lastSearchFailure)
                : reason;
        long now = System.currentTimeMillis();
        retryReason = r;
        if (task == TaskType.BUILD && buildController.isWaiting()) {
            // onPathFailed 已让施工控制器进入内部冷却等待：清掉旧路径/执行器态后把节奏交还给
            // BuildController.tickSession 的等待计时器，不额外暂停 1~4 秒，也不累计寻路重试次数。
            nextRetryAtMillis = 0L;
            statusText = buildController.statusText();
            Log.LOGGER.info("[PathRetry] task={} deferred-to-build-wait reason={} player={}",
                    task, r, player == null ? "-" : MoveGeometry.shortPos(player.getBlockPos()));
            return;
        }
        if (task == TaskType.BUILD && buildController.hasActivePathStand()) {
            // onPathFailed 已切换到下一个施工/清理站位：下一 tick 直接为新站位重新搜索，
            // 不再暂停 1~4 秒，也避免对旧站位重复发起同一个不可达目标。
            nextRetryAtMillis = 0L;
            retryReason = r;
            statusText = buildController.statusText();
            Log.LOGGER.info("[PathRetry] task=BUILD deferred-to-next-stand reason={} target={} stand={} player={}",
                    r, buildTargetText(), buildStandText(),
                    player == null ? "-" : MoveGeometry.shortPos(player.getBlockPos()));
            return;
        }
        retryAttempt++;
        long delay = retryDelayMillis(retryAttempt);
        nextRetryAtMillis = now + delay;
        statusText = "寻路失败（" + r + "），" + ((delay + 999L) / 1000L)
                + " 秒后自动重试（第 " + retryAttempt + " 次）";
        Log.LOGGER.info("[PathRetry] task={} attempt={} delayMs={} reason={} player={}",
                task, retryAttempt, delay, r,
                player == null ? "-" : MoveGeometry.shortPos(player.getBlockPos()));
    }

    private static long retryDelayMillis(int attempt) {
        return Math.min(5000L, 1000L * (1L << Math.min(2, Math.max(0, attempt - 1))));
    }

    private void resetRetryBackoff() {
        retryAttempt = 0;
        retryReason = "";
        nextRetryAtMillis = 0L;
    }

    private String cancelReason(boolean calcFailed) {
        if (task == TaskType.MINE) {
            if (!calcFailed) {
                return mineDoneMessage();
            }
            try {
                String note = this.mineController.statusText();
                if (note != null && !note.isEmpty()) {
                    return note;
                }
            } catch (RuntimeException ignored) {
            }
            return "挖掘寻路失败：" + lastSearchFailure;
        }
        if (task == TaskType.EXPLORE) {
            try {
                if (exploreProcess.isDone()) {
                    return exploreDoneMessage();
                }
            } catch (RuntimeException ignored) {
            }
            return calcFailed ? ("探索失败：" + lastSearchFailure) : "探索结束";
        }
        if (task == TaskType.FOLLOW) {
            return calcFailed ? ("寻找跟随路径失败：" + lastSearchFailure) : "跟随目标丢失";
        }
        if (task == TaskType.GOTO) {
            return calcFailed ? ("无法到达：" + lastSearchFailure) : "已到达目的地";
        }
        return calcFailed ? ("寻路失败：" + lastSearchFailure) : "任务结束";
    }

    private boolean applyPathingCommand(MinecraftClient client, ClientPlayerEntity player,
                                        PathingCommand command, boolean calcFailed) {
        PathingCommandType type = command.getCommandType();
        Goal newGoal = command.getGoal();
        switch (type) {
            case SET_GOAL_AND_PATH -> {
                if (newGoal != null) {
                    goal = newGoal;
                }
            }
            case REVALIDATE_GOAL_AND_PATH -> {
                if (newGoal == null) {
                    return true;
                }
                boolean changed = !newGoal.equals(goal);
                goal = newGoal;
                if (!changed) {
                    return true;
                }
                if (task == TaskType.FOLLOW) {
                    if (isSafeToCancel()
                            && path != null && !path.isEmpty()
                            && !newGoal.isInGoal(path.get(path.size() - 1))
                            && followCooldown <= 0) {
                        path = null;
                        pathMovements = List.of();
                        pathCosts = null;
                        executionContext = null;
                        executor.state().pathIndex = 0;
                        executor.state().segmentIndex = -1;
                        executor.state().resetSegmentClock();
                        previousPathForFavoring = null;
                        partialPath = false;
                        planner.reset();
                        statusText = "目标移动，重新计算路径...";
                    }
                } else if (isSafeToCancel()
                        && path != null && !path.isEmpty()
                        && !newGoal.isInGoal(path.get(path.size() - 1))) {
                    clearPathAndSearch(client);
                    statusText = "目标变化，重新计算路径...";
                }
            }
            case FORCE_REVALIDATE_GOAL_AND_PATH -> {
                if (newGoal == null) {
                    if (!isSafeToCancel()) {
                        return true;
                    }
                    clearPathAndSearch(client);
                    return stopTask("目标失效");
                }
                boolean invalidated = ProcessManager.forceRevalidateGoal(newGoal, goal, currentPathDest())
                        || ProcessManager.revalidateGoal(newGoal, goal, currentPathDest());
                if (invalidated) {
                    if (!isSafeToCancel()) {
                        return true;
                    }
                    clearPathAndSearch(client);
                    goal = newGoal;
                    statusText = "重新计算路径...";
                } else {
                    goal = newGoal;
                }
            }
            case CANCEL_AND_SET_GOAL -> {
                if (newGoal == null) {
                    if (isSafeToCancel()) {
                        clearPathAndSearch(client);
                    }
                    return stopTask("目标已取消");
                }
                goal = newGoal;
                if (isSafeToCancel()) {
                    clearPathAndSearch(client);
                }
            }
            case SET_GOAL_AND_PAUSE -> {
                if (newGoal != null) {
                    goal = newGoal;
                }
                if (isSafeToCancel()) {
                    clearPathAndSearch(client);
                }
                InputArbiter.clearMovement();
                executor.releaseJump(client);
                return false;
            }
            case REQUEST_PAUSE -> {
                InputArbiter.clearMovement();
                // 建筑施工本地阶段由 BuildController 自己控制起跳（例如把方块放到脚下），
                // 这里不能把施工控制器按住的跳跃键松开，否则起跳放置永远不会生效。
                if (!(task == TaskType.BUILD && buildController.isWorking())) {
                    executor.releaseJump(client);
                }
                return false;
            }
            case SET_GOAL -> {
                goal = newGoal;
                if (goal == null) {
                    return stopTask("任务结束");
                }
            }
            case CANCEL -> {
                return stopTask(cancelReason(calcFailed));
            }
            default -> {
            }
        }
        return true;
    }

    private void clearPathAndSearch(MinecraftClient client) {
        if (task == TaskType.BUILD) {
            logBuildSearchAbort("clear-path", client == null ? null : client.player);
        }
        stopExecutionActions(client);
        path = null;
        pathMovements = List.of();
        pathCosts = null;
        executionContext = null;
        partialPath = false;
        pendingPrefix = null;
        previousPathForFavoring = null;
        search = null;
        if (asyncSearch != null && asyncSearch.isRunning()) {
            asyncSearch.cancel();
        }
        asyncSearchInFlight = false;
        this.asyncSearchStartNanos = 0L;
        this.timedSearch = null;
        this.searchStartNanos = 0L;
        asyncCanFallback = false;
        activeSnapshot = null;
        asyncUsedCacheView = false;
        syncSearchUsedCacheView = false;
        planner.reset();
        executor.state().pathIndex = 0;
        executor.state().segmentIndex = -1;
        executor.state().resetSegmentClock();
    }

    private void updateTaskLabelFromProcess() {
        try {
            if (task == TaskType.EXPLORE) {
                taskLabel = "区域探索";
                return;
            }
            if (task == TaskType.MINE) {
                taskLabel = "区域挖掘";
                return;
            }
            String display = processManager.getDisplayName();
            if (display != null && !display.isEmpty()) {
                taskLabel = display;
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void handleExploreArrival(MinecraftClient client, ClientPlayerEntity player) {
        clearPathAndSearch(client);
        InputArbiter.clearMovement();
        if (player != null) {
            try {
                WorldCacheService.getInstance().markExplored(player.getBlockX() >> 4, player.getBlockZ() >> 4);
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[Pathing] markExplored failed: {}", e.toString());
            }
        }
        statusText = "已到达探索目标，等待下一目标...";
    }

    /**
     * 区域挖掘到达目标点：站定后由挖掘控制器驱动竖挖/等待掉落物。
     * 保留当前路径与 breaker 进度，只清移动输入；目标变化时由下一 tick 的寻路命令自然触发重算。
     */
    private void handleMineArrival(MinecraftClient client, ClientPlayerEntity player) {
        executor.releaseJump(client);
        executor.settleCompletedActions(client, player);
        // 到达 GoalNear 范围内时挖掘控制器接手破坏目标；若执行器还残留“不可中断动作”状态
        // （例如刚好在放置垫脚方块/立柱途中达标），isSafeToCancel() 会一直是 false，
        // 导致 tickShaftMining 永远不开始动作、HUD 停在“到达目标”。这里清理掉这类残留状态。
        if (!this.mineController.isShaftMining() && !isSafeToCancel()) {
            executor.stopExecutionActions(client);
            Log.LOGGER.info("[Mining] cleared stale executor action at arrival player={}",
                    MoveGeometry.shortPos(MoveGeometry.pathPos(client.world, player)));
        }
        InputArbiter.setMovement(0.0F, 0.0F);
        InputArbiter.setSprinting(false);
        try {
            this.mineController.onArrivedAtGoal(client, player);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Mining] arrival action failed: {}", e.toString());
        }
        statusText = this.mineController.statusText();
    }

    /** 自动补给到达补给箱：清理路径后交给补给控制器开始开箱流程。 */
    private void handleSupplyArrival(MinecraftClient client, ClientPlayerEntity player) {
        if (path != null || search != null || asyncSearchInFlight) {
            clearPathAndSearch(client);
        }
        executor.releaseJump(client);
        InputArbiter.setMovement(0.0F, 0.0F);
        InputArbiter.setSprinting(false);
        try {
            this.supplyController.onArrived(client, player);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Supply] arrival failed: {}", e.toString());
        }
        statusText = this.supplyController.statusText();
    }

    /** 建筑施工到达施工站位/补给箱：交给 BuildController 的对应阶段。 */
    private void handleBuildArrival(MinecraftClient client, ClientPlayerEntity player) {
        if (!buildController.isPathingArrival(player)) {
            return;
        }
        if (path != null || search != null || asyncSearchInFlight) {
            clearPathAndSearch(client);
        }
        executor.releaseJump(client);
        InputArbiter.setMovement(0.0F, 0.0F);
        InputArbiter.setSprinting(false);
        try {
            this.buildController.onArrived(client, player);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Build] arrival failed: {}", e.toString());
        }
        statusText = this.buildController.statusText();
    }

    private static BlockPos anchorOf(Goal targetGoal) {
        if (targetGoal instanceof GoalBlock gb) {
            return new BlockPos(gb.getX(), gb.getY(), gb.getZ());
        }
        if (targetGoal instanceof GoalNear gn) {
            return new BlockPos(gn.getX(), gn.getY(), gn.getZ());
        }
        if (targetGoal instanceof GoalSurfaceXZ surfaceGoal) {
            return surfaceGoal.hasPreferredY()
                    ? new BlockPos(surfaceGoal.getX(), surfaceGoal.getPreferredY(), surfaceGoal.getZ())
                    : null;
        }
        if (targetGoal instanceof com.autobridge.path.model.GoalTwoBlocks g2) {
            return new BlockPos(g2.getX(), g2.getY(), g2.getZ());
        }
        if (targetGoal instanceof com.autobridge.path.model.GoalThreeBlocks g3) {
            return new BlockPos(g3.getX(), g3.getY(), g3.getZ());
        }
        if (targetGoal instanceof com.autobridge.path.model.GoalComposite composite) {
            for (Goal sub : composite.getGoals()) {
                BlockPos anchor = anchorOf(sub);
                if (anchor != null) {
                    return anchor;
                }
            }
        }
        return null;
    }

    /** 展开目标里的全部坐标锚点（GoalComposite 多矿点目标用；去重保持顺序）。 */
    private static List<BlockPos> anchorsOf(Goal targetGoal) {
        List<BlockPos> out = new ArrayList<>();
        collectAnchors(targetGoal, out);
        return out;
    }

    private static void collectAnchors(Goal targetGoal, List<BlockPos> out) {
        if (targetGoal == null) {
            return;
        }
        if (targetGoal instanceof com.autobridge.path.model.GoalComposite composite) {
            for (Goal sub : composite.getGoals()) {
                collectAnchors(sub, out);
            }
            return;
        }
        BlockPos anchor = anchorOf(targetGoal);
        if (anchor != null && !out.contains(anchor)) {
            out.add(anchor);
        }
    }

    private BlockPos goalAnchor() {
        return anchorOf(goal);
    }

    /**
     * 模仿 Baritone 的 {@code simplifyUnloadedYCoord}：远处目标所在区块尚未加载时先把目标降为
     * {@link GoalXZ}，先朝目标 XZ 方向算出到当前已加载/已缓存边界的部分路径；等玩家走近、
     * 目标区块加载后再按原来的 3D 目标（精确 Y）继续。
     */
    private Goal simplifyGoalForView(PathWorldView view, Goal targetGoal) {
        if (view == null || targetGoal == null) {
            return targetGoal;
        }
        if (targetGoal instanceof GoalSurfaceXZ) {
            return targetGoal; // 地表目标本身已按 X/Z + 搜索期地表过滤，不再降级成纯 GoalXZ
        }
        if (!(targetGoal instanceof GoalBlock) && !(targetGoal instanceof GoalNear)) {
            return targetGoal;
        }
        BlockPos anchor = anchorOf(targetGoal);
        if (anchor == null) {
            return targetGoal;
        }
        if (view.isChunkLoaded(anchor.getX() >> 4, anchor.getZ() >> 4)) {
            return targetGoal;
        }
        if (this.surfaceNavigation && task == TaskType.GOTO) {
            return new GoalSurfaceXZ(anchor.getX(), anchor.getZ(), anchor.getY());
        }
        return new GoalXZ(anchor.getX(), anchor.getZ());
    }

    /** 缓存视图能接手搜索的最低要求：包含起点所在区块；目标可以在视图外，由部分路径分段推进。 */
    private static boolean cachedViewContainsStart(CachedPathWorldView view, BlockPos start) {
        return view != null && start != null && view.containsChunk(start.getX() >> 4, start.getZ() >> 4);
    }

    /** 找到目标列中目标 Y 下方最近的可站立脚部方块（目标在空中的精确坐标时，先走到这一列底部）。 */
    private static BlockPos findTargetColumnGround(ClientWorld world, BlockPos target) {
        if (world == null || target == null) {
            return null;
        }
        if (!world.getChunkManager().isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)) {
            return null;
        }
        boolean allowDoors = PathingConfig.allowOpenDoors;
        int bottom = world.getBottomY();
        for (int supportY = target.getY() - 1; supportY >= bottom; supportY--) {
            BlockPos support = new BlockPos(target.getX(), supportY, target.getZ());
            if (!PathBlockRules.canWalkOn(world, support)) {
                continue;
            }
            BlockPos feet = support.up();
            if (PathBlockRules.canWalkThrough(world, feet, allowDoors)
                    && PathBlockRules.canWalkThrough(world, feet.up(), allowDoors)) {
                return feet;
            }
        }
        return null;
    }

    private static boolean canClearOrBreak(ClientWorld world, BlockPos pos, boolean allowDoors,
                                            boolean allowBreak) {
        return PathBlockRules.canWalkThrough(world, pos, allowDoors)
                || (allowBreak && PathBlockRules.canBreak(world, pos));
    }

    /** 从 fromFeet 这一列连续垫脚到 target 是否可行（每步脚下可替换、目标脚/头可通行或可挖）。 */
    private static boolean canPillarColumn(ClientWorld world, BlockPos fromFeet, BlockPos target,
                                            boolean allowPlace, boolean allowBreak) {
        if (world == null || fromFeet == null || target == null) {
            return false;
        }
        if (!allowPlace) {
            return false;
        }
        if (fromFeet.getX() != target.getX() || fromFeet.getZ() != target.getZ()) {
            return false;
        }
        if (target.getY() <= fromFeet.getY()) {
            return false;
        }
        boolean allowDoors = PathingConfig.allowOpenDoors;
        for (int y = fromFeet.getY(); y < target.getY(); y++) {
            BlockPos feet = new BlockPos(target.getX(), y, target.getZ());
            if (!PathBlockRules.isReplaceable(world.getBlockState(feet))) {
                return false;
            }
            BlockPos next = feet.up();
            if (!canClearOrBreak(world, next, allowDoors, allowBreak)
                    || !canClearOrBreak(world, next.up(), allowDoors, allowBreak)) {
                return false;
            }
        }
        return true;
    }

    /** 当前任务是否允许连续垫脚上搭（BUILD 读取施工专用放置开关，其余读取普通寻路配置）。 */
    private boolean goalPillarAllowed() {
        if (task == TaskType.BUILD) {
            return BuildPathingConfig.allowPlace && !buildController.isCleaningUp()
                    && BuildPathingConfig.placeWeight > 0;
        }
        return PathingConfig.allowPlace && PathingConfig.placeWeight > 0;
    }

    /** 当前任务是否允许为直接上搭清障破坏。 */
    private boolean goalBreakAllowed() {
        if (task == TaskType.BUILD) {
            return BuildPathingConfig.allowBreak && !buildController.isCleaningUp();
        }
        return PathingConfig.allowBreak;
    }

    /**
     * 若当前 GOTO 目标仍是未解析的地表目标且目标区块已加载，则在目标附近解析真实可站立地表落点，
     * 更新 GotoProcess/PathController 目标；若旧路径/搜索已不匹配则清掉重算。
     */
    private void updateSurfaceGoal(MinecraftClient client) {
        if (!surfaceNavigation || task != TaskType.GOTO || client == null
                || client.world == null || !(goal instanceof GoalSurfaceXZ surfaceGoal)) {
            return;
        }
        final ClientWorld world = client.world;
        final int tx = surfaceGoal.getX();
        final int tz = surfaceGoal.getZ();
        if (!world.getChunkManager().isChunkLoaded(tx >> 4, tz >> 4)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < nextSurfaceResolveAtMillis) {
            return;
        }
        final BlockPos resolved = SurfaceNavigation.resolveTarget(world, tx, tz,
                PathingConfig.allowOpenDoors, PathingConfig.allowSwimming);
        if (resolved == null) {
            nextSurfaceResolveAtMillis = now + 500L;
            statusText = "目标附近没有可站立的表面落点";
            return;
        }
        nextSurfaceResolveAtMillis = 0L;
        try {
            gotoProcess.setSurfaceTarget(resolved);
            goal = gotoProcess.getGoal();
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Surface] resolve goal failed: {}", e.toString());
            return;
        }
        surfaceNavigation = true;
        taskLabel = "前往地表 (" + resolved.getX() + ", " + resolved.getY() + ", " + resolved.getZ() + ")";
        boolean pathMatches = path != null && !path.isEmpty() && goal.isInGoal(path.get(path.size() - 1));
        if (!pathMatches || search != null || asyncSearchInFlight) {
            clearPathAndSearch(client);
            statusText = "地表落点已解析，重新规划路径...";
        }
        Log.LOGGER.info("[Surface] target resolved ({}, {}) -> ({}, {}, {})", tx, tz,
                resolved.getX(), resolved.getY(), resolved.getZ());
    }

    /**
     * 精确目标在空中（例如 /navigate 指定目标列的半空 Y）时：若该列底部可以连续垫脚到目标，
     * 搜索阶段先把目标改成该列的地面脚部方块；到达后再由 {@link #tryStartDirectPillar} 连续上搭。
     */
    private Goal effectiveSearchGoal(ClientWorld world, ClientPlayerEntity player, Goal current) {
        if (task == TaskType.MINE) {
            return current; // 挖矿目标由 MineController.coalesce 决定，不做“改到列底再上搭”改写
        }
        if (this.surfaceNavigation && task == TaskType.GOTO) {
            return current; // 地表目标不做“改到列底再上搭”转换（水面/屋顶/洞穴逻辑均不适用）
        }
        if (!(current instanceof GoalBlock gb)) {
            return current;
        }
        if (!goalPillarAllowed()) {
            return current;
        }
        BlockPos target = new BlockPos(gb.getX(), gb.getY(), gb.getZ());
        BlockPos ground = findTargetColumnGround(world, target);
        if (ground == null || ground.getY() >= target.getY()) {
            return current;
        }
        if (player != null && player.getBlockX() == target.getX() && player.getBlockZ() == target.getZ()
                && MoveGeometry.pathPos(world, player).getY() < target.getY()) {
            // 已在目标列：交给 tryStartDirectPillar；失败则保持原目标走常规寻路
            return current;
        }
        if (!canPillarColumn(world, ground, target, goalPillarAllowed(), goalBreakAllowed())) {
            return current;
        }
        return new GoalBlock(ground.getX(), ground.getY(), ground.getZ());
    }

    /** 已站在目标列正下方时，直接生成垂直上搭路径（不依赖 A* 在空目标附近盲搜）。 */
    private boolean tryStartDirectPillar(MinecraftClient client, ClientPlayerEntity player) {
        if (!(goal instanceof GoalBlock gb) || client.world == null) {
            return false;
        }
        BlockPos target = new BlockPos(gb.getX(), gb.getY(), gb.getZ());
        BlockPos feet = MoveGeometry.pathPos(client.world, player);
        if (feet.getX() != target.getX() || feet.getZ() != target.getZ() || target.getY() <= feet.getY()) {
            return false;
        }
        if (!canPillarColumn(client.world, feet, target, goalPillarAllowed(), goalBreakAllowed())) {
            return false;
        }
        CalculationContext context = captureCalculationContext(client, player);
        if (context != null && !context.hasThrowaway()) {
            return false;
        }
        List<BlockPos> pillar = new ArrayList<>(target.getY() - feet.getY() + 1);
        pillar.add(feet);
        for (int y = feet.getY() + 1; y <= target.getY(); y++) {
            pillar.add(new BlockPos(target.getX(), y, target.getZ()));
        }
        search = null;
        pendingPrefix = null;
        previousPathForFavoring = null;
        path = pillar;
        pathMovements = List.of();
        pathCosts = null;
        executionContext = context;
        partialPath = false;
        planner.reset();
        executor.onNewPath(1, feet);
        statusText = "直线上搭 → (" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ")";
        Log.LOGGER.info("[Pathing] direct pillar column=({},{}) fromY={} toY={}",
                target.getX(), target.getZ(), feet.getY(), target.getY());
        return true;
    }

    private PathSearch createPathSearch(PathWorldView view, ClientPlayerEntity player, BlockPos start,
                                        Goal searchGoal, CalculationContext context) {
        return createPathSearch(view, player, start, searchGoal, context, false);
    }

    private PathSearch createPathSearch(PathWorldView view, ClientPlayerEntity player, BlockPos start,
                                        Goal searchGoal, CalculationContext context, boolean planAhead) {
        Goal effectiveGoal = simplifyGoalForView(view, searchGoal);
        long primaryMs = planAhead ? planAheadPrimaryTimeoutMs() : primaryTimeoutMs();
        long failureMs = planAhead ? planAheadFailureTimeoutMs() : failureTimeoutMs();
        List<BlockPos> previousPath = previousPathForFavoring();
        try {
            if (task == TaskType.MINE) {
                List<BlockPos> miningTargets = anchorsOf(effectiveGoal);
                if (!miningTargets.isEmpty()) {
                    BlockPos target = miningTargets.get(0);
                    // 挖矿特调 A* 使用独立的破块额外惩罚与疾跑/游泳疾跑开关，不影响普通寻路
                    CalculationContext miningContext = applyMiningRuntimeOptions(context);
                    PurePathSearch.Options options = this.miningFallbackSearch
                            ? MiningSearchOptions.full(miningContext, start, miningTargets,
                                    PathingConfig.maxSearchNodes, PathingConfig.maxFallHeight,
                                    com.autobridge.mining.MineConfig.miningSearchWeight)
                            : MiningSearchOptions.fast(miningContext, start, miningTargets,
                                    PathingConfig.maxFallHeight,
                                    com.autobridge.mining.MineConfig.miningSearchWeight);
                    // GoalComposite 多候选目标时不做单目标走廊裁剪（否则会切掉其它矿点），
                    // 单目标时沿用现有走廊裁剪配置。
                    boolean miningCorridorPruning = PathingConfig.corridorPruning && miningTargets.size() <= 1;
                    return new PathSearch(view, start, effectiveGoal, options, miningContext,
                            previousPath, miningCorridorPruning ? target : null, miningCorridorPruning,
                            primaryMs, failureMs);
                }
            }
            if (task == TaskType.BUILD) {
                boolean cleaning = buildController.isCleaningUp();
                int maxNodes = cleaning
                        ? Math.min(BuildPathingConfig.maxSearchNodes, BuildController.CLEANUP_MAX_SEARCH_NODES)
                        : BuildPathingConfig.maxSearchNodes;
                boolean buildCorridorPruning = BuildPathingConfig.corridorPruning;
                BlockPos corridorTarget = buildCorridorPruning ? anchorOf(effectiveGoal) : null;
                int configuredBuildTimeoutMs = BuildPathingConfig.searchTimeoutMs > 0
                        ? BuildPathingConfig.searchTimeoutMs : BuildPathingConfig.DEFAULT_SEARCH_TIMEOUT_MS;
                long buildTimeoutMs = Math.max(BuildPathingConfig.MIN_SEARCH_TIMEOUT_MS,
                        Math.min(BuildPathingConfig.MAX_SEARCH_TIMEOUT_MS, configuredBuildTimeoutMs));
                return new PathSearch(view, start, effectiveGoal,
                        maxNodes,
                        BuildPathingConfig.maxFallHeight,
                        context, previousPath, corridorTarget, buildCorridorPruning,
                        buildTimeoutMs, buildTimeoutMs);
            }
            boolean corridorPruning = PathingConfig.corridorPruning;
            BlockPos corridorTarget = corridorPruning ? anchorOf(effectiveGoal) : null;
            boolean surfaceMode = this.surfaceNavigation && task == TaskType.GOTO;
            return new PathSearch(view, start, effectiveGoal,
                    PathingConfig.maxSearchNodes,
                    PathingConfig.maxFallHeight,
                    context, previousPath, corridorTarget, corridorPruning,
                    primaryMs, failureMs, surfaceMode);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] PathSearch construct failed: {}", e.toString());
            return null;
        }
    }

    /** 冻结当前执行路径（或刚被局部重算替换掉的旧路径）作为本次搜索的上一路径偏好快照。 */
    private List<BlockPos> previousPathForFavoring() {
        if (this.path != null && !this.path.isEmpty()) {
            return List.copyOf(this.path);
        }
        if (this.previousPathForFavoring != null && !this.previousPathForFavoring.isEmpty()) {
            return this.previousPathForFavoring;
        }
        return List.of();
    }

    private PathSearch createSyncSearch(MinecraftClient client, ClientPlayerEntity player, Goal searchGoal,
                                        CalculationContext context) {
        syncSearchUsedCacheView = false;
        BlockPos start = MoveGeometry.pathPos(client.world, player);
        boolean allowOpenDoors = PathingConfig.allowOpenDoors;
        // 建筑与挖矿搜索使用实时/快照精确状态，避免复用缓存视图里已被施工改动的旧方块导致路径节点反复失效重算
        boolean useLiveWorld = task == TaskType.MINE || task == TaskType.BUILD;
        if (!useLiveWorld && !skipCacheViewForNextSearch && !asyncCacheFallback) {
            try {
                WorldCacheService.SearchInputs inputs =
                        WorldCacheService.getInstance().captureForSearch(player, client.world, allowOpenDoors,
                                this::isThrowawayAllowed);
                if (inputs != null && inputs.view() != null
                        && cachedViewContainsStart(inputs.view(), start)) {
                    PathSearch cached = createPathSearch(inputs.view(), player, start, searchGoal,
                            applyTaskRuntimeOptions(inputs.context() != null ? inputs.context() : context, client.world));
                    if (cached != null) {
                        syncSearchUsedCacheView = true;
                        Log.LOGGER.info("[PathView] sync search using cached view chunks={} bytes={} goal={}",
                                inputs.view().getLoadedChunkCount(), inputs.view().getApproximateMemoryBytes(), searchGoal);
                        return cached;
                    }
                }
            } catch (RuntimeException e) {
                Log.LOGGER.warn("[PathView] cached sync view failed: {}", e.toString());
            }
        }
        PathWorldView liveView;
        try {
            liveView = new ClientPathWorldView(client.world, player, allowOpenDoors);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] live world view failed: {}", e.toString());
            return null;
        }
        return createPathSearch(liveView, player, start, searchGoal, context);
    }

    /**
     * 尝试用“世界缓存视图/世界快照 + 后台线程”启动寻路（Baritone 异步搜索思路）。
     * 缓存视图优先；缓存覆盖不到目标或捕获失败时回退旧的世界快照；都不行返回 false，
     * 由调用方回退到主线程分片搜索。
     */
    private boolean tryStartAsyncSearch(MinecraftClient client, ClientPlayerEntity player) {
        if (task == TaskType.MINE && !this.miningFallbackSearch) {
            // 挖矿快速搜索只搜 5000 节点，直接用主线程实时视图（避免缓存视图的缺口/陈旧数据把它逼到回退）
            return false;
        }
        if (!PathingConfig.useAsyncSearch || asyncFallbackMode || client.world == null) {
            return false;
        }
        BlockPos start = MoveGeometry.pathPos(client.world, player);
        Goal searchGoal = effectiveSearchGoal(client.world, player, goal);
        List<BlockPos> goalAnchors = anchorsOf(searchGoal);
        if (goalAnchors.isEmpty()) {
            return false;
        }
        BlockPos ga = goalAnchors.get(0);
        CalculationContext context = captureCalculationContext(client, player);

        // 1) 优先：WorldCacheService 的不可变缓存视图 + 冻结上下文
        // 挖矿与建筑跳过缓存视图（建筑方块变化频繁，缓存视图会过期导致路径节点反复失效重算），
        // 直接走后面的实时快照路径。
        if (!asyncCacheFallback && task != TaskType.MINE && task != TaskType.BUILD) {
            try {
                WorldCacheService.SearchInputs inputs =
                        WorldCacheService.getInstance().captureForSearch(player, client.world,
                                PathingConfig.allowOpenDoors, this::isThrowawayAllowed);
                if (inputs != null && inputs.view() != null
                        && cachedViewContainsStart(inputs.view(), start)) {
                    CachedPathWorldView view = inputs.view();
                    CalculationContext cacheContext = applyTaskRuntimeOptions(
                            inputs.context() != null ? inputs.context() : context, client.world);
                    PathSearch cachedTask = createPathSearch(view, player, start, searchGoal, cacheContext);
                    if (cachedTask != null) {
                        if (asyncSearch == null) {
                            asyncSearch = new AsyncPathSearch("AutoBridge-AsyncPathSearch");
                        }
                        if (asyncSearch.isRunning()) {
                            asyncSearch.cancel();
                            return false;
                        }
                        if (asyncSearch.submit(cachedTask)) {
                            activeSnapshot = null;
                            asyncSearchInFlight = true;
                            asyncCanFallback = true;
                            asyncUsedCacheView = true;
                            nodesExpanded = 0;
                            statusText = "异步计算路径（缓存视图）...";
                            if (task == TaskType.BUILD) {
                                Log.LOGGER.info("[BuildSearch] start mode=async-cache target={} stand={} goal={} expanded=0 timeoutMs={} chunks={} player={}",
                                        buildTargetText(), buildStandText(), searchGoal, searchTimeoutMillis(),
                                        view.getLoadedChunkCount(), MoveGeometry.shortPos(player.getBlockPos()));
                            }
                            Log.LOGGER.info("[PathAsync] cache view submitted chunks={} bytes={} context={} "
                                            + "startPass={} startDownWalk={} startUpPass={} goalPass={} goalDownWalk={} goalUpPass={}",
                                    view.getLoadedChunkCount(), view.getApproximateMemoryBytes(), cacheContext != null,
                                    view.isPassable(start.getX(), start.getY(), start.getZ()),
                                    view.isWalkableOn(start.getX(), start.getY() - 1, start.getZ()),
                                    view.isPassable(start.getX(), start.getY() + 1, start.getZ()),
                                    view.isPassable(ga.getX(), ga.getY(), ga.getZ()),
                                    view.isWalkableOn(ga.getX(), ga.getY() - 1, ga.getZ()),
                                    view.isPassable(ga.getX(), ga.getY() + 1, ga.getZ()));
                            executor.releaseJump(client);
                            InputArbiter.clearMovement();
                            return true;
                        }
                        return false;
                    }
                }
            } catch (RuntimeException e) {
                asyncCacheFallback = true;
                Log.LOGGER.warn("[PathAsync] cache view failed: {} (fallback to snapshot)", e.toString());
            }
        }

        // 2) 旧逻辑：主线程捕获有限区域快照 + 后台搜索（包围盒覆盖起点与全部候选目标）
        int boxMinX = start.getX();
        int boxMaxX = start.getX();
        int boxMinY = start.getY();
        int boxMaxY = start.getY();
        int boxMinZ = start.getZ();
        int boxMaxZ = start.getZ();
        for (BlockPos anchor : goalAnchors) {
            boxMinX = Math.min(boxMinX, anchor.getX());
            boxMaxX = Math.max(boxMaxX, anchor.getX());
            boxMinY = Math.min(boxMinY, anchor.getY());
            boxMaxY = Math.max(boxMaxY, anchor.getY());
            boxMinZ = Math.min(boxMinZ, anchor.getZ());
            boxMaxZ = Math.max(boxMaxZ, anchor.getZ());
        }
        int dx = boxMaxX - boxMinX;
        int dz = boxMaxZ - boxMinZ;
        int maxHoriz = Math.max(dx, dz);
        int radius = (maxHoriz / 2 + 24 + 15) / 16;
        if (radius < 2) {
            radius = 2;
        }
        int requiredRadius = (maxHoriz / 2 + 15) / 16;
        if (radius > PathSnapshotWorldView.MAX_RADIUS_CHUNKS || requiredRadius > PathSnapshotWorldView.MAX_RADIUS_CHUNKS) {
            return false;
        }
        int centerX = (boxMinX + boxMaxX) / 2;
        int centerY = (boxMinY + boxMaxY) / 2;
        int centerZ = (boxMinZ + boxMaxZ) / 2;
        int minY = boxMinY;
        int maxY = boxMaxY;
        int yBelow = Math.min(256, Math.max(PathSnapshotWorldView.DEFAULT_Y_BELOW, centerY - minY + 16));
        int yAbove = Math.min(256, Math.max(PathSnapshotWorldView.DEFAULT_Y_ABOVE, maxY - centerY + 16));
        long columns = (long) (2 * radius + 1) * (2 * radius + 1) * 256L;
        long cells = columns * (yBelow + yAbove + 2L);
        if (cells > PathSnapshotWorldView.MAX_CELLS * 9L / 10L) {
            return false;
        }
        PathSnapshotWorldView snapshot;
        try {
            PathSnapshotWorldView.Options opts = new PathSnapshotWorldView.Options(
                    radius, yBelow, yAbove, PathingConfig.allowOpenDoors,
                    PathingConfig.allowBreak, PathingConfig.allowBreak);
            snapshot = PathSnapshotWorldView.capture(client.world, player, centerX, centerY, centerZ, opts);
        } catch (RuntimeException e) {
            return false;
        }
        if (!snapshot.isSuccessful()) {
            return false;
        }
        if (!snapshot.contains(start.getX(), start.getY(), start.getZ())) {
            return false;
        }
        boolean anyGoalContained = false;
        for (BlockPos anchor : goalAnchors) {
            if (snapshot.contains(anchor.getX(), anchor.getY(), anchor.getZ())) {
                anyGoalContained = true;
                break;
            }
        }
        if (!anyGoalContained) {
            return false;
        }
        if (asyncSearch == null) {
            asyncSearch = new AsyncPathSearch("AutoBridge-AsyncPathSearch");
        }
        if (asyncSearch.isRunning()) {
            asyncSearch.cancel();
            return false;
        }
        PathSearch asyncTask = createPathSearch(snapshot, player, start, searchGoal, context);
        if (asyncTask == null || !asyncSearch.submit(asyncTask)) {
            return false;
        }
        activeSnapshot = snapshot;
        asyncSearchInFlight = true;
        asyncCanFallback = true;
        asyncUsedCacheView = false;
        nodesExpanded = 0;
        statusText = "异步计算路径...";
        if (task == TaskType.BUILD) {
            Log.LOGGER.info("[BuildSearch] start mode=async-snapshot target={} stand={} goal={} expanded=0 timeoutMs={} cells={} radius={} player={}",
                    buildTargetText(), buildStandText(), searchGoal, searchTimeoutMillis(),
                    snapshot.getCellCount(), radius, MoveGeometry.shortPos(player.getBlockPos()));
        }
        Log.LOGGER.info("[PathAsync] snapshot captured chunks={} cells={} radius={} captureNanos={} "
                        + "startPass={} startDownWalk={} startUpPass={} goalPass={} goalDownWalk={} goalUpPass={}",
                snapshot.getLoadedChunkCount(), snapshot.getCellCount(), radius, snapshot.getCaptureNanos(),
                snapshot.isPassable(start.getX(), start.getY(), start.getZ()),
                snapshot.isWalkableOn(start.getX(), start.getY() - 1, start.getZ()),
                snapshot.isPassable(start.getX(), start.getY() + 1, start.getZ()),
                snapshot.isPassable(ga.getX(), ga.getY(), ga.getZ()),
                snapshot.isWalkableOn(ga.getX(), ga.getY() - 1, ga.getZ()),
                snapshot.isPassable(ga.getX(), ga.getY() + 1, ga.getZ()));
        executor.releaseJump(client);
        InputArbiter.clearMovement();
        return true;
    }

    // ---------------------------------------------------------------- 下一段预规划（Gap 5）

    /**
     * 推进预规划：路径剩余节点不多时，用<b>不可变缓存视图</b>在当前路径的终点上后台提前算下一段
     * （对齐 Baritone 的“路径快用完时提前算下一段”，配合下面的拼接实现无停顿续走）。
     */
    private void tickPreplan(MinecraftClient client, ClientPlayerEntity player) {
        this.planner.tick(this.goal);
        if (this.goal == null || this.path == null || this.path.size() < 2) {
            return;
        }
        if (task == TaskType.BUILD) {
            return; // 建筑路径用实时快照重算，不拼接可能过期的缓存预规划
        }
        if (this.search != null || this.asyncSearchInFlight) {
            return;
        }
        if (!PathingConfig.useAsyncSearch || Services.isBridging()) {
            return;
        }
        int remaining = this.path.size() - Math.max(1, this.executor.state().pathIndex);
        if (!this.planner.canStart(this.goal, remaining, false)) {
            return;
        }
        BlockPos start = this.path.get(this.path.size() - 1);
        if (this.goal.isInGoal(start)) {
            return; // 当前终点已满足目标：没有下一段可算
        }
        if (!effectiveSearchGoal(client.world, player, this.goal).equals(this.goal)) {
            this.planner.defer(PREPLAN_CAPTURE_BACKOFF_MILLIS);
            return;
        }
        try {
            WorldCacheService.SearchInputs inputs = WorldCacheService.getInstance()
                    .captureForSearch(player, client.world, PathingConfig.allowOpenDoors, this::isThrowawayAllowed);
            if (inputs == null || inputs.view() == null || !cachedViewContainsStart(inputs.view(), start)) {
                // 缓存连预规划起点都不含：不预规划（走完时按原流程重新搜索），并退避一会儿避免每 tick 重复捕获
                this.planner.defer(PREPLAN_CAPTURE_BACKOFF_MILLIS);
                return;
            }
            CalculationContext context = applyTaskRuntimeOptions(
                    inputs.context() != null ? inputs.context() : captureCalculationContext(client, player),
                    client.world);
            // 预规划在玩家继续走当前路径时后台进行，使用更长的 plan-ahead 时间预算。
            PathSearch preSearch = createPathSearch(inputs.view(), player, start, this.goal, context, true);
            if (preSearch == null) {
                this.planner.defer(PREPLAN_CAPTURE_BACKOFF_MILLIS);
                return;
            }
            if (this.planner.submit(preSearch, start, this.goal)) {
                Log.LOGGER.info("[PathPreplan] submitted remaining={} start={} goal={} chunks={} bytes={}",
                        remaining, MoveGeometry.shortPos(start), this.goal,
                        inputs.view().getLoadedChunkCount(), inputs.view().getApproximateMemoryBytes());
            }
        } catch (RuntimeException e) {
            this.planner.defer(PREPLAN_CAPTURE_BACKOFF_MILLIS);
            Log.LOGGER.warn("[PathPreplan] submit failed: {}", e.toString());
        }
    }

    /** 取出并校验已就绪的预规划段；目标不匹配/终点失效/过短时丢弃，返回 null。 */
    private NextSegmentPlanner.Segment validatedReadySegment() {
        NextSegmentPlanner.Segment seg = this.planner.ready();
        if (seg == null) {
            return null;
        }
        if (this.goal == null || seg.goal == null || !seg.goal.equals(this.goal)) {
            this.planner.discard("目标变化，丢弃预规划段");
            Log.LOGGER.info("[PathPreplan] discarded: goal changed");
            return null;
        }
        BlockPos segEnd = seg.end();
        if (!seg.partial && (segEnd == null || !this.goal.isInGoal(segEnd))) {
            this.planner.discard("预规划终点不再满足目标");
            Log.LOGGER.info("[PathPreplan] discarded: end {} not in goal", MoveGeometry.shortPos(segEnd));
            return null;
        }
        if (seg.positions.size() < 2) {
            this.planner.discard("预规划段过短");
            return null;
        }
        return seg;
    }

    /**
     * 当前路径还在执行时，把预规划好的下一段直接接在路径末尾
     * （移植 Soprano {@code PathingBehavior.tickPath()} 的实时 {@code trySplice(next)}）：
     * <ul>
     *   <li>只在执行器处于可安全取消状态时替换路径；不安全/暂停时保留当前路径和预规划段，下一 tick 再试；</li>
     *   <li>严格按 {@code SplicedPath.trySplice(first, second, false)}：要求当前终点 == 下一段起点，
     *       且除共享连接点外不允许任何路径重叠，避免拼出回头路/环；</li>
     *   <li>保留执行器当前 {@code pathIndex}（路径尾部只是追加，不裁前缀），只在拼接时补全新路径的代价/上下文；</li>
     *   <li>不清理 {@code pendingPrefix}——当前路径仍在执行，只有新搜索结果落地时才清。</li>
     * </ul>
     */
    private boolean trySpliceLive(MinecraftClient client, ClientPlayerEntity player) {
        if (this.paused || task == TaskType.BUILD
                || this.path == null || this.path.size() < 2) {
            return false;
        }
        NextSegmentPlanner.Segment seg = validatedReadySegment();
        if (seg == null) {
            return false;
        }
        if (!this.executor.state().isSafeToCancel()) {
            return false; // 正在做不可安全取消的动作：旧路径和预规划段都留着，稍后再拼
        }
        List<BlockPos> current = this.path;
        BlockPos join = current.get(current.size() - 1);
        BlockPos segStart = seg.positions.get(0);
        if (!join.equals(segStart)) {
            this.planner.discard("预规划起点与当前路径终点不吻合");
            this.planner.defer(NextSegmentPlanner.FAILURE_BACKOFF_MILLIS);
            Log.LOGGER.info("[PathPreplan] live splice rejected: current dest {} != segment start {}",
                    MoveGeometry.shortPos(join), MoveGeometry.shortPos(segStart));
            return false;
        }
        if (seg.positions.subList(1, seg.positions.size()).contains(join)) {
            this.planner.discard("预规划段重复经过连接点，拒绝回头路");
            this.planner.defer(NextSegmentPlanner.FAILURE_BACKOFF_MILLIS);
            Log.LOGGER.info("[PathPreplan] live splice rejected: join {} repeated in segment",
                    MoveGeometry.shortPos(join));
            return false;
        }
        HashSet<BlockPos> segmentNodes = new HashSet<>(seg.positions);
        for (int i = 0; i < current.size() - 1; i++) {
            BlockPos old = current.get(i);
            if (segmentNodes.contains(old)) {
                this.planner.discard("预规划段与当前路径重叠，拒绝回头路");
                this.planner.defer(NextSegmentPlanner.FAILURE_BACKOFF_MILLIS);
                Log.LOGGER.info("[PathPreplan] live splice rejected: overlap at {} (current={} segment={})",
                        MoveGeometry.shortPos(old), current.size(), seg.positions.size());
                return false;
            }
        }
        NextSegmentPlanner.Segment used = this.planner.consume();
        List<BlockPos> spliced = new ArrayList<>(current.size() + used.positions.size() - 1);
        spliced.addAll(current);
        spliced.addAll(used.positions.subList(1, used.positions.size()));
        int newIndex = Math.max(1, Math.min(this.executor.state().pathIndex, current.size()));
        double[] splicedCosts = combineCosts(this.pathCosts, current.size(),
                used.costs, used.positions.size());
        BlockPos playerPos = MoveGeometry.pathPos(client.world, player);
        this.path = spliced;
        this.pathMovements = List.of();
        this.pathCosts = splicedCosts;
        this.executionContext = captureCalculationContext(client, player);
        this.partialPath = used.partial;
        this.previousPathForFavoring = null;
        // pendingPrefix 不动：当前路径仍在执行，只是向后追加；等新搜索结果落地时再清。
        this.executor.onNewPath(newIndex, playerPos);
        this.statusText = this.partialPath
                ? ("拼接预规划路径（部分，" + used.reason + "）")
                : "拼接预规划路径，继续前进";
        Log.LOGGER.info("[PathPreplan] live spliced oldNodes={} added={} total={} index={} partial={} expanded={} reason={}",
                current.size(), spliced.size() - current.size(), spliced.size(), newIndex,
                this.partialPath, used.nodesExpanded, used.reason);
        return true;
    }

    /**
     * 把预规划好的下一段拼到已走完的路径上（对齐 Baritone {@code SplicedPath} / 既有 {@code pendingPrefix} 思路）：
     * 只在“目标没变、终点满足目标（或本来就是部分路径）、玩家就在该段的某个节点上”时才拼接，
     * 否则丢弃并按原有流程从玩家位置重新搜索。
     */
    private boolean trySplicePreplanned(MinecraftClient client, ClientPlayerEntity player) {
        NextSegmentPlanner.Segment seg = validatedReadySegment();
        if (seg == null) {
            return false;
        }
        BlockPos playerPos = MoveGeometry.pathPos(client.world, player);
        int onSegment = seg.positions.indexOf(playerPos);
        if (onSegment < 0) {
            this.planner.discard("起点不吻合");
            this.planner.defer(NextSegmentPlanner.FAILURE_BACKOFF_MILLIS);
            Log.LOGGER.info("[PathPreplan] discarded: player {} not on segment (start={})",
                    MoveGeometry.shortPos(playerPos), MoveGeometry.shortPos(seg.start));
            return false;
        }
        NextSegmentPlanner.Segment used = this.planner.consume();
        int removedPrefix = Math.max(0, onSegment);
        List<BlockPos> positions = removedPrefix == 0
                ? new ArrayList<>(used.positions)
                : new ArrayList<>(used.positions.subList(removedPrefix, used.positions.size()));
        double[] costs = null;
        if (used.costs.length == used.positions.size() && Double.isFinite(used.costs[removedPrefix])) {
            if (removedPrefix == 0) {
                costs = used.costs;
            } else {
                double base = used.costs[removedPrefix];
                double[] rebased = new double[used.positions.size() - removedPrefix];
                boolean finite = true;
                for (int i = 0; i < rebased.length; i++) {
                    double c = used.costs[removedPrefix + i];
                    if (!Double.isFinite(c)) {
                        finite = false;
                        break;
                    }
                    rebased[i] = c - base;
                }
                costs = finite ? rebased : null;
            }
        }
        this.path = positions;
        this.pathMovements = List.of();
        this.pathCosts = costs;
        this.executionContext = captureCalculationContext(client, player);
        this.partialPath = used.partial;
        this.previousPathForFavoring = null;
        this.search = null;
        if (removedPrefix > 0) {
            // 路径头部裁掉了玩家已经站在其上的节点：先同步执行器下标/HighWater，再安装新路径下标。
            this.executor.notePathPrefixRemoved(removedPrefix);
        }
        int newIndex = 1;
        this.executor.onNewPath(newIndex, playerPos);
        this.statusText = this.partialPath
                ? ("拼接预规划路径（部分，" + used.reason + "）")
                : "拼接预规划路径，继续前进";
        Log.LOGGER.info("[PathPreplan] spliced nodes={} index={} removedPrefix={} partial={} expanded={} reason={}",
                this.path.size(), newIndex, removedPrefix, this.partialPath, used.nodesExpanded, used.reason);
        return true;
    }

    /** 把两段路径的累计代价数组拼接起来；任一数组缺失/长度不配套返回 {@code null}（执行器回退实时估算）。 */
    private static double[] combineCosts(double[] firstCosts, int firstSize,
                                         double[] secondCosts, int secondSize) {
        if (firstCosts == null || secondCosts == null
                || firstCosts.length != firstSize || secondCosts.length != secondSize
                || firstSize <= 0 || secondSize <= 0) {
            return null;
        }
        double base = firstCosts[firstSize - 1];
        double secondBase = secondCosts[0];
        if (!Double.isFinite(base) || !Double.isFinite(secondBase)) {
            return null;
        }
        double[] combined = new double[firstSize + secondSize - 1];
        System.arraycopy(firstCosts, 0, combined, 0, firstSize);
        for (int i = 1; i < secondSize; i++) {
            double c = secondCosts[i];
            if (!Double.isFinite(c)) {
                return null;
            }
            combined[firstSize - 1 + i] = base + (c - secondBase);
        }
        return combined;
    }

    // ---------------------------------------------------------------- 重算 / 复位

    /**
     * 局部重算（原实现）：保留到“玩家当前所在节点”为止的前缀（新路径起点与之重合就能无缝拼上），
     * 清执行状态，并把重算计数 +1；次数过多则直接停止任务。
     */
    private void abortPathAndReplan(MinecraftClient client, String reason) {
        ExecutionState st = this.executor.state();
        if (client != null && client.player != null && client.world != null
                && reason != null && reason.contains("卡住")) {
            ClientPlayerEntity p = client.player;
            World w = client.world;
            BlockPos pp = p.getBlockPos();
            BlockPos t = this.path != null && st.pathIndex >= 0 && st.pathIndex < this.path.size()
                    ? this.path.get(st.pathIndex) : null;
            BlockPos prev = this.path != null && st.pathIndex > 0 && st.pathIndex - 1 < this.path.size()
                    ? this.path.get(st.pathIndex - 1) : null;
            BlockPos next = this.path != null && st.pathIndex + 1 < this.path.size()
                    ? this.path.get(st.pathIndex + 1) : null;
            Log.LOGGER.info(
                    "[PathDiag] STUCK pos={} actual={} target={} prev={} next={} idx={}/{} mode={} onGround={} water={} swim={} submerged={} air={} sneak={} sprint={} vel={} "
                            + "targetBlock={} targetUp={} supportBlock={} supportWalk={} targetPass={} headPass={} feetBlock={} feetUp={} prevBlock={} prevUp={} replans={} stuckTicks={}",
                    MoveGeometry.shortPos(pp), String.format("%.2f,%.2f,%.2f", p.getX(), p.getY(), p.getZ()),
                    t == null ? "-" : MoveGeometry.shortPos(t),
                    prev == null ? "-" : MoveGeometry.shortPos(prev),
                    next == null ? "-" : MoveGeometry.shortPos(next),
                    st.pathIndex, this.path == null ? 0 : this.path.size(), st.phase, p.isOnGround(), p.isTouchingWater(),
                    p.isSwimming(), p.isSubmergedInWater(), p.getAir(),
                    p.isSneaking(), p.isSprinting(),
                    String.format("%.3f,%.3f,%.3f", p.getVelocity().x, p.getVelocity().y, p.getVelocity().z),
                    t == null ? "-" : MoveGeometry.blockId(w, t),
                    t == null ? "-" : MoveGeometry.blockId(w, t.up()),
                    t == null ? "-" : MoveGeometry.blockId(w, t.down()),
                    t == null ? "-" : PathBlockRules.canWalkOn(w, t.down()),
                    t == null ? "-" : PathBlockRules.canWalkThrough(w, t, PathingConfig.allowOpenDoors),
                    t == null ? "-" : PathBlockRules.canWalkThrough(w, t.up(), PathingConfig.allowOpenDoors),
                    MoveGeometry.blockId(w, pp), MoveGeometry.blockId(w, pp.up()),
                    prev == null ? "-" : MoveGeometry.blockId(w, prev),
                    prev == null ? "-" : MoveGeometry.blockId(w, prev.up()),
                    st.localReplans, st.stuckTicks);
        }
        // 保留到“玩家当前所在节点”为止的前缀：新路径的起点与它重合时就能无缝拼上（Baritone SplicedPath 的等价近似）
        List<BlockPos> prefix = null;
        List<BlockPos> previousPath = (this.path != null && !this.path.isEmpty()) ? new ArrayList<>(this.path) : null;
        BlockPos playerPos = client != null && client.player != null
                ? MoveGeometry.pathPos(client.world, client.player) : null;
        if (this.path != null && !this.path.isEmpty() && playerPos != null) {
            int end = Math.min(st.pathIndex, this.path.size() - 1);
            for (int i = end; i >= 0; i--) {
                if (this.path.get(i).equals(playerPos)) {
                    prefix = new ArrayList<>(this.path.subList(0, i + 1));
                    break;
                }
            }
        }
        stopExecutionActions(client);
        this.path = null;
        this.pathCosts = null;
        this.executionContext = null;
        this.partialPath = false;
        this.planner.reset();
        st.pathIndex = 0;
        st.stuckTicks = 0;
        st.lastPos = null;
        st.stuckAnchorValid = false;
        st.ticksAway = 0;
        st.backtracks = 0;
        st.resetSegmentClock();
        st.segmentIndex = -1;
        st.phase = ExecutionState.Phase.IDLE;
        // “前瞻失效”只是执行侧的优化信号：不计入重算次数（避免把任务刷停），也不再偏好旧路径
        boolean lookaheadReplan = reason != null && reason.startsWith("前瞻");
        if (!lookaheadReplan) {
            st.localReplans++;
            st.replanStreak++;
        }
        // Soprano Favoring 语义：只有当前路径被局部重算替换掉时才把它作为下一次搜索的偏好快照；
        // 前瞻失效不偏好旧路径。快照只服务这一次重算，新路径安装/任务收尾时清除。
        this.previousPathForFavoring = lookaheadReplan || previousPath == null
                ? null : List.copyOf(previousPath);
        if (st.localReplans > MAX_LOCAL_REPLANS || st.replanStreak > MAX_REPLAN_STREAK) {
            this.pendingPrefix = null;
            scheduleRetry(client, client == null ? null : client.player,
                    reason == null || reason.isBlank() ? "连续局部重算未推进" : reason);
            return;
        }
        this.pendingPrefix = prefix;
        this.statusText = "局部重算：" + reason;
    }

    private void resetAll(MinecraftClient client, String reason) {
        stopExecutionActions(client);
        try {
            processManager.requestStop();
        } catch (RuntimeException ignored) {
        }
        this.mineController.reset();
        this.supplyController.reset(client);
        this.buildController.reset(client);
        if (pathOwnsCameraSplit && client != null && client.player != null) {
            CameraSplit.end(client.player);
            CameraSplit.reset();
        }
        pathOwnsCameraSplit = false;
        SmoothAim.reset();
        VanillaInteraction.reset(client != null ? client : MinecraftClient.getInstance());
        InputArbiter.clearMovement();
        task = TaskType.NONE;
        goal = null;
        surfaceNavigation = false;
        taskLabel = "-";
        search = null;
        if (asyncSearch != null) {
            asyncSearch.cancel();
        }
        asyncSearchInFlight = false;
        this.asyncSearchStartNanos = 0L;
        this.timedSearch = null;
        this.searchStartNanos = 0L;
        this.miningFallbackSearch = false;
        this.miningSearchGoalAnchor = null;
        asyncCanFallback = false;
        asyncFallbackMode = false;
        activeSnapshot = null;
        asyncUsedCacheView = false;
        asyncCacheFallback = false;
        syncSearchUsedCacheView = false;
        skipCacheViewForNextSearch = false;
        paused = false;
        path = null;
        pathMovements = List.of();
        pathCosts = null;
        executionContext = null;
        pendingPrefix = null;
        previousPathForFavoring = null;
        partialPath = false;
        followTargetId = -1;
        nodesExpanded = 0;
        followCooldown = 0;
        calcFailedLastTick = false;
        nextRetryAtMillis = 0L;
        nextSurfaceResolveAtMillis = 0L;
        retryAttempt = 0;
        retryReason = "";
        resetStuckAction();
        lastSearchFailure = "";
        planner.reset();
        executor.state().resetAll();
        statusText = reason == null ? "" : reason;
    }

    private void stopExecutionActions(MinecraftClient client) {
        executor.stopExecutionActions(client);
        if (task == TaskType.BUILD) {
            buildController.releaseInputs(client);
        }
    }

    /** 执行器视角的宿主实现：只读写本类的任务/路径态，不引入新的任务语义。 */
    private final class ExecutorHost implements MovementHost {

        @Override
        public List<BlockPos> path() {
            return PathController.this.path;
        }

        @Override
        public List<Movement> movements() {
            return PathController.this.pathMovements;
        }

        @Override
        public Goal goal() {
            return PathController.this.goal;
        }

        @Override
        public boolean isGotoTask() {
            return PathController.this.task == TaskType.GOTO;
        }

        @Override
        public boolean isExploreTask() {
            return PathController.this.task == TaskType.EXPLORE;
        }

        @Override
        public boolean isFollowTask() {
            return PathController.this.task == TaskType.FOLLOW;
        }

        @Override
        public boolean isAtGoal(ClientPlayerEntity player) {
            return PathController.this.atGoal(player);
        }

        @Override
        public void setStatusText(String text) {
            PathController.this.statusText = text;
        }

        @Override
        public int nodesExpanded() {
            return PathController.this.nodesExpanded;
        }

        @Override
        public boolean isPartialPath() {
            return PathController.this.partialPath;
        }

        @Override
        public double[] pathCosts() {
            return PathController.this.pathCosts;
        }

        @Override
        public void requestReplan(String reason) {
            PathController.this.abortPathAndReplan(MinecraftClient.getInstance(), reason);
        }

        @Override
        public void stopTask(String reason) {
            PathController.this.stop(reason);
        }

        @Override
        public void handleArrival(MinecraftClient client, ClientPlayerEntity player) {
            PathController.this.onExecutionArrival(client, player);
        }

        @Override
        public void handlePathFinished(MinecraftClient client, ClientPlayerEntity player) {
            PathController.this.onExecutionPathFinished(client, player);
        }

        @Override
        public boolean isThrowawayAllowed(ItemStack stack) {
            return PathController.this.isThrowawayAllowed(stack);
        }

        @Override
        public boolean isThrowawayAllowedAt(net.minecraft.world.World world, BlockPos cell, ItemStack stack) {
            if (PathController.this.task != TaskType.BUILD) {
                return PathController.this.isThrowawayAllowed(stack);
            }
            if (!PathController.this.isThrowawayAllowed(stack)) {
                return false;
            }
            CalculationContext context = PathController.this.executionContext;
            if (context != null && context.hasBuilderRules()) {
                return context.isThrowawayAllowedAt(cell);
            }
            return PathController.this.buildController.builderCalculationContext().isThrowawayAllowed(cell);
        }

        @Override
        public net.minecraft.item.Item blueprintPlaceItemAt(BlockPos cell) {
            return PathController.this.task == TaskType.BUILD
                    ? PathController.this.buildController.blueprintPlaceItemFor(cell) : null;
        }

        @Override
        public boolean isBlueprintPlacementAllowedAt(net.minecraft.world.World world, BlockPos cell,
                                                     net.minecraft.item.ItemStack stack) {
            if (PathController.this.task != TaskType.BUILD || cell == null || stack == null || stack.isEmpty()) {
                return false;
            }
            net.minecraft.item.Item item = PathController.this.buildController.blueprintPlaceItemFor(cell);
            return item != null && item != net.minecraft.item.Items.AIR && stack.getItem() == item;
        }

        @Override
        public net.minecraft.block.BlockState blueprintPlaceStateAt(BlockPos cell) {
            return PathController.this.task == TaskType.BUILD
                    ? PathController.this.buildController.blueprintPlaceStateFor(cell) : null;
        }

        @Override
        public boolean recoverFromMovementFailure(String reason) {
            if (PathController.this.task != TaskType.BUILD) {
                return false;
            }
            MinecraftClient client = MinecraftClient.getInstance();
            ClientPlayerEntity player = client == null ? null : client.player;
            PathController.this.scheduleRetry(client, player, reason);
            return true;
        }

        @Override
        public boolean isProtectedFromBreaking(net.minecraft.world.World world, BlockPos pos) {
            // 建筑施工对齐 Soprano：正确蓝图（10x）与保留脚手架（1000x）由 BuilderRules 高倍率绕行，
            // 不做硬禁止；被困在脚手架/蓝图结构内时仍允许应急挖开，避免永远无法脱困。
            return false;
        }

        @Override
        public void notePathDugBlock(net.minecraft.world.World world, BlockPos pos) {
            notePathDugBlock(world, pos, null);
        }

        @Override
        public void notePathDugBlock(net.minecraft.world.World world, BlockPos pos,
                                     net.minecraft.block.BlockState before) {
            if (PathController.this.task == TaskType.BUILD) {
                PathController.this.buildController.notePathDugBlock(pos, before);
            }
        }

        @Override
        public CalculationContext calculationContext() {
            return PathController.this.executionContext;
        }

        @Override
        public void recordFailedMove(BlockPos src, BlockPos dest) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.world != null) {
                PathController.this.failedMoves.record(src, dest, client.world, System.currentTimeMillis());
            }
        }

        @Override
        public void recordSwimStall(BlockPos src, BlockPos dest) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.world != null) {
                PathController.this.swimStalls.record(src, dest, client.world, System.currentTimeMillis());
            }
        }
    }

    /** 执行器到达目标时的收尾（与 tickTask 的到达分支等价）。 */
    private void onExecutionArrival(MinecraftClient client, ClientPlayerEntity player) {
        previousPathForFavoring = null;
        if (task == TaskType.GOTO) {
            stop("已到达目的地");
        } else if (task == TaskType.EXPLORE) {
            handleExploreArrival(client, player);
        } else if (task == TaskType.MINE) {
            handleMineArrival(client, player);
        } else if (task == TaskType.SUPPLY) {
            handleSupplyArrival(client, player);
        } else if (task == TaskType.BUILD) {
            handleBuildArrival(client, player);
        } else {
            search = null;
            path = null;
            pathMovements = List.of();
            pathCosts = null;
            executionContext = null;
            executor.state().pathIndex = 0;
            partialPath = false;
            planner.reset();
            stopExecutionActions(client);
            InputArbiter.clearMovement();
            statusText = "跟随中（已到达范围内）";
        }
    }

    /** 执行器走完整条路径时的收尾（清路径，等下一段/预规划拼接）。 */
    private void onExecutionPathFinished(MinecraftClient client, ClientPlayerEntity player) {
        stopExecutionActions(client);
        path = null;
        pathMovements = List.of();
        pathCosts = null;
        executionContext = null;
        previousPathForFavoring = null;
        executor.state().pathIndex = 0;
        executor.state().segmentIndex = -1;
        executor.state().resetSegmentClock();
        partialPath = false;
        InputArbiter.clearMovement();
        if (atGoal(player)) {
            if (task == TaskType.GOTO) {
                stop("已到达目的地");
            } else if (task == TaskType.EXPLORE) {
                handleExploreArrival(client, player);
            } else if (task == TaskType.MINE) {
                handleMineArrival(client, player);
            } else if (task == TaskType.SUPPLY) {
                handleSupplyArrival(client, player);
            } else if (task == TaskType.BUILD) {
                handleBuildArrival(client, player);
            } else {
                statusText = "跟随中（已到达范围内）";
            }
        } else {
            statusText = "继续计算路径...";
        }
    }

    // ---------------------------------------------------------------- helpers

    private void ensurePathCameraSplit(ClientPlayerEntity player) {
        if (CameraSplit.isSplitActive()) {
            return;
        }
        CameraSplit.begin(player);
        pathOwnsCameraSplit = true;
    }

    private boolean atGoal(ClientPlayerEntity player) {
        if (goal == null) {
            return false;
        }
        if (task == TaskType.BUILD && !buildController.isPathingArrival(player)) {
            return false;
        }
        BlockPos pos = MoveGeometry.pathPos(player.getWorld(), player);
        if (!goal.isInGoal(pos)) {
            return false;
        }
        if (player.isOnGround() && PathBlockRules.canWalkOn(player.getWorld(), pos.down())) {
            return true;
        }
        // 水中目标（例如水面/水下可站立列）：游泳时不会处于 onGround，但到达目标格且人在水里就算到达
        return MoveGeometry.isPlayerInWater(player.getWorld(), player, player.getBlockPos())
                && MoveGeometry.isSwimTarget(player.getWorld(), pos);
    }
}
