package com.autobridge.path.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 复合目标：任意一个子目标成立即算到达；启发式取所有子目标启发式的最小值。
 * 空目标（或全为 null）时 {@link #isInGoal(int, int, int)} 恒为 false、{@link #heuristic(int, int, int)} 为 0，
 * 不会产生 NaN。
 */
public final class GoalComposite implements Goal {

    private final Goal[] goals;

    public GoalComposite(Goal... goals) {
        if (goals == null) {
            this.goals = new Goal[0];
            return;
        }
        List<Goal> filtered = new ArrayList<>(goals.length);
        for (Goal goal : goals) {
            if (goal != null) {
                filtered.add(goal);
            }
        }
        this.goals = filtered.toArray(new Goal[0]);
    }

    /**
     * 返回子目标数组的副本（防止外部修改内部状态）。
     */
    public Goal[] getGoals() {
        return this.goals.clone();
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        for (Goal goal : this.goals) {
            if (goal.isInGoal(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        double best = Double.POSITIVE_INFINITY;
        for (Goal goal : this.goals) {
            double h = goal.heuristic(x, y, z);
            if (Double.isFinite(h) && h < best) {
                best = h;
            }
        }
        if (best == Double.POSITIVE_INFINITY || best < 0.0) {
            return 0.0;
        }
        return best;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalComposite other)) {
            return false;
        }
        return Arrays.equals(this.goals, other.goals);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(this.goals);
    }

    @Override
    public String toString() {
        return "GoalComposite{goals=" + Arrays.toString(this.goals) + "}";
    }
}
