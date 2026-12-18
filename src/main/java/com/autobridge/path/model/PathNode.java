package com.autobridge.path.model;

/**
 * A* 搜索节点：一个可站立的方块坐标 + 到目标的启发式估计 + 已知的实际代价。
 *
 * <p>节点由 {@link com.autobridge.path.search.PathSearch} 创建并保存在其哈希表中；{@link com.autobridge.path.search.BinaryHeapOpenSet} 通过
 * {@link #heapPosition} 维护节点在开放堆中的下标（-1 表示不在堆里，即未入堆或已出堆）。
 */
public final class PathNode {

    public final int x;
    public final int y;
    public final int z;

    /** 到目标的启发式估计代价（非负有限值）。 */
    public final double estimatedCostToGoal;

    /** 从起点到本节点的已知最小代价；未确定前为 {@link ActionCosts#COST_INF}。 */
    public double cost;

    /** 优先队列排序键：{@code cost + estimatedCostToGoal}。 */
    public double combinedCost;

    /** 回溯指针。 */
    public PathNode previous;

    /** 在二叉堆中的下标；-1 表示不在堆里。仅供二叉堆实现维护。 */
    private int heapPosition = -1;

    public PathNode(int x, int y, int z, Goal goal) {
        this.x = x;
        this.y = y;
        this.z = z;
        double h = goal == null ? 0.0 : goal.heuristic(x, y, z);
        if (!Double.isFinite(h) || h < 0.0) {
            h = 0.0;
        }
        this.estimatedCostToGoal = h;
        this.cost = ActionCosts.COST_INF;
        this.combinedCost = this.cost + this.estimatedCostToGoal;
    }

    /**
     * 是否仍在开放堆中（待展开）。
     */
    public boolean isOpen() {
        return this.heapPosition != -1;
    }

    /** 二叉堆内部下标；只有堆实现应调用。 */
    public int heapPosition() {
        return this.heapPosition;
    }

    /** 交由二叉堆维护本节点在堆中的下标。 */
    public void setHeapPosition(int position) {
        this.heapPosition = position;
    }

    @Override
    public String toString() {
        return "PathNode{x=" + this.x + ", y=" + this.y + ", z=" + this.z
                + ", cost=" + this.cost
                + ", h=" + this.estimatedCostToGoal
                + ", f=" + this.combinedCost
                + ", open=" + isOpen() + "}";
    }
}
