package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import com.autobridge.path.cost.MovementWeights;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

/**
 * 跑酷边（对齐 Baritone {@code MovementParkour}）：
 * 同层/上跳/落点放置跑酷的助跑、起跳、空中落点放置与越过处理都在本类。
 */
public final class MovementParkour extends Movement {

    /** 起跳沿向位置（从起点中心算起；0.5 为方块前方边缘）。 */
    private static final double PARKOUR_TAKEOFF_ALONG = 0.45D;
    private static final double PARKOUR_WALK_TAKEOFF_ALONG = 0.35D;

    /** 跑酷起跳允许的最大朝向误差（度）。 */
    private static final float PARKOUR_TAKEOFF_YAW_TOLERANCE = 15.0F;

    /** 接近起跳边缘但朝向还没对准时，沿向超过该值就停止前进等待视角到位，避免走出边缘。 */
    private static final double PARKOUR_RUNUP_HOLD_ALONG = 0.15D;

    /**
     * 疾跑跳能跨过的最大间隙格数（与搜索层 {@code PurePathSearch.SPRINT_JUMP_MAX_GAP} 一致）。
     * 注意「间隙」与「落点距离 jumpDist」差 1：间隙 3 格 ⇔ jumpDist 4。
     */
    private static final int SPRINT_JUMP_MAX_GAP = 3;

