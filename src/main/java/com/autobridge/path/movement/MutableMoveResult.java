package com.autobridge.path.movement;

import com.autobridge.path.model.ActionCosts;

/**
 * Reusable result holder for one generated candidate edge.
 *
 * <p>Single instance per search; {@link #reset()} before each {@link Moves#apply} call.
 * {@code cost >= ActionCosts.COST_INF} means invalid.
 */
public final class MutableMoveResult {

    public int x;
    public int y;
    public int z;
    public double cost = ActionCosts.COST_INF;

    public void reset() {
        this.x = 0;
        this.y = 0;
        this.z = 0;
        this.cost = ActionCosts.COST_INF;
    }
}
