package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;

/** 上台阶 +1（含跳跃净空、开/挖清障与支撑放置）。 */
public final class MovementAscend extends Movement {

    public MovementAscend(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }
}
