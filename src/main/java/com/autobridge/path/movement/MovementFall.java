package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.core.InputArbiter;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 下落 >= 2 格（含落点偏置与 {@link FallOverride} 链式落点前移）。
 */
public final class MovementFall extends Movement {

    public MovementFall(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }

    /**
     * 下落执行（移植 Baritone {@code MovementFall}）：
     * 空中只朝落点列中心走（忽略 Y），落点中心向出发格偏 0.125 格以防冲过落点；
     * 落水时不偏置也不潜行，直接冲进水面（进入水里后由 {@link MovementSwim} 接手）。
     *
     * <p>另外接上 {@link FallOverride} 的保守子集：当后面紧跟同向的平层直走（fall → traverse 链）时，
     * 把瞄准点前移到更远的落点，减少落地时的停顿（不改变 pathIndex 推进，跳步留给执行器/advanceAlongPath）。
     */
    static void tickFall(Movement move, MoveContext ctx, MovementState state, BlockPos prevNode,
                         BlockPos target, List<BlockPos> path) {
        ClientPlayerEntity player = ctx.player;
        World world = ctx.world;
        if (ctx.executor().checkSegmentTimeout(ctx, state, prevNode, target, false)) {
            return;
        }
        if (ctx.executor().checkStuck(ctx, state, false)) {
            return;
        }
        ctx.execution.phase = ExecutionState.Phase.FALLING;
        state.setStatus(MovementStatus.RUNNING);
        boolean intoWater = MoveGeometry.isSwimTarget(world, target);
        int maxFallHeight = ctx.calculationContext() != null
                ? ctx.calculationContext().maxFallHeight() : FallOverride.MAX_FALL_DROP;
        FallOverride.Suggestion chain = FallOverride.analyze(world, path, ctx.execution.pathIndex,
                prevNode, target, player, maxFallHeight, ctx.calculationContext());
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
            move.alignFacing(state, player, target, path, ctx.execution.pathIndex, ax, az);
        }
        float speed = 1.0F;
        if (ah < 0.1D) {
            speed = (float) Math.max(0.15D, ah / 0.1D);
        }
        ctx.executor().setPathSneak(ctx.client, false);
        ctx.executor().setForcedJump(ctx.client, false);
        InputArbiter.setSprinting(false);
        state.setInput(MovementState.Input.SNEAK, false);
        state.setInput(MovementState.Input.JUMP, false);
        state.setInput(MovementState.Input.SPRINT, false);
        state.setInput(MovementState.Input.MOVE, true);
        InputArbiter.setMovement(dirX * speed, dirZ * speed);
        ctx.host().setStatusText((intoWater ? "落水 " : "下落 ") + MoveGeometry.shortPos(target));
    }
}
