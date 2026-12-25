package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;

/** 同列向下 -1（向下挖/低洞入口清障与支撑放置）。 */
public final class MovementDownward extends Movement {

    public MovementDownward(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }
}
