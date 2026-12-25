package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.EntityPose;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

/**
 * 水中上浮/游泳边（对齐 Baritone {@code Movement.update()} 的游泳分支）。
 *
 * <p>游泳逻辑也从通用流程中被其它地面移动复用：只要玩家在水中且允许游泳/疾泳，
 * {@link Movement#updateStandardMovement} 会调用本类的 {@link #tickSwim}。
 */
public final class MovementSwim extends Movement {

    // ---------------------------------------------------------------- 游泳参数（对齐 Baritone Movement）

    /** 游泳时脚底位于水面以下的深度（Baritone {@code WATERLINE_DEPTH}）。 */
    static final double SWIM_WATERLINE_DEPTH = 0.15D;

    /** 目的地是陆地/更高处时，脚底至少抬到 {@code dest.y + 该值}。 */
    static final double SWIM_DEST_CLEARANCE = 0.3D;

    /** 低顶盖/涉水时目标上方留出的抬身余量（与 Soprano 的 BOB_CLEARANCE 对应）。 */
    static final double BOB_CLEARANCE = 0.6D;

    /** 水下目标保持的水格内高度（脚底 y+0.65）。 */
    private static final double SWIM_SUBMERGED_LEVEL = 0.65D;

    /** 垂直误差死区：误差很小只做阻尼，不继续打俯仰角。 */
    private static final double SWIM_VERTICAL_DEADZONE = 0.12D;

    /** 浅水里氧气低于该 tick 数就站起来换气。 */
    static final int SURFACE_AT_AIR = 100;

    // 原版游泳垂直物理：
    private static final double SWIM_JUMP_BOOST = 0.04D;
    private static final double SWIM_PULL = 0.06D;
    private static final double SWIM_PULL_STEEP = 0.085D;
    private static final double SWIM_STEEP_LOOK = -0.2D;
    private static final double WATER_DRAG_Y = 0.8D;

    /** 水线控制：每格高度误差对应的期望垂直速度，以及当前垂直速度的阻尼。 */
    private static final double SWIM_WATERLINE_GAIN = 0.3D;
    private static final double SWIM_WATERLINE_DAMPING = 0.9D;

    /** 水中滑行距离（tick，按每 tick 一格速度计）。 */
    private static final double SWIM_COAST_TICKS = 5.0D;

    public MovementSwim(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }

