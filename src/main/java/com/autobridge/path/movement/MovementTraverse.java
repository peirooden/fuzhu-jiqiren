package com.autobridge.path.movement;

import com.autobridge.core.InputArbiter;
import com.autobridge.core.LedgeClamp;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ButtonBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.LeverBlock;
import net.minecraft.block.RepeaterBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.BlockItem;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

/**
 * 同层直走/搭桥（水平 1 格，含跨水面与落点放置支撑）。
 *
 * <p>搭桥放置（走向边缘 → 瞄准锚点 → 原版使用键）逻辑在本类，普通地面走/跳由
 * {@link Movement#updateStandardMovement(MoveContext, MovementState)} 提供。
 * 可选的神桥（GodBridge）执行也由本类的放置分支驱动，默认关闭（{@link GodBridge#enabled}）。
 */
public final class MovementTraverse extends Movement {

    /** 放置支撑时可贴靠的方向（对齐 Baritone 的除 UP 外全方向）。 */
    private static final Direction[] GOD_ANCHOR_DIRECTIONS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN};

    /** 本边独立的神桥状态（换边/重置时由 {@link #onReset()} 清零）。 */
    private final GodBridge.Session godSession = new GodBridge.Session();

    public MovementTraverse(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    protected void onReset() {
        this.godSession.reset();
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }

    /**
     * 桥接放置（对齐 Baritone {@code MovementTraverse.updateState()} 的放置分支）：
     *
     * <ol>
     *   <li>要放的格子是路径节点正下方 {@code support}；</li>
     *   <li>枚举 {@code support} 四周（北/南/东/西/下）可贴靠的锚点，找第一个当前视线上真正可见、
     *       且原版校验能放进 {@code support} 的面；</li>
     *   <li>还没看到可放置面时继续走向目标格中心；距离目标格中心 &lt; 0.6 或已经看到可放置面时按住潜行；</li>
     *   <li>看到可放置面后停下前进、精确瞄准并在潜行状态下按使用键，潜行一直保持到目标格有支撑。</li>
     * </ol>
     *
     * @return {@code true} = 本 tick 已占用
     */
    static boolean tickBridgePlacement(Movement move, MoveContext ctx, MovementState state,
                                       BlockPos node, BlockPos support, BlockPos prevNode, double reach) {
        World world = ctx.world;
        ClientPlayerEntity player = ctx.player;
        if (world == null) {
            return true;
        }
        LedgeClamp.setActive(false);
        InputArbiter.setSprinting(false);
        // 搭桥过程从不起跳：清掉上一段（立柱/跑酷/上台阶）可能残留的强制跳跃标记
        ctx.executor().setForcedJump(ctx.client, false);

        // 与立柱的分工：同列竖直 +1 才是立柱；这里处理水平相邻（含平桥与“垫一格再上跳”）。
        // 由于放置期间 execute 会跳过偏离检查，被击退/踩空掉到起点层以下要立刻重算。
        BlockPos levelRef = prevNode != null ? prevNode : node;
        if (MoveGeometry.pathPos(world, player, ctx.calculationContext()).getY() < levelRef.getY()) {
            move.fail(ctx, state, "搭桥坠落");
            return true;
        }

        double dx = (node.getX() + 0.5D) - player.getX();
        double dz = (node.getZ() + 0.5D) - player.getZ();
        double horiz = Math.hypot(dx, dz);
        // Baritone MovementTraverse 的 dist1：到目标格中心的切比雪夫距离
        double distToDest = Math.max(Math.abs(dx), Math.abs(dz));

        boolean godForceSneak = false;
        if (move instanceof MovementTraverse traverse) {
            if (godBridgeTick(traverse, ctx, state, node, support, prevNode, player, world)) {
                return true;
            }
            godForceSneak = traverse.godSession.consumeForceSneak();
        }

        Placement placement = findBridgePlacement(move, ctx, support, prevNode, reach);

        // Baritone：看到可放置面（READY_TO_PLACE）或离目标格中心不足 0.6 格时潜行。
        // 0.6 = 到边缘还有 0.1 格，留出足够时间让原版边缘钳制在本 tick 生效。
        boolean sneak = godForceSneak || placement != null || distToDest < 0.6D;
        ctx.executor().setPathSneak(ctx.client, sneak);
        state.setInput(MovementState.Input.SNEAK, sneak);

        if (placement != null) {
            // 放置前兜底确认手持物品仍是该格允许的物品（蓝图目标物品或 throwaway），避免背包变化后空点。
            if (!move.ensureBlockInHand(ctx, support)) {
                move.failTask(ctx, state, "搭桥缺少可放置方块 " + MoveGeometry.shortPos(support));
                return true;
            }
            // 已找到可见放置面：停下前进，精确瞄准；对准后由原版 doItemUse 放置（潜行保持开启）
            InputArbiter.setMovement(0.0F, 0.0F);
            move.aimPrecise(state, placement.aimed().yaw(), placement.aimed().pitch());
            if (move.requestPlaceWithKeys(ctx, placement.aim(), placement.aimed())) {
                ctx.host().setStatusText("搭桥中 " + MoveGeometry.shortPos(support));
            } else {
                ctx.host().setStatusText("瞄准桥面 " + MoveGeometry.shortPos(support) + " ...");
            }
            return true;
        }

        // 还没有可见放置面：继续走向目标格中心（接近边缘时已在潜行，受原版边缘钳制保护）
        if (horiz > 1.0E-4D) {
            InputArbiter.setMovement((float) (dx / horiz), (float) (dz / horiz));
            float yaw = yawForDirection(dx, dz);
            SmoothAim.setTarget(yaw, 20.0F);
            state.setTarget(yaw, 20.0F, false);
        } else {
            InputArbiter.setMovement(0.0F, 0.0F);
        }
        ctx.host().setStatusText("走向边缘搭桥 " + MoveGeometry.shortPos(support) + " ...");
        return true;
    }

    // ---------------------------------------------------------------- 神桥（GodBridge）

    /**
     * 神桥执行（移植自 Soprano {@code MovementTraverse.godBridge}）：
     * 背对目标、瞄向脚下支撑块朝行进方向的侧面，越过边缘时点击放置；
     * 没把握就退回普通潜行搭桥。返回 {@code true} 表示本 tick 已接管输入。
     */
    private static boolean godBridgeTick(MovementTraverse move, MoveContext ctx, MovementState state,
                                         BlockPos dest, BlockPos support, BlockPos src, ClientPlayerEntity player,
                                         World world) {
        GodBridge.Session session = move.godSession;
        if (!GodBridge.enabled) {
            session.state = GodBridge.Session.State.DONE;
            return false;
        }
        if (session.state == GodBridge.Session.State.UNDECIDED) {
            session.state = godEligible(ctx, player, world, dest, src)
                    ? GodBridge.Session.State.RIDING : GodBridge.Session.State.DONE;
        }
        if (session.state != GodBridge.Session.State.RIDING) {
            return false;
        }
        if (session.clicked) {
            abandonGodBridge(session, state);
            return false;
        }
        if (src == null) {
            abandonGodBridge(session, state);
            return false;
        }
        int dirX = Integer.signum(dest.getX() - src.getX());
        int dirZ = Integer.signum(dest.getZ() - src.getZ());
        if ((dirX == 0 && dirZ == 0) || Math.abs(dirX) + Math.abs(dirZ) != 1
                || dest.getY() != src.getY()) {
            abandonGodBridge(session, state);
            return false;
        }
        double lateral = GodBridge.lateral(player.getX(), player.getZ(),
                src.getX(), src.getZ(), dirX, dirZ);
        if (!player.isOnGround() || player.isTouchingWater() || player.isClimbing()
                || player.hasVehicle() || Math.abs(lateral) > GodBridge.BAIL_LATERAL
                || hasEntityInCell(world, player, support)
                || PathBlockRules.isLiquid(world.getBlockState(ctx.playerPos))
                || !move.ensureBlockInHand(ctx, support)) {
            abandonGodBridge(session, state);
            return false;
        }
        // 疾跑会在本 tick 稍后由执行器重新接管，先主动关掉，速度模型只按步行加速度计算
        player.setSprinting(false);
        InputArbiter.setSprinting(false);
        state.setInput(MovementState.Input.SPRINT, false);
        double accel = GodBridge.accel(player.getAttributeValue(EntityAttributes.GENERIC_MOVEMENT_SPEED));
        double e = GodBridge.pastEdge(player.getX(), player.getZ(),
                src.getX(), src.getZ(), dirX, dirZ);
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(ctx.client);
        HitResult hit = ctx.client.crosshairTarget;
        Direction face = Direction.getFacing(dirX, 0.0D, dirZ);
        boolean onFace = hit instanceof BlockHitResult blockHit
                && blockHit.getBlockPos().equals(src.down())
                && blockHit.getSide() == face;
        boolean ready = !player.getItemCooldownManager().isCoolingDown(player.getMainHandStack().getItem())
                && player.getMainHandStack().getItem() instanceof BlockItem;
        GodBridge.Plan plan = GodBridge.decide(e,
                GodBridge.along(player.getVelocity().x, player.getVelocity().z, dirX, dirZ),
                accel, onFace, ready);
        if (plan.abandon()) {
            abandonGodBridge(session, state);
            return false;
        }
        float yaw = GodBridge.facingYaw(dirX, dirZ);
        float pitch = (float) plan.pitch();
        SmoothAim.setPreciseTarget(yaw, pitch);
        state.setTarget(yaw, pitch, true);
        ctx.executor().setPathSneak(ctx.client, plan.sneak());
        state.setInput(MovementState.Input.SNEAK, plan.sneak());
        // 面朝来路、沿行进方向后退：世界空间输入直接写行进方向向量
        InputArbiter.setMovement(dirX, dirZ);
        if (plan.click()) {
            VanillaInteraction.wantEntityAimCrosshair();
            VanillaInteraction.refreshCrosshair(ctx.client);
            VanillaInteraction.wantUse();
            session.clicked = true;
        }
        ctx.host().setStatusText((plan.click() ? "神桥放置 " : "神桥移动 ") + MoveGeometry.shortPos(support));
        return true;
    }

    private static void abandonGodBridge(GodBridge.Session session, MovementState state) {
        session.state = GodBridge.Session.State.DONE;
        session.forceSneak = true;
        state.setInput(MovementState.Input.SNEAK, true);
        // 让普通搭桥的 SmoothAim.setTarget 不被神桥的精确瞄准优先窗挡住
        SmoothAim.releasePrecise();
    }

    private static boolean godEligible(MoveContext ctx, ClientPlayerEntity player, World world,
                                       BlockPos dest, BlockPos src) {
        if (!GodBridge.enabled || src == null) {
            return false;
        }
        int dx = dest.getX() - src.getX();
        int dz = dest.getZ() - src.getZ();
        if (dest.getY() != src.getY() || Math.abs(dx) + Math.abs(dz) != 1) {
            return false;
        }
        BlockPos srcFloor = src.down();
        BlockState srcDown = world.getBlockState(srcFloor);
        boolean allowMagma = allowWalkOnMagmaBlocks(ctx.calculationContext());
        if (!godFooting(srcDown, allowMagma)
                || !PathBlockRules.canPlaceAgainst(world, srcFloor)
                || !noSidePlace(world, src, dest)) {
            return false;
        }
        return player.isOnGround() && !player.hasVehicle() && !player.isClimbing()
                && !player.isTouchingWater()
                && !PathBlockRules.isLiquid(world.getBlockState(ctx.playerPos))
                && player.getWidth() <= 0.6F
                && Math.abs(player.getEyeHeight(EntityPose.STANDING) - GodBridge.EYE) <= 0.01D
                && Math.abs(GodBridge.lateral(player.getX(), player.getZ(),
                        src.getX(), src.getZ(), dx, dz)) <= GodBridge.ENTRY_LATERAL
                && Math.abs(GodBridge.lateralSpeed(player.getVelocity().x, player.getVelocity().z,
                        dx, dz)) <= GodBridge.ENTRY_LATERAL_SPEED;
    }

    /** 神桥脚下方块要求：0.6 摩擦、速度系数 1.0，且不会误触发交互界面。 */
    static boolean godFooting(BlockState srcDown, boolean allowMagma) {
        if (srcDown == null) {
            return false;
        }
        Block block = srcDown.getBlock();
        return block.getSlipperiness() == 0.6F
                && block.getVelocityMultiplier() == 1.0F
                && !(allowMagma && block == Blocks.MAGMA_BLOCK)
                && !opensWhenClicked(srcDown);
    }

    /** 点击会打开界面/切换状态的方块：神桥不潜行点击，必须把它当作不可用支撑。 */
    private static boolean opensWhenClicked(BlockState state) {
        Block block = state.getBlock();
        return state.hasBlockEntity()
                || block == Blocks.CRAFTING_TABLE || block == Blocks.CARTOGRAPHY_TABLE
                || block == Blocks.SMITHING_TABLE || block == Blocks.LOOM
                || block == Blocks.NOTE_BLOCK || block == Blocks.RESPAWN_ANCHOR
                || block instanceof DoorBlock || block instanceof FenceGateBlock
                || (block instanceof TrapdoorBlock && block != Blocks.IRON_TRAPDOOR)
                || block instanceof ButtonBlock || block instanceof LeverBlock
                || block instanceof RepeaterBlock;
    }

    /** 除了脚下支撑块之外没有别的可贴靠面（否则普通潜行搭桥就能解决，不需要神桥）。 */
    private static boolean noSidePlace(World world, BlockPos src, BlockPos dest) {
        BlockPos below = dest.down();
        for (Direction direction : GOD_ANCHOR_DIRECTIONS) {
            BlockPos against = below.offset(direction);
            if (against.getX() == src.getX() && against.getZ() == src.getZ()) {
                continue;
            }
            if (PathBlockRules.canPlaceAgainst(world, against)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasEntityInCell(World world, ClientPlayerEntity player, BlockPos cell) {
        return !world.getOtherEntities(player, new Box(cell), entity -> !entity.isSpectator()).isEmpty();
    }

    private static Placement findBridgePlacement(Movement move, MoveContext ctx, BlockPos support,
                                                 BlockPos prevNode, double reach) {
        return move.findPlacementForCell(ctx, support,
                bridgeAnchorOrder(ctx.player, support, prevNode), reach);
    }
}