    public MovementParkour(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public boolean isSafeToCancel() {
        return isSafeToCancel(getState());
    }

    @Override
    protected boolean isSafeToCancel(MovementState state) {
        // 一旦开始助跑/起跳，中途换路会直接掉缺口（对齐 Baritone MovementParkour.safeToCancel）
        return state.getStatus() != MovementStatus.RUNNING;
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        if (atDestination(ctx)) {
            return success(state);
        }
        if (tickCommonObstacles(ctx, state)) {
            return state;
        }
        BlockPos support = ctx.target.down();
        boolean swimmingTarget = MoveGeometry.isSwimTarget(ctx.world, ctx.target);
        if (!swimmingTarget && !canWalkOn(ctx.world, support, ctx.calculationContext())
                && !parkourPlaceAllowed(ctx)) {
            ctx.executor().clearPlaceState(ctx.client);
            return fail(ctx, state, "跑酷落点无支撑");
        }
        tickParkour(ctx, state);
        return state;
    }

    /**
     * 跑酷执行（对齐 Baritone {@code MovementParkour.updateState}）：
     * <ul>
     *   <li>掉到起点以下直接放弃本段（{@code UNREACHABLE}）；</li>
     *   <li>目标格 {@code dist >= 3} 或上跳一格时必须疾跑；</li>
     *   <li>先朝落点中心转正（精确快速瞄准），起跳时 yaw 必须对准跳跃方向；</li>
     *   <li>贴边起跳，上台阶撞墙时允许直接起跳；</li>
     *   <li>落点无支撑的跑酷放置只在离地后瞄准并放置；</li>
     *   <li>落点已经越过时判定跳过（SUCCESS）或重算。</li>
     * </ul>
     */
    private void tickParkour(MoveContext ctx, MovementState state) {
        net.minecraft.client.MinecraftClient client = ctx.client;
        ClientPlayerEntity player = ctx.player;
        BlockPos prevNode = ctx.prevNode;
        BlockPos target = ctx.target;
        if (ctx.executor().checkSegmentTimeout(ctx, state, prevNode, target, false)) {
            return;
        }
        if (ctx.executor().checkStuck(ctx, state, false)) {
            return;
        }
        BlockPos fromNode = prevNode != null ? prevNode : target;
        World parkourWorld = ctx.world;
        if (parkourWorld != null) {
            BlockPos feet = MoveGeometry.pathPos(parkourWorld, player, ctx.calculationContext());
            if (feet != null && !MoveGeometry.isPlayerInWater(parkourWorld, player, feet)
                    && !PathBlockRules.isClimbable(parkourWorld.getBlockState(feet))) {
                double rise = (target.getY() - feet.getY())
                        + PathBlockRules.supportTopFraction(parkourWorld, target)
                        - PathBlockRules.supportTopFraction(parkourWorld, feet);
                if (rise > 1.251D) {
                    fail(ctx, state, "跑酷高度差过大 " + MoveGeometry.shortPos(target));
                    return;
                }
            }
        }
        int dirX = Integer.signum(target.getX() - fromNode.getX());
        int dirZ = Integer.signum(target.getZ() - fromNode.getZ());
        int jumpDist = Math.abs(target.getX() - fromNode.getX()) + Math.abs(target.getZ() - fromNode.getZ());
        boolean ascend = target.getY() == fromNode.getY() + 1;
        boolean parkourSprint = jumpDist >= 3 || ascend;
        int gap = jumpDist - 1;
        int allowedGap = (ctx.calculationContext() != null
                ? ctx.calculationContext().weights().parkour()
                : PathingConfig.parkourWeight) >= MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT
                ? SPRINT_JUMP_MAX_GAP + 1   // 允许极限跳
                : SPRINT_JUMP_MAX_GAP;      // 只到普通疾跑跳
        if (gap > allowedGap) {
            fail(ctx, state, "超出跳跃距离上限 间隙 " + gap + " 格");
            return;
        }
        if (!allowParkour(ctx.calculationContext(), ascend)) {
            fail(ctx, state, "跑酷已关闭");
            return;
        }
        if (parkourSprint && !(allowSprint(ctx.calculationContext()) && SprintPlanner.canSprint(player))) {
            fail(ctx, state, "无法疾跑，跳过 " + jumpDist + " 格跑酷");
            return;
        }
        // Baritone：掉到起点以下就是没跳过去，立刻交给局部重算，别在原地反复试跳
        if (MoveGeometry.pathPos(ctx.world, player, ctx.calculationContext()).getY() < fromNode.getY()) {
            ctx.executor().clearPlaceState(client);
            fail(ctx, state, "跑酷坠落");
            return;
        }
        // 疾跑跳偶尔会越过目标格落到下一格：落地后不要回头朝旧节点中心走，直接跳过该节点。
        int pastCells = (player.getBlockX() - target.getX()) * dirX
                + (player.getBlockZ() - target.getZ()) * dirZ;
        if (player.isOnGround() && pastCells > 0) {
            SmoothAim.releasePrecise();
            ctx.executor().setForcedJump(client, false);
            InputArbiter.setMovement(0.0F, 0.0F);
            List<BlockPos> path = ctx.path;
            boolean skipSafe = false;
            int pathIndex = ctx.execution.pathIndex;
            if (path != null && pathIndex + 1 < path.size()) {
                BlockPos nextNode = path.get(pathIndex + 1);
                skipSafe = Math.abs(nextNode.getX() - target.getX()) <= 1
                        && Math.abs(nextNode.getZ() - target.getZ()) <= 1
                        && Math.abs(nextNode.getY() - target.getY()) <= 1;
            }
            if (skipSafe) {
                // 由 PathExecutor 收到 SUCCESS 后统一推进 pathIndex 并复位段状态
                success(state);
            } else {
                fail(ctx, state, "跑酷越过落点");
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
            // 直接朝落点中心瞄准（不用前瞻合并点）：跑酷需要尽快把 yaw 对准跳跃方向
            aimPrecise(state, yawToTarget, 15.0F);
        }
        float yawError = Math.abs(MathHelper.wrapDegrees(yawToTarget - player.getYaw()));
        boolean yawReady = yawError <= PARKOUR_TAKEOFF_YAW_TOLERANCE;

        ctx.execution.phase = ExecutionState.Phase.PARKOUR;
        state.setStatus(MovementStatus.RUNNING);
        // 跑酷不能潜行：潜行既会降速也会取消疾跑，必须显式松开。
        ctx.executor().setPathSneak(client, false);
        state.setInput(MovementState.Input.SNEAK, false);
        InputArbiter.setSprinting(parkourSprint);
        state.setInput(MovementState.Input.SPRINT, parkourSprint);
        if (!parkourSprint) {
            player.setSprinting(false);
        }

        World world = ctx.world;
        BlockPos support = target.down();
        boolean needPlace = world != null && parkourPlaceAllowed(ctx)
                && !canWalkOn(world, support, ctx.calculationContext());
        boolean jumping = false;
        float speed = 1.0F;
        if (horiz < 0.45D) {
            speed = (float) Math.max(0.2D, horiz / 0.45D);
        }
        if (player.isOnGround()) {
            if (!yawReady && along >= PARKOUR_RUNUP_HOLD_ALONG) {
                speed = 0.0F;
            } else if (yawReady) {
                if (ascend) {
                    jumping = along >= PARKOUR_TAKEOFF_ALONG || player.horizontalCollision;
                } else if (parkourSprint) {
                    jumping = along >= PARKOUR_TAKEOFF_ALONG;
                } else {
                    jumping = along >= PARKOUR_WALK_TAKEOFF_ALONG;
                }
            }
        }
        InputArbiter.setMovement(dirXf * speed, dirZf * speed);

        // 空中越过（或接近）落点中心后，不再朝中心回拉，松开水平输入靠惯性落到落点格。
        boolean coastingPastCenter = !player.isOnGround() && along >= jumpDist - 0.15D;
        if (coastingPastCenter) {
            InputArbiter.setMovement(0.0F, 0.0F);
        }
        // 跑酷落点放置：只在高空（离地后）瞄准并放置，助跑阶段不转向落点贴面。
        if (needPlace && !player.isOnGround()) {
            attemptParkourLandingPlace(ctx, state, target, support);
        }

        ctx.executor().setForcedJump(client, jumping);
        state.setInput(MovementState.Input.JUMP, jumping);
        ctx.host().setStatusText((ascend ? "疾跑上跳 " : (parkourSprint ? "疾跑跑酷 " : "跑酷跳跃 "))
                + jumpDist + " 格 → " + MoveGeometry.shortPos(target));
    }

    /**
     * 跑酷落点空中放置：不打断移动、不潜行、不清空速度，通过原版使用键放置。
     * 锚点顺序对齐 Baritone {@code MovementParkour} 的 {@code attemptToPlaceABlock(preferDown=true)}。
     */
    private void attemptParkourLandingPlace(MoveContext ctx, MovementState state,
                                            BlockPos target, BlockPos support) {
        if (!parkourPlaceAllowed(ctx)) {
            return;
        }
        World world = ctx.world;
        if (world == null) {
            return;
        }
        double reach = ctx.player.getBlockInteractionRange();
        Placement landing = findParkourPlacement(ctx, support, reach);
        if (landing != null) {
            if (!ensureBlockInHand(ctx, support)) {
                return;
            }
            aimPrecise(state, landing.aimed().yaw(), landing.aimed().pitch());
            requestPlaceWithKeys(ctx, landing.aim(), landing.aimed());
            return;
        }
        // 还没看到可贴面：先转向落点方向并压低视角，飞出角度后下一 tick 就能命中
        double dx = (target.getX() + 0.5D) - ctx.player.getX();
        double dz = (target.getZ() + 0.5D) - ctx.player.getZ();
        if (Math.hypot(dx, dz) > 1.0E-4D) {
            aimPrecise(state, yawForDirection(dx, dz), 50.0F);
        }
    }

    /**
     * 跑酷落点可贴面搜索：目标格可替换就直接替换；否则按 [DOWN, 玩家同侧最近的水平锚点...]
     * 顺序尝试五个方向。
     */
    private Placement findParkourPlacement(MoveContext ctx, BlockPos support, double reach) {
        List<Direction> order = new ArrayList<>(5);
        order.add(Direction.DOWN);
        Direction[] horizontal = new Direction[HORIZONTALS.length];
        double[] score = new double[HORIZONTALS.length];
        int count = 0;
        double px = ctx.player.getX() - (support.getX() + 0.5D);
        double pz = ctx.player.getZ() - (support.getZ() + 0.5D);
        double pl = Math.hypot(px, pz);
        for (Direction side : HORIZONTALS) {
            BlockPos anchor = support.offset(side);
            if (!PathBlockRules.canPlaceAgainst(ctx.world, anchor)) {
                continue;
            }
            double ax = anchor.getX() - support.getX();
            double az = anchor.getZ() - support.getZ();
            double dot = pl > 1.0E-4D ? (ax * px + az * pz) / (Math.hypot(ax, az) * pl) : 0.0D;
            double dist = Math.hypot(ctx.player.getX() - (anchor.getX() + 0.5D),
                    ctx.player.getZ() - (anchor.getZ() + 0.5D));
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
        return findPlacementForCell(ctx, support, order.toArray(new Direction[0]), reach);
    }

    private static boolean parkourPlaceAllowed(MoveContext ctx) {
        var context = ctx.calculationContext();
        if (context != null) {
            return context.options().allowParkour()
                    && context.weights().parkourEnabled()
                    && context.allowPlace()
                    && context.weights().placeEnabled()
                    && context.allowParkourPlace();
        }
        return PathingConfig.allowParkour && PathingConfig.parkourWeight > 0
                && PathingConfig.allowPlace && PathingConfig.placeWeight > 0
                && PathingConfig.allowParkourPlace && PathingConfig.parkourPlaceWeight > 0;
    }
}
