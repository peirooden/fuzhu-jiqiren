package com.autobridge.path;

import com.autobridge.api.ScreenOpener;
import com.autobridge.api.Services;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.food.AutoEat;
import com.autobridge.mining.MineArea;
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
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalXZ;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.PathWorldView;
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
 *   <li>局部重算与“已走前缀”保留（{@code pendingPrefix}）、以及下一段预规划（{@link NextSegmentPlanner}）。</li>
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
    private static final int MAX_REPLAN_STREAK = 4;

    /** 预规划拿不到缓存视图/覆盖不到目标时的退避（毫秒），避免每 tick 重复捕获。 */
    private static final long PREPLAN_CAPTURE_BACKOFF_MILLIS = 400L;

    /** 单次寻路搜索总时长上限（非挖掘任务，沿用旧的 8 秒兜底）。 */
    private static final long SEARCH_TIMEOUT_NANOS = 8_000_000_000L;

    /** 挖掘任务单次搜索总时长上限（对齐 Baritone failureTimeoutMS 默认 2 秒，留 2.5 秒余量）。 */
    private static final long MINING_SEARCH_TIMEOUT_NANOS = 2_500_000_000L;

    private enum TaskType {
        NONE, GOTO, FOLLOW, EXPLORE, MINE, SUPPLY
    }

    private TaskType task = TaskType.NONE;

    private Goal goal;

    private String taskLabel = "-";

    private String statusText = "";

    private PathSearch search;

    private List<BlockPos> path;

    /** 当前路径每个位置的累计估算代价（来自搜索结果的元数据；拼接/未知时为 {@code null}）。 */
    private double[] pathCosts;

    /** 局部重算时保留的已完成路径前缀（用于界面/路径预览不闪断）。 */
    private List<BlockPos> pendingPrefix;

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

    private int followCooldown = 0;

    /** 最近一次搜索已展开的节点数（HUD/状态文案用）。 */
    private int nodesExpanded = 0;

    private boolean partialPath = false;

    private int followTargetId = -1;

    private boolean paused = false;

    /** 寻路任务是否自己开启了相机分离（避免结束寻路时误关大陀螺/搭路的分离）。 */
    private boolean pathOwnsCameraSplit = false;

    // ---------------------------------------------------------------- 执行器 / 预规划（Gap 5）

    /** 交给执行器的“任务/路径态”窄接口实现（内部类，不对外暴露）。 */
    private final ExecutorHost executorHost = new ExecutorHost();

    /** 执行器：走/跑酷/攀爬/游泳/下落/开门/挖掘/放置/立柱/垫脚 + 前瞻 + 疾跑。 */
    private final PathExecutor executor = new PathExecutor(this.executorHost);

    /** 下一段预规划器（路径快走完时后台提前算下一段，走完时拼接）。 */
    private final NextSegmentPlanner planner = new NextSegmentPlanner();

    /** 当前路径安装时冻结的代价上下文（前瞻成本校验用；可为 {@code null}）。 */
    private CalculationContext executionContext;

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
            return;
        }
        paused = value;
        MinecraftClient client = MinecraftClient.getInstance();
        if (paused) {
            stopExecutionActions(client);
            this.mineController.cancelAction();
            InputArbiter.clearMovement();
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
        if (center == null) {
            statusText = "无效的挖掘中心";
            return false;
        }
        if (Services.isBridging()) {
            statusText = "搭路接管中，请先停止搭路";
            return false;
        }
        int bottom = client.world.getBottomY();
        int topExclusive = bottom + client.world.getHeight();
        MineArea area = MineArea.fullHeight(center, radiusXZ, bottom, topExclusive);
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
            this.mineController.start(client.world, area,
                    filter == null ? MineFilter.of(MineFilter.Mode.ORES) : filter, collectDrops);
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
        boolean supplyLocal = task == TaskType.SUPPLY && supplyController.isLocalBusy();
        boolean eatAllowed = client.currentScreen == null && player.isOnGround() && !player.isTouchingWater()
                && !supplyLocal && (task == TaskType.NONE || isSafeToCancel());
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
        }

        // 2) 交给 ProcessManager 决定本 tick 的目标/命令
        boolean calcFailed = calcFailedLastTick;
        calcFailedLastTick = false;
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
            } else {
                search = null;
                path = null;
                pathCosts = null;
                executionContext = null;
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
            }
        }

        if (search != null) {
            if (this.timedSearch != search) {
                this.timedSearch = search;
                this.searchStartNanos = System.nanoTime();
            }
            if (System.nanoTime() - this.searchStartNanos > searchTimeoutNanos()) {
                String reason = "搜索超时";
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
            activeSnapshot = null;
            path = newPath;
            pathCosts = spliced ? null : cumulativeCostsOf(result, newPath.size());
            executionContext = captureCalculationContext(client, player);
            partialPath = result.partial;
            executor.state().onNewPath(newIndex, MoveGeometry.pathPos(client.world, player));
            statusText = partialPath ? ("沿部分路径前进（" + result.reason + "）") : "沿路径前进";
        }

        if (asyncSearchInFlight) {
            if (this.asyncSearchStartNanos == 0L) {
                this.asyncSearchStartNanos = System.nanoTime();
            }
            AsyncPathSearch.Completion completion = asyncSearch == null ? null : asyncSearch.getCompletion();
            if (completion == null) {
                if (System.nanoTime() - this.asyncSearchStartNanos > searchTimeoutNanos()) {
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
                activeSnapshot = null;
                path = newPath;
                pathCosts = spliced ? null : cumulativeCostsOf(result, newPath.size());
                executionContext = captureCalculationContext(client, player);
                partialPath = result.partial;
                executor.state().onNewPath(newIndex, MoveGeometry.pathPos(client.world, player));
                asyncCanFallback = false;
                nodesExpanded = completion.nodesExpanded;
                statusText = partialPath ? ("沿部分路径前进（" + result.reason + "）") : "沿路径前进";
            } else {
                String reason = result == null ? "异步搜索失败" : result.reason;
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
        if (task != TaskType.MINE) {
            tickPreplan(client, player);
        }
        executor.execute(client, player);

        // 5) 路径刚被走完：优先拼接预规划好的下一段，避免“从玩家位置重新搜一遍”
        if (path == null && task != TaskType.NONE && !atGoal(player)) {
            trySplicePreplanned(client, player);
        }
    }

    /** 当前任务的单次寻路搜索总时长上限。 */
    private long searchTimeoutNanos() {
        return task == TaskType.MINE ? MINING_SEARCH_TIMEOUT_NANOS : SEARCH_TIMEOUT_NANOS;
    }

    /** 挖矿目标变化时回到快速搜索阶段（快速失败后才升级到完整 A*）。 */
    private void syncMiningSearchPhase() {
        BlockPos anchor = anchorOf(goal);
        if (anchor == null) {
            return;
        }
        if (this.miningSearchGoalAnchor == null || !anchor.equals(this.miningSearchGoalAnchor)) {
            this.miningSearchGoalAnchor = anchor.toImmutable();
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
        this.miningSearchGoalAnchor = anchorOf(goal);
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
        if (task != TaskType.MINE || result == null || !result.partial || player == null || result.positions.isEmpty()) {
            return false;
        }
        if (result.positions.size() > 2) {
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

    private static CalculationContext captureCalculationContext(MinecraftClient client, ClientPlayerEntity player) {
        try {
            return CalculationContext.capture(client.world, player);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] CalculationContext capture failed: {}", e.toString());
            return null;
        }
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

    private String cancelReason(boolean calcFailed) {
        if (task == TaskType.MINE) {
            return calcFailed ? ("挖掘寻路失败：" + lastSearchFailure) : mineDoneMessage();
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
                        pathCosts = null;
                        executionContext = null;
                        executor.state().pathIndex = 0;
                        executor.state().segmentIndex = -1;
                        executor.state().resetSegmentClock();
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
                executor.releaseJump(client);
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
        stopExecutionActions(client);
        path = null;
        pathCosts = null;
        executionContext = null;
        partialPath = false;
        pendingPrefix = null;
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

    private static BlockPos anchorOf(Goal targetGoal) {
        if (targetGoal instanceof GoalBlock gb) {
            return new BlockPos(gb.getX(), gb.getY(), gb.getZ());
        }
        if (targetGoal instanceof GoalNear gn) {
            return new BlockPos(gn.getX(), gn.getY(), gn.getZ());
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

    private BlockPos goalAnchor() {
        return anchorOf(goal);
    }

    /**
     * 模仿 Baritone 的 {@code simplifyUnloadedYCoord}：远处目标所在区块尚未加载时先把目标降为
     * {@link GoalXZ}，先朝目标 XZ 方向算出到当前已加载/已缓存边界的部分路径；等玩家走近、
     * 目标区块加载后再按原来的 3D 目标（精确 Y）继续。
     */
    private static Goal simplifyGoalForView(PathWorldView view, Goal targetGoal) {
        if (view == null || targetGoal == null) {
            return targetGoal;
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

    private static boolean canClearOrBreak(ClientWorld world, BlockPos pos, boolean allowDoors) {
        return PathBlockRules.canWalkThrough(world, pos, allowDoors)
                || (PathingConfig.allowBreak && PathBlockRules.canBreak(world, pos));
    }

    /** 从 fromFeet 这一列连续垫脚到 target 是否可行（每步脚下可替换、目标脚/头可通行或可挖）。 */
    private static boolean canPillarColumn(ClientWorld world, BlockPos fromFeet, BlockPos target) {
        if (world == null || fromFeet == null || target == null) {
            return false;
        }
        if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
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
            if (!canClearOrBreak(world, next, allowDoors)
                    || !canClearOrBreak(world, next.up(), allowDoors)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 精确目标在空中（例如 /navigate 指定目标列的半空 Y）时：若该列底部可以连续垫脚到目标，
     * 搜索阶段先把目标改成该列的地面脚部方块；到达后再由 {@link #tryStartDirectPillar} 连续上搭。
     */
    private static Goal effectiveSearchGoal(ClientWorld world, ClientPlayerEntity player, Goal current) {
        if (!(current instanceof GoalBlock gb)) {
            return current;
        }
        if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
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
        if (!canPillarColumn(world, ground, target)) {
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
        if (!canPillarColumn(client.world, feet, target)) {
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
        path = pillar;
        pathCosts = null;
        executionContext = context;
        partialPath = false;
        planner.reset();
        executor.state().onNewPath(1, feet);
        statusText = "直线上搭 → (" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ")";
        Log.LOGGER.info("[Pathing] direct pillar column=({},{}) fromY={} toY={}",
                target.getX(), target.getZ(), feet.getY(), target.getY());
        return true;
    }

    private PathSearch createPathSearch(PathWorldView view, ClientPlayerEntity player, BlockPos start,
                                        Goal searchGoal, CalculationContext context) {
        Goal effectiveGoal = simplifyGoalForView(view, searchGoal);
        try {
            if (task == TaskType.MINE) {
                BlockPos target = anchorOf(searchGoal);
                if (target != null) {
                    PurePathSearch.Options options = this.miningFallbackSearch
                            ? MiningSearchOptions.full(context, start, target,
                                    PathingConfig.maxSearchNodes, PathingConfig.maxFallHeight,
                                    com.autobridge.mining.MineConfig.miningSearchWeight)
                            : MiningSearchOptions.fast(context, start, target, PathingConfig.maxFallHeight,
                                    com.autobridge.mining.MineConfig.miningSearchWeight);
                    return new PathSearch(view, start, effectiveGoal, options, context);
                }
            }
            BlockPos corridorTarget = PathingConfig.corridorPruning ? anchorOf(effectiveGoal) : null;
            return new PathSearch(view, start, effectiveGoal,
                    PathingConfig.maxSearchNodes,
                    PathingConfig.maxFallHeight,
                    context, corridorTarget);
        } catch (RuntimeException e) {
            Log.LOGGER.warn("[Pathing] PathSearch construct failed: {}", e.toString());
            return null;
        }
    }

    private PathSearch createSyncSearch(MinecraftClient client, ClientPlayerEntity player, Goal searchGoal,
                                        CalculationContext context) {
        syncSearchUsedCacheView = false;
        BlockPos start = MoveGeometry.pathPos(client.world, player);
        boolean allowOpenDoors = PathingConfig.allowOpenDoors;
        boolean liveFastMining = task == TaskType.MINE && !this.miningFallbackSearch;
        if (!liveFastMining && !skipCacheViewForNextSearch && !asyncCacheFallback) {
            try {
                WorldCacheService.SearchInputs inputs =
                        WorldCacheService.getInstance().captureForSearch(player, client.world, allowOpenDoors);
                if (inputs != null && inputs.view() != null
                        && cachedViewContainsStart(inputs.view(), start)) {
                    PathSearch cached = createPathSearch(inputs.view(), player, start, searchGoal, inputs.context() != null ? inputs.context() : context);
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
        BlockPos ga = anchorOf(searchGoal);
        if (ga == null) {
            return false;
        }
        CalculationContext context = captureCalculationContext(client, player);

        // 1) 优先：WorldCacheService 的不可变缓存视图 + 冻结上下文
        if (!asyncCacheFallback) {
            try {
                WorldCacheService.SearchInputs inputs =
                        WorldCacheService.getInstance().captureForSearch(player, client.world, PathingConfig.allowOpenDoors);
                if (inputs != null && inputs.view() != null
                        && cachedViewContainsStart(inputs.view(), start)) {
                    CachedPathWorldView view = inputs.view();
                    CalculationContext cacheContext = inputs.context() != null ? inputs.context() : context;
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

        // 2) 旧逻辑：主线程捕获有限区域快照 + 后台搜索
        int dx = Math.abs(start.getX() - ga.getX());
        int dz = Math.abs(start.getZ() - ga.getZ());
        int maxHoriz = Math.max(dx, dz);
        int radius = (maxHoriz / 2 + 24 + 15) / 16;
        if (radius < 2) {
            radius = 2;
        }
        int requiredRadius = (maxHoriz / 2 + 15) / 16;
        if (radius > PathSnapshotWorldView.MAX_RADIUS_CHUNKS || requiredRadius > PathSnapshotWorldView.MAX_RADIUS_CHUNKS) {
            return false;
        }
        int centerX = (start.getX() + ga.getX()) / 2;
        int centerY = (start.getY() + ga.getY()) / 2;
        int centerZ = (start.getZ() + ga.getZ()) / 2;
        int minY = Math.min(start.getY(), ga.getY());
        int maxY = Math.max(start.getY(), ga.getY());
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
        if (!snapshot.contains(start.getX(), start.getY(), start.getZ())
                || !snapshot.contains(ga.getX(), ga.getY(), ga.getZ())) {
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
                    .captureForSearch(player, client.world, PathingConfig.allowOpenDoors);
            if (inputs == null || inputs.view() == null || !cachedViewContainsStart(inputs.view(), start)) {
                // 缓存连预规划起点都不含：不预规划（走完时按原流程重新搜索），并退避一会儿避免每 tick 重复捕获
                this.planner.defer(PREPLAN_CAPTURE_BACKOFF_MILLIS);
                return;
            }
            CalculationContext context = inputs.context() != null
                    ? inputs.context() : captureCalculationContext(client, player);
            PathSearch preSearch = createPathSearch(inputs.view(), player, start, this.goal, context);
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

    /**
     * 把预规划好的下一段拼到路径上（对齐 Baritone {@code SplicedPath} / 既有 {@code pendingPrefix} 思路）：
     * 只在“目标没变、终点满足目标（或本来就是部分路径）、玩家就在该段的某个节点上”时才拼接，
     * 否则丢弃并按原有流程从玩家位置重新搜索。
     */
    private boolean trySplicePreplanned(MinecraftClient client, ClientPlayerEntity player) {
        NextSegmentPlanner.Segment seg = this.planner.ready();
        if (seg == null) {
            return false;
        }
        if (this.goal == null || seg.goal == null || !seg.goal.equals(this.goal)) {
            this.planner.discard("目标变化，丢弃预规划段");
            Log.LOGGER.info("[PathPreplan] discarded: goal changed");
            return false;
        }
        BlockPos segEnd = seg.end();
        if (!seg.partial && (segEnd == null || !this.goal.isInGoal(segEnd))) {
            this.planner.discard("预规划终点不再满足目标");
            Log.LOGGER.info("[PathPreplan] discarded: end {} not in goal", MoveGeometry.shortPos(segEnd));
            return false;
        }
        if (seg.positions.size() < 2) {
            this.planner.discard("预规划段过短");
            return false;
        }
        BlockPos playerPos = MoveGeometry.pathPos(client.world, player);
        int onSegment = seg.positions.indexOf(playerPos);
        if (onSegment < 0) {
            this.planner.discard("起点不吻合");
            Log.LOGGER.info("[PathPreplan] discarded: player {} not on segment (start={})",
                    MoveGeometry.shortPos(playerPos), MoveGeometry.shortPos(seg.start));
            return false;
        }
        NextSegmentPlanner.Segment used = this.planner.consume();
        this.path = new ArrayList<>(used.positions);
        int newIndex = Math.max(1, onSegment + 1);
        this.pathCosts = used.costs.length == this.path.size() ? used.costs : null;
        this.executionContext = captureCalculationContext(client, player);
        this.partialPath = used.partial;
        this.pendingPrefix = null;
        this.search = null;
        this.executor.state().onNewPath(newIndex, playerPos);
        this.statusText = this.partialPath
                ? ("拼接预规划路径（部分，" + used.reason + "）")
                : "拼接预规划路径，继续前进";
        Log.LOGGER.info("[PathPreplan] spliced nodes={} index={} partial={} expanded={} reason={}",
                this.path.size(), newIndex, this.partialPath, used.nodesExpanded, used.reason);
        return true;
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
        if (st.localReplans > MAX_LOCAL_REPLANS || st.replanStreak > MAX_REPLAN_STREAK) {
            this.pendingPrefix = null;
            stop(reason);
        } else {
            this.pendingPrefix = prefix;
            this.statusText = "局部重算：" + reason;
        }
    }

    private void resetAll(MinecraftClient client, String reason) {
        stopExecutionActions(client);
        try {
            processManager.requestStop();
        } catch (RuntimeException ignored) {
        }
        this.mineController.reset();
        this.supplyController.reset(client);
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
        pathCosts = null;
        executionContext = null;
        pendingPrefix = null;
        partialPath = false;
        followTargetId = -1;
        nodesExpanded = 0;
        followCooldown = 0;
        calcFailedLastTick = false;
        lastSearchFailure = "";
        planner.reset();
        executor.state().resetAll();
        statusText = reason == null ? "" : reason;
    }

    private void stopExecutionActions(MinecraftClient client) {
        executor.stopExecutionActions(client);
    }

    /** 执行器视角的宿主实现：只读写本类的任务/路径态，不引入新的任务语义。 */
    private final class ExecutorHost implements MovementHost {

        @Override
        public List<BlockPos> path() {
            return PathController.this.path;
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
        public CalculationContext calculationContext() {
            return PathController.this.executionContext;
        }
    }

    /** 执行器到达目标时的收尾（与 tickTask 的到达分支等价）。 */
    private void onExecutionArrival(MinecraftClient client, ClientPlayerEntity player) {
        if (task == TaskType.GOTO) {
            stop("已到达目的地");
        } else if (task == TaskType.EXPLORE) {
            handleExploreArrival(client, player);
        } else if (task == TaskType.MINE) {
            handleMineArrival(client, player);
        } else if (task == TaskType.SUPPLY) {
            handleSupplyArrival(client, player);
        } else {
            search = null;
            path = null;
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
        pathCosts = null;
        executionContext = null;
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
