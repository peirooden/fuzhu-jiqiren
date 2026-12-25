package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;

/** 同层对角与对角升降 ±1（对角步态/侧向对准/清障与支撑放置）。 */
public final class MovementDiagonal extends Movement {

    public MovementDiagonal(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }
}
