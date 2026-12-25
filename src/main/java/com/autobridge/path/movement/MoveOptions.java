package com.autobridge.path.movement;

import com.autobridge.path.cost.MovementWeights;

/**
 * Immutable snapshot of the movement-related search options.
 *
 * <p>Constructed once per search from {@code PurePathSearch.Options} + context values so
 * pricing helpers behave identically even when the legacy constructors pass a {@code null}
 * context.
 */
public record MoveOptions(
        boolean allowDiagonal,
        boolean allowDiagonalVertical,
        boolean allowPlace,
        boolean allowBreak,
        boolean allowDownward,
        boolean allowParkour,
        boolean allowParkourAscend,
        boolean allowParkourPlace,
        boolean allowExtremeParkour,
        boolean allowClimb,
        boolean allowSwimming,
        boolean canSprint,
        int maxFallHeight,
        double jumpPenalty,
        double waterTransitionPenalty,
        MovementWeights weights,
        boolean allowWalkOnMagmaBlocks) {
}
