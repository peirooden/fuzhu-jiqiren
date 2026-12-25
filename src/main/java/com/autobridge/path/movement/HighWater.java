package com.autobridge.path.movement;

/**
 * 单条路径上的“历史最高进度”卡死检测（移植 Soprano {@code pathing.path.HighWater}）。
 *
 * <p>为什么需要它：普通的“当前移动超时”会在 pathPosition 每次变化时清零。如果执行器在相邻两步之间
 * 来回回退/重试（击退、贴回合法位置、落地抖动），两步会互相刷新对方的计时，超时永远不触发。
 * 这里只在“到达了从未到达过的更远下标”时重开计时，并在已到达的最高点之后累计停留时间：
 * <ul>
 *   <li>停留在历史最高点（{@code pathPosition == high}）的每一 tick 记 <b>2 个半 tick</b>；</li>
 *   <li>退回到历史最高点之前（{@code pathPosition < high}）的每一 tick 只记 <b>1 个半 tick</b>；</li>
 *   <li>预算为 {@code 2 * (cost + timeout)} 个半 tick，即“这一步原本预计耗时 + 超时余量”的整 tick 配额。</li>
 * </ul>
 * 后退只算半价，是为了容忍击退/冲过头一秒后又继续前进；真正在两步之间来回震荡时，每一圈总会在最高点
 * 花掉一部分配额，最终仍会在约两倍预算内触发。
 *
 * <p>本类不依赖 Minecraft 世界/玩家，完全按调用方喂入的 {@code pathPosition}、原始估算代价
 * {@code cost} 与超时 tick 计数工作，方便 PathExecutor 后续按 tick 接入并做离线测试。
 *
 * <p>与 Soprano 原实现一致；仅对非有限的原始代价做 0 兜底，避免 NaN 让预算比较永远为 false
 * 而悄悄关闭卡死检测。
 */
public final class HighWater {

    /** 已经到达过的最大 pathPosition（尚未走过任何一步时为 -1）。 */
    private int high = -1;

    /** 自上次刷新最高点（或 forget）以来经过的 tick 数。 */
    private int ticks;

    /** 按半 tick 累计的预算消耗量，见 {@link #tick(int, double, int)}。 */
    private int halves;

    /** 最高点那一步的原始估算代价（tick）。 */
    private double cost;

    /**
     * 每个执行 tick 调用一次（Soprano 在 {@code ticksOnCurrent} 处每 tick 调用一次）。
     *
     * @param pathPosition 当前路径下标（越大越接近终点）
     * @param costHere     当前这一步的<b>原始</b>估算代价（搜索时缓存的值，不要每 tick 重算覆盖）
     * @param timeout      单步超时余量（tick），与 {@code costHere} 一起构成预算
     * @return {@code true} 表示在最高点/其后停留已超过 {@code cost + timeout} 的预算，应取消当前路径并重算
     */
    public boolean tick(int pathPosition, double costHere, int timeout) {
        if (pathPosition > this.high) {
            this.high = pathPosition;
            this.cost = Double.isFinite(costHere) && costHere > 0.0D ? costHere : 0.0D;
            this.ticks = 0;
            this.halves = 0;
        }
        this.ticks++;
        this.halves += pathPosition == this.high ? 2 : 1;
        int budget = Math.max(0, timeout);
        return this.halves > 2 * (this.cost + budget);
    }

    /** 当前到达过的最大 pathPosition（-1 表示尚未开始）。 */
    public int high() {
        return this.high;
    }

    /**
     * 路径被裁剪掉头部 {@code by} 步时调用：最高点下标同步往前移。
     * 例如剪掉前 3 个节点，原下标 5 的新下标为 2；不足则回到 -1。
     */
    public void shift(int by) {
        if (this.high >= 0) {
            this.high = Math.max(-1, this.high - by);
        }
    }

    /**
     * 发生了不属于“进度/卡住”的位移（例如被船/传送/外部接管带走）时调用：
     * 丢弃最高点，从头开始计数。
     */
    public void forget() {
        this.high = -1;
        this.ticks = 0;
        this.halves = 0;
    }

    @Override
    public String toString() {
        return "HighWater{high=" + this.high + ", ticks=" + this.ticks
                + ", halves=" + this.halves + ", cost=" + this.cost + "}";
    }
}