    /**
     * 水中执行（移植 Baritone {@code Movement.update()} 的游泳分支）：
     * <ul>
     *   <li>疾跑键维持原版泳姿；泳姿成立时按住跳跃并用水线控制（俯仰当油门）把脚底稳在水面下 0.15 格；</li>
     *   <li>浅水贴底爬行把眼睛埋在水下时，氧气低于 {@value #SURFACE_AT_AIR} 就放开疾跑站起来换气；</li>
     *   <li>目标是陆地/更高处时按 {@code dest.y + 0.3} 抬脚爬上岸；目标仍是水格且下一个拐角很近时提前转向。</li>
     * </ul>
     */
    static void tickSwim(Movement move, MoveContext ctx, MovementState state, BlockPos prevNode,
                         BlockPos target, List<BlockPos> path, double dx, double dz, double horiz,
                         float dirX, float dirZ) {
        ClientPlayerEntity player = ctx.player;
        World world = ctx.world;
        if (ctx.executor().checkSegmentTimeout(ctx, state, prevNode, target, true)) {
            return;
        }
        if (ctx.executor().checkStuck(ctx, state, true)) {
            return;
        }
        ctx.execution.phase = ExecutionState.Phase.SWIMMING;
        state.setStatus(MovementStatus.RUNNING);
        double feetY = player.getY();
        int feetBlock = MathHelper.floor(feetY);
        boolean lowRoofOwn = false;
        boolean lowRoofDest = false;
        if (MoveGeometry.isPlayerInWater(world, player, ctx.playerPos)) {
            lowRoofOwn = LowRoof.tooLow(LowRoof.column(world,
                    MathHelper.floor(player.getX()), feetBlock, MathHelper.floor(player.getZ())), target.getY());
            lowRoofDest = LowRoof.tooLow(LowRoof.column(world, target.getX(), feetBlock, target.getZ()),
                    target.getY());
        }
        boolean lowRoof = lowRoofOwn || lowRoofDest;
        boolean surfacing = Surfacing.wantsAir(player, world);
        boolean lowAir = surfacing
                || (MoveGeometry.isEyeUnderwater(world, player) && player.getAir() < SURFACE_AT_AIR);
        if (shouldSwim(ctx, lowRoof)) {
            if (!player.isOnGround()) {
                // 疾跑就是原版泳姿的开关（每 tick 自己压上）
                InputArbiter.setSprinting(true);
                player.setSprinting(true);
                state.setInput(MovementState.Input.SPRINT, true);
                if (!player.isSwimming() && player.isTouchingWater()) {
                    // 等价于 Baritone 的 MixinEntity.allowSwimStart
                    player.setSwimming(true);
                }
                if (player.isSwimming()) {
                    // Soprano SwimStall：窗口内距目标没有进展 → 尝试下潜绕开；下潜也无效 → 记 SwimStalls 并重算
                    boolean floating = player.isSwimming() && !player.isOnGround();
                    boolean canDive = canDive(ctx, prevNode, target);
                    SwimStallDetector.Verdict verdict = move.swimStallDetector().tickToward(
                            prevNode, target, player.getX(), player.getY(), player.getZ(), floating, canDive);
                    if (verdict == SwimStallDetector.Verdict.GIVE_UP) {
                        ctx.executor().recordSwimStall(prevNode, target);
                        move.swimStallDetector().reset();
                        move.fail(ctx, state, "游泳卡死 " + MoveGeometry.shortPos(target));
                        return;
                    }
                    // 泳姿成立：贴水线 / 下潜 / 爬上岸（俯仰油门）+ 提前转向
                    ctx.executor().setPathSneak(ctx.client, false);
                    ctx.executor().setForcedJump(ctx.client, true);
                    state.setInput(MovementState.Input.SNEAK, false);
                    state.setInput(MovementState.Input.JUMP, true);
                    float pitch = holdWaterlinePitch(world, player, target, lowAir);
                    float paceX = dirX;
                    float paceZ = dirZ;
                    if (horiz < 1.0E-4D) {
                        // 同列竖直下潜/上浮时没有水平目标向量，用当前面朝方向给一个前进分量
                        double yr = Math.toRadians(player.getYaw());
                        paceX = (float) (-Math.sin(yr));
                        paceZ = (float) Math.cos(yr);
                    }
                    float moveX = paceX;
                    float moveZ = paceZ;
                    double speedH = Math.hypot(player.getVelocity().x, player.getVelocity().z);
                    // 在水下窄水道贴墙/低速时，沿当前路径段中心线校正横向偏移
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
                            double wx = moveX + (ox / od) * 0.8D;
                            double wz = moveZ + (oz / od) * 0.8D;
                            double wl = Math.hypot(wx, wz);
                            if (wl > 1.0E-4D) {
                                moveX = (float) (wx / wl);
                                moveZ = (float) (wz / wl);
                            }
                        }
                    }
                    float swimYaw = player.getYaw();
                    if (horiz > 1.0E-4D) {
                        Float bendYaw = preTurnIntoTheBendYaw(ctx, player, prevNode, target, path);
                        double[] dir = aimDirection(player, path, ctx.execution.pathIndex, target, moveX, moveZ);
                        swimYaw = bendYaw != null
                                ? bendYaw
                                : (dir != null ? yawForDirection(dir[0], dir[1]) : player.getYaw());
                        SmoothAim.setYawTargetNoPitch(swimYaw);
                    }
                    state.setTarget(swimYaw, pitch, false);
                    player.setPitch(pitch);
                    InputArbiter.setMovement(moveX, moveZ);
                    ctx.host().setStatusText("游泳中 · 节点 " + ctx.host().nodesExpanded()
                            + " · 路径点 " + ctx.execution.pathIndex + "/" + path.size());
                    return;
                }
            }
            // 站在水底/水下台阶：先退出泳姿，按普通前进+起跳跨上台阶
            InputArbiter.setSprinting(false);
            if (player.isSwimming()) {
                player.setSwimming(false);
            }
            boolean standingPose = player.getPose() == EntityPose.STANDING;
            boolean bob = player.isOnGround()
                    && (player.getY() < target.getY() + BOB_CLEARANCE || player.horizontalCollision);
            boolean jump = bob || surfacing
                    || LowRoof.jump(lowRoofOwn, standingPose, feetY, target.getY());
            ctx.executor().setPathSneak(ctx.client, false);
            ctx.executor().setForcedJump(ctx.client, jump);
            state.setInput(MovementState.Input.JUMP, jump);
            if (horiz > 1.0E-4D) {
                move.alignFacing(state, player, target, path, ctx.execution.pathIndex, dx, dz);
            }
            boolean holdForward = false;
            if (lowRoof) {
                boolean fits = !lowRoofOwn && lowRoofDest
                        && LowRoof.standingFits(world, target.getX(), target.getZ(), feetY);
                LowRoof.Forward forward = move.lowRoofLip.tick(lowRoofOwn, lowRoofDest, fits, true);
                if (forward == LowRoof.Forward.GIVE_UP) {
                    move.lowRoofLip.reset();
                    move.fail(ctx, state, "低顶盖水域无法进入 " + MoveGeometry.shortPos(target));
                    return;
                }
                holdForward = forward != LowRoof.Forward.GO;
            }
            InputArbiter.setMovement(holdForward ? 0.0F : dirX, holdForward ? 0.0F : dirZ);
            ctx.host().setStatusText("涉水/水下推进 · 节点 " + ctx.host().nodesExpanded()
                    + " · 路径点 " + ctx.execution.pathIndex + "/" + path.size());
            return;
        }
        // 浅水呼吸：泳姿会把眼睛埋在水下时放开疾跑站起来
        InputArbiter.setSprinting(false);
        if (player.isSwimming()) {
            player.setSprinting(false);
            player.setSwimming(false);
        }
        ctx.executor().setPathSneak(ctx.client, false);
        boolean standingPose = player.getPose() == EntityPose.STANDING;
        boolean needJump = player.getY() < target.getY() + BOB_CLEARANCE || lowAir || surfacing
                || LowRoof.jump(lowRoofOwn, standingPose, feetY, target.getY());
        ctx.executor().setForcedJump(ctx.client, needJump);
        state.setInput(MovementState.Input.JUMP, needJump);
        if (horiz > 1.0E-4D) {
            move.alignFacing(state, player, target, path, ctx.execution.pathIndex, dx, dz);
        }
        boolean holdForward = false;
        if (lowRoof) {
            boolean fits = !lowRoofOwn && lowRoofDest
                    && LowRoof.standingFits(world, target.getX(), target.getZ(), feetY);
            LowRoof.Forward forward = move.lowRoofLip.tick(lowRoofOwn, lowRoofDest, fits, true);
            if (forward == LowRoof.Forward.GIVE_UP) {
                move.lowRoofLip.reset();
                move.fail(ctx, state, "低顶盖水域无法进入 " + MoveGeometry.shortPos(target));
                return;
            }
            holdForward = forward != LowRoof.Forward.GO;
        }
        InputArbiter.setMovement(holdForward ? 0.0F : dirX, holdForward ? 0.0F : dirZ);
        ctx.host().setStatusText((lowAir ? "水下换气中" : "涉水中")
                + " · 节点 " + ctx.host().nodesExpanded() + " · 路径点 " + ctx.execution.pathIndex + "/" + path.size());
    }

    /** Soprano Movement.canDive：欠气/上行不尝试潜泳；头顶被挡且下方是水才可下潜。 */
    private static boolean canDive(MoveContext ctx, BlockPos prev, BlockPos target) {
        ClientPlayerEntity player = ctx.player;
        if (player.getAir() < SURFACE_AT_AIR || target.getY() > prev.getY()) {
            return false;
        }
        World world = ctx.world;
        BlockPos head = target.up();
        boolean headBlocked = !MoveGeometry.isWaterCell(world, head)
                && !PathBlockRules.canWalkThrough(world, head, allowOpenDoors(ctx.calculationContext()));
        return headBlocked
                && MoveGeometry.isWaterCell(world, target)
                && MoveGeometry.isWaterCell(world, target.down());
    }

    /** 是否该保持泳姿（移植 Baritone {@code Movement.shouldSwim}）。低顶盖水域强制站立/下沉钻入。 */
    private static boolean shouldSwim(MoveContext ctx, boolean lowRoof) {
        ClientPlayerEntity player = ctx.player;
        if (!allowSwimming(ctx.calculationContext())
                || !allowSwimSprint(ctx.calculationContext())
                || !SprintPlanner.canSprint(player)) {
            return false;
        }
        if (lowRoof) {
            return false;
        }
        if (!MoveGeometry.isPlayerInWater(ctx.world, player, player.getBlockPos())) {
            return false;
        }
        if (!player.isOnGround()) {
            return true;
        }
        int air = player.getAir();
        if (player.isSubmergedInWater()) {
            return air >= SURFACE_AT_AIR;
        }
        return player.isSwimming() || air >= player.getMaxAir();
    }

    /**
     * 水线控制：算出本 tick 该用的俯仰角（俯仰在水里就是垂直速度的平滑油门）。
     */
    private static float holdWaterlinePitch(World world, ClientPlayerEntity player, BlockPos target, boolean lowAir) {
        double feetY = player.getY();
        double surfaceY = feetY + player.getFluidHeight(FluidTags.WATER);
        double waterlineY = surfaceY - SWIM_WATERLINE_DEPTH;
        boolean targetSubmerged = PathBlockRules.isWater(world, target) && PathBlockRules.isWater(world, target.up());
        double targetY = targetSubmerged
                ? target.getY() + SWIM_SUBMERGED_LEVEL
                : Math.max(waterlineY, target.getY() + SWIM_DEST_CLEARANCE);
        if (lowAir) {
            targetY = Math.max(targetY, waterlineY + 0.03D);
        }
        double verticalError = targetY - feetY;
        double wanted = Math.abs(verticalError) <= SWIM_VERTICAL_DEADZONE
                ? -SWIM_WATERLINE_DAMPING * player.getVelocity().y
                : SWIM_WATERLINE_GAIN * verticalError - SWIM_WATERLINE_DAMPING * player.getVelocity().y;
        return swimPitchForVelocity(wanted);
    }

    /** 水中拐角提前转向（对齐 Baritone {@code Movement.preTurnIntoTheBend}）。 */
    private static Float preTurnIntoTheBendYaw(MoveContext ctx, ClientPlayerEntity player, BlockPos prevNode,
                                               BlockPos target, List<BlockPos> path) {
        World world = ctx.world;
        if (!MoveGeometry.isWaterCell(world, target)) {
            return null;
        }
        if (target.getX() == prevNode.getX() && target.getZ() == prevNode.getZ()) {
            return null;
        }
        int pathIndex = ctx.execution.pathIndex;
        if (path == null || pathIndex + 1 >= path.size()) {
            return null;
        }
        BlockPos next = path.get(pathIndex + 1);
        double ax = target.getX() - prevNode.getX();
        double az = target.getZ() - prevNode.getZ();
        double bx = next.getX() - target.getX();
        double bz = next.getZ() - target.getZ();
        if (bx == 0.0D && bz == 0.0D) {
            return null;
        }
        double la = Math.hypot(ax, az);
        double lb = Math.hypot(bx, bz);
        if (la < 1.0E-6D || lb < 1.0E-6D) {
            return null;
        }
        if (ax * bx + az * bz >= 0.99D * la * lb) {
            return null;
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

    private static float swimPitchForVelocity(double wanted) {
        double look = swimLookForVelocity(wanted, SWIM_PULL);
        if (look < SWIM_STEEP_LOOK) {
            look = Math.min(SWIM_STEEP_LOOK, swimLookForVelocity(wanted, SWIM_PULL_STEEP));
        }
        look = Math.max(-1.0D, Math.min(1.0D, look));
        return (float) -Math.toDegrees(Math.asin(look));
    }

    private static double swimLookForVelocity(double velocity, double pull) {
        double carry = WATER_DRAG_Y * (1.0D - pull);
        return (velocity * (1.0D - carry) - carry * SWIM_JUMP_BOOST) / (WATER_DRAG_Y * pull);
    }
}
