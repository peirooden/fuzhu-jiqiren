package com.autobridge.path.movement;

import com.autobridge.core.InputArbiter;

import net.minecraft.util.math.BlockPos;

/** 沿梯子/藤蔓/脚手架向上或向下（攀爬边）。 */
public final class MovementClimb extends Movement {

    public MovementClimb(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        if (atDestination(ctx)) {
            return success(state);
        }
        if (ctx.executor().checkSegmentTimeout(ctx, state, ctx.prevNode, ctx.target, false)) {
            return state;
        }
        if (ctx.executor().checkStuck(ctx, state, false)) {
            return state;
        }
        ctx.execution.phase = ExecutionState.Phase.CLIMBING;
        state.setStatus(MovementStatus.RUNNING);
        InputArbiter.setSprinting(false);
        boolean up = ctx.target.getY() > MoveGeometry.pathPos(ctx.world, ctx.player,
                ctx.calculationContext()).getY();
        double dx = (ctx.target.getX() + 0.5D) - ctx.player.getX();
        double dz = (ctx.target.getZ() + 0.5D) - ctx.player.getZ();
        double dist = Math.hypot(dx, dz);
        ctx.executor().setPathSneak(ctx.client, false);
        state.setInput(MovementState.Input.SNEAK, false);
        if (dist > 0.08D) {
            double speed = Math.min(1.0D, dist / 0.15D);
            InputArbiter.setMovement((float) (dx / dist * speed), (float) (dz / dist * speed));
        } else {
            InputArbiter.clearMovement();
        }
        InputArbiter.setSprinting(false);
        ctx.executor().setForcedJump(ctx.client, up);
        state.setInput(MovementState.Input.JUMP, up);
        ctx.host().setStatusText((up ? "向上攀爬 " : "向下攀爬 ") + MoveGeometry.shortPos(ctx.target));
        return state;
    }
}
