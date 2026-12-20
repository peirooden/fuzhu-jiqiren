package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.AutoBridgeClient;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.BlockBreaker;
import com.autobridge.core.BridgeAim;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.LedgeClamp;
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
import net.minecraft.util.math.Vec3d;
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

    private static final int PLACE_TIMEOUT_TICKS = 160;
    private static final int BREAK_OUT_OF_REACH_GRACE_TICKS = 20;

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
    private static final double PARKOUR_WALK_TAKEOFF_ALONG = 0.35D;

    /**
     * 跑酷起跳允许的最大朝向误差（度）。
     *
     * <p>原版疾跑跳在起跳瞬间会沿实体 yaw 方向额外加 0.2 水平初速（{@code LivingEntity.jump()}）。
     * 朝向没对准跳跃方向时这份加成会跑到侧面甚至反方向，三格空档直接掉下去。
     * 所以起跳前必须先把 yaw 对准落点中心；接近边缘仍未对准时先停在边缘等视角到位。
     */
    private static final float PARKOUR_TAKEOFF_YAW_TOLERANCE = 15.0F;

    /** 接近起跳边缘但朝向还没对准时，沿向超过该值就停止前进等待视角到位，避免走出边缘。 */
    private static final double PARKOUR_RUNUP_HOLD_ALONG = 0.15D;

    /**
     * 疾跑跳能跨过的最大间隙格数（与搜索层 {@code PurePathSearch.SPRINT_JUMP_MAX_GAP} 一致）。
     *
     * <p>注意「间隙」与「落点距离 jumpDist」差 1：间隙 3 格 ⇔ jumpDist 4。
     * 执行层所有关于间隙的判断都必须做这个换算，否则会把普通疾跑跳误判成极限跳。
     */
    private static final int SPRINT_JUMP_MAX_GAP = 3;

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
            LedgeClamp.setActive(false);
            return;
        }
        World world = client.world;
        BlockPos playerPos = MoveGeometry.pathPos(world, player);

        // 每 tick 统一复位边缘钳制：只有「走向边缘放置」那一步会重新打开它。
        //
        // clipAtLedge() 为 true 时原版会压低玩家在方块边缘附近的移动速度。
        // 一旦这个开关被遗留在开启状态，之后所有普通行走都会在边缘无缘无故减速。
        // 放在 execute() 而不是 tickPlaceSupport()，是因为后者只在"本 tick 需要放置"时
        // 才被调用 —— 不需要放置的那些 tick 仍然可能残留上一次的开启状态。
        LedgeClamp.setActive(false);

        // 上一 tick 的挖掘/放置已由原版输入链路完成：清理状态并通知地图/缓存
        if (world != null) {
            if (this.state.breakingPos != null && !MoveGeometry.isSolid(world, this.state.breakingPos)) {
                notifyBlockChanged(world, this.state.breakingPos);
                this.breaker.reset();
                this.state.breakingPos = null;
                this.state.breakingTicks = 0;
                this.state.breakingStarted = false;
            }
            if (this.pendingPlaceNotify != null && MoveGeometry.isSolid(world, this.pendingPlaceNotify)) {
                notifyBlockChanged(world, this.pendingPlaceNotify);
                this.pendingPlaceNotify = null;
            }
            settleCompletedPlacement(client, world);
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
            if (PathingConfig.debugPathPlan) {
                Log.LOGGER.info("[PathPlan] idx={}/{} from={} plan={}",
                        this.state.pathIndex, path.size(),
                        MoveGeometry.shortPos(playerPos),
                        describeNear(path, 0, Math.min(path.size() - 1, 14)));
            }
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
        BlockPos blocked = findBlockedCell(world, target, playerPos);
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
            // 站到节点上才推进：地面类节点要求真正落地（立柱/上台阶/跑酷完成动作后
            // 等落稳再切下一段，避免在空中就启动下一段的移动而滑出窄柱/落点），
            // 攀爬节点在空中贴住梯子就算到达，水中节点按水平列+高度另行判定。
            boolean groundedArrival = node.equals(playerPos) && groundNode && player.isOnGround();
            boolean climbArrival = node.equals(playerPos) && climbNode;
            if (groundedArrival || climbArrival || waterReached) {
                if (MoveGeometry.isParkourStep(prev, node)) {
                    MoveRiskMemory.recordParkourSuccess(prev, node);
                }
                if (groundNode) {
                    MoveRiskMemory.recordPlaceSuccess(node.down());
                }
                // 本段动作（放置/跑酷/立柱）完成：让走位瞄准立即接管，不被精确模式优先窗挡 400ms
                SmoothAim.releasePrecise();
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
     * 跑酷执行（对齐 Baritone {@code MovementParkour.updateState}）：
     * <ul>
     *   <li>掉到起点以下直接放弃本段（{@code UNREACHABLE}）；</li>
     *   <li>目标格 {@code dist >= 3} 或上跳一格时必须疾跑（与原版疾跑跳距离上限一致）；</li>
     *   <li>先朝落点中心转正（精确快速瞄准），起跳时 yaw 必须对准跳跃方向——
     *       原版疾跑跳的 +0.2 水平加成沿实体 yaw 方向，朝向歪了就会掉缺口；
     *       接近边缘还没转正时先停在边缘等待，不硬跳也不走出边缘；</li>
     *   <li>贴边起跳（沿向从起点中心算起），上台阶撞墙时允许直接起跳；</li>
     *   <li>落点无支撑的跑酷放置（parkourPlace）像 Baritone 一样只在离地后瞄准并放置，
     *       助跑阶段保持朝向跳跃方向；</li>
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
        // 间隙与距离的换算：jumpDist = gap + 1。
        // 上限按间隙判定，与搜索层同一套常量（走跳 1 格、疾跑跳 3 格、极限跳 4 格且需高权重）。
        int gap = jumpDist - 1;
        int allowedGap = PathingConfig.parkourWeight >= MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT
                ? SPRINT_JUMP_MAX_GAP + 1   // 允许极限跳
                : SPRINT_JUMP_MAX_GAP;      // 只到普通疾跑跳
        if (gap > allowedGap) {
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("超出跳跃距离上限 间隙 " + gap + " 格");
            return;
        }
        if (!PathingConfig.allowParkour || PathingConfig.parkourWeight <= 0
                || (ascend && !PathingConfig.allowParkourAscend)) {
            this.host.requestReplan("跑酷已关闭");
            return;
        }
        if (parkourSprint && !(PathingConfig.allowSprint && SprintPlanner.canSprint(player))) {
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("无法疾跑，跳过 " + jumpDist + " 格跑酷");
            return;
        }
        // Baritone：掉到起点以下就是没跳过去，立刻交给局部重算，别在原地反复试跳
        if (MoveGeometry.pathPos(player.getWorld(), player).getY() < fromNode.getY()) {
            clearPlaceState(client);
            MoveRiskMemory.recordParkourFailure(fromNode, target);
            this.host.requestReplan("跑酷坠落");
            return;
        }
        // 疾跑跳偶尔会越过目标格落到下一格（尤其三格空档 + 朝向加成）：落地后不要回头
        // 朝旧节点中心走（表现为“跳完往回走一小段”），直接跳过该节点按后续路径继续。
        int pastCells = (player.getBlockX() - target.getX()) * dirX
                + (player.getBlockZ() - target.getZ()) * dirZ;
        if (player.isOnGround() && pastCells > 0) {
            MoveRiskMemory.recordParkourSuccess(fromNode, target);
            SmoothAim.releasePrecise();
            setForcedJump(client, false);
            InputArbiter.setMovement(0.0F, 0.0F);
            List<BlockPos> path = this.host.path();
            boolean skipSafe = false;
            if (path != null && this.state.pathIndex + 1 < path.size()) {
                BlockPos nextNode = path.get(this.state.pathIndex + 1);
                // 只在下一段是相邻/对角/上下一步时直接跳过；下一段还是跑酷（要从目标格起跳）
                // 说明落点偏移已经影响助跑位置，交给局部重算重新规划。
                skipSafe = Math.abs(nextNode.getX() - target.getX()) <= 1
                        && Math.abs(nextNode.getZ() - target.getZ()) <= 1
                        && Math.abs(nextNode.getY() - target.getY()) <= 1;
            }
            if (skipSafe) {
                this.state.pathIndex++;
                this.state.segmentIndex = -1;
                this.state.resetSegmentClock();
                this.state.onSegmentProgress();
            } else {
                this.host.requestReplan("跑酷越过落点");
            }
            return;
        }
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        double along = (player.getX() - (fromNode.getX() + 0.5D)) * dirX
                + (player.getZ() - (fromNode.getZ() + 0.5D)) * dirZ;
        float dirXf = 0.0F;
        float dirZf = 0.0F;
        float yawToTarget = player.getYaw();
        if (horiz > 1.0E-4D) {
            dirXf = (float) (dx / horiz);
            dirZf = (float) (dz / horiz);
            yawToTarget = yawForDirection(dx, dz);
            // 直接朝落点中心瞄准（不用前瞻合并点）：跑酷需要尽快把 yaw 对准跳跃方向，
            // 原版疾跑跳的 +0.2 水平加成按实体 yaw 方向给，朝向误差太大会直接掉缺口。
            SmoothAim.setPreciseTarget(yawToTarget, 15.0F);
        }
        float yawError = Math.abs(MathHelper.wrapDegrees(yawToTarget - player.getYaw()));
        boolean yawReady = yawError <= PARKOUR_TAKEOFF_YAW_TOLERANCE;

        this.state.phase = ExecutionState.Phase.PARKOUR;
        // 跑酷不能潜行：潜行既会降速（InputArbiter 按原版潜行属性减速），也会取消疾跑，
        // 助跑距离不够就会直接掉进缺口。上一步可能是搭桥（结束时潜行被按住），必须显式松开。
        setPathSneak(client, false);
        InputArbiter.setSprinting(parkourSprint);
        if (!parkourSprint) {
            // 非疾跑跳（1 格间隙走跳）不能被残留的疾跑状态加上 +0.2 加成冲过头
            player.setSprinting(false);
        }

        World world = client.world;
        BlockPos support = target.down();
        boolean needPlace = world != null && parkourPlaceAllowed()
                && !PathBlockRules.canWalkOn(world, support);
        boolean jumping = false;
        float speed = 1.0F;
        if (horiz < 0.45D) {
            speed = (float) Math.max(0.2D, horiz / 0.45D);
        }
        if (player.isOnGround()) {
            if (!yawReady && along >= PARKOUR_RUNUP_HOLD_ALONG) {
                // 已经接近起跳边缘但视角还没对准（拐角接跑酷时常见）：停在边缘等朝向到位
                speed = 0.0F;
            } else if (yawReady) {
                // 沿向距离基于起点方块中心固定计算；不能用 distanceToBlockEdgeToward（跨过方块边界后
                // 它会改成算“下一个方块”的边缘，导致已经越过源方块时反而判不到边缘）。
                if (ascend) {
                    // 上跳一格：贴边或撞上台阶侧面起跳
                    jumping = along >= PARKOUR_TAKEOFF_ALONG || player.horizontalCollision;
                } else if (parkourSprint) {
                    jumping = along >= PARKOUR_TAKEOFF_ALONG;
                } else {
                    jumping = along >= PARKOUR_WALK_TAKEOFF_ALONG;
                }
            }
        }
        InputArbiter.setMovement(dirXf * speed, dirZf * speed);

        // 空中越过（或接近）落点中心后，不再朝中心回拉：世界空间反向输入会让人在空中/落地前
        // 明显往回缩一下。改为松开水平输入，靠惯性落到落点格（或由上面的越过处理接上后续路径）。
        boolean coastingPastCenter = !player.isOnGround() && along >= jumpDist - 0.15D;
        if (coastingPastCenter) {
            InputArbiter.setMovement(0.0F, 0.0F);
        }
        // 跑酷落点放置：像 Baritone MovementParkour 一样只在高空（离地后）瞄准并放置；
        // 助跑阶段不转向落点贴面，避免把疾跑跳的朝向加成带歪。
        if (needPlace && !player.isOnGround()) {
            attemptParkourLandingPlace(client, player, target, support);
        }

        setForcedJump(client, jumping);
        this.host.setStatusText((ascend ? "疾跑上跳 " : (parkourSprint ? "疾跑跑酷 " : "跑酷跳跃 "))
                + jumpDist + " 格 → " + MoveGeometry.shortPos(target));
    }

    /**
     * 跑酷落点空中放置：不打断移动、不潜行、不清空速度，通过原版使用键放置。
     *
     * <p>锚点顺序对齐 Baritone {@code MovementParkour} 的 {@code attemptToPlaceABlock(preferDown=true)}：
     * 优先 DOWN（空中垂直往下放不需要转头、稳定），其次玩家这一侧最近的水平面；
     * 由 {@link #findPlacementForCell} 逐个做真实射线校验后返回第一个可行面。
     */
    private void attemptParkourLandingPlace(MinecraftClient client, ClientPlayerEntity player,
                                            BlockPos target, BlockPos support) {
        if (!parkourPlaceAllowed()) {
            return;
        }
        World world = client.world;
        if (world == null) {
            return;
        }
        double reach = player.getBlockInteractionRange();
        Placement landing = findParkourPlacement(client, player, world, support, reach);
        if (landing != null) {
            if (!ensureBlockInHand(player)) {
                return;
            }
            SmoothAim.setPreciseTarget(landing.aimed().yaw(), landing.aimed().pitch());
            requestPlaceWithKeys(client, player, landing.aim(), landing.aimed());
            return;
        }
        // 还没看到可贴面：先转向落点方向并压低视角，飞出角度后下一 tick 就能命中
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        if (Math.hypot(dx, dz) > 1.0E-4D) {
            SmoothAim.setPreciseTarget(yawForDirection(dx, dz), 50.0F);
        }
    }

    /**
     * 跑酷落点可贴面搜索：目标格可替换就直接替换；否则按 [DOWN, 玩家同侧最近的水平锚点...]
     * 顺序尝试五个方向（与 {@link #findBridgePlacement} 共用同一套原版校验）。
     */
    private Placement findParkourPlacement(MinecraftClient client, ClientPlayerEntity player,
                                           World world, BlockPos support, double reach) {
        // Baritone：DOWN 优先（空中不用转头、稳定）；其余水平面按“在玩家这一侧 + 距离近”排序
        List<Direction> order = new ArrayList<>(5);
        order.add(Direction.DOWN);
        Direction[] horizontal = new Direction[HORIZONTALS.length];
        double[] score = new double[HORIZONTALS.length];
        int count = 0;
        double px = player.getX() - (support.getX() + 0.5D);
        double pz = player.getZ() - (support.getZ() + 0.5D);
        double pl = Math.hypot(px, pz);
        for (Direction side : HORIZONTALS) {
            BlockPos anchor = support.offset(side);
            if (!PathBlockRules.canPlaceAgainst(world, anchor)) {
                continue;
            }
            double ax = anchor.getX() - support.getX();
            double az = anchor.getZ() - support.getZ();
            double dot = pl > 1.0E-4D ? (ax * px + az * pz) / (Math.hypot(ax, az) * pl) : 0.0D;
            double dist = Math.hypot(player.getX() - (anchor.getX() + 0.5D),
                    player.getZ() - (anchor.getZ() + 0.5D));
            horizontal[count] = side;
            score[count] = -dot * 10.0D + dist;
            count++;
        }
        for (int i = 0; i < count; i++) {
            for (int j = i + 1; j < count; j++) {
                if (score[j] < score[i]) {
                    Direction td = horizontal[i];
                    horizontal[i] = horizontal[j];
                    horizontal[j] = td;
                    double ts = score[i];
                    score[i] = score[j];
                    score[j] = ts;
                }
            }
            order.add(horizontal[i]);
        }
        return findPlacementForCell(client, player, world, support, order.toArray(new Direction[0]), reach);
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
        boolean up = target.getY() > MoveGeometry.pathPos(client.world, player).getY();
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

    /**
     * 瞄准时「向前合并多少个节点」。
     *
     * <h3>为什么不再逐节点瞄准</h3>
     * 旧实现每 tick 都指向 {@code path[pathIndex]} 的中心。问题不是抖，而是<b>太频繁</b>：
     * 路径每前进一格，目标点就换一次，方向随之跳变；90° 折线更是每格掉头一次。
     * 结果 {@link SmoothAim} 每次都从零重新加速，视角一直在追赶一个不断跳动的目标。
     *
     * <p>改成「看向前方第 N 个节点」后，目标点只在每 N 格才切换一次，
     * 中间的若干格共用同一个目标 —— 转向指令频率直接降到 1/N。
     *
     * <h3>为什么是 3</h3>
     * 太小（1）等于没合并；太大（≥5）在窄地形里会指向拐角之后，走出路径。
     * 3 格约等于 0.7 秒的行走距离，既足够平滑，又不会越过拐弯。
     */
    private static final int AIM_MERGE_NODES = 3;

    private static float yawForDirection(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
    }

    /**
     * 计算朝向用的方向向量。
     *
     * <p>取「当前节点之后的第 {@link #AIM_MERGE_NODES} 个节点」作为观察点；
     * 路径剩余不足时退回最后一个节点。这样相邻的多格共用同一个朝向目标。
     *
     * <p>这个做法同时解决了「贴到节点中心时方向翻转 180°」的老问题：
     * 观察点永远在 3 格开外，玩家不可能越过它，所以不存在穿心翻转。
     *
     * @return {@code {dx, dz}}；返回 {@code null} 表示本轮不应更新朝向
     */
    private static double[] aimDirection(ClientPlayerEntity player, List<BlockPos> path, int pathIndex,
                                         BlockPos target, double dx, double dz) {
        if (path == null || path.isEmpty()) {
            return Math.hypot(dx, dz) < 1.0E-4D ? null : new double[]{dx, dz};
        }
        int idx = Math.max(0, Math.min(path.size() - 1, pathIndex));

        // 观察点：向前合并 N 个节点（越界则取末尾）
        int lookIndex = Math.min(path.size() - 1, idx + AIM_MERGE_NODES);
        BlockPos look = path.get(lookIndex);
        double lx = look.getX() + 0.5D - player.getX();
        double lz = look.getZ() + 0.5D - player.getZ();

        // 观察点几乎与玩家重合（路径快走完）：退回用调用方给的原始方向
        if (Math.hypot(lx, lz) < 1.0E-4D) {
            return Math.hypot(dx, dz) < 1.0E-4D ? null : new double[]{dx, dz};
        }
        return new double[]{lx, lz};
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

        // pitch 用与 yaw 相同的观察点，保持「视线落在一个点上」的一致性。
        // 旧实现固定看 pathIndex + 2，既和 yaw 的观察点不一致，又每 tick 重算；
        // 现在随 yaw 一起只在合并节点切换时才变化。
        float pitch = 10.0F;
        if (path != null && !path.isEmpty()) {
            int idx = Math.max(0, Math.min(path.size() - 1, pathIndex));
            int lookIndex = Math.min(path.size() - 1, idx + AIM_MERGE_NODES);
            BlockPos ahead = path.get(lookIndex);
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

    private static BlockPos findBlockedCell(World world, BlockPos target, BlockPos playerPos) {
        BlockPos head = target.up();
        // 向斜下方/下方进入目标格时，脚格在玩家脚下，先挖与玩家同高/上方的头格才看得到脚格；
        // 其他情况按脚先头后的常规顺序。
        boolean descending = playerPos != null && target.getY() < playerPos.getY();
        if (descending) {
            if (!PathBlockRules.canWalkThrough(world, head, PathingConfig.allowOpenDoors)) {
                return head;
            }
            if (!PathBlockRules.canWalkThrough(world, target, PathingConfig.allowOpenDoors)) {
                return target;
            }
            return null;
        }
        if (!PathBlockRules.canWalkThrough(world, target, PathingConfig.allowOpenDoors)) {
            return target;
        }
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
        if (world == null) {
            this.host.requestReplan("无法破坏方块 " + MoveGeometry.shortPos(pos));
            return;
        }
        if (this.state.breakingPos == null || !this.state.breakingPos.equals(pos)) {
            this.state.breakingPos = pos;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
        }
        this.state.breakingTicks++;

        InputArbiter.clearMovement();
        setPathSneak(client, false);
        setForcedJump(client, false);

        BlockBreaker.Result result = this.breaker.tick(client, player, pos);
        switch (result) {
            case BROKEN -> {
                notifyBlockChanged(world, pos);
                this.state.breakingPos = null;
                this.state.breakingTicks = 0;
                this.state.breakingStarted = false;
                this.state.phase = ExecutionState.Phase.IDLE;
            }
            case AIMING -> {
                this.state.breakingStarted = false;
                this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
            }
            case ATTACKING -> {
                this.state.breakingStarted = true;
                this.host.setStatusText("挖掘方块 " + MoveGeometry.shortPos(pos) + " ...");
            }
            case OUT_OF_REACH -> {
                if (this.state.breakingTicks > BREAK_OUT_OF_REACH_GRACE_TICKS) {
                    this.breaker.reset();
                    this.state.breakingPos = null;
                    this.state.breakingTicks = 0;
                    this.state.breakingStarted = false;
                    this.host.requestReplan("无法破坏方块 " + MoveGeometry.shortPos(pos));
                } else {
                    this.host.setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
                }
            }
            case TIMEOUT -> {
                this.breaker.reset();
                this.state.breakingPos = null;
                this.state.breakingTicks = 0;
                this.state.breakingStarted = false;
                this.host.requestReplan("挖掘超时 " + MoveGeometry.shortPos(pos));
            }
            case NO_WORLD -> {
            }
        }
    }

    // ---------------------------------------------------------------- 放置 / 立柱 / 垫脚

    /** 一次放置动作的瞄准结果（原 {@code PathController.Placement}）。 */
    private record Placement(BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
    }

    private static final Direction[] HORIZONTALS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /** 可贴靠锚点的方向（对齐 Baritone {@code HORIZONTALS_BUT_ALSO_DOWN}，不含 UP）。 */
    private static final Direction[] ANCHOR_DIRECTIONS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN};

    /**
     * 放置一个支撑方块（搭桥 / 补洞）。
     *
     * <h2>几何：为什么必须探出边缘</h2>
     * 设玩家站在 A 格，要填的是 {@code cell}（= A 朝行进方向偏移一格的地板）。
     * 能贴的锚点就是 A 自己脚下那块 {@code A.floor}，要打的是它<b>朝 cell 的侧面</b>。
     *
     * <p>A 的侧面位于平面 {@code x = A.x + 1}（朝 +x 时），竖直范围 {@code A.floor.y .. +1}。
     * 从 A 中心或边缘朝「侧面中心」打射线时，射线在到达该平面之前就已经穿过
     * {@code A.floor} 的顶面 —— 因为眼睛在顶面之上、而侧面中心在顶面之下。
     * 于是 {@code raycast} 命中的是顶面，原版会把方块放到 {@code A.floor.up()}，
     * 也就是玩家自己身上，{@code canPlace()} 返回 false。
     *
     * <p>唯一的出路是<b>让身体探出边缘</b>：眼睛越过 {@code x = A.x + 1} 之后，
     * 侧面才成为射线的第一交点。原版 {@code clipAtLedge} 允许身体最多探出 0.3 格
     * 而不掉下去，所以身体中心的目标位置是
     * {@code A 中心 + 0.5（到格边）+ 0.3（探出）= 0.8 格}。
     * 这个 0.8 与 {@code ActionCosts.WALK_OFF_BLOCK_COST}（"走出边缘只需走 0.8 格"）同源。
     *
     * <h2>三个阶段</h2>
     * <ol>
     *   <li><b>APPROACH</b>：潜行走向边缘站位点（探出 0.8 格）；</li>
     *   <li><b>AIM</b>：站定后枚举 5 个贴面找可见角度，交给 {@link SmoothAim} 转过去；</li>
     *   <li><b>PLACE</b>：对准后按原版使用键，由 {@code doItemUse} 发包。</li>
     * </ol>
     *
     * @return {@code true} = 本 tick 已占用（调用方应立即返回）；{@code false} = 支撑已就位，继续走
     */
    private boolean tickPlaceSupport(MinecraftClient client, ClientPlayerEntity player, BlockPos node,
                                     BlockPos support, List<BlockPos> path) {
        this.state.phase = ExecutionState.Phase.PLACING;
        World world = client.world;
        InputArbiter.setSprinting(false);

        // 每 tick 先复位边缘钳制，只在"走向边缘"那一步重新打开。
        //
        // 必须这样做的原因：clipAtLedge() 为 true 时，原版会把玩家在方块边缘附近的
        // 移动速度压下来。如果钳制被遗留在开启状态（例如走了直接放置/立柱等提前返回的分支），
        // 之后所有普通行走都会在边缘减速 —— 表现为「寻路一走到方块边缘就变慢」。
        // 开-关必须每 tick 成对，不能依赖某条分支的收尾。
        LedgeClamp.setActive(false);

        // 支撑已经出现（上一 tick 的放置生效了）：收工，继续走路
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

        // 换了要放的格子：重置相位
        if (this.state.placingPos == null || !this.state.placingPos.equals(support)) {
            clearPlaceState(client);
            this.state.placingPos = support;
            this.state.placingTicks = 0;
            this.state.placeCooldownTicks = 0;
        }

        // 立柱判定只能看路径步本身（同列竖直上升 1 格），不能看玩家当前所在列：
        // 搭桥时玩家探出边缘后中心会进入目标节点列，而支撑格恰好也在玩家所在列，
        // 旧判定会把平桥误判成立柱（清移动、松潜行、原地起跳），玩家直接掉下去。
        BlockPos prevStep = (path != null && this.state.pathIndex > 0
                && this.state.pathIndex - 1 < path.size())
                ? path.get(this.state.pathIndex - 1) : null;
        this.state.placingPillar = MoveGeometry.isPillarStep(prevStep, node);

        this.state.placingTicks++;
        if (this.state.placingTicks > PLACE_TIMEOUT_TICKS) {
            MoveRiskMemory.recordPlaceFailure(support);
            this.host.requestReplan("放置超时 " + MoveGeometry.shortPos(support));
            return true;
        }
        double reach = player.getBlockInteractionRange();

        // ---------------- 立柱（原地往上垫）：目标格在自己所站的列上 ----------------
        if (this.state.placingPillar) {
            return tickPlacePillar(client, player, support, reach);
        }

        // ---------------- 桥接：与 Baritone MovementTraverse 同一套做法 ----------------
        return tickPlaceBridge(client, player, node, support, prevStep, reach);
    }

    /**
     * 桥接放置。照 Baritone {@code MovementTraverse.updateState()} 的做法：
     *
     * <ol>
     *   <li>要放的格子是路径节点正下方 {@code support}（不依赖玩家当前碰撞箱覆盖了哪块）；</li>
     *   <li>像 Baritone {@code attemptToPlaceABlock} 一样，枚举 {@code support} 四周（北/南/东/西/下）
     *       可贴靠的锚点，找第一个当前视线上真正可见、且原版校验能放进 {@code support} 的面；</li>
     *   <li>还没看到可放置面时继续走向目标格中心；距离目标格中心 &lt; 0.6 或已经看到可放置面时
     *       按住潜行（原版 {@code clipAtLedge()} 在潜行时为真，不会走出边缘，也允许探出最多 0.3 格）；</li>
     *   <li>看到可放置面后停下前进、精确瞄准并在潜行状态下按使用键，潜行一直保持到目标格有支撑。</li>
     * </ol>
     *
     * <p><b>之前的问题</b>：① 在玩家探出边缘、中心进入目标列时，被 {@code tickPlaceSupport}
     * 误判成“立柱”，于是清空移动、松开潜行并原地起跳，残余动量直接把玩家带下边缘；
     * ② 找到可放置面时调用 {@code placeWith}，其中又把潜行键松开了；
     * ③ 只从玩家碰撞箱下的脚下方块找锚点，且硬性要求 {@code overhang > 0}，探出到极限
     * （碰撞箱离开脚下方块后 {@code findFootBlock} 返回 null）时反而永远找不到放置面。
     *
     * @return {@code true} = 本 tick 已占用
     */
    private boolean tickPlaceBridge(MinecraftClient client, ClientPlayerEntity player,
                                    BlockPos node, BlockPos support, BlockPos prevNode, double reach) {
        World world = client.world;
        if (world == null) {
            return true;
        }
        LedgeClamp.setActive(false);
        InputArbiter.setSprinting(false);
        // 搭桥过程从不起跳：清掉上一段（立柱/跑酷/上台阶）可能残留的强制跳跃标记
        setForcedJump(client, false);

        // 与立柱的分工：同列竖直 +1 才是立柱；这里处理水平相邻（含平桥与“垫一格再上跳”）。
        // 由于放置期间 execute 会跳过偏离检查，被击退/踩空掉到起点层以下要立刻重算。
        BlockPos levelRef = prevNode != null ? prevNode : node;
        if (MoveGeometry.pathPos(world, player).getY() < levelRef.getY()) {
            MoveRiskMemory.recordPlaceFailure(support);
            this.host.requestReplan("搭桥坠落");
            return true;
        }

        double dx = (node.getX() + 0.5D) - player.getX();
        double dz = (node.getZ() + 0.5D) - player.getZ();
        double horiz = Math.hypot(dx, dz);
        // Baritone MovementTraverse 的 dist1：到目标格中心的切比雪夫距离
        double distToDest = Math.max(Math.abs(dx), Math.abs(dz));

        Placement placement = findBridgePlacement(client, player, world, support, prevNode, reach);

        // Baritone：看到可放置面（READY_TO_PLACE）或离目标格中心不足 0.6 格时潜行。
        // 0.6 = 到边缘还有 0.1 格，留出足够时间让原版边缘钳制在本 tick 生效。
        setPathSneak(client, placement != null || distToDest < 0.6D);

        if (placement != null) {
            // 已找到可见放置面：停下前进，精确瞄准；对准后由原版 doItemUse 放置（潜行保持开启）
            InputArbiter.setMovement(0.0F, 0.0F);
            SmoothAim.setPreciseTarget(placement.aimed().yaw(), placement.aimed().pitch());
            if (requestPlaceWithKeys(client, player, placement.aim(), placement.aimed())) {
                this.host.setStatusText("搭桥中 " + MoveGeometry.shortPos(support));
            } else {
                this.host.setStatusText("瞄准桥面 " + MoveGeometry.shortPos(support) + " ...");
            }
            return true;
        }

        // 还没有可见放置面：继续走向目标格中心（接近边缘时已在潜行，受原版边缘钳制保护）
        if (horiz > 1.0E-4D) {
            InputArbiter.setMovement((float) (dx / horiz), (float) (dz / horiz));
            SmoothAim.setTarget(yawForDirection(dx, dz), 20.0F);
        } else {
            InputArbiter.setMovement(0.0F, 0.0F);
        }
        this.host.setStatusText("走向边缘搭桥 " + MoveGeometry.shortPos(support) + " ...");
        return true;
    }

    /**
     * 按 Baritone {@code MovementHelper.attemptToPlaceABlock} 的方式寻找可放置面：
     * <ul>
     *   <li>目标格本身是可替换方块（草/雪层等）时，直接瞄准它任意可见面替换；</li>
     *   <li>否则枚举目标格北/南/东/西/下五个相邻锚点，优先来向（路径上一步的支撑块），
     *       锚点必须可贴靠（{@code PathBlockRules.canPlaceAgainst}），算出的面用几何射线和
     *       原版 {@link BridgeValidator} 双重校验，放置格必须正好是 {@code support}。</li>
     * </ul>
     *
     * <p>是否“看得见”完全交给真实射线判定（眼睛越过边缘平面后才能打到侧面），
     * 不再用玩家中心探出量做硬性门槛。
     */
    private Placement findBridgePlacement(MinecraftClient client, ClientPlayerEntity player, World world,
                                          BlockPos support, BlockPos prevNode, double reach) {
        return findPlacementForCell(client, player, world, support,
                bridgeAnchorOrder(player, support, prevNode), reach);
    }

    /**
     * 为 {@code cell} 找一个当前视线上可见、原版校验能放进去的可贴面。
     *
     * <p>与 Baritone {@code MovementHelper.attemptToPlaceABlock} 同一套逻辑：
     * 目标格本身可替换就直接替换；否则按给定方向顺序枚举相邻锚点，锚点必须可贴靠
     * （{@code PathBlockRules.canPlaceAgainst}），用几何射线 + {@link BridgeValidator} 双重校验。
     * 搭桥与跑酷落点放置共用本方法，只是锚点方向顺序不同。
     */
    private Placement findPlacementForCell(MinecraftClient client, ClientPlayerEntity player, World world,
                                           BlockPos cell, Direction[] anchorOrder, double reach) {
        BlockState cellState = world.getBlockState(cell);
        if (!cellState.isAir() && PathBlockRules.isReplaceable(cellState)) {
            BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, world, cell, reach);
            if (aimed != null) {
                BridgeAim.Aim aim = new BridgeAim.Aim(aimed.hit().getSide(), cell, cell);
                if (BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                    return new Placement(aim, aimed);
                }
            }
        }
        for (Direction dir : anchorOrder) {
            BlockPos anchor = cell.offset(dir);
            if (!PathBlockRules.canPlaceAgainst(world, anchor)) {
                continue;
            }
            // 面法线：锚点朝向目标格的面（anchor.offset(side) == cell）
            BridgeAim.Aim aim = new BridgeAim.Aim(dir.getOpposite(), anchor, cell);
            BridgeAim.Aimed aimed = BridgeAim.aimAtFace(player, world, aim, reach);
            if (aimed == null) {
                continue;
            }
            if (!BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                continue;
            }
            return new Placement(aim, aimed);
        }
        return null;
    }

    /**
     * 锚点方向尝试顺序：优先来向（路径上一步脚下的支撑块），其余水平方向，最后下方。
     * 下方对应从低处方块顶面往上放（目标格悬空但下方有实心方块的情况）。
     */
    private static Direction[] bridgeAnchorOrder(ClientPlayerEntity player, BlockPos support, BlockPos prevNode) {
        Direction prefer = null;
        if (prevNode != null) {
            prefer = horizontalDirectionBetween(support, prevNode.down());
        }
        if (prefer == null) {
            BlockPos playerFoot = new BlockPos(
                    MathHelper.floor(player.getX()), support.getY(), MathHelper.floor(player.getZ()));
            prefer = horizontalDirectionBetween(support, playerFoot);
        }
        if (prefer == null) {
            return ANCHOR_DIRECTIONS;
        }
        Direction[] out = new Direction[ANCHOR_DIRECTIONS.length];
        out[0] = prefer;
        int i = 1;
        for (Direction d : ANCHOR_DIRECTIONS) {
            if (d != prefer) {
                out[i++] = d;
            }
        }
        return out;
    }

    /** 从 {@code from} 指向 {@code to} 的主水平方向；同列返回 null。 */
    private static Direction horizontalDirectionBetween(BlockPos from, BlockPos to) {
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (dx == 0 && dz == 0) {
            return null;
        }
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * 立柱（垫脚上搭）：在自己脚下往上放一格（对齐 Baritone {@code MovementPillar}）。
     *
     * <ol>
     *   <li><b>潜行</b>：Baritone 同样按 SNEAK，起步/等待时不会滑出这一列；</li>
     *   <li><b>先瞄准脚下顶面</b>：必须在按跳跃<b>之前</b>把视角转好。
     *       {@link SmoothAim} 有限加速，转 90° 要几十毫秒；如果等升空后才开始转，
     *       人已经到了最高点、开始下落，等视角到位时已经不在放置窗口内；</li>
     *   <li><b>站位对准并站稳</b>：离柱心超过 0.17 格或水平速度过大时先走回中心，不跳
     *       （Baritone：{@code dist > 0.17} 前进，{@code flatMotion < 0.05} 才起跳）；</li>
     *   <li><b>起跳并等脚底升到目标格之上</b>（{@code minY >= support.y + 1}）——
     *       只有此时方块格才有空间容纳方块，否则原版会判定与玩家碰撞箱重叠；</li>
     *   <li><b>按使用键</b>，由原版 {@code doItemUse} 放置。</li>
     * </ol>
     */
    private boolean tickPlacePillar(MinecraftClient client, ClientPlayerEntity player,
                                    BlockPos support, double reach) {
        World world = client.world;

        // ① 潜行 + 停疾跑
        LedgeClamp.setActive(false);
        InputArbiter.setSprinting(false);
        setPathSneak(client, true);

        if (!PathBlockRules.canWalkOn(world, support.down())) {
            this.host.requestReplan("柱式上搭缺少支撑");
            return true;
        }
        // 放置期间 execute 跳过偏离检查：掉下柱子或横向被击飞/走偏时立刻重算，
        // 否则会带着起跳/瞄准一直等到 160 tick 放置超时才处理。
        double supportCx = support.getX() + 0.5D;
        double supportCz = support.getZ() + 0.5D;
        if (MoveGeometry.pathPos(world, player).getY() < support.getY()
                || Math.hypot(player.getX() - supportCx, player.getZ() - supportCz) > 1.25D) {
            MoveRiskMemory.recordPlaceFailure(support);
            this.host.requestReplan("立柱偏离");
            return true;
        }

        // ③ 先瞄准脚下顶面。放在按跳跃之前，给平滑瞄准留出时间。
        //
        // 注意：立柱与搭桥的瞄准几何完全不同。
        // 搭桥要打的是"别人那一格的侧面"，可以从远处看见；
        // 而立柱要打的是"自己正下方那格的顶面"——站在它上面时射线只会打到自己脚底，
        // 所以 aimAtFace 在这里几乎总是返回 null，不能指望它。
        //
        // 因此立柱直接用几何角度：目标点在 support.down() 的顶面中心，往下看。
        // 这个角度起跳后依然成立（方块就在脚正下方），且是精确模式的目标，
        // 起跳前就转好，落位瞬间即可按使用键。
        BridgeAim.Aim aim = new BridgeAim.Aim(Direction.UP, support.down(), support);
        BridgeAim.Aimed aimed = null;

        // 脚底是可替换低方块（单层雪/高草）时，射线先打到的可能是它：
        // 优先尝试直接瞄 support 自己的顶面，让原版替换掉。
        BlockState supportState = world.getBlockState(support);
        if (!supportState.isAir() && PathBlockRules.isReplaceable(supportState)) {
            BridgeAim.Aim replaceAim = new BridgeAim.Aim(Direction.UP, support, support);
            BridgeAim.Aimed replaceAimed = BridgeAim.aimAtFace(player, world, replaceAim, reach);
            if (replaceAimed != null
                    && BridgeValidator.validate(client, replaceAim, replaceAimed.hit()).ok()) {
                aim = replaceAim;
                aimed = replaceAimed;
            }
        }
        if (aimed == null) {
            // 几何角度：从眼睛看向 support.down() 顶面中心。
            //
            // 符号约定（必须和 BridgeAim.aimAtPoint 一致）：
            //   Minecraft 的 pitch 是【正数 = 向下看】，
            //   所以竖直分量要用 eye.y - target.y —— 目标在脚下时为正，得正 pitch。
            //   反过来写成 target.y - eye.y 会得到负 pitch，表现为"抬头看天"。
            //   yaw 用 atan2(eye.x - target.x, -(eye.z - target.z))，与 aimAtPoint 同式。
            Vec3d eye = player.getEyePos();
            double tx = support.getX() + 0.5D;
            double ty = support.down().getY() + 1.0D;
            double tz = support.getZ() + 0.5D;
            double dx = eye.x - tx;          // 眼睛 - 目标
            double dy = eye.y - ty;          // 目标在脚下 => dy > 0 => pitch > 0 => 向下看
            double dz = eye.z - tz;
            double flat = Math.sqrt(dx * dx + dz * dz);
            float yaw;
            double pitch;
            if (flat < 0.05D) {
                // 正站在方块中心上方：水平方向无意义，保持当前 yaw，只低头
                yaw = player.getYaw();
                pitch = 89.0D;
            } else {
                yaw = (float) Math.toDegrees(Math.atan2(dx, -dz));
                pitch = Math.toDegrees(Math.atan2(dy, flat));
            }
            aimed = new BridgeAim.Aimed(yaw, (float) pitch, null);
        }

        // 立柱：必须在起跳前对准脚下顶面，是精确动作
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());

        // ③ 对准柱心并站稳：偏离中心或还有明显水平速度时先回去，不跳
        double cx = (support.getX() + 0.5D) - player.getX();
        double cz = (support.getZ() + 0.5D) - player.getZ();
        double centerDist = Math.hypot(cx, cz);
        double flatMotion = Math.hypot(player.getVelocity().x, player.getVelocity().z);
        if (player.isOnGround() && (centerDist > 0.17D || flatMotion >= 0.06D)) {
            if (centerDist > 0.05D) {
                double speed = Math.min(1.0D, centerDist / 0.2D);
                InputArbiter.setMovement((float) (cx / centerDist * speed),
                        (float) (cz / centerDist * speed));
            } else {
                InputArbiter.setMovement(0.0F, 0.0F);
            }
            setForcedJump(client, false);
            this.host.setStatusText("对齐垫脚位置 " + MoveGeometry.shortPos(support) + " ...");
            return true;
        }
        InputArbiter.setMovement(0.0F, 0.0F);

        // 视角还没转到位就继续等 —— 这就是「先瞄准」的含义
        if (!SmoothAim.isAimed(2.0F)) {
            this.host.setStatusText("瞄准垫脚位置 " + MoveGeometry.shortPos(support) + " ...");
            setForcedJump(client, false);
            return true;
        }

        // ④ 视角已就位：只在仍低于目标格时按跳跃（落地后再按，避免连续起跳）
        if (player.getY() < support.getY() + 1.0D) {
            setForcedJump(client, player.isOnGround());
            this.host.setStatusText("垫脚上搭 " + MoveGeometry.shortPos(support) + " ...");
        } else {
            setForcedJump(client, false);
        }

        // ⑤ 等脚底升到目标格之上
        if (player.getBoundingBox().minY < support.getY() + 1.0D) {
            return true;
        }

        // ⑥ 按使用键（真正的放置由原版 doItemUse 完成）
        requestPlaceWithKeys(client, player, aim, aimed);
        return true;
    }

    /**
     * 放置前的瞄准容差（度）。
     *
     * <p>放宽到 5° 是安全的：{@code requestPlaceWithKeys} 里紧接着会做
     * {@code refreshCrosshair} 与 {@code BridgeValidator.validate}，
     * 只有真实射线命中「目标面」才会按下使用键。
     *
     * <p>所以角度略差只会让本 tick 空放一次（下一 tick 继续收敛），
     * 而不会放到错误的位置。把容差收紧到 1.5° 只会白白多等几十毫秒。
     */
    private static final float PLACE_AIM_TOLERANCE_DEG = 5.0F;

    /**
     * 平滑瞄准后用原版准星射线验证放置面，校验通过则请求按住原版使用键；
     * 真正的放置包、挥手和 4 tick 冷却由原版 {@code doItemUse} 处理。
     */
    private boolean requestPlaceWithKeys(MinecraftClient client, ClientPlayerEntity player,
                                         BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
        if (client.interactionManager == null || client.world == null) {
            return false;
        }
        if (!SmoothAim.isAimed(PLACE_AIM_TOLERANCE_DEG)) {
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
        // 开门：精确动作
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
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

    /**
     * 到达目标/结束执行后清理已经完成、但尚未被下一段执行分支复位的动作状态：
     * 放置支撑已落地、门已打开、挖掘目标已消失。避免 {@code isSafeToCancel()} 被陈旧状态长期卡在 false，
     * 导致挖矿到达目标后竖挖/移动永久停摆。
     */
    public void settleCompletedActions(MinecraftClient client, ClientPlayerEntity player) {
        if (client == null || player == null || client.world == null) {
            return;
        }
        World world = client.world;
        if (this.state.breakingPos != null && !MoveGeometry.isSolid(world, this.state.breakingPos)) {
            notifyBlockChanged(world, this.state.breakingPos);
            this.breaker.reset();
            this.state.breakingPos = null;
            this.state.breakingTicks = 0;
            this.state.breakingStarted = false;
        }
        if (this.state.openingDoorPos != null && !isClosedDoor(world.getBlockState(this.state.openingDoorPos))) {
            this.state.openingDoorPos = null;
            this.state.openingDoorTicks = 0;
        }
        settleCompletedPlacement(client, world);
    }

    private void settleCompletedPlacement(MinecraftClient client, World world) {
        if (this.state.placingPos != null && PathBlockRules.canWalkOn(world, this.state.placingPos)) {
            MoveRiskMemory.recordPlaceSuccess(this.state.placingPos);
            clearPlaceState(client);
        }
        if (this.state.phase == ExecutionState.Phase.BREAKING && this.state.breakingPos == null) {
            this.state.phase = ExecutionState.Phase.IDLE;
        }
    }

    /** 停掉一切正在进行的动作（挖掘、开门、放置、潜行、跳跃、疾跑），并回到 IDLE。 */
    public void stopExecutionActions(MinecraftClient client) {
        VanillaInteraction.releaseNow(client);
        this.pendingPlaceNotify = null;
        this.breaker.reset();
        if (this.state.breakingPos != null) {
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
        LedgeClamp.reset();   // 停止时撤掉边缘钳制，避免残留影响手动行走
        SmoothAim.releasePrecise();   // 释放精确模式优先窗，否则走位瞄准会被挡 400ms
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
            // 放置/立柱结束：释放精确瞄准优先窗，让走位瞄准立刻可以接管下一段
            SmoothAim.releasePrecise();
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
