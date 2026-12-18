package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.AutoBridgeClient;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.BridgeAim;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.map.ConfluxMapIntegration;
import com.autobridge.path.cost.MovementWeights;
import com.autobridge.path.search.MoveRiskMemory;
import com.autobridge.path.world.WorldCacheService;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.state.property.Properties;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.util.Log;
/**
 * 寻路执行器：把 {@code PathController} 里原先的 {@code executePath} 及其全部分支
 * （游泳 / 攀爬 / 跑酷 / 下落 / 走 / 开门 / 挖掘 / 放置 / 立柱 / 垫脚）搬到这里，
 * 并组织成“分类 → 校验 → 前瞻 → 分派”的模块化流程。
 *
 * <h2>每 tick 的流程</h2>
 * <ol>
 *   <li><b>到达 / 推进</b>：到达目标交给宿主收尾；否则 {@link #advanceAlongPath} 推进 {@code pathIndex}
 *       （落地可站/贴梯子/水中同列即可，一次最多看 +2 个节点，Baritone 的 overshoot 近似）；</li>
 *   <li><b>合法位置贴合</b>：{@link #snapToValidSegment} 处理掉线/击退往回、被传送往后跳；</li>
 *   <li><b>偏离检查</b>：{@link #isOffPath} 横向容忍 + 宽限 tick + 硬上限；</li>
 *   <li><b>当前节点可行性</b>：{@link MovementLookahead#isStepFeasible}；</li>
 *   <li><b>成本前瞻</b>：{@link MovementLookahead#verify} 看接下来的 2~3 步（新增，对齐 Baritone
 *       {@code costVerificationLookahead}）；</li>
 *   <li><b>分派</b>：攀爬 → 开门 → 挖掘 → 头顶受阻 → 放置支撑 → 跑酷 → 游泳 → 下落 → 普通移动；</li>
 *   <li><b>普通移动</b>：潜行/跳跃对正、{@link SprintPlanner} 疾跑决策、{@link InputArbiter} 输出。</li>
 * </ol>
 *
 * <p>所有可变状态都在 {@link ExecutionState} 里；执行器只通过 {@link MovementHost} 读写任务/路径态。
 * 行为、状态文案、相机分离与 {@link InputArbiter} 语义与原实现保持一致。
 */
public final class PathExecutor {

    // ---------------------------------------------------------------- 超时

    private static final int BREAK_TIMEOUT_TICKS = 400;
    private static final int PLACE_TIMEOUT_TICKS = 160;

    // ---------------------------------------------------------------- 游泳参数（对齐 Baritone Movement）

    /**
     * 游泳时脚底位于水面以下的深度（Baritone {@code WATERLINE_DEPTH}）。
     * 原版泳姿眼睛在脚上方 0.4 格、且眼睛判定浸水时还往下偏 1/9 格，所以脚在水面下 0.15 格时：
     * 头露在水面外（氧气恢复）、身体仍在水里（泳姿与疾泳速度保持）。
     */
    private static final double SWIM_WATERLINE_DEPTH = 0.15D;

    /**
     * 目的地是陆地/更高处时，脚底至少抬到 {@code dest.y + 该值}（Baritone {@code DEST_CLEARANCE}），
     * 低于水线时仍以水线为准（同层岸边交给原版自动上台阶）。
     */
    private static final double SWIM_DEST_CLEARANCE = 0.3D;

    /** 水下目标保持的水格内高度（脚底 y+0.65），避免贴着水底俯冲把水平速度顶没。 */
    private static final double SWIM_SUBMERGED_LEVEL = 0.65D;

    /** 垂直误差死区：误差很小只做阻尼，不继续打俯仰角。 */
    private static final double SWIM_VERTICAL_DEADZONE = 0.12D;

    /**
     * 浅水里贴着水底爬行时，氧气（满值 300）低于该 tick 数就站起来换气
     * （Baritone {@code SURFACE_AT_AIR}：留 5 秒余量再开始溺水掉血）。
     */
    private static final int SWIM_SURFACE_AT_AIR = 100;

    // 原版游泳垂直物理（LivingEntity.jumpInLiquid / Player.travel / LivingEntity.travel）：
    // 按住跳跃提供 +0.04 推力，随后垂直速度被视角俯仰按 0.06 牵引（俯视超过阈值时改用 0.085），
    // 再乘 0.8 的垂直阻力；疾跑在水中没有重力，所以泳者会浮起来。
    private static final double SWIM_JUMP_BOOST = 0.04D;
    private static final double SWIM_PULL = 0.06D;
    private static final double SWIM_PULL_STEEP = 0.085D;
    private static final double SWIM_STEEP_LOOK = -0.2D;
    private static final double WATER_DRAG_Y = 0.8D;

    /** 水线控制：每格高度误差对应的期望垂直速度，以及当前垂直速度的阻尼（Baritone 同值）。 */
    private static final double SWIM_WATERLINE_GAIN = 0.3D;
    private static final double SWIM_WATERLINE_DAMPING = 0.9D;

    /**
     * 水中滑行距离（tick，按每 tick 一格速度计）：阻力 0.8 时滑行约 {@code 1/(1-0.8)=5} 格。
     * 拐角距离小于“水平速度 × 该值”时就开始把视角提前转向拐角后的节点，避免冲出河道弯。
     */
    private static final double SWIM_COAST_TICKS = 5.0D;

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

    /**
     * 起跳沿向位置（从起点中心算起；0.5 为方块前方边缘）。
     * 疾跑每 tick 约前进 0.28 格；0.45 起跳能覆盖“刚好跨过边缘但仍站在原方块上”的那一 tick，
     * 不会再出现下一 tick 已经离地而没按跳的情况。
     */
    private static final double PARKOUR_TAKEOFF_ALONG = 0.45D;
    private static final double PARKOUR_WALK_TAKEOFF_ALONG = 0.20D;

    /** 一次前瞻重算的最小间隔（毫秒）：{@link MovementLookahead#REPLAN_COOLDOWN_TICKS} tick。 */
    private static final long LOOKAHEAD_REPLAN_COOLDOWN_MILLIS = MovementLookahead.REPLAN_COOLDOWN_TICKS * 50L;

    private final MovementHost host;

    private final ExecutionState state = new ExecutionState();

    private final SprintPlanner sprintPlanner = new SprintPlanner();

    private final MovementLookahead lookahead = new MovementLookahead();

    /** 通过原版按键放置后，下一 tick 确认并通知地图/缓存的方块坐标。 */
    private BlockPos pendingPlaceNotify;

    public PathExecutor(MovementHost host) {
        this.host = host;
    }

    /** 执行器状态（宿主用它读路径下标、安全取消、执行阶段）。 */
    public ExecutionState state() {
        return this.state;
    }

    // ---------------------------------------------------------------- 主入口

