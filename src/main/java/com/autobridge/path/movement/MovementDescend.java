package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;

/** 下台阶 -1（含低洞入口清障与支撑放置）。 */
public final class MovementDescend extends Movement {

    public MovementDescend(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }
}
