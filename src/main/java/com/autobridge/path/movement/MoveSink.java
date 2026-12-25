package com.autobridge.path.movement;

/**
 * Sink for generated candidate edges.
 */
@FunctionalInterface
public interface MoveSink {

    /** Called once per generated candidate edge. {@code res} is reused by caller; consume immediately. */
    void accept(Moves kind, MutableMoveResult res);
}