    /**
     * 执行当前路径（原 {@code PathController.executePath}）。宿主必须保证 {@code path != null && !path.isEmpty()}。
     */
    public void execute(MinecraftClient client, ClientPlayerEntity player) {
        List<BlockPos> path = this.host.path();
        if (path == null || path.isEmpty()) {
            releaseJump(client);
            InputArbiter.clearMovement();
            return;
        }
        BlockPos playerPos = player.getBlockPos();
        World world = client.world;

        // 上一 tick 的挖掘/放置已由原版输入链路完成：清理状态并通知地图/缓存
        if (world != null) {
            if (this.state.breakingPos != null && !MoveGeometry.isSolid(world, this.state.breakingPos)) {
                notifyBlockChanged(world, this.state.breakingPos);
                this.state.breakingPos = null;
                this.state.breakingTicks = 0;
                this.state.breakingStarted = false;
            }
            if (this.pendingPlaceNotify != null && MoveGeometry.isSolid(world, this.pendingPlaceNotify)) {
                notifyBlockChanged(world, this.pendingPlaceNotify);
                this.pendingPlaceNotify = null;
            }
        }

        // 0) 到达判定（任务级收尾交给宿主：GOTO 停止 / EXPLORE 记区块 / FOLLOW 清路径）
        if (this.host.isAtGoal(player)) {
            this.host.handleArrival(client, player);
            return;
        }

        // 1) 推进 pathIndex：落到节点上（或到达水中节点的水平列）即完成该节点
        advanceAlongPath(player, world, playerPos);

        if (this.state.pathIndex >= path.size()) {
            this.host.handlePathFinished(client, player);
            return;
        }

        BlockPos target = path.get(this.state.pathIndex);
        BlockPos prevNode = this.state.pathIndex > 0 ? path.get(this.state.pathIndex - 1) : playerPos;
        if (this.state.segmentIndex != this.state.pathIndex) {
            this.state.segmentIndex = this.state.pathIndex;
            this.state.resetSegmentClock();
        }

        // 当前/下一步移动描述（分类器 + 搜索估算代价），供前瞻、疾跑衔接与调试使用
        double[] costs = this.host.pathCosts();
        PathMove currentMove = PathMoveClassifier.moveAt(world, path, this.state.pathIndex, costs, playerPos);
        this.state.currentMove = currentMove;
        this.state.nextMove = this.state.pathIndex + 1 < path.size()
                ? PathMoveClassifier.moveAt(world, path, this.state.pathIndex + 1, costs, playerPos)
                : null;

        boolean relocatingForPlacement = this.state.placementRelocating
                || (this.state.phase == ExecutionState.Phase.PLACING && this.state.placingPos != null);

        // 2) Baritone PathExecutor 的“合法位置”贴合：被击退/掉线回到已走过的段就退回去，
        //    被传送/一次跨过多个节点就往前跳（跳过 +1/+2 避免打断正在放置或开门的节点）。
        //    放置找角度/安全站位期间暂停回退，否则“移开一点找角度”会被当成回退，形成死循环。
        if (!relocatingForPlacement && snapToValidSegment(client, player, playerPos, path)) {
            return;
        }

        // 3) 偏离路径：横向距离用容忍值 + 宽限 tick，硬上限立刻重算；竖直显著不符（掉过头/掉到计划以下）立刻重算
        if (!relocatingForPlacement && isOffPath(player, world, prevNode, target, playerPos)) {
            this.host.requestReplan("偏离路径");
            return;
        }

        // 4) 当前节点在现在的世界/配置下是否仍可执行（含跑酷中间列、下落列、对角侧边、支撑/放置）
        if (!MovementLookahead.isStepFeasible(world, prevNode, target, playerPos)) {
            logNodeInvalid(client, player, world, path, prevNode, target, playerPos);
            this.host.requestReplan("路径节点失效 " + MoveGeometry.shortPos(target));
            return;
        }

        // 5) 成本前瞻（Baritone costVerificationLookahead）：接下来 2~3 步是否仍可行 / 成本是否显著升高
        if (lookaheadStep(world, path, costs, currentMove)) {
            return;
        }

        // 6) 分派：攀爬
        if (MoveGeometry.isClimbStep(world, prevNode, target)) {
            executeClimb(client, player, prevNode, target);
            return;
        }

        // 6) 分派：开门
        if (PathingConfig.allowOpenDoors) {
            BlockPos closedDoor = findClosedDoor(world, target);
            if (closedDoor != null) {
                tickOpenDoor(client, player, closedDoor);
                return;
            }
            this.state.openingDoorPos = null;
            this.state.openingDoorTicks = 0;
        }

        // 6) 分派：挖掘挡路的脚/头格
        BlockPos blocked = findBlockedCell(client, world, target);
        if (blocked != null) {
            if (PathBlockRules.canBreak(world, blocked)) {
                tickBreak(client, player, blocked);
            } else {
                this.host.requestReplan("无法破坏方块 " + MoveGeometry.shortPos(blocked));
            }
            return;
        }

        // 6) 分派：上台阶时头顶受阻（先挖开再跳）
        BlockPos headroomBlocked = findJumpHeadroomBlocked(world, player, playerPos, target);
        if (headroomBlocked != null) {
            if (PathBlockRules.canBreak(world, headroomBlocked)) {
                tickBreak(client, player, headroomBlocked);
            } else {
                this.host.requestReplan("跳跃头顶受阻 " + MoveGeometry.shortPos(headroomBlocked));
            }
            return;
        }

        // 6) 分派：向下 1 格进入低洞时，目标列第二格高（玩家站立头部会经过的高度）受阻 → 先挖开。
        //    普通平层移动只需要脚/头两格；但从更高的地板跨进低洞时，脚会先保持原高度，
        //    目标列 y+2 的实心方块会挡住身体，必须挖掉或重算。
        BlockPos entryHeadroom = findEntryHeadroomBlocked(world, playerPos, target);
        if (entryHeadroom != null) {
            if (PathBlockRules.canBreak(world, entryHeadroom)) {
                tickBreak(client, player, entryHeadroom);
            } else {
                this.host.requestReplan("低洞入口受阻 " + MoveGeometry.shortPos(entryHeadroom));
            }
            return;
        }

        BlockPos support = target.down();
        boolean swimmingTarget = MoveGeometry.isSwimTarget(world, target);
        BlockPos fromNode = this.state.pathIndex > 0 ? path.get(this.state.pathIndex - 1) : playerPos;

        // 6) 分派：跑酷必须先于普通支撑放置处理。
        //    parkourPlace（落点无支撑的跑酷）不能进普通放置分支，否则会在起跳前停下蹲着放方块。
        if (MoveGeometry.isParkourStep(fromNode, target)) {
            if (!swimmingTarget && !PathBlockRules.canWalkOn(world, support)
                    && !parkourPlaceAllowed()) {
                clearPlaceState(client);
                MoveRiskMemory.recordParkourFailure(fromNode, target);
                this.host.requestReplan("跑酷落点无支撑");
                return;
            }
            executeParkour(client, player, prevNode, target);
            return;
        }

        // 6) 分派：落点没支撑 → 放置 / 立柱 / 垫脚
        if (!swimmingTarget && !PathBlockRules.canWalkOn(world, support)) {
            if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
                clearPlaceState(client);
                MoveRiskMemory.recordPlaceFailure(support);
                this.host.requestReplan("放置已禁用");
                return;
            }
            if (tickPlaceSupport(client, player, target, support, path)) {
                return;
            }
        } else {
            clearPlaceState(client);
        }

        boolean fallStep = MoveGeometry.isFallStep(fromNode, target);

        if (this.state.lastPos == null || !this.state.lastPos.equals(playerPos)) {
            this.state.lastPos = playerPos;
        }

        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float dirX = 0.0F;
        float dirZ = 0.0F;
        if (horiz > 1.0E-4D) {
            dirX = (float) (dx / horiz);
            dirZ = (float) (dz / horiz);
        }
        boolean inWater = MoveGeometry.isPlayerInWater(world, player, playerPos);
        if (inWater && PathingConfig.allowSwimming
                && PathingConfig.allowSprint && SprintPlanner.canSprint(player)) {
            executeSwim(client, player, world, prevNode, target, path, dx, dz, horiz, dirX, dirZ);
            return;
        }
        if (fallStep) {
            executeFall(client, player, world, prevNode, target, path);
            return;
        }
        if (updateStuckDetection(client, player)) {
            return;
        }
        if (segmentTimedOut(client, prevNode, target)) {
            return;
        }
        boolean nextHigher = target.getY() > playerPos.getY();
        boolean onClimbable = PathBlockRules.isClimbable(world.getBlockState(playerPos));
        boolean lowAir = inWater && MoveGeometry.isEyeUnderwater(world, player)
                && player.getAir() < SWIM_SURFACE_AT_AIR;
        boolean sink = inWater && target.getY() < playerPos.getY() && !lowAir;
        setPathSneak(client, sink);
        // 上台阶的起跳对正：直走/上台阶要沿边走（Baritone MovementAscend 的 sideDist 检查），
        // 对角上台阶按 Baritone MovementDiagonal 只在撞到台阶侧面（horizontalCollision）时才跳
        boolean diagonalStep = Math.abs(target.getX() - prevNode.getX()) == 1
                && Math.abs(target.getZ() - prevNode.getZ()) == 1;
        boolean jumpAligned = diagonalStep
                ? player.horizontalCollision
                : (inWater || player.horizontalCollision
                        || MoveGeometry.perpendicularOffset(prevNode, target, player) <= 0.35D);
        boolean needJump = (nextHigher && (player.isOnGround() || onClimbable || inWater)
                && (jumpAligned || horiz <= 0.78D)) || lowAir;
        setForcedJump(client, needJump);

        // 疾跑决策（原 landSprint / waterSprint + Baritone 的 traverse→ascend / descend→ascend 衔接）
        SprintPlanner.Decision sprint = this.sprintPlanner.decide(world, player, path, this.state.pathIndex,
                currentMove, this.state.nextMove, inWater, sink);
        boolean wantSprint = sprint.sprint;
        this.state.sprintRequested = wantSprint;

