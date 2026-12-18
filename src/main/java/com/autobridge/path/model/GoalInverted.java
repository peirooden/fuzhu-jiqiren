package com.autobridge.path.model;

import java.util.Objects;

/**
 * 反向目标：对任意一个 {@link Goal} 取“补集 + 反向启发式”，即“离原目标越远越好”。
 *
 * <p>行为（设计参考 Baritone 的 {@code GoalInverted}）：
 * <ul>
 *   <li>{@link #isInGoal(int, int, int)} 恒为 {@code false}：反向目标没有“到达”这一说；</li>
 *   <li>{@link #heuristic(int, int, int)} 返回 {@code -origin.heuristic(x, y, z)}，即原目标的启发式越小
 *       （离原目标越远）该值越大。若原目标返回非有限值则退化为 0。</li>
 * </ul>
 *
 * <p><b>与当前搜索器的配合注意：</b>{@link PathNode} 会把负启发式夹到 0，因此在本项目的 A* 里反向目标
 * 实际退化为“零启发式（近似 Dijkstra）”。配合 {@link GoalComposite} 等仍能得到正确但无方向性的路径；
 * 若需要“远离某点直到距离足够”，请优先使用本身就带终点判定的 {@link GoalRunAway}。
 *
 * <p>{@link #heuristic()}（无参附加代价）不重写，保持 {@link Goal} 默认的 0；当前项目不使用该值，
 * 而 Baritone 在同类中返回 {@code -infinity}，这里刻意不复刻以免破坏“非负/有限”的接口约定。
 */
public final class GoalInverted implements Goal {

    private final Goal origin;

    /**
     * @param origin 被反向的原始目标，不能为 {@code null}
     */
    public GoalInverted(Goal origin) {
        this.origin = Objects.requireNonNull(origin, "origin");
    }

    /**
     * 被反向的原始目标。
     */
    public Goal getOrigin() {
        return this.origin;
    }

    /**
     * 恒为 {@code false}：反向目标永远不算“已到达”。
     */
    @Override
    public boolean isInGoal(int x, int y, int z) {
        return false;
    }

    /**
     * 原目标启发式的相反数（离原目标越远越大）。原目标给出非有限值时返回 0。
     */
    @Override
    public double heuristic(int x, int y, int z) {
        double h = this.origin.heuristic(x, y, z);
        if (!Double.isFinite(h)) {
            return 0.0;
        }
        return -h;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalInverted other)) {
            return false;
        }
        return Objects.equals(this.origin, other.origin);
    }

    @Override
    public int hashCode() {
        return this.origin.hashCode() * 495796690;
    }

    @Override
    public String toString() {
        return "GoalInverted{" + this.origin + "}";
    }
}
