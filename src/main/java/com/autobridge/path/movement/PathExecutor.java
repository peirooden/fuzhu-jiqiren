package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.autobridge.AutoBridgeClient;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.BlockBreaker;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.LedgeClamp;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.TemporaryBlockTracker;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.map.AbridgeMapIntegration;
import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.world.WorldCacheService;
import com.autobridge.util.Log;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 寻路执行器（编排层）：负责路径推进、合法位置贴合、偏离/可行性校验、成本前瞻、疾跑决策、
 * 卡住/段超时检测、宿主的失败/重算/停止回调以及输入释放，并每 tick 调用当前
 * {@link Movement#tick(MoveContext)} 执行单条边的具体动作。
 *
 * <h2>每 tick 的流程</h2>
 * <ol>
 *   <li><b>到达 / 推进</b>：到达目标交给宿主收尾；否则 {@link #advanceAlongPath} 推进 {@code pathIndex}；</li>
 *   <li><b>取当前/下一步 Movement</b>：优先复用搜索给出的真实边对象，旧路径来源回退到几何分类；</li>
 *   <li><b>合法位置贴合</b>：{@link #snapToValidSegment} 处理掉线/击退往回、被传送往后跳；</li>
 *   <li><b>偏离检查</b>：{@link #isOffPath} 横向容忍 + 宽限 tick + 硬上限；</li>
 *   <li><b>当前节点可行性</b>：{@link MovementLookahead#isStepFeasible}；</li>
 *   <li><b>成本前瞻</b>：{@link MovementLookahead#verify} 看接下来的 2~3 步；</li>
 *   <li><b>分派执行</b>：{@code currentMove.tick(ctx)} 返回 {@link MovementStatus}；
 *       SUCCESS 推进下标，FAILED/UNREACHABLE 记录失败并局部重算，其余保持。</li>
 * </ol>
 *
 * <p>所有可变状态都在 {@link ExecutionState} 里；各边的清障/放置/跳跃/游泳/下落/跑酷/攀爬逻辑
 * 位于 {@link Movement} 及其子类。行为、状态文案、相机分离与 {@link InputArbiter} 语义保持与原实现一致。
 */
public final class PathExecutor {

    // ---------------------------------------------------------------- 执行器容错参数（对齐 Baritone PathExecutor）

    /** 偏离路径的容忍横向距离（Baritone {@code MAX_DIST_FROM_PATH}），持续过久才局部重算。 */
    private static final double OFF_PATH_TOLERANCE = 2.0D;

    /** 偏离路径的硬上限（Baritone {@code MAX_MAX_DIST_FROM_PATH}），超过立刻局部重算。 */
    private static final double OFF_PATH_MAX_DISTANCE = 3.0D;

    /** 横向距离在容忍值与硬上限之间允许持续的 tick（Baritone {@code MAX_TICKS_AWAY} 的缩短版）。 */
    private static final int OFF_PATH_GRACE_TICKS = 60;

    /** 单个路径段允许的最长 tick：基础值 + 每格余量（超时说明被卡住/绕远了，局部重算）。 */
    private static final int SEGMENT_BASE_TICKS = 100;
    private static final int SEGMENT_TICKS_PER_BLOCK = 25;

    /** 同一路径段上允许回退（贴回已走过的节点）的次数，超出就局部重算，避免来回鬼畜。 */
    private static final int MAX_BACKTRACKS = 4;

    /** 一次前瞻重算的最小间隔（毫秒）：{@link MovementLookahead#REPLAN_COOLDOWN_TICKS} tick。 */
    private static final long LOOKAHEAD_REPLAN_COOLDOWN_MILLIS = MovementLookahead.REPLAN_COOLDOWN_TICKS * 50L;

    private final MovementHost host;

    private final ExecutionState state = new ExecutionState();

    private final SprintPlanner sprintPlanner = new SprintPlanner();

    private final MovementLookahead lookahead = new MovementLookahead();

    /** 与挖矿/补给共用的 Baritone 风格破坏器。 */
    private final BlockBreaker breaker = new BlockBreaker();

    /** 通过原版按键放置后，下一 tick 确认并通知地图/缓存的方块坐标。 */
    private BlockPos pendingPlaceNotify;

    /** 跨 tick 计划动作余量：只在历史最高路径下标之后累计，防止相邻两步互相回退刷新超时。 */
    private final HighWater highWater = new HighWater();

    /** 当前路径步的原始估算代价（搜索时缓存），供 HighWater 预算使用。 */
    private double movementOriginalCost = Double.NaN;

    // ---------------------------------------------------------------- 诊断：计划/实际耗时记录（不参与执行决策）

    /** 计划耗时 vs 实际耗时记录器；仅在 {@link PathingConfig#recordMovementTimings} 为 true 时启用。 */
    private final PathTiming pathTiming = new PathTiming();

    /** 当前挂起计时的移动与下标（用于判断是否已为当前段调用过 begin）。 */
    private Movement timingMove;
    private int timingIndex = -1;
    private boolean timingHeldForFall;
    private int timingSamplesSinceLog;
    private int timingSamplesSinceMismatchLog;

    private static final int TIMING_LOG_INTERVAL = 20;
    private static final int TIMING_MISMATCH_LOG_INTERVAL = 10;

    /**
     * 旧路径来源（没有 host.movements()）回退分类出的 Movement 缓存：按路径对象+下标复用同一对象，
     * 让 PathTiming 的身份匹配能够收尾；路径切换/停止时清空。
     */
    private final Map<Integer, Movement> fallbackMovements = new HashMap<>();
    private List<BlockPos> fallbackPathRef;

    /** 当前疾跑跳跃飞行控制（Soprano SprintJump）；非空表示正在按模拟飞行控制。 */
    private SprintJump flight;

    /** 下界悬崖/岩浆边规避的列扫描缓存（每个执行器独立，换路径/停止时清空）。 */
    private final CliffAvoidance.Memo cliffMemo = new CliffAvoidance.Memo();

    public PathExecutor(MovementHost host) {
        this.host = host;
        this.timingSamplesSinceMismatchLog = TIMING_MISMATCH_LOG_INTERVAL;
    }

    /** PathController 设置新路径/新下标时的入口：重置不适用的 HighWater 记忆并委托 ExecutionState。 */
    public void onNewPath(int newIndex, BlockPos playerPos) {
        if (this.highWater.high() >= 0 && newIndex < this.highWater.high()) {
            this.highWater.forget();
        }
        this.flight = null;
        this.cliffMemo.clear();
        abandonTiming();
        resetFallbackMovements();
        this.state.onNewPath(newIndex, playerPos);
    }

    /**
     * 路径头部被裁剪掉 {@code removedPrefixNodes} 个节点时同步执行器状态：
     * 历史最高水位与所有路径下标一起左移，保证卡死检测、段计时和回退记录仍指向同一条边。
     *
     * <p>调用约定：宿主报告的是“路径列表本身已经裁掉这么多节点”，执行器据此一次性调整下标；
     * 调用方不要再额外改 {@code state().pathIndex}。裁剪量小于等于 0 时无操作。
     */
    public void notePathPrefixRemoved(int removedPrefixNodes) {
        if (removedPrefixNodes <= 0) {
            return;
        }
        // 只有旧下标严格大于裁剪量时，当前段的前驱节点（pathIndex-1）也还在；否则当前段已被裁掉。
        boolean currentSurvives = this.state.pathIndex > removedPrefixNodes;
        this.highWater.shift(removedPrefixNodes);
        this.state.pathIndex = Math.max(0, this.state.pathIndex - removedPrefixNodes);
        if (this.state.segmentIndex >= removedPrefixNodes) {
            this.state.segmentIndex -= removedPrefixNodes;
        } else {
            this.state.segmentIndex = -1;
        }
        this.state.resetSegmentClock();
        if (this.state.lastBacktrackFrom >= removedPrefixNodes
                && this.state.lastBacktrackTo >= removedPrefixNodes
                && this.state.lastBacktrackFrom >= 0 && this.state.lastBacktrackTo >= 0) {
            this.state.lastBacktrackFrom -= removedPrefixNodes;
            this.state.lastBacktrackTo -= removedPrefixNodes;
        } else {
            this.state.lastBacktrackFrom = -1;
            this.state.lastBacktrackTo = -1;
        }
        if (!currentSurvives) {
            this.state.currentMove = null;
            this.state.nextMove = null;
            this.state.segmentIndex = -1;
            this.state.phase = ExecutionState.Phase.IDLE;
            this.state.sprintRequested = false;
            this.flight = null;
            abandonTiming();
        } else if (this.timingIndex >= 0) {
            if (this.timingIndex >= removedPrefixNodes) {
                this.timingIndex -= removedPrefixNodes;
            } else {
                abandonTiming();
            }
        }
        // 回退分类缓存按路径下标索引；裁剪后键位不再有效，直接丢弃，按需在下一 tick 重建。
        this.cliffMemo.clear();
        resetFallbackMovements();
    }

    /** 执行器状态（宿主用它读路径下标、安全取消、执行阶段）。 */
    public ExecutionState state() {
        return this.state;
    }

    // ---------------------------------------------------------------- 包内服务（供 Movement 子类使用）

    MovementHost host() {
        return this.host;
    }

    BlockBreaker breaker() {
        return this.breaker;
    }

    void markPendingPlaceNotify(BlockPos pos) {
        this.pendingPlaceNotify = pos;
    }

    /** 疾跑决策（由 {@link SprintPlanner} 给出）；由地面移动在确定 inWater/sink 后调用。 */
    SprintPlanner.Decision decideSprint(MoveContext ctx, boolean inWater, boolean sink) {
        SprintPlanner.Decision decision = this.sprintPlanner.decide(ctx.world, ctx.player, ctx.path, ctx.pathIndex,
                this.state.currentMove, this.state.nextMove, inWater, sink, this.host.calculationContext());
        if (decision.sprint && cliffSprintUnsafe(ctx)) {
            return SprintPlanner.Decision.no("下界岩浆/悬崖边不疾跑");
        }
        return decision;
    }

    /** 下界（Nether）岩浆/悬崖边执行侧疾跑否决（与搜索侧 CliffAvoidance 加价一致）。 */
    private boolean cliffSprintUnsafe(MoveContext ctx) {
        World world = ctx.world;
        if (world == null || ctx.path == null || ctx.pathIndex < 1 || ctx.pathIndex >= ctx.path.size()) {
            return false;
        }
        if (!CliffAvoidance.cliffEdges(world)) {
            return false;
        }
        BlockPos src = ctx.path.get(ctx.pathIndex - 1);
        BlockPos dest = ctx.path.get(ctx.pathIndex);
        if (CliffAvoidance.nearADrop(world, this.cliffMemo, src.getX(), src.getY(), src.getZ())
                || CliffAvoidance.nearADrop(world, this.cliffMemo, dest.getX(), dest.getY(), dest.getZ())) {
            return true;
        }
        CliffAvoidance.Cells cells = CliffAvoidance.of(world);
        if (src.getX() != dest.getX() && src.getZ() != dest.getZ()) {
            return CliffAvoidance.diagonalByLava(cells, src.getX(), src.getY(), src.getZ(),
                    dest.getX(), dest.getY(), dest.getZ());
        }
        return CliffAvoidance.traverseByLava(cells, src.getX(), src.getY(), src.getZ(),
                dest.getX(), dest.getZ());
    }

    /** 卡住检测（Baritone 的 movementTimeout 近似）：位置连续多少 tick 没有明显位移就局部重算。 */
    boolean checkStuck(MoveContext ctx, MovementState moveState, boolean swimming) {
        ClientPlayerEntity player = ctx.player;
        if (!this.state.stuckAnchorValid) {
            this.state.stuckAnchorValid = true;
            this.state.stuckAnchorX = player.getX();
            this.state.stuckAnchorY = player.getY();
            this.state.stuckAnchorZ = player.getZ();
            this.state.stuckTicks = 0;
            return false;
        }
        double sx = player.getX() - this.state.stuckAnchorX;
        double sy = player.getY() - this.state.stuckAnchorY;
        double sz = player.getZ() - this.state.stuckAnchorZ;
        if (sx * sx + sy * sy + sz * sz > 0.04D) {
            this.state.stuckAnchorX = player.getX();
            this.state.stuckAnchorY = player.getY();
            this.state.stuckAnchorZ = player.getZ();
            this.state.stuckTicks = 0;
            return false;
        }
        this.state.stuckTicks++;
        if (this.state.stuckTicks > Math.max(10, PathingConfig.stuckTicks)) {
            recordMoveFailure();
            if (swimming || this.state.phase == ExecutionState.Phase.SWIMMING) {
                recordSwimStall(null, null);
            }
            if (moveState != null) {
                moveState.fail("卡住");
                moveState.markFailureRecorded();
                moveState.markFailureHandled();
            }
            abandonTiming();
            this.host.requestReplan("卡住");
            return true;
        }
        return false;
    }

    /** 当前路径段是否执行超时（只计移动/跑酷/攀爬/游泳/下落的 tick，不含挖掘、放置、开门的 tick）。 */
    boolean checkSegmentTimeout(MoveContext ctx, MovementState moveState, BlockPos prev, BlockPos target,
                                boolean swimming) {
        this.state.segmentTicks++;
        double dist = Math.hypot(target.getX() - prev.getX(), target.getZ() - prev.getZ());
        int limit = SEGMENT_BASE_TICKS
                + (int) Math.ceil(Math.max(1.0D, dist) * SEGMENT_TICKS_PER_BLOCK)
                + (target.getY() > prev.getY() ? 40 : 0);
        if (this.state.segmentTicks > limit) {
            recordMoveFailure(prev, target);
            if (swimming || this.state.phase == ExecutionState.Phase.SWIMMING) {
                recordSwimStall(prev, target);
            }
            if (moveState != null) {
                moveState.fail("路径段超时 " + MoveGeometry.shortPos(target));
                moveState.markFailureRecorded();
                moveState.markFailureHandled();
            }
            abandonTiming();
            this.host.requestReplan("路径段超时 " + MoveGeometry.shortPos(target));
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- 主入口

    /**
     * 执行当前路径（原 {@code PathController.executePath}）。宿主必须保证 {@code path != null && !path.isEmpty()}。
     */
    public void execute(MinecraftClient client, ClientPlayerEntity player) {
        syncTimingEnabled();
        List<BlockPos> path = this.host.path();
        if (path == null || path.isEmpty()) {
            abandonTiming();
            releaseJump(client);
            InputArbiter.clearMovement();
            LedgeClamp.setActive(false);
            return;
        }
        World world = client.world;
        BlockPos playerPos = MoveGeometry.pathPos(world, player, activeContext());

        // 疾跑跳跃在空中时由模拟全权接管输入；落地后在同一 tick 接回普通路径执行
        if (this.flight != null && flySprintJump(client, player, world, path, playerPos)) {
            return;
        }

        // 每 tick 统一复位边缘钳制：只有「走向边缘放置」那一步会重新打开它。
        LedgeClamp.setActive(false);

        // 上一 tick 的挖掘/放置已由原版输入链路完成：清理状态并通知地图/缓存
        if (world != null) {
            if (this.state.breakingPos != null && !MoveGeometry.isSolid(world, this.state.breakingPos)) {
                notifyBlockChanged(world, this.state.breakingPos);
                this.host.notePathDugBlock(world, this.state.breakingPos, this.state.breakingBeforeState);
                this.breaker.reset();
                this.state.breakingPos = null;
                this.state.breakingBeforeState = null;
                this.state.breakingTicks = 0;
                this.state.breakingStarted = false;
            }
            if (this.pendingPlaceNotify != null && MoveGeometry.isSolid(world, this.pendingPlaceNotify)) {
                notifyBlockChanged(world, this.pendingPlaceNotify);
                TemporaryBlockTracker.record(this.pendingPlaceNotify);
                this.pendingPlaceNotify = null;
            }
            settleCompletedPlacement(client, world);
        }

        // 0) 到达判定（任务级收尾交给宿主：GOTO 停止 / EXPLORE 记区块 / FOLLOW 清路径）
        if (this.host.isAtGoal(player)) {
            abandonTiming();
            this.host.handleArrival(client, player);
            return;
        }

        // 1) 推进 pathIndex：落到节点上（或到达水中节点的水平列）即完成该节点
        advanceAlongPath(player, world, playerPos);

        if (this.state.pathIndex >= path.size()) {
            abandonTiming();
            this.host.handlePathFinished(client, player);
            return;
        }

        BlockPos target = path.get(this.state.pathIndex);
        BlockPos prevNode = this.state.pathIndex > 0 ? path.get(this.state.pathIndex - 1) : playerPos;
        boolean newSegment = this.state.segmentIndex != this.state.pathIndex;
        if (newSegment) {
            this.state.segmentIndex = this.state.pathIndex;
            this.state.resetSegmentClock();
            if (PathingConfig.debugPathPlan) {
                Log.LOGGER.info("[PathPlan] idx={}/{} from={} plan={}",
                        this.state.pathIndex, path.size(),
                        MoveGeometry.shortPos(playerPos),
                        describeNear(path, 0, Math.min(path.size() - 1, 14)));
            }
        }

        // 当前/下一步移动描述（搜索真实边对象 或 分类器 + 搜索估算代价），供前瞻、疾跑衔接与调试使用
        double[] costs = this.host.pathCosts();
        List<Movement> movements = this.host.movements();
        boolean hostProvidesMoves = movements != null && this.state.pathIndex >= 1
                && movements.size() == path.size() - 1;
        Movement currentMove = movementAt(world, path, this.state.pathIndex, costs, playerPos, movements);
        if (currentMove != null && (newSegment || this.state.currentMove != currentMove || !hostProvidesMoves)) {
            currentMove.reset();
        }
        this.state.currentMove = currentMove;
        this.state.nextMove = this.state.pathIndex + 1 < path.size()
                ? movementAt(world, path, this.state.pathIndex + 1, costs, playerPos, movements)
                : null;
        if (newSegment) {
            this.movementOriginalCost = currentMove != null && currentMove.hasCost()
                    ? currentMove.getCostOrNaN()
                    : PathMoveClassifier.estimatedCost(costs, this.state.pathIndex);
        }

        boolean relocatingForPlacement = this.state.phase == ExecutionState.Phase.PLACING
                && this.state.placingPos != null;

        // 2) Baritone PathExecutor 的“合法位置”贴合：被击退/掉线回到已走过的段就退回去，
        //    被传送/一次跨过多个节点就往前跳（跳过 +1/+2 避免打断正在放置或开门的节点）。
        if (!relocatingForPlacement && snapToValidSegment(client, player, playerPos, path)) {
            abandonTiming();
            return;
        }

        // 3) 偏离路径：横向距离用容忍值 + 宽限 tick，硬上限立刻重算；竖直显著不符立刻重算
        if (!relocatingForPlacement && isOffPath(player, world, prevNode, target, playerPos)) {
            abandonTiming();
            this.host.requestReplan("偏离路径");
            return;
        }

        // 4) 当前节点在现在的世界/配置下是否仍可执行（含跑酷中间列、下落列、对角侧边、支撑/放置）
        if (!MovementLookahead.isStepFeasible(world, prevNode, target, playerPos, this.activeContext())) {
            logNodeInvalid(client, player, world, path, prevNode, target, playerPos);
            abandonTiming();
            this.host.requestReplan("路径节点失效 " + MoveGeometry.shortPos(target));
            return;
        }
        if (!PathBlockRules.canStepAcrossDoor(world, playerPos, target)) {
            abandonTiming();
            this.host.requestReplan("门口方向受阻 " + MoveGeometry.shortPos(target));
            return;
        }

        // 5) 成本前瞻（Baritone costVerificationLookahead）：接下来 2~3 步是否仍可行 / 成本是否显著升高
        if (lookaheadStep(world, path, costs, currentMove)) {
            abandonTiming();
            return;
        }

        // 6) 分派执行：每条边由自己的 Movement 子类负责本 tick 的动作与状态机
        Movement active = currentMove != null
                ? currentMove
                : Movement.create(prevNode != null ? prevNode : playerPos, target,
                        PathMoveClassifier.classify(world, prevNode != null ? prevNode : playerPos, target,
                                activeContext()),
                        PathMoveClassifier.estimatedCost(costs, this.state.pathIndex));
        if (currentMove == null) {
            active.reset();
            this.state.currentMove = active;
        }
        beginSegmentTiming(player, playerPos, active, costs, newSegment);
        // 专用疾跑跳跃：着地且当前条件满足时接管本 tick 的起跳（默认关闭，见 SprintJump.enabled）
        if (SprintJump.enabled && this.flight == null
                && player.isOnGround() && !player.isSneaking()
                && !player.isTouchingWater() && !player.isInLava()
                && this.state.breakingPos == null && this.state.placingPos == null
                && this.state.openingDoorPos == null) {
            SprintJump planned = SprintJump.plan(world, player, path, this.state.pathIndex,
                    hostProvidesMoves ? movements : null, activeContext());
            if (planned != null) {
                this.flight = planned;
                float yaw = planned.steerYaw(player);
                this.state.phase = ExecutionState.Phase.MOVING;
                this.state.sprintRequested = true;
                SmoothAim.setYawTarget(yaw);
                InputArbiter.setMovement((float) planned.forwardX(), (float) planned.forwardZ());
                InputArbiter.setSprinting(true);
                setForcedJump(client, true);
                this.host.setStatusText("疾跑跳跃 · 节点 " + this.host.nodesExpanded()
                        + " · 路径点 " + this.state.pathIndex + "/" + path.size());
                return;
            }
        }
        MoveContext moveCtx = new MoveContext(this, this.host, client, player, world, path, playerPos,
                prevNode, target, this.state.pathIndex, this.state, this.host.calculationContext());
        MovementStatus status = active.tick(moveCtx);
        this.pathTiming.afterSprint(active);
        if (status == MovementStatus.PREPPING || status == MovementStatus.WAITING) {
            this.timingHeldForFall = true;
        }
        if (status == MovementStatus.RUNNING) {
            int timeout = Math.max(20, PathingConfig.stuckTicks);
            if (highWater.tick(this.state.pathIndex, this.movementOriginalCost, timeout)) {
                int idx = Math.max(1, Math.min(highWater.high(), path.size() - 1));
                BlockPos stuckTo = path.get(idx);
                BlockPos stuckFrom = idx > 0 ? path.get(idx - 1) : playerPos;
                recordMoveFailure(stuckFrom, stuckTo);
                highWater.forget();
                abandonTiming();
                this.host.requestReplan("高水位卡死 " + MoveGeometry.shortPos(stuckTo));
                return;
            }
        }
        if (status == MovementStatus.RUNNING) {
            applyHeadHit(active, client, player, world, path, playerPos);
        }
        handleMovementStatus(status, active, path, player);
    }

    /**
     * 疾跑跳跃飞行控制（移植自 Soprano {@code PathExecutor.fly/steer}）。
     *
     * @return {@code true} 表示本 tick 仍在空中并由模拟接管输入；{@code false} 表示已落地/失效并接回执行
     */
    private boolean flySprintJump(MinecraftClient client, ClientPlayerEntity player, World world,
                                  List<BlockPos> path, BlockPos playerPos) {
        SprintJump jump = this.flight;
        if (jump == null) {
            return false;
        }
        if (SprintJump.enabled && !player.isOnGround() && !player.isTouchingWater()
                && !player.isInLava() && !player.isClimbing()
                && jump.ticks() < SprintJump.MAX_TICKS) {
            float yaw = jump.steerYaw(player);
            int throttle = jump.throttle();
            boolean push = throttle == SprintJump.PUSH;
            float magnitude = push ? 1.0F : throttle == SprintJump.BACK ? -1.0F : 0.0F;
            SmoothAim.setYawTarget(yaw);
            InputArbiter.setMovement((float) (jump.forwardX() * magnitude),
                    (float) (jump.forwardZ() * magnitude));
            InputArbiter.setSprinting(push);
            this.state.sprintRequested = push;
            this.state.phase = ExecutionState.Phase.MOVING;
            setForcedJump(client, false);
            this.host.setStatusText("疾跑跳跃 · 节点 " + this.host.nodesExpanded()
                    + " · 路径点 " + this.state.pathIndex + "/" + path.size());
            return true;
        }
        // 落地/入水/超时：在飞行覆盖的段里找回玩家所在的那一段
        int runway = Math.max(1, jump.runwayCells());
        int firstMovement = Math.max(0, this.state.pathIndex - 1);
        int lastMovement = Math.min(path.size() - 2, firstMovement + runway - 1);
        if (world != null && lastMovement >= firstMovement) {
            double[] costs = this.host.pathCosts();
            List<Movement> movements = this.host.movements();
            for (int movementIndex = firstMovement; movementIndex <= lastMovement; movementIndex++) {
                Movement movement = movementAt(world, path, movementIndex + 1, costs, playerPos, movements);
                if (movement != null && movement.validPositions().contains(playerPos)) {
                    this.state.pathIndex = movementIndex + 1;
                    break;
                }
            }
        }
        this.flight = null;
        InputArbiter.clearMovement();
        InputArbiter.setSprinting(false);
        this.state.sprintRequested = false;
        setForcedJump(client, false);
        this.state.segmentIndex = -1;
        this.state.resetSegmentClock();
        this.state.ticksAway = 0;
        abandonTiming();
        return false;
    }

    /** 顶头跳（HeadHit）：平层走廊里在移动 tick 之后补一个跳跃，获得起跳初速度（默认关闭）。 */
    private void applyHeadHit(Movement active, MinecraftClient client, ClientPlayerEntity player, World world,
                              List<BlockPos> path, BlockPos playerPos) {
        if (!HeadHit.enabled || active == null || world == null || player == null || path == null
                || !this.state.sprintRequested) {
            return;
        }
        boolean sneaking = player.isSneaking() || this.state.forcedPathSneak
                || Boolean.TRUE.equals(active.getState().getInputStates().get(MovementState.Input.SNEAK));
        boolean busy = this.state.breakingPos != null || this.state.placingPos != null
                || this.state.openingDoorPos != null
                || this.state.phase == ExecutionState.Phase.BREAKING
                || this.state.phase == ExecutionState.Phase.PLACING
                || this.state.phase == ExecutionState.Phase.OPENING_DOOR;
        CalculationContext context = activeContext();
        if (!HeadHit.canStart(active, player, world, playerPos, sneaking, busy, context)) {
            return;
        }
        int dirX = active.to.getX() - active.from.getX();
        int dirY = active.to.getY() - active.from.getY();
        int dirZ = active.to.getZ() - active.from.getZ();
        if (dirY != 0) {
            return;
        }
        BlockPos dir = new BlockPos(dirX, 0, dirZ);
        if (!HeadHit.underHeadBonkCeiling(world, player, dir, playerPos)
                || !HeadHit.clearOfLedgesAhead(world, path, this.state.pathIndex, dir, context)) {
            return;
        }
        setForcedJump(client, true);
        active.getState().setInput(MovementState.Input.JUMP, true);
    }

    /**
     * 处理 {@link Movement#tick(MoveContext)} 返回的状态：
     * SUCCESS → 推进路径下标；UNREACHABLE/FAILED → 记录失败边并请求局部重算；
     * PREPPING/WAITING/RUNNING → 保持当前边。
     */
    private void handleMovementStatus(MovementStatus status, Movement movement, List<BlockPos> path,
                                      ClientPlayerEntity player) {
        if (status == null) {
            return;
        }
        switch (status) {
            case SUCCESS -> {
                if (movement == null || path == null || this.state.pathIndex >= path.size()) {
                    abandonTiming();
                    return;
                }
                // 本段动作（放置/跑酷/立柱）完成：让走位瞄准立即接管，不被精确模式优先窗挡 400ms
                SmoothAim.releasePrecise();
                finishSegmentTiming(movement, this.state.segmentTicks, player);
                this.state.pathIndex = this.state.pathIndex + 1;
                this.state.segmentIndex = -1;
                this.state.resetSegmentClock();
                this.state.onSegmentProgress();
            }
            case UNREACHABLE, FAILED -> {
                MovementState moveState = movement != null ? movement.getState() : null;
                if (moveState != null && moveState.isFailureHandled()) {
                    abandonTiming();
                    return;
                }
                if (moveState == null || !moveState.isFailureRecorded()) {
                    if (movement != null) {
                        recordMoveFailure(movement.from, movement.to);
                    } else {
                        recordMoveFailure();
                    }
                }
                if (moveState != null) {
                    moveState.markFailureRecorded();
                    moveState.markFailureHandled();
                }
                String reason = moveState != null && moveState.getFailureReason() != null
                        ? moveState.getFailureReason()
                        : ("移动失败 " + (movement != null ? MoveGeometry.shortPos(movement.to) : "?"));
                abandonTiming();
                this.host.requestReplan(reason);
            }
            default -> {
                // PREPPING / WAITING / RUNNING：继续执行同一条边
                if (status == MovementStatus.CANCELED) {
                    abandonTiming();
                }
            }
        }
    }

    // ---------------------------------------------------------------- 失败记录 / 上下文

    /**
     * 记录当前执行边的失败，供下次搜索避开/惩罚。优先用 {@code currentMove.from/to}，
     * 不可用时退回给定的 {@code fallbackFrom -> fallbackTo}（两者都为空时再从当前路径下标推导）。
     */
    void recordMoveFailure(BlockPos fallbackFrom, BlockPos fallbackTo) {
        Movement current = this.state.currentMove;
        BlockPos from = current != null ? current.from : fallbackFrom;
        BlockPos to = current != null ? current.to : fallbackTo;
        if ((from == null || to == null) && fallbackFrom == null && fallbackTo == null) {
            List<BlockPos> path = this.host.path();
            int idx = this.state.pathIndex;
            if (path != null && idx >= 0 && idx < path.size()) {
                to = path.get(idx);
                from = idx > 0 ? path.get(idx - 1) : null;
            }
        }
        if (from != null && to != null) {
            this.host.recordFailedMove(from, to);
        }
    }

    void recordMoveFailure() {
        recordMoveFailure(null, null);
    }

    /** 记录游泳卡住的边（与通用失败记忆分开，搜索端对游泳边施加单独惩罚）。 */
    void recordSwimStall(BlockPos fallbackFrom, BlockPos fallbackTo) {
        Movement current = this.state.currentMove;
        BlockPos from = current != null ? current.from : fallbackFrom;
        BlockPos to = current != null ? current.to : fallbackTo;
        if ((from == null || to == null) && fallbackFrom == null && fallbackTo == null) {
            List<BlockPos> path = this.host.path();
            int idx = this.state.pathIndex;
            if (path != null && idx >= 0 && idx < path.size()) {
                to = path.get(idx);
                from = idx > 0 ? path.get(idx - 1) : null;
            }
        }
        if (from != null && to != null) {
            this.host.recordSwimStall(from, to);
        }
    }

    /** 当前执行上下文里的开关优先（挖矿任务可独立覆盖），为空时退回全局配置。 */
    private CalculationContext activeContext() {
        return this.host.calculationContext();
    }

    private void logNodeInvalid(MinecraftClient client, ClientPlayerEntity player, World world,
                                List<BlockPos> path, BlockPos prevNode, BlockPos target, BlockPos playerPos) {
        CalculationContext active = this.activeContext();
        boolean allowDoors = active != null ? active.allowOpenDoors() : PathingConfig.allowOpenDoors;
        boolean allowBreak = active != null ? active.allowBreak() : PathingConfig.allowBreak;
        boolean allowMagma = active != null
                ? active.allowWalkOnMagmaBlocks() : PathingConfig.allowWalkOnMagmaBlocks;
        Log.LOGGER.info(
                "[PathDiag] NODE_INVALID idx={}/{} prev={} target={} player={} pos={} d=({},{},{}) "
                        + "tBlock={} tUp={} tDown={} tPass={} tUpPass={} tBreak={} tUpBreak={} "
                        + "walkOnDown={} allowPlace={} allowBreak={} placeAnchor={}",
                this.state.pathIndex, path.size(), MoveGeometry.shortPos(prevNode), MoveGeometry.shortPos(target),
                MoveGeometry.shortPos(playerPos), MoveGeometry.shortPos(player.getBlockPos()),
                target.getX() - prevNode.getX(), target.getY() - prevNode.getY(), target.getZ() - prevNode.getZ(),
                world.getBlockState(target), world.getBlockState(target.up()), world.getBlockState(target.down()),
                PathBlockRules.canWalkThrough(world, target, allowDoors),
                PathBlockRules.canWalkThrough(world, target.up(), allowDoors),
                PathBlockRules.canBreak(world, target), PathBlockRules.canBreak(world, target.up()),
                PathBlockRules.canWalkOn(world, target.down(), allowMagma), Movement.allowPlace(active),
                allowBreak, MoveGeometry.supportAnchorSummary(world, target.down(), allowMagma));
    }

    /**
     * 取路径第 {@code index} 步的 Movement：优先使用搜索给出的真实边对象（保留搜索期胜出的边类型），
     * 预规划拼接/直接立柱等旧路径来源没有 movements 时回退到几何分类。
     *
     * <p>回退分支按“路径对象 + 下标”缓存同一 Movement 实例，保证同一段跨 tick 对象身份稳定，
     * {@link PathTiming} 的身份匹配才能在完成时收尾；代价每 tick 仍按最新估算刷新，与原先每次
     * 新建的语义一致。
     */
    private Movement movementAt(World world, List<BlockPos> path, int index, double[] costs,
                                BlockPos playerPos, List<Movement> movements) {
        if (index < 0 || index >= path.size()) {
            return null;
        }
        if (movements != null && index >= 1 && movements.size() == path.size() - 1) {
            return movements.get(index - 1);
        }
        BlockPos to = path.get(index);
        BlockPos from = index > 0 ? path.get(index - 1) : (playerPos != null ? playerPos : to);
        double estimated = PathMoveClassifier.estimatedCost(costs, index);
        if (!PathingConfig.recordMovementTimings) {
            // 默认关闭诊断时保持原有每次新建的语义，避免缓存影响任何执行行为。
            return Movement.create(from, to, PathMoveClassifier.classify(world, from, to, activeContext()), estimated);
        }
        if (this.fallbackPathRef != path) {
            this.fallbackPathRef = path;
            this.fallbackMovements.clear();
        }
        Movement cached = this.fallbackMovements.get(index);
        if (cached != null && cached.from.equals(from) && cached.to.equals(to)) {
            cached.overrideCost(estimated);
            return cached;
        }
        PathMoveType type = PathMoveClassifier.classify(world, from, to, activeContext());
        Movement created = Movement.create(from, to, type, estimated);
        this.fallbackMovements.put(index, created);
        return created;
    }

    // ---------------------------------------------------------------- 诊断：计划/实际耗时接入

    private void syncTimingEnabled() {
        boolean enabled = PathingConfig.recordMovementTimings;
        if (this.pathTiming.isEnabled() == enabled) {
            return;
        }
        this.pathTiming.setEnabled(enabled);
        if (!enabled) {
            this.timingMove = null;
            this.timingIndex = -1;
            this.timingHeldForFall = false;
            this.timingSamplesSinceLog = 0;
            this.timingSamplesSinceMismatchLog = TIMING_MISMATCH_LOG_INTERVAL;
            resetFallbackMovements();
        }
    }

    private void beginSegmentTiming(ClientPlayerEntity player, BlockPos playerPos, Movement active,
                                    double[] costs, boolean newSegment) {
        if (!PathingConfig.recordMovementTimings || active == null || player == null) {
            return;
        }
        if (!newSegment && this.timingIndex == this.state.pathIndex && this.timingMove == active) {
            return;
        }
        if (this.timingMove != active || this.timingIndex != this.state.pathIndex) {
            this.pathTiming.abandon();
        }
        double planned = active.hasCost() ? active.getCostOrNaN()
                : PathMoveClassifier.estimatedCost(costs, this.state.pathIndex);
        // 只读现有路径估算作为“重算代价”参考，不调用 Movement.recalculateCost 以免改写移动缓存影响行为。
        double recost = PathMoveClassifier.estimatedCost(costs, this.state.pathIndex);
        this.timingHeldForFall = false;
        this.timingMove = active;
        this.timingIndex = this.state.pathIndex;
        this.pathTiming.begin(active, playerPos, planned, recost, 0, 0,
                player.isSprinting(), player.isTouchingWater(),
                player.getVelocity().x, player.getVelocity().z,
                player.isUsingItem(), player.age);
    }

    private void finishSegmentTiming(Movement movement, int ticks, ClientPlayerEntity player) {
        if (!PathingConfig.recordMovementTimings || !this.pathTiming.isEnabled() || player == null) {
            if (this.timingMove == movement) {
                this.timingMove = null;
                this.timingIndex = -1;
            }
            this.timingHeldForFall = false;
            return;
        }
        boolean produced = this.pathTiming.finish(movement, ticks, player.age,
                player.isUsingItem(), this.timingHeldForFall);
        if (this.timingMove == movement) {
            this.timingMove = null;
            this.timingIndex = -1;
        }
        this.timingHeldForFall = false;
        if (produced) {
            handleTimingSample(this.pathTiming.lastSample());
        }
    }

    private void abandonTiming() {
        this.pathTiming.abandon();
        this.timingMove = null;
        this.timingIndex = -1;
        this.timingHeldForFall = false;
    }

    private void resetFallbackMovements() {
        this.fallbackMovements.clear();
        this.fallbackPathRef = null;
    }

    private void handleTimingSample(PathTiming.Sample sample) {
        if (sample == null || !PathingConfig.recordMovementTimings) {
            return;
        }
        this.timingSamplesSinceLog++;
        this.timingSamplesSinceMismatchLog++;
        boolean gross = sample.hasPlannedCost()
                && (sample.actualTicks > sample.plannedCost * 2.0D + 4.0D
                        || sample.plannedCost > sample.actualTicks * 3.0D + 4.0D);
        if (gross && this.timingSamplesSinceMismatchLog >= TIMING_MISMATCH_LOG_INTERVAL) {
            this.timingSamplesSinceMismatchLog = 0;
            this.timingSamplesSinceLog = 0;
            Log.LOGGER.info("[PathTiming] MISMATCH ratio={} {}",
                    String.format("%.2f", sample.actualTicks / sample.plannedCost), sample);
            return;
        }
        if (this.timingSamplesSinceLog >= TIMING_LOG_INTERVAL) {
            this.timingSamplesSinceLog = 0;
            Log.LOGGER.info("[PathTiming] summary count={} last={}",
                    this.pathTiming.sampleCount(), sample);
        }
    }

    /**
     * 成本前瞻（Baritone {@code costVerificationLookahead}）：往前看 {@link MovementLookahead#LOOKAHEAD_MOVES} 步，
     * 发现失效/成本显著升高就请求局部重算。
     *
     * @return {@code true} 表示已经请求重算（调用方直接返回）
     */
    private boolean lookaheadStep(World world, List<BlockPos> path, double[] costs, Movement currentMove) {
        if (!this.state.isLookaheadSafe()) {
            return false; // 正在挖/放/开门/立柱/跑酷/下落，不能打断
        }
        if (currentMove != null && (currentMove.type.isParkour() || currentMove.type.isFall())) {
            return false; // 当前段是跑酷或下落：起跳/落地中途不接受重算（对齐 Baritone safeToCancel）
        }
        if (currentMove != null && !currentMove.isSafeToCancel()) {
            return false;
        }
        if (this.state.lookaheadReplans >= MovementLookahead.MAX_LOOKAHEAD_REPLANS) {
            return false; // 上限内已经靠前瞻重算过若干次，不再打扰
        }
        long now = System.currentTimeMillis();
        if (this.state.lastLookaheadReplanMillis > 0L
                && now - this.state.lastLookaheadReplanMillis < LOOKAHEAD_REPLAN_COOLDOWN_MILLIS) {
            return false;
        }
        MovementLookahead.Verdict verdict = this.lookahead.verify(world, path, this.state.pathIndex,
                this.host.calculationContext(), this.state, costs);
        if (verdict.isOk()) {
            this.state.lastLookaheadWarnKey = "";
            return false;
        }
        String key = verdict.key();
        if (!key.equals(this.state.lastLookaheadWarnKey)) {
            this.state.lastLookaheadWarnKey = key;
            Log.LOGGER.info("[PathDiag] LOOKAHEAD_INVALID idx={}/{} {} -> replan ({}/{})",
                    this.state.pathIndex, path.size(), verdict,
                    this.state.lookaheadReplans + 1, MovementLookahead.MAX_LOOKAHEAD_REPLANS);
        }
        this.state.lastLookaheadReplanMillis = now;
        this.state.lookaheadReplans++;
        this.host.requestReplan("前瞻失效 " + verdict.reason + " " + MoveGeometry.shortPos(verdict.pos));
        return true;
    }

    // ---------------------------------------------------------------- 路径推进

    /**
     * 沿路径推进 {@code pathIndex}：脚站在节点上（落地可站 / 贴梯子）或到达水中节点的水平列就算完成。
     * 一次最多检查 {@code pathIndex..pathIndex+2}（Baritone 的 overshootTraverse 近似：冲过一格也能接上）。
     *
     * @return 是否推进了路径索引
     */
    private boolean advanceAlongPath(ClientPlayerEntity player, World world, BlockPos playerPos) {
        List<BlockPos> path = this.host.path();
        if (path == null || path.isEmpty()) {
            return false;
        }
        for (int i = Math.max(1, this.state.pathIndex); i <= Math.min(path.size() - 1, this.state.pathIndex + 2); i++) {
            BlockPos node = path.get(i);
            BlockPos prev = path.get(i - 1);
            boolean climbNode = MoveGeometry.isClimbStep(world, prev, node);
            boolean groundNode = Movement.canWalkOn(world, node.down(), activeContext());
            boolean waterNode = MoveGeometry.isWaterCell(world, node)
                    || MoveGeometry.isWaterCell(world, node.up())
                    || MoveGeometry.isWaterCell(world, node.down());
            // 水中的路径节点可能在水面/水底不同高度：必须水平列与高度都到达
            boolean waterReached = waterNode
                    && node.getX() == playerPos.getX() && node.getZ() == playerPos.getZ()
                    && node.getY() == playerPos.getY()
                    && MoveGeometry.isPlayerInWater(world, player, playerPos);
            // 站到节点上才推进：地面类节点要求真正落地，攀爬节点贴住梯子就算到达，水中节点另行判定。
            boolean groundedArrival = node.equals(playerPos) && groundNode && player.isOnGround();
            boolean climbArrival = node.equals(playerPos) && climbNode;
            if (groundedArrival || climbArrival || waterReached) {
                // 本段动作（放置/跑酷/立柱）完成：让走位瞄准立即接管，不被精确模式优先窗挡 400ms
                SmoothAim.releasePrecise();
                if (i == this.state.pathIndex) {
                    finishSegmentTiming(this.state.currentMove, this.state.segmentTicks, player);
                } else {
                    abandonTiming();
                }
                this.state.pathIndex = i + 1;
                this.state.onSegmentProgress();
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 偏离 / 贴合

    /**
     * 当前玩家是否已偏离当前路径段（被击退、掉落、走歪、传送等）。
     *
     * <p>与 Baritone {@code PathExecutor.possiblyOffPath} 同思路：
     * <ul>
     *   <li>横向距离用“到路径段的投影距离”：超过 {@value #OFF_PATH_MAX_DISTANCE} 立刻算偏离；
     *       在 {@value #OFF_PATH_TOLERANCE} ~ {@value #OFF_PATH_MAX_DISTANCE} 之间先累计 tick，
     *       超过 {@value #OFF_PATH_GRACE_TICKS} 才算偏离（短暂擦边不反复重算）；</li>
     *   <li>空中下落时只看水平距离到落点中心（忽略 Y，Baritone MovementFall）；</li>
     *   <li>在水里按水平列判偏差（节点可能在水面/水底不同高度，Y 不参与）；</li>
     *   <li>站在地面时，竖直明显不对（掉到计划落点以下、或目标不低于起点却掉到起点以下、
     *       或超出两节点 Y ±4）直接算偏离。</li>
     * </ul>
     */
    private boolean isOffPath(ClientPlayerEntity player, World world,
                              BlockPos prev, BlockPos target, BlockPos playerPos) {
        boolean inWater = MoveGeometry.isPlayerInWater(world, player, playerPos);
        double lateral = MoveGeometry.distanceToSegmentLine(player, prev, target);
        double distFromPath = lateral;
        if (!player.isOnGround() && MoveGeometry.isFallStep(prev, target)) {
            distFromPath = Math.hypot(player.getX() - (target.getX() + 0.5D),
                    player.getZ() - (target.getZ() + 0.5D));
        }
        if (inWater) {
            if (distFromPath > OFF_PATH_MAX_DISTANCE) {
                return true;
            }
            if (distFromPath > OFF_PATH_TOLERANCE) {
                this.state.ticksAway++;
                return this.state.ticksAway > OFF_PATH_GRACE_TICKS;
            }
            this.state.ticksAway = 0;
            return false;
        }
        int py = playerPos.getY();
        int minY = Math.min(prev.getY(), target.getY()) - 4;
        int maxY = Math.max(prev.getY(), target.getY()) + 4;
        if (py < minY || py > maxY) {
            return true;
        }
        if (player.isOnGround()) {
            if (target.getY() < prev.getY() && py < target.getY()) {
                return true; // 比计划落点掉得更低
            }
            if (target.getY() >= prev.getY() && py < prev.getY()) {
                return true; // 目标不低于起点，却掉到起点以下
            }
        }
        if (distFromPath > OFF_PATH_MAX_DISTANCE) {
            return true;
        }
        if (distFromPath > OFF_PATH_TOLERANCE) {
            this.state.ticksAway++;
            return this.state.ticksAway > OFF_PATH_GRACE_TICKS;
        }
        this.state.ticksAway = 0;
        return false;
    }

    /**
     * Baritone {@code PathExecutor} 的合法位置贴合：
     * 先看玩家是否还在当前段（prev → target 的合法站位）上；不在的话
     * <ul>
     *   <li>往后退：找更早的段是否包含玩家当前站位（掉线/被击退），退回去并清掉动作状态；</li>
     *   <li>往前跳：找 {@code pathIndex + 3} 之后、倒数第二个之前是否有节点正好是玩家所在格
     *       （被传送/一次跨过多个节点）；跳过 +1/+2 是为了不打断正在放置支撑或开门的节点。</li>
     * </ul>
     *
     * @return {@code true} 表示已经改了 pathIndex 并复位了本 tick 的控制（调用方直接返回）
     */
    private boolean snapToValidSegment(MinecraftClient client, ClientPlayerEntity player, BlockPos playerPos,
                                       List<BlockPos> path) {
        if (path == null || path.isEmpty() || this.state.pathIndex <= 0 || this.state.pathIndex >= path.size()) {
            return false;
        }
        BlockPos prev = path.get(this.state.pathIndex - 1);
        BlockPos target = path.get(this.state.pathIndex);
        if (MoveGeometry.isPositionOnSegment(prev, target, playerPos)) {
            return false;
        }
        // 往后退
        for (int i = this.state.pathIndex - 1; i >= 1; i--) {
            BlockPos src = path.get(i - 1);
            BlockPos dest = path.get(i);
            if (MoveGeometry.isPositionOnSegment(src, dest, playerPos)) {
                int oldIndex = this.state.pathIndex;
                this.state.pathIndex = i;
                long now = System.currentTimeMillis();
                if (this.state.lastBacktrackFrom == oldIndex && this.state.lastBacktrackTo == i
                        && now - this.state.lastBacktrackMillis < 2500L) {
                    this.state.oscillationBacktracks++;
                } else {
                    this.state.oscillationBacktracks = 1;
                }
                this.state.lastBacktrackFrom = oldIndex;
                this.state.lastBacktrackTo = i;
                this.state.lastBacktrackMillis = now;
                AutoBridgeClient.debug(
                        "[PathDiag] BACKTRACK {}->{} pos={} seg=[{} -> {}] prev={} target={} osc={} path={}",
                        oldIndex, this.state.pathIndex, MoveGeometry.shortPos(playerPos),
                        MoveGeometry.shortPos(src), MoveGeometry.shortPos(dest),
                        MoveGeometry.shortPos(prev), MoveGeometry.shortPos(target),
                        this.state.oscillationBacktracks, pathNear(path, this.state.pathIndex, 3));
                if (this.state.oscillationBacktracks >= 3) {
                    this.state.oscillationBacktracks = 0;
                    recordMoveFailure(prev, target);
                    abandonTiming();
                    this.host.requestReplan("路径来回振荡");
                    return true;
                }
                this.state.segmentIndex = -1;
                this.state.resetSegmentClock();
                this.state.ticksAway = 0;
                this.state.backtracks++;
                stopExecutionActionsInternal(client);
                abandonTiming();
                if (this.state.backtracks > MAX_BACKTRACKS) {
                    recordMoveFailure(prev, target);
                    this.host.requestReplan("回退过多");
                }
                return true;
            }
        }
        // 往前跳（Baritone：不检查 +1、+2，也不检查终点）
        World world = player.getWorld();
        for (int j = this.state.pathIndex + 3; j <= path.size() - 2; j++) {
            BlockPos node = path.get(j);
            if (!node.equals(playerPos)) {
                continue;
            }
            // 只有真的站到/游到/爬到该节点才算跨过去了；空中小跳经过不算
            boolean reached = player.isOnGround()
                    || MoveGeometry.isPlayerInWater(world, player, playerPos)
                    || PathBlockRules.isClimbable(world.getBlockState(playerPos));
            if (!reached) {
                continue;
            }
            this.state.pathIndex = j + 1;
            this.state.segmentIndex = -1;
            this.state.resetSegmentClock();
            this.state.ticksAway = 0;
            stopExecutionActionsInternal(client);
            abandonTiming();
            return true;
        }
        return false;
    }

    private String pathNear(List<BlockPos> path, int center, int radius) {
        if (path == null || path.isEmpty()) {
            return "[]";
        }
        int from = Math.max(0, center - radius);
        int to = Math.min(path.size() - 1, center + radius);
        StringBuilder sb = new StringBuilder("[");
        for (int i = from; i <= to; i++) {
            if (i > from) {
                sb.append(", ");
            }
            sb.append(i).append(':').append(MoveGeometry.shortPos(path.get(i)));
        }
        return sb.append(']').toString();
    }

    // ---------------------------------------------------------------- 输入接管（跳跃 / 潜行）

    /** 寻路自己按跳跃键（{@code want=true}）或松开（记录标记以便结束时复位）。 */
    public void setForcedJump(MinecraftClient client, boolean want) {
        if (want) {
            if (!client.options.jumpKey.isPressed()) {
                client.options.jumpKey.setPressed(true);
                this.state.forcedJump = true;
            }
        } else {
            releaseJump(client);
        }
    }

    /** 松开寻路自己按下的跳跃键。 */
    public void releaseJump(MinecraftClient client) {
        if (this.state.forcedJump && client != null) {
            client.options.jumpKey.setPressed(false);
            this.state.forcedJump = false;
        }
    }

    /** 需要时按住潜行（防走出边缘），不需要时只松开寻路自己按下的那一次。 */
    public void setPathSneak(MinecraftClient client, boolean want) {
        if (client == null) {
            this.state.forcedPathSneak = false;
            return;
        }
        if (want) {
            if (!client.options.sneakKey.isPressed()) {
                client.options.sneakKey.setPressed(true);
                this.state.forcedPathSneak = true;
            }
        } else if (this.state.forcedPathSneak) {
            client.options.sneakKey.setPressed(false);
            this.state.forcedPathSneak = false;
        }
    }

    // ---------------------------------------------------------------- 动作状态复位

    /**
     * 到达目标/结束执行后清理已经完成、但尚未被下一段执行分支复位的动作状态：
     * 放置支撑已落地、门已打开、挖掘目标已消失。避免 {@code isSafeToCancel()} 被陈旧状态长期卡在 false。
     */
    public void settleCompletedActions(MinecraftClient client, ClientPlayerEntity player) {
        if (client == null || player == null || client.world == null) {
            return;
        }
        World world = client.world;
        if (this.state.breakingPos != null && !MoveGeometry.isSolid(world, this.state.breakingPos)) {
            notifyBlockChanged(world, this.state.breakingPos);
            this.host.notePathDugBlock(world, this.state.breakingPos, this.state.breakingBeforeState);
            this.breaker.reset();
            this.state.breakingPos = null;
            this.state.breakingBeforeState = null;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
        }
        if (this.state.openingDoorPos != null
                && !Movement.isClosedDoor(world.getBlockState(this.state.openingDoorPos))) {
            this.state.openingDoorPos = null;
            this.state.openingDoorTicks = 0;
        }
        settleCompletedPlacement(client, world);
    }

    private void settleCompletedPlacement(MinecraftClient client, World world) {
        if (this.pendingPlaceNotify != null && MoveGeometry.isSolid(world, this.pendingPlaceNotify)) {
            notifyBlockChanged(world, this.pendingPlaceNotify);
            TemporaryBlockTracker.record(this.pendingPlaceNotify);
            this.pendingPlaceNotify = null;
        }
        if (this.state.placingPos != null
                && Movement.canWalkOn(world, this.state.placingPos, activeContext())) {
            clearPlaceState(client);
        }
        if (this.state.phase == ExecutionState.Phase.BREAKING && this.state.breakingPos == null) {
            this.state.phase = ExecutionState.Phase.IDLE;
        }
    }

    /**
     * 把已经通过原版按键放下、但还没来得及在下一 tick execute() 顶部确认的临时方块立即记账。
     * 到达/切换状态会先调用 stopExecutionActions() 清空 pendingPlaceNotify，如果不先 flush，
     * 最后一 tick 垫的柱子/桥就会丢失记录，永远不会被清理。
     */
    public void flushPendingPlaceNotify(World world) {
        if (this.pendingPlaceNotify == null) {
            return;
        }
        if (world != null && MoveGeometry.isSolid(world, this.pendingPlaceNotify)) {
            notifyBlockChanged(world, this.pendingPlaceNotify);
            TemporaryBlockTracker.record(this.pendingPlaceNotify);
        }
        this.pendingPlaceNotify = null;
    }

    /** 停掉一切正在进行的动作（挖掘、开门、放置、潜行、跳跃、疾跑），并回到 IDLE。 */
    public void stopExecutionActions(MinecraftClient client) {
        stopExecutionActionsInternal(client);
        this.pathTiming.clear();
        this.timingMove = null;
        this.timingIndex = -1;
        this.timingHeldForFall = false;
        this.timingSamplesSinceLog = 0;
        this.timingSamplesSinceMismatchLog = TIMING_MISMATCH_LOG_INTERVAL;
        resetFallbackMovements();
    }

    /** {@link #stopExecutionActions} 的动作复位部分；段内回退/跳步只清动作但保留计时样本。 */
    private void stopExecutionActionsInternal(MinecraftClient client) {
        flushPendingPlaceNotify(client == null ? null : client.world);
        VanillaInteraction.releaseNow(client);
        this.pendingPlaceNotify = null;
        this.breaker.reset();
        if (this.state.breakingPos != null) {
            this.state.breakingPos = null;
            this.state.breakingBeforeState = null;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
        }
        this.state.openingDoorPos = null;
        this.state.openingDoorTicks = 0;
        InputArbiter.clearMovement();
        InputArbiter.setSprinting(false);
        clearPlaceState(client);
        setPathSneak(client, false);
        LedgeClamp.reset();   // 停止时撤掉边缘钳制，避免残留影响手动行走
        SmoothAim.releasePrecise();   // 释放精确模式优先窗，否则走位瞄准会被挡 400ms
        releaseJump(client);
        this.state.phase = ExecutionState.Phase.IDLE;
        this.state.sprintRequested = false;
        this.flight = null;
        this.cliffMemo.clear();
        this.highWater.forget();
    }

    void clearPlaceState(MinecraftClient client) {
        if (this.state.placingPos != null || this.state.placingPillar) {
            InputArbiter.setSprinting(false);
            setPathSneak(client, false);
            if (this.state.placingPillar) {
                setForcedJump(client, false);
            }
            this.state.placingPos = null;
            this.state.placingPillar = false;
            this.state.placingTicks = 0;
            this.state.placeCooldownTicks = 0;
            // 放置/立柱结束：释放精确瞄准优先窗，让走位瞄准立刻可以接管下一段
            SmoothAim.releasePrecise();
        }
    }

    // ---------------------------------------------------------------- 世界变更通知

    /**
     * 方块被挖掘/放置后同时通知地图与寻路缓存失效（仅当世界仍是当前客户端世界）。
     */
    static void notifyBlockChanged(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return;
        }
        try {
            AbridgeMapIntegration.markBlockChanged(world, pos);
        } catch (RuntimeException ignored) {
        }
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.world == world) {
                WorldCacheService.getInstance().markBlockChanged(pos.getX(), pos.getY(), pos.getZ());
            }
        } catch (RuntimeException ignored) {
        }
    }

    /** 调试用：把路径附近的一段打印成字符串（原 {@code PathController.pathNear}）。 */
    public String describeNear(List<BlockPos> path, int center, int radius) {
        return pathNear(path, center, radius);
    }

    /** 当前路径节点附近的可读快照（诊断用；不参与执行逻辑）。 */
    public String describeState() {
        List<BlockPos> path = this.host.path();
        if (path == null) {
            return "phase=" + this.state.phase + " path=null";
        }
        List<BlockPos> window = new ArrayList<>(path);
        return "phase=" + this.state.phase + " idx=" + this.state.pathIndex + "/" + window.size()
                + " move=" + this.state.currentMove
                + (this.state.currentMove != null
                        ? " status=" + this.state.currentMove.getStatus() : "");
    }
}