        float speed = 1.0F;
        if (horiz < 0.2D && !wantSprint) {
            speed = (float) Math.max(0.15D, horiz / 0.2D);
        }
        if (horiz > 1.0E-4D) {
            lookAheadAim(player, dx, dz, path, this.state.pathIndex);
        }
        this.state.phase = ExecutionState.Phase.MOVING;
        InputArbiter.setMovement(dirX * speed, dirZ * speed);
        InputArbiter.setSprinting(wantSprint);
        this.host.setStatusText(this.host.isPartialPath()
                ? ("沿部分路径前进 · 节点 " + this.host.nodesExpanded())
                : ((wantSprint ? "疾跑中" : "前进中") + " · 节点 " + this.host.nodesExpanded()
                        + " · 路径点 " + this.state.pathIndex + "/" + path.size()));
    }

    /** 当前节点失效的诊断日志（原 {@code [PathDiag] NODE_INVALID}）。 */
    private void logNodeInvalid(MinecraftClient client, ClientPlayerEntity player, World world,
                                List<BlockPos> path, BlockPos prevNode, BlockPos target, BlockPos playerPos) {
        boolean allowDoors = PathingConfig.allowOpenDoors;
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
                PathBlockRules.canWalkOn(world, target.down()), PathingConfig.allowPlace,
                PathingConfig.allowBreak, MoveGeometry.supportAnchorSummary(world, target.down()));
    }

    /**
     * 成本前瞻（Baritone {@code costVerificationLookahead}）：往前看 {@link MovementLookahead#LOOKAHEAD_MOVES} 步，
     * 发现失效/成本显著升高就请求局部重算。
     *
     * @return {@code true} 表示已经请求重算（调用方直接返回）
     */
    private boolean lookaheadStep(World world, List<BlockPos> path, double[] costs, PathMove currentMove) {
        if (!this.state.isLookaheadSafe()) {
            return false; // 正在挖/放/开门/立柱/跑酷/下落，不能打断
        }
        if (currentMove != null && (currentMove.type.isParkour() || currentMove.type.isFall())) {
            return false; // 当前段是跑酷或下落：起跳/落地中途不接受重算（对齐 Baritone safeToCancel）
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
            boolean groundNode = PathBlockRules.canWalkOn(world, node.down());
            boolean waterNode = MoveGeometry.isWaterCell(world, node)
                    || MoveGeometry.isWaterCell(world, node.up())
                    || MoveGeometry.isWaterCell(world, node.down());
            // 水中的路径节点可能在水面/水底不同高度：必须水平列与高度都到达，
            // 否则站在水面就会被误判成已经到达水底节点，随后回退逻辑反复拉回形成振荡。
            boolean waterReached = waterNode
                    && node.getX() == playerPos.getX() && node.getZ() == playerPos.getZ()
                    && node.getY() == playerPos.getY()
                    && MoveGeometry.isPlayerInWater(world, player, playerPos);
            if ((node.equals(playerPos) && (groundNode || climbNode)) || waterReached) {
                if (MoveGeometry.isParkourStep(prev, node)) {
                    MoveRiskMemory.recordParkourSuccess(prev, node);
                }
                if (groundNode) {
                    MoveRiskMemory.recordPlaceSuccess(node.down());
                }
                this.state.pathIndex = i + 1;
                this.state.onSegmentProgress();
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 游泳（对齐 Baritone Movement 游泳分支）

    /**
     * 水中执行（移植 Baritone {@code Movement.update()} 的游泳分支）：
     * <ul>
     *   <li>疾跑键维持原版泳姿；泳姿成立时按住跳跃并用水线控制（俯仰当油门）把脚底稳在水面下 0.15 格；</li>
     *   <li>浅水贴底爬行把眼睛埋在水下时，氧气低于 {@value #SWIM_SURFACE_AT_AIR} 就放开疾跑站起来换气，
     *       跳起到氧气回满再重新入水；</li>
     *   <li>目标是陆地/更高处时按 {@code dest.y + 0.3} 抬脚爬上岸；目标仍是水格且下一个拐角很近时提前转向。</li>
     * </ul>
     */
    private void executeSwim(MinecraftClient client, ClientPlayerEntity player, World world, BlockPos prevNode,
                             BlockPos target, List<BlockPos> path, double dx, double dz, double horiz,
                             float dirX, float dirZ) {
        if (segmentTimedOut(client, prevNode, target)) {
            return;
        }
        if (updateStuckDetection(client, player)) {
            return;
        }
        this.state.phase = ExecutionState.Phase.SWIMMING;
        boolean lowAir = MoveGeometry.isEyeUnderwater(world, player) && player.getAir() < SWIM_SURFACE_AT_AIR;
        if (shouldSwim(world, player)) {
            if (!player.isOnGround()) {
            // 疾跑就是原版泳姿的开关（原版只在地面或眼睛入水时允许起跑，又会在水面主动取消，所以每 tick 自己压上）
            InputArbiter.setSprinting(true);
            player.setSprinting(true);
            if (!player.isSwimming() && player.isTouchingWater()) {
                // 等价于 Baritone 的 MixinEntity.allowSwimStart：疾跑 + 水里立刻挂上泳姿，
                // 不等重力把眼睛压进水里（否则浅水永远进不了泳姿，只能原地跳）
                player.setSwimming(true);
            }
            if (player.isSwimming()) {
                // 泳姿成立：贴水线 / 下潜 / 爬上岸（俯仰油门）+ 提前转向
                setPathSneak(client, false);
                setForcedJump(client, true);
                float pitch = holdWaterlinePitch(world, player, target, lowAir);
                float paceX = dirX;
                float paceZ = dirZ;
                if (horiz < 1.0E-4D) {
                    // 同列竖直下潜/上浮时没有水平目标向量，但水里前进输入仍沿视线俯仰推进；
                    // 用当前面朝方向给一个前进分量，配合 pitch 产生竖直运动。
                    double yr = Math.toRadians(player.getYaw());
                    paceX = (float) (-Math.sin(yr));
                    paceZ = (float) Math.cos(yr);
                }
                float moveX = paceX;
                float moveZ = paceZ;
                double speedH = Math.hypot(player.getVelocity().x, player.getVelocity().z);
                // 在水下窄水道贴墙/低速时，沿当前路径段中心线校正横向偏移（不能拉回当前格中心，
                // 否则目标在相邻格时会和前进方向相反）；贴墙时先偏离线归位，再继续沿线前进。
                if (speedH < 0.04D || player.horizontalCollision) {
                    double ax = prevNode.getX() + 0.5D;
                    double az = prevNode.getZ() + 0.5D;
                    double bx = target.getX() + 0.5D;
                    double bz = target.getZ() + 0.5D;
                    double abx = bx - ax;
                    double abz = bz - az;
                    double len2 = abx * abx + abz * abz;
                    double t = len2 > 1.0E-6D
                            ? ((player.getX() - ax) * abx + (player.getZ() - az) * abz) / len2
                            : 0.0D;
                    t = Math.max(0.0D, Math.min(1.0D, t));
                    double cx = ax + abx * t;
                    double cz = az + abz * t;
                    double ox = cx - player.getX();
                    double oz = cz - player.getZ();
                    double od = Math.hypot(ox, oz);
                    if (od > 0.08D) {
                        // 前进分量 + 横向归线混合，避免纯横向修正抵消前进导致原地卡住
                        double wx = moveX + (ox / od) * 0.8D;
                        double wz = moveZ + (oz / od) * 0.8D;
                        double wl = Math.hypot(wx, wz);
                        if (wl > 1.0E-4D) {
                            moveX = (float) (wx / wl);
                            moveZ = (float) (wz / wl);
                        }
                    }
                }
                if (horiz > 1.0E-4D) {
                    Float bendYaw = preTurnIntoTheBendYaw(world, player, prevNode, target, path);
                    double[] dir = aimDirection(player, path, this.state.pathIndex, target, moveX, moveZ);
                    float swimYaw = bendYaw != null
                            ? bendYaw
                            : (dir != null ? yawForDirection(dir[0], dir[1]) : player.getYaw());
                    SmoothAim.setYawTargetNoPitch(swimYaw);
                }
                player.setPitch(pitch);
                InputArbiter.setMovement(moveX, moveZ);
                this.host.setStatusText("游泳中 · 节点 " + this.host.nodesExpanded()
                        + " · 路径点 " + this.state.pathIndex + "/" + path.size());
                return;
            }
            }
            // 站在水底/水下台阶：不要保持爬泳姿势（会导致卡在地面跳不起来）。
            // 先退出泳姿，按普通前进+起跳跨上台阶，离地后下一 tick 再进入泳姿。
            InputArbiter.setSprinting(false);
            if (player.isSwimming()) {
                player.setSwimming(false);
            }
            boolean bob = player.isOnGround()
                    && (player.getY() < target.getY() + 0.6D || player.horizontalCollision);
            setPathSneak(client, false);
            setForcedJump(client, bob);
            if (horiz > 1.0E-4D) {
                alignFacing(player, target, path, this.state.pathIndex, dx, dz);
            }
            InputArbiter.setMovement(dirX, dirZ);
            this.host.setStatusText("涉水/水下推进 · 节点 " + this.host.nodesExpanded()
                    + " · 路径点 " + this.state.pathIndex + "/" + path.size());
            return;
        }
        // 浅水呼吸：泳姿会把眼睛埋在水下时放开疾跑站起来（站在水底时只有站起来才能真正浮出水面，
        // 俯仰做不到），跳起换气直到氧气回满再重新入水（Baritone shouldSwim 的站立分支）
        InputArbiter.setSprinting(false);
        if (player.isSwimming()) {
            // Baritone：站起来换气时显式放开疾跑与泳姿（站着才能真的浮出水面；
            // 原版下个 tick 也会因为不再疾跑而清掉泳姿，这里直接清掉保证同一 tick 就站直）
            player.setSprinting(false);
            player.setSwimming(false);
        }
        setPathSneak(client, false);
        boolean needJump = player.getY() < target.getY() + 0.6D || lowAir;
        setForcedJump(client, needJump);
        if (horiz > 1.0E-4D) {
            alignFacing(player, target, path, this.state.pathIndex, dx, dz);
        }
        InputArbiter.setMovement(dirX, dirZ);
        this.host.setStatusText((lowAir ? "水下换气中" : "涉水中")
                + " · 节点 " + this.host.nodesExpanded() + " · 路径点 " + this.state.pathIndex + "/" + path.size());
    }

    /**
     * 是否该保持泳姿（移植 Baritone {@code Movement.shouldSwim}）。
     *
     * <p>判断顺序与原版一致：
     * <ol>
     *   <li>配置允许游泳、允许疾跑且饥饿值够疾跑；</li>
     *   <li>玩家确实在水里；</li>
     *   <li>没站在地上（悬浮/已游泳）：水线控制能把眼睛露出来，氧气不会耗尽 → 保持泳姿；</li>
     *   <li>站在地上（浅水）：泳姿会贴底爬行把眼睛埋在水下，氧气就是倒计时。
     *       眼睛已入水时氧气低于 {@value #SWIM_SURFACE_AT_AIR} 就站起来，否则继续；
     *       眼睛在水面上则只要“已在泳姿”或“氧气回满”就可以重新入水。</li>
     * </ol>
     *
     * <p>挖掘/放置/开门这些动作态在本执行器里独立占 tick（执行泳姿的同 tick 不会去挖），
     * 所以不需要 Baritone 的 PREPPING 分支。
     */
    private boolean shouldSwim(World world, ClientPlayerEntity player) {
        if (!PathingConfig.allowSwimming || !PathingConfig.allowSprint || !SprintPlanner.canSprint(player)) {
            return false;
        }
        if (!MoveGeometry.isPlayerInWater(world, player, player.getBlockPos())) {
            return false;
        }
        if (!player.isOnGround()) {
            return true;
        }
        int air = player.getAir();
        if (player.isSubmergedInWater()) {
            return air >= SWIM_SURFACE_AT_AIR;
        }
        return player.isSwimming() || air >= player.getMaxAir();
    }

    /**
     * 水线控制：算出本 tick 该用的俯仰角（俯仰在水里就是垂直速度的平滑油门）。
     *
     * <p>脚底目标高度 = 水面 - {@value #SWIM_WATERLINE_DEPTH}，但目的地是陆地/更高处时取
     * {@code dest.y + }{@value #SWIM_DEST_CLEARANCE} 的较大值（爬上岸）。期望垂直速度 =
     * 增益 × 高度误差 − 阻尼 × 当前垂直速度，再按原版游泳物理（跳跃 +0.04 推力、俯仰牵引、0.8 阻力）
     * 反解俯仰。氧气偏低（眼睛在水下）时至少把脚压回水线，保证先换气（氧气守护）。
     */
    private static float holdWaterlinePitch(World world, ClientPlayerEntity player, BlockPos target, boolean lowAir) {
        double feetY = player.getY();
        double surfaceY = feetY + player.getFluidHeight(FluidTags.WATER);
        double waterlineY = surfaceY - SWIM_WATERLINE_DEPTH;
        // 目标在水下（目标及格上方都是水）：按目标高度下潜，不能被“水线控制”强行拉回水面；
        // 只有目标在水面/陆地上时才贴水线或抬到目标上方。
        boolean targetSubmerged = PathBlockRules.isWater(world, target) && PathBlockRules.isWater(world, target.up());
        double targetY = targetSubmerged
                ? target.getY() + SWIM_SUBMERGED_LEVEL
                : Math.max(waterlineY, target.getY() + SWIM_DEST_CLEARANCE);
        if (lowAir) {
            // 氧气守护：眼睛已在水下且氧气不足时，脚底再抬过水线 0.03 格（抵消视角随机抖动），先把头露出水面
            targetY = Math.max(targetY, waterlineY + 0.03D);
        }
        double verticalError = targetY - feetY;
        double wanted = Math.abs(verticalError) <= SWIM_VERTICAL_DEADZONE
                ? -SWIM_WATERLINE_DAMPING * player.getVelocity().y
                : SWIM_WATERLINE_GAIN * verticalError - SWIM_WATERLINE_DAMPING * player.getVelocity().y;
        return swimPitchForVelocity(wanted);
    }

    /**
     * 水中拐角提前转向：水里的动量会冲过拐点半格（0.6 宽的碰撞箱一并带过去），
     * 而原版一旦前进键不再算“前进”就会取消疾跑泳姿，没法靠松键刹住，所以改成提前瞄准拐角后的节点。
     *
     * <p>条件与 Baritone {@code Movement.preTurnIntoTheBend} 一致：目标格仍是水（上岸要的是速度，不提前转）、
     * 有水平拐角（不是同列竖直、也不是直行）、且到目标格中心的距离小于
     * {@code 水平速度 × }{@value #SWIM_COAST_TICKS}。
     *
     * @return 提前转向后的偏航角；不需要提前转时返回 {@code null}
     */
    private Float preTurnIntoTheBendYaw(World world, ClientPlayerEntity player, BlockPos prevNode,
                                        BlockPos target, List<BlockPos> path) {
        if (!MoveGeometry.isWaterCell(world, target)) {
            return null;
        }
        if (target.getX() == prevNode.getX() && target.getZ() == prevNode.getZ()) {
            return null; // 同列竖直（上浮/下潜），水平面上没有拐角
        }
        if (path == null || this.state.pathIndex + 1 >= path.size()) {
            return null; // 路径到头了，没有可提前转向的节点
        }
        BlockPos next = path.get(this.state.pathIndex + 1);
        double ax = target.getX() - prevNode.getX();
        double az = target.getZ() - prevNode.getZ();
        double bx = next.getX() - target.getX();
        double bz = next.getZ() - target.getZ();
        if (bx == 0.0D && bz == 0.0D) {
            return null; // 下一段是同列竖直（下潜），也没有拐角
        }
        double la = Math.hypot(ax, az);
        double lb = Math.hypot(bx, bz);
        if (la < 1.0E-6D || lb < 1.0E-6D) {
            return null;
        }
        if (ax * bx + az * bz >= 0.99D * la * lb) {
            return null; // 直行链（含 45° 折线内积也接近 1 的情况）不算拐角
        }
        double speed = Math.hypot(player.getVelocity().x, player.getVelocity().z);
        double dist = Math.hypot(target.getX() + 0.5D - player.getX(), target.getZ() + 0.5D - player.getZ());
        if (dist >= speed * SWIM_COAST_TICKS) {
            return null;
        }
        double ndx = (next.getX() + 0.5D) - player.getX();
        double ndz = (next.getZ() + 0.5D) - player.getZ();
        if (Math.abs(ndx) < 1.0E-4D && Math.abs(ndz) < 1.0E-4D) {
            return null;
        }
        return (float) Math.toDegrees(Math.atan2(ndz, ndx)) - 90.0F;
    }

    /**
     * 由期望垂直速度反推游泳俯仰角（与 Baritone 的水中控制同一套原版物理近似）：
     * 跳跃键提供 +0.04 推力，视角俯仰按 0.06（陡看 0.085）牵引垂直速度，再乘 0.8 阻力。
     */
    private static float swimPitchForVelocity(double wanted) {
        double look = swimLookForVelocity(wanted, SWIM_PULL);
        if (look < SWIM_STEEP_LOOK) {
            // 看得比阈值更陡时原版改用更大的牵引系数：分段函数在阈值处有极小间隙，直接夹到阈值
            look = Math.min(SWIM_STEEP_LOOK, swimLookForVelocity(wanted, SWIM_PULL_STEEP));
        }
        look = Math.max(-1.0D, Math.min(1.0D, look));
        // 视线向量的 y 分量是 -sin(pitch)
        return (float) -Math.toDegrees(Math.asin(look));
    }

    private static double swimLookForVelocity(double velocity, double pull) {
        // v = drag * ((1 - pull) * (v + boost) + pull * look) 的稳态，反解 look
        double carry = WATER_DRAG_Y * (1.0D - pull);
        return (velocity * (1.0D - carry) - carry * SWIM_JUMP_BOOST) / (WATER_DRAG_Y * pull);
    }

    // ---------------------------------------------------------------- 跑酷

    /**
     * 跑酷执行（移植 Baritone {@code MovementParkour.updateState} 的时机）：
     * <ul>
     *   <li>掉到起点以下直接放弃本段（{@code UNREACHABLE}）；</li>
     *   <li>目标格 {@code dist >= 3} 或上跳一格时必须疾跑（与原版疾跑跳距离上限一致）；</li>
     *   <li>站在起点后方（被击退/起步歪了）先走回起点中心，不走也不跳；</li>
     *   <li>落地前贴边起跳：走到当前格边沿 {@code <= 0.30} 且对准直线轴才按跳；
     *       3 格平跳要走过起点 0.7 格再起跳（Baritone 防“跳早了掉缺口”）；</li>
     *   <li>落点已经越过时靠前进冲过一格，由 {@link #advanceAlongPath} 的 +2 预读接上。</li>
     * </ul>
     */
    private void executeParkour(MinecraftClient client, ClientPlayerEntity player, BlockPos prevNode, BlockPos target) {
        if (segmentTimedOut(client, prevNode, target)) {
            return;
        }
        if (updateStuckDetection(client, player)) {
            return;
        }
        BlockPos fromNode = prevNode != null ? prevNode : target;
        int dirX = Integer.signum(target.getX() - fromNode.getX());
        int dirZ = Integer.signum(target.getZ() - fromNode.getZ());
        int jumpDist = Math.abs(target.getX() - fromNode.getX()) + Math.abs(target.getZ() - fromNode.getZ());
        boolean ascend = target.getY() == fromNode.getY() + 1;
        boolean parkourSprint = jumpDist >= 3 || ascend;
        double maxJumpDistance;
        if (ascend) {
            maxJumpDistance = Math.min(3.0D, ActionCosts.SPRINT_JUMP_MAX_DISTANCE);
        } else {
            maxJumpDistance = parkourSprint
                    ? ActionCosts.SPRINT_JUMP_MAX_DISTANCE
                    : ActionCosts.WALK_JUMP_MAX_DISTANCE;
        }
        if (jumpDist > maxJumpDistance + 1.0E-9D) {
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("超出跳跃距离上限 " + jumpDist + " 格");
            return;
        }
        if (!PathingConfig.allowParkour || PathingConfig.parkourWeight <= 0
                || (ascend && !PathingConfig.allowParkourAscend)) {
            this.host.requestReplan("跑酷已关闭");
            return;
        }
        if (jumpDist >= 4 && PathingConfig.parkourWeight < MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT) {
            clearPlaceState(client);
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("三格跑酷权重不足（需跑酷权重≥"
                    + MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT + "）");
            return;
        }
        if (parkourSprint && !(PathingConfig.allowSprint && SprintPlanner.canSprint(player))) {
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("无法疾跑，跳过 " + jumpDist + " 格跑酷");
            return;
        }
        // Baritone：掉到起点以下就是没跳过去，立刻交给局部重算，别在原地反复试跳
        if (player.getBlockY() < fromNode.getY()) {
            clearPlaceState(client);
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("跑酷坠落");
            return;
        }
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        double along = (player.getX() - (fromNode.getX() + 0.5D)) * dirX
                + (player.getZ() - (fromNode.getZ() + 0.5D)) * dirZ;
        // 不因为你刚跨进起点列就回头找中心：直接朝落点方向持续疾跑，保留助跑动量。
        // （旧逻辑在沿向 < -0.15 时取消疾跑并往回走，导致每次跑酷都只剩半格加速距离。）
        float dirXf = 0.0F;
        float dirZf = 0.0F;
        if (horiz > 1.0E-4D) {
            dirXf = (float) (dx / horiz);
            dirZf = (float) (dz / horiz);
            alignFacing(player, target, this.host.path(), this.state.pathIndex, dx, dz);
        }
        float speed = 1.0F;
        if (horiz < 0.45D) {
            speed = (float) Math.max(0.2D, horiz / 0.45D);
        }
        this.state.phase = ExecutionState.Phase.PARKOUR;
        InputArbiter.setMovement(dirXf * speed, dirZf * speed);
        InputArbiter.setSprinting(parkourSprint);

        World world = client.world;
        boolean jump = false;
        if (player.isOnGround()) {
            // 沿向距离基于起点方块中心固定计算；不能用 distanceToBlockEdgeToward（跨过方块边界后
            // 它会改成算“下一个方块”的边缘，导致已经越过源方块时反而判不到边缘）。
            if (ascend) {
                if (along >= PARKOUR_TAKEOFF_ALONG || player.horizontalCollision) {
                    // 上跳一格：贴边或撞上台阶侧面起跳
                    jump = true;
                }
            } else if (jumpDist >= 3) {
                if (along >= PARKOUR_TAKEOFF_ALONG) {
                    // 到达起跳边缘附近就按跳；速度/对正只影响落点稳定性，不能因此不跳而直接走出去
                    jump = true;
                }
            } else if (along >= PARKOUR_WALK_TAKEOFF_ALONG) {
                jump = true;
            }
        }

        // 跑酷落点放置（默认关闭）：只允许在已经离地后再尝试，不在起点蹲着放
        BlockPos support = target.down();
        if (parkourPlaceAllowed() && world != null && !player.isOnGround()
                && !PathBlockRules.canWalkOn(world, support)) {
            attemptParkourLandingPlace(client, player, support);
        }

        setForcedJump(client, jump);
        this.host.setStatusText((ascend ? "疾跑上跳 " : (parkourSprint ? "疾跑跑酷 " : "跑酷跳跃 "))
                + jumpDist + " 格 → " + MoveGeometry.shortPos(target));
    }

    /** 跑酷落点空中放置：不打断移动、不潜行、不清空速度，通过原版使用键放置。 */
    private void attemptParkourLandingPlace(MinecraftClient client, ClientPlayerEntity player, BlockPos support) {
        if (!parkourPlaceAllowed()) {
            return;
        }
        if (!ensureBlockInHand(player)) {
            return;
        }
        Placement placement = findPlacement(client, player, support, player.getBlockInteractionRange());
        if (placement == null) {
            return;
        }
        BridgeAim.Aimed aimed = placement.aimed();
        SmoothAim.setTarget(aimed.yaw(), aimed.pitch());
        requestPlaceWithKeys(client, player, placement.aim(), aimed);
    }

    private static boolean parkourPlaceAllowed() {
        return PathingConfig.allowParkour && PathingConfig.parkourWeight > 0
                && PathingConfig.allowPlace && PathingConfig.placeWeight > 0
                && PathingConfig.allowParkourPlace && PathingConfig.parkourPlaceWeight > 0;
    }

    // ---------------------------------------------------------------- 攀爬

    private void executeClimb(MinecraftClient client, ClientPlayerEntity player, BlockPos prevNode, BlockPos target) {
        if (segmentTimedOut(client, prevNode, target)) {
            return;
        }
        if (updateStuckDetection(client, player)) {
            return;
        }
        this.state.phase = ExecutionState.Phase.CLIMBING;
        InputArbiter.setSprinting(false);
        boolean up = target.getY() > player.getBlockY();
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double dist = Math.hypot(dx, dz);
        setPathSneak(client, false);
        if (dist > 0.08D) {
            double speed = Math.min(1.0D, dist / 0.15D);
            InputArbiter.setMovement((float) (dx / dist * speed), (float) (dz / dist * speed));
        } else {
            InputArbiter.clearMovement();
        }
        InputArbiter.setSprinting(false);
        setForcedJump(client, up);
        this.host.setStatusText((up ? "向上攀爬 " : "向下攀爬 ") + MoveGeometry.shortPos(target));
    }

    // ---------------------------------------------------------------- 下落

    /**
     * 下落执行（移植 Baritone {@code MovementFall}）：
     * 空中只朝落点列中心走（忽略 Y），落点中心向出发格偏 0.125 格以防冲过落点；
     * 落水时不偏置也不潜行，直接冲进水面（进入水里后由 {@link #executeSwim} 接手）。
     *
     * <p>另外接上 {@link FallOverride} 的保守子集：当后面紧跟同向的平层直走（fall → traverse 链）时，
     * 把瞄准点前移到更远的落点，减少落地时的停顿（不改变 pathIndex 推进，跳步留给 {@code advanceAlongPath}）。
     */
    private void executeFall(MinecraftClient client, ClientPlayerEntity player, World world,
                             BlockPos prevNode, BlockPos target, List<BlockPos> path) {
        if (segmentTimedOut(client, prevNode, target)) {
            return;
        }
        if (updateStuckDetection(client, player)) {
            return;
        }
        this.state.phase = ExecutionState.Phase.FALLING;
        boolean intoWater = MoveGeometry.isSwimTarget(world, target);
        FallOverride.Suggestion chain = FallOverride.analyze(world, path, this.state.pathIndex,
                prevNode, target, player);
        double centerX = target.getX() + 0.5D;
        double centerZ = target.getZ() + 0.5D;
        if (chain != null) {
            centerX = chain.aimX;
            centerZ = chain.aimZ;
        } else if (!intoWater) {
            double bx = prevNode.getX() - target.getX();
            double bz = prevNode.getZ() - target.getZ();
            double bl = Math.hypot(bx, bz);
            if (bl > 1.0E-6D) {
                centerX += 0.125D * bx / bl;
                centerZ += 0.125D * bz / bl;
            }
        }
        double ax = centerX - player.getX();
        double az = centerZ - player.getZ();
        double ah = Math.hypot(ax, az);
        float dirX = 0.0F;
        float dirZ = 0.0F;
        if (ah > 1.0E-4D) {
            dirX = (float) (ax / ah);
            dirZ = (float) (az / ah);
            alignFacing(player, target, path, this.state.pathIndex, ax, az);
        }
        float speed = 1.0F;
        if (ah < 0.1D) {
            speed = (float) Math.max(0.15D, ah / 0.1D);
        }
        setPathSneak(client, false);
        setForcedJump(client, false);
        InputArbiter.setSprinting(false);
        InputArbiter.setMovement(dirX * speed, dirZ * speed);
        this.host.setStatusText((intoWater ? "落水 " : "下落 ") + MoveGeometry.shortPos(target));
    }

    // ---------------------------------------------------------------- 转向

    /** 玩家离当前节点中心小于这个距离时，改用更靠后的节点作为观察点，避免贴中心时方向瞬间翻转。 */
    private static final double AIM_NEAR_DISTANCE = 0.8D;

    private static float yawForDirection(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
    }

    /**
     * 计算朝向用的方向向量。玩家贴近（或越过）当前节点中心时，指向该中心的方位角会不稳定
     * （穿过中心会在相邻 tick 间翻转 180°），此时改为指向路径上更靠后的下一个足够远的节点中心，
     * 让视线稳定地沿路径前进。返回 {@code null} 表示已经贴着路径末端中心，本轮不更新朝向。
     */
    private static double[] aimDirection(ClientPlayerEntity player, List<BlockPos> path, int pathIndex,
                                         BlockPos target, double dx, double dz) {
        if (target == null) {
            return Math.hypot(dx, dz) < 1.0E-4D ? null : new double[]{dx, dz};
        }
        double tx = target.getX() + 0.5D - player.getX();
        double tz = target.getZ() + 0.5D - player.getZ();
        if (Math.hypot(tx, tz) >= AIM_NEAR_DISTANCE || path == null || path.isEmpty()) {
            return new double[]{dx, dz};
        }
        int idx = Math.max(0, Math.min(path.size() - 1, pathIndex));
        for (int i = idx + 1; i < path.size() && i <= idx + 4; i++) {
            BlockPos n = path.get(i);
            double nx = n.getX() + 0.5D - player.getX();
            double nz = n.getZ() + 0.5D - player.getZ();
            if (Math.hypot(nx, nz) >= AIM_NEAR_DISTANCE) {
                return new double[]{nx, nz};
            }
        }
        return null;
    }

    /** 只平滑更新 yaw（跑酷/下落/涉水），俯仰状态保持不变。 */
    private void alignFacing(ClientPlayerEntity player, BlockPos target, List<BlockPos> path,
                             int pathIndex, double dx, double dz) {
        double[] dir = aimDirection(player, path, pathIndex, target, dx, dz);
        if (dir == null) {
            return;
        }
        SmoothAim.setYawTarget(yawForDirection(dir[0], dir[1]));
    }

    /** 步行时平滑转向并看向前方路径节点（yaw + 自然俯仰）。 */
    private static void lookAheadAim(ClientPlayerEntity player, double dx, double dz,
                                     List<BlockPos> path, int pathIndex) {
        BlockPos target = path != null && pathIndex >= 0 && pathIndex < path.size()
                ? path.get(pathIndex) : null;
        double[] dir = aimDirection(player, path, pathIndex, target, dx, dz);
        if (dir == null) {
            return;
        }
        float yaw = yawForDirection(dir[0], dir[1]);
        float pitch = 10.0F;
        if (path != null && !path.isEmpty()) {
            BlockPos ahead = path.get(Math.min(path.size() - 1, Math.max(1, pathIndex + 2)));
            double lx = ahead.getX() + 0.5D - player.getX();
            double lz = ahead.getZ() + 0.5D - player.getZ();
            double dist = Math.hypot(lx, lz);
            if (dist > 0.25D) {
                double dy = (ahead.getY() + 1.0D) - player.getEyeY();
                pitch = (float) MathHelper.clamp(-Math.toDegrees(Math.atan2(dy, dist)), -35.0F, 35.0F);
            }
        }
        SmoothAim.setTarget(yaw, pitch);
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
            // 游泳时玩家浮在水面平面，路径节点可能在水底不同高度，不能按节点 Y 判偏航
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
        int py = player.getBlockY();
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
                    if (MoveGeometry.isParkourStep(prev, target)) {
                        MoveRiskMemory.recordParkourFailure(prev, target);
                    }
                    this.host.requestReplan("路径来回振荡");
                    return true;
                }
                this.state.segmentIndex = -1;
                this.state.resetSegmentClock();
                this.state.ticksAway = 0;
                this.state.backtracks++;
                stopExecutionActions(client);
                if (this.state.backtracks > MAX_BACKTRACKS) {
                    if (MoveGeometry.isParkourStep(prev, target)) {
                        MoveRiskMemory.recordParkourFailure(prev, target);
                    }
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
            stopExecutionActions(client);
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

    // ---------------------------------------------------------------- 卡住 / 段超时

    /** 卡住检测（Baritone 的 movementTimeout 近似）：位置连续多少 tick 没有明显位移就局部重算。 */
    private boolean updateStuckDetection(MinecraftClient client, ClientPlayerEntity player) {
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
            if (this.state.phase == ExecutionState.Phase.PLACING && this.state.placingPos != null) {
                MoveRiskMemory.recordPlaceFailure(this.state.placingPos);
            } else if (this.state.currentMove != null && this.state.currentMove.type.isParkour()) {
                MoveRiskMemory.recordParkourFailure(this.state.currentMove.from, this.state.currentMove.to);
            }
            this.host.requestReplan("卡住");
            return true;
        }
        return false;
    }

    /** 当前路径段是否执行超时（只计移动/跑酷/攀爬/游泳/下落的 tick，不含挖掘、放置、开门的 tick）。 */
    private boolean segmentTimedOut(MinecraftClient client, BlockPos prev, BlockPos target) {
        this.state.segmentTicks++;
        double dist = Math.hypot(target.getX() - prev.getX(), target.getZ() - prev.getZ());
        int limit = SEGMENT_BASE_TICKS
                + (int) Math.ceil(Math.max(1.0D, dist) * SEGMENT_TICKS_PER_BLOCK)
                + (target.getY() > prev.getY() ? 40 : 0);
        if (this.state.segmentTicks > limit) {
            if (this.state.currentMove != null && this.state.currentMove.type.isParkour()) {
                MoveRiskMemory.recordParkourFailure(this.state.currentMove.from, this.state.currentMove.to);
            } else if (MoveGeometry.isParkourStep(prev, target)) {
                MoveRiskMemory.recordParkourFailure(prev, target);
            }
            this.host.requestReplan("路径段超时 " + MoveGeometry.shortPos(target));
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- 挖掘 / 放置 / 开门 判定

    private static BlockPos findJumpHeadroomBlocked(World world, ClientPlayerEntity player,
                                                    BlockPos playerPos, BlockPos target) {
        if (target.getY() <= playerPos.getY()) {
            return null;
        }
        boolean allowDoors = PathingConfig.allowOpenDoors;
        BlockPos head = playerPos.up();
        if (!PathBlockRules.canWalkThrough(world, head, allowDoors)) {
            return head;
        }
        BlockPos aboveHead = playerPos.up(2);
        if (!PathBlockRules.canWalkThrough(world, aboveHead, allowDoors)) {
            return aboveHead;
        }
        return null;
    }

    /**
     * 从较高地板向下 1 格进入洞穴时，目标列 y+2 的方块会挡住玩家的站立高度；
     * 返回需要挖开的方块，不需要挖返回 null。
     */
    private static BlockPos findEntryHeadroomBlocked(World world, BlockPos playerPos, BlockPos target) {
        if (target.getY() != playerPos.getY() - 1) {
            return null;
        }
        BlockPos headCell = target.up(2);
        if (PathBlockRules.canWalkThrough(world, headCell, PathingConfig.allowOpenDoors)) {
            return null;
        }
        return headCell;
    }

    private static BlockPos findBlockedCell(MinecraftClient client, World world, BlockPos target) {
        if (!PathBlockRules.canWalkThrough(world, target, PathingConfig.allowOpenDoors)) {
            return target;
        }
        BlockPos head = target.up();
        if (!PathBlockRules.canWalkThrough(world, head, PathingConfig.allowOpenDoors)) {
            return head;
        }
        return null;
    }

    private static BlockPos findClosedDoor(World world, BlockPos target) {
        BlockPos head = target.up();
        BlockState lower = world.getBlockState(target);
        if (isClosedDoor(lower)) {
            return target;
        }
        BlockState upper = world.getBlockState(head);
        if (isClosedDoor(upper)) {
            return head;
        }
        return null;
    }

    private static boolean isClosedDoor(BlockState state) {
        return PathBlockRules.isOpenableDoor(state)
                && state.contains(Properties.OPEN)
                && !state.get(Properties.OPEN);
    }

    // ---------------------------------------------------------------- 挖掘

    private void tickBreak(MinecraftClient client, ClientPlayerEntity player, BlockPos pos) {
        this.state.phase = ExecutionState.Phase.BREAKING;
        World world = client.world;
        double reach = player.getBlockInteractionRange();
        if (this.state.breakingPos == null || !this.state.breakingPos.equals(pos)) {
            this.state.breakingPos = pos;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
            selectBestBreakingTool(player, client.world, pos);
            double cost = PathBlockRules.breakCostTicks(player, client.world, pos);
            if (cost < 0.0D) {
                this.host.requestReplan("无法破坏方块 " + MoveGeometry.shortPos(pos));
                return;
            }
            this.state.breakingMaxTicks = Math.max(BREAK_TIMEOUT_TICKS, (int) Math.ceil(cost) + 120);
        }
        this.state.breakingTicks++;
        if (this.state.breakingTicks > this.state.breakingMaxTicks) {
            this.host.requestReplan("挖掘超时 " + MoveGeometry.shortPos(pos));
            return;
        }

        InputArbiter.clearMovement();
        setPathSneak(client, false);
        setForcedJump(client, false);

        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, world, pos, reach);
        float yaw;
        float pitch;
        if (aimed != null) {
            yaw = aimed.yaw();
            pitch = aimed.pitch();
        } else {
            double dx = (pos.getX() + 0.5D) - player.getX();
            double dy = (pos.getY() + 0.5D) - player.getEyeY();
            double dz = (pos.getZ() + 0.5D) - player.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            yaw = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F);
            pitch = MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, horiz)), -90.0F, 90.0F);
        }
        SmoothAim.setTarget(yaw, pitch);
        VanillaInteraction.wantEntityAimCrosshair();
        if (!SmoothAim.isAimed(1.5F)) {
            this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
            return;
        }

        // 按原版准星射线校验：只有真实视角正对目标方块时才按住攻击键
        VanillaInteraction.refreshCrosshair(client);
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit) || !hit.getBlockPos().equals(pos)) {
            this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
            return;
        }
        this.state.breakingSide = hit.getSide();
        this.state.breakingStarted = true;
        this.host.setStatusText("挖掘方块 " + MoveGeometry.shortPos(pos) + " ...");
        VanillaInteraction.wantAttack();
    }

    private static void selectBestBreakingTool(ClientPlayerEntity player, World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        PlayerInventory inv = player.getInventory();
        int original = inv.selectedSlot;
        int bestSlot = original;
        float bestDelta = state.calcBlockBreakingDelta(player, world, pos);
        for (int i = 0; i < 9; i++) {
            if (i == original) {
                continue;
            }
            inv.selectedSlot = i;
            float delta = state.calcBlockBreakingDelta(player, world, pos);
            if (delta > bestDelta) {
                bestDelta = delta;
                bestSlot = i;
            }
        }
        inv.selectedSlot = bestSlot;
    }

    // ---------------------------------------------------------------- 放置 / 立柱 / 垫脚

    /** 一次放置动作的瞄准结果（原 {@code PathController.Placement}）。 */
    private record Placement(BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
    }

    private static Placement findPlacement(MinecraftClient client, ClientPlayerEntity player,
                                           BlockPos target, double reach) {
        World world = client.world;
        if (world == null) {
            return null;
        }
        for (Direction side : Direction.values()) {
            BlockPos support = target.offset(side.getOpposite());
            if (!PathBlockRules.canWalkOn(world, support)) {
                continue;
            }
            BridgeAim.Aim aim = new BridgeAim.Aim(side, support, target);
            BridgeAim.Aimed aimed = BridgeAim.aimAtFace(player, world, aim, reach);
            if (aimed == null) {
                continue;
            }
            // 射线能打到还不够：再按原版 ItemPlacementContext 校验最终放置格是否等于目标
            if (!BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                continue;
            }
            return new Placement(aim, aimed);
        }
        return null;
    }

    private boolean tickPlaceSupport(MinecraftClient client, ClientPlayerEntity player, BlockPos node,
                                     BlockPos support, List<BlockPos> path) {
        this.state.phase = ExecutionState.Phase.PLACING;
        World world = client.world;
        InputArbiter.setSprinting(false);
        if (PathBlockRules.canWalkOn(world, support)) {
            MoveRiskMemory.recordPlaceSuccess(support);
            clearPlaceState(client);
            return false;
        }
        if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
            this.host.requestReplan("放置权重为 0");
            return true;
        }
        if (!ensureBlockInHand(player)) {
            this.host.stopTask("没有可放置的方块（快捷栏或副手）");
            return true;
        }
        if (this.state.placingPos == null || !this.state.placingPos.equals(support)) {
            clearPlaceState(client);
            this.state.placingPos = support;
            this.state.placingPillar = support.equals(player.getBlockPos())
                    && node.getX() == player.getBlockX()
                    && node.getZ() == player.getBlockZ();
            this.state.placingTicks = 0;
            this.state.placeCooldownTicks = 0;
        }
        this.state.placingTicks++;
        if (this.state.placingTicks > PLACE_TIMEOUT_TICKS) {
            MoveRiskMemory.recordPlaceFailure(support);
            this.host.requestReplan("放置超时 " + MoveGeometry.shortPos(support));
            return true;
        }
        double reach = player.getBlockInteractionRange();
        if (this.state.placingPillar) {
            InputArbiter.clearMovement();
            setPathSneak(client, false);
            if (!PathBlockRules.canWalkOn(world, support.down())) {
                this.host.requestReplan("柱式上搭缺少支撑");
                return true;
            }
            setForcedJump(client, true);
            this.host.setStatusText("垫脚上搭 " + MoveGeometry.shortPos(support) + " ...");
            if (player.getBoundingBox().minY >= support.getY() + 1.0D) {
                BridgeAim.Aim aim = null;
                BridgeAim.Aimed aimed = null;
                BlockState supportState = world.getBlockState(support);
                if (!supportState.isAir() && PathBlockRules.isReplaceable(supportState)) {
                    // 脚底格是可替换低方块（单层雪/高草等）：射线会先打到它，直接瞄准该格顶面让原版替换掉
                    BridgeAim.Aim replaceAim = new BridgeAim.Aim(Direction.UP, support, support);
                    BridgeAim.Aimed replaceAimed = BridgeAim.aimAtFace(player, world, replaceAim, reach);
                    if (replaceAimed != null
                            && BridgeValidator.validate(client, replaceAim, replaceAimed.hit()).ok()) {
                        aim = replaceAim;
                        aimed = replaceAimed;
                    }
                }
                if (aimed == null) {
                    aim = new BridgeAim.Aim(Direction.UP, support.down(), support);
                    aimed = BridgeAim.aimAtFace(player, world, aim, reach);
                }
                if (aimed == null) {
                    return true;
                }
                SmoothAim.setTarget(aimed.yaw(), aimed.pitch());
                requestPlaceWithKeys(client, player, aim, aimed);
            }
            return true;
        }

        Placement placement = findPlacement(client, player, support, reach);
        if (placement != null) {
            InputArbiter.clearMovement();
            setPathSneak(client, true);
            BridgeAim.Aimed aimed = placement.aimed();
            SmoothAim.setTarget(aimed.yaw(), aimed.pitch());
            requestPlaceWithKeys(client, player, placement.aim(), aimed);
            return true;
        }

        // 当前站位没有“能看见且原版校验通过”的放置面：先找一个安全地面站位，避免朝坑里/脚底硬瞄。
        BlockPos stance = findPlacementStance(world, player, support);
        if (stance != null && !stance.equals(player.getBlockPos()) && this.state.placingTicks <= 40) {
            double sdx = (stance.getX() + 0.5D) - player.getX();
            double sdz = (stance.getZ() + 0.5D) - player.getZ();
            double sDist = Math.hypot(sdx, sdz);
            if (sDist > 0.08D) {
                this.state.placementRelocating = true;
                setPathSneak(client, true);
                double speed = Math.min(1.0D, sDist / 0.3D);
                InputArbiter.setMovement((float) (sdx / sDist * speed), (float) (sdz / sDist * speed));
                this.host.setStatusText("移动到可放置位置 " + MoveGeometry.shortPos(stance) + " ...");
                return true;
            }
        }
        // 没有更安全的备用站位（例如正从岸边向虚空搭桥）：继续潜行向落点边缘靠近再尝试放置，
        // 但限时避免原地一直空放。
        double dx = (node.getX() + 0.5D) - player.getX();
        double dz = (node.getZ() + 0.5D) - player.getZ();
        double horiz = Math.hypot(dx, dz);
        if (horiz > 0.08D && this.state.placingTicks <= 40) {
            this.state.placementRelocating = true;
            setPathSneak(client, true);
            double speed = Math.min(0.6D, Math.max(0.2D, horiz / 0.3D));
            InputArbiter.setMovement((float) (dx / horiz * speed), (float) (dz / horiz * speed));
            this.host.setStatusText("靠近边缘搭方块 " + MoveGeometry.shortPos(support) + " ...");
            return true;
        }
        InputArbiter.clearMovement();
        setPathSneak(client, true);
        this.host.setStatusText("寻找放置角度 " + MoveGeometry.shortPos(support) + " ...");
        if (this.state.placingTicks > 40) {
            MoveRiskMemory.recordPlaceFailure(support);
            this.host.requestReplan("没有可见的放置角度 " + MoveGeometry.shortPos(support));
            return true;
        }
        return true;
    }

    /**
     * 附近能站且能看到目标支撑面的备用站位：找最近的安全地面格，玩家先挪过去再重新瞄准。
     * 找不到返回 {@code null}（调用方等待到超时后重算并写入失败记忆）。
     */
    private static BlockPos findPlacementStance(World world, ClientPlayerEntity player, BlockPos support) {
        BlockPos origin = player.getBlockPos();
        int standY = origin.getY();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                BlockPos p = new BlockPos(support.getX() + dx, standY, support.getZ() + dz);
                if (p.equals(origin)) {
                    continue;
                }
                if (!PathBlockRules.canWalkOn(world, p.down())
                        || !PathBlockRules.canFullyPassThrough(world, p)
                        || !PathBlockRules.canFullyPassThrough(world, p.up())) {
                    continue;
                }
                double d = Math.pow(player.getX() - (p.getX() + 0.5D), 2)
                        + Math.pow(player.getZ() - (p.getZ() + 0.5D), 2);
                if (d < 0.04D) {
                    continue;
                }
                if (d < bestDist) {
                    bestDist = d;
                    best = p;
                }
            }
        }
        return best;
    }

    /**
     * 平滑瞄准后用原版准星射线验证放置面，校验通过则请求按住原版使用键；
     * 真正的放置包、挥手和 4 tick 冷却由原版 {@code doItemUse} 处理。
     */
    private boolean requestPlaceWithKeys(MinecraftClient client, ClientPlayerEntity player,
                                         BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
        if (client.interactionManager == null || client.world == null) {
            return false;
        }
        if (!SmoothAim.isAimed(1.5F)) {
            this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(aim.target()) + " ...");
            return false;
        }
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(client);
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit)) {
            this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(aim.target()) + " ...");
            return false;
        }
        BridgeValidator.Result result = BridgeValidator.validate(client, aim, hit);
        if (!result.ok()) {
            this.host.setStatusText("等待放置：" + result.reason());
            return false;
        }
        this.pendingPlaceNotify = aim.target();
        VanillaInteraction.wantUse();
        return true;
    }

    private static boolean ensureBlockInHand(ClientPlayerEntity player) {
        if (player.getMainHandStack().getItem() instanceof BlockItem) {
            return true;
        }
        if (player.getOffHandStack().getItem() instanceof BlockItem) {
            return true;
        }
        PlayerInventory inv = player.getInventory();
        int size = Math.min(9, inv.main.size());
        for (int i = 0; i < size; i++) {
            ItemStack stack = inv.main.get(i);
            if (stack != null && !stack.isEmpty() && stack.getItem() instanceof BlockItem) {
                inv.selectedSlot = i;
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 开门

    private void tickOpenDoor(MinecraftClient client, ClientPlayerEntity player, BlockPos pos) {
        this.state.phase = ExecutionState.Phase.OPENING_DOOR;
        World world = client.world;
        if (this.state.openingDoorPos == null || !this.state.openingDoorPos.equals(pos)) {
            this.state.openingDoorPos = pos;
            this.state.openingDoorTicks = 0;
        }
        this.state.openingDoorTicks++;
        if (this.state.openingDoorTicks > 80) {
            this.host.requestReplan("开门超时 " + MoveGeometry.shortPos(pos));
            return;
        }
        InputArbiter.clearMovement();
        setPathSneak(client, false);
        setForcedJump(client, false);
        this.host.setStatusText("开门 " + MoveGeometry.shortPos(pos) + " ...");
        double reach = player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, world, pos, reach);
        if (aimed == null) {
            return;
        }
        SmoothAim.setTarget(aimed.yaw(), aimed.pitch());
        VanillaInteraction.wantEntityAimCrosshair();
        if (!SmoothAim.isAimed(1.5F)) {
            this.host.setStatusText("瞄准门 " + MoveGeometry.shortPos(pos) + " ...");
            return;
        }
        VanillaInteraction.refreshCrosshair(client);
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit) || !hit.getBlockPos().equals(pos)) {
            this.host.setStatusText("瞄准门 " + MoveGeometry.shortPos(pos) + " ...");
            return;
        }
        this.host.setStatusText("开门 " + MoveGeometry.shortPos(pos) + " ...");
        VanillaInteraction.wantUse();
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

    /** 停掉一切正在进行的动作（挖掘、开门、放置、潜行、跳跃、疾跑），并回到 IDLE。 */
    public void stopExecutionActions(MinecraftClient client) {
        VanillaInteraction.releaseNow(client);
        this.pendingPlaceNotify = null;
        if (this.state.breakingPos != null) {
            if (client != null && client.interactionManager != null) {
                client.interactionManager.cancelBlockBreaking();
            }
            this.state.breakingPos = null;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
        }
        this.state.openingDoorPos = null;
        this.state.openingDoorTicks = 0;
        InputArbiter.clearMovement();
        InputArbiter.setSprinting(false);
        clearPlaceState(client);
        this.state.placementRelocating = false;
        setPathSneak(client, false);
        releaseJump(client);
        this.state.phase = ExecutionState.Phase.IDLE;
        this.state.sprintRequested = false;
    }

    private void clearPlaceState(MinecraftClient client) {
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
        }
    }

    // ---------------------------------------------------------------- 世界变更通知

    /**
     * 方块被挖掘/放置后同时通知地图与寻路缓存失效（仅当世界仍是当前客户端世界）。
     */
    private static void notifyBlockChanged(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return;
        }
        try {
            ConfluxMapIntegration.markBlockChanged(world, pos);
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
                + " move=" + this.state.currentMove;
    }
}
