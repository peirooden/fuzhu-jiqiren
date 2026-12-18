package com.autobridge.path.process;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
/**
 * 每 tick 由接入方（后续 {@code PathController}）喂给 {@link ProcessManager#tick(PathTickContext)}
 * 的只读上下文快照，用来替代 Baritone 里直接读 {@code IPathingBehavior}/{@code IPathExecutor} 的做法，
 * 从而让 process 层完全不依赖 {@code PathController}、{@code PathSearch} 的具体实现。
 *
 * <p>字段含义：
 * <ul>
 *   <li>{@link #isCalcFailed()}：上一 tick 有没有寻路计算失败（{@code calcFailed}）。注意
 *       {@link ProcessManager} 只把它传给“上一 tick 正在控制寻路的那个 process”（对齐 Baritone），
 *       其他 process 收到 {@code false}；</li>
 *   <li>{@link #isSafeToCancel()}：现在取消/暂停执行器是否安全（执行器没有正在进行的挖掘/放置/开门等
 *       不可中断动作）。等价于 Baritone 的 {@code isSafeToCancel}；</li>
 *   <li>{@link #getCurrentPathGoal()}：当前正在执行/计算中的路径，其规划时使用的目标（可能为 {@code null}）；</li>
 *   <li>{@link #getCurrentPathDest()}：当前路径的终点坐标（可能为 {@code null}）；</li>
 *   <li>{@link #getPlayerPos()}：玩家脚下方块坐标（可能为 {@code null}，表示接入方没有提供）。</li>
 * </ul>
 *
 * <p>不可变；{@link #withCalcFailed(boolean)} 用于 {@link ProcessManager} 为每个 process 生成
 * “把 calcFailed 归零”的副本。
 */
public final class PathTickContext {

    private final boolean calcFailed;
    private final boolean isSafeToCancel;
    private final Goal currentPathGoal;
    private final BlockPos currentPathDest;
    private final BlockPos playerPos;

    /**
     * 最小上下文：只有两个布尔量，其余字段为 {@code null}。
     *
     * @param calcFailed    上一 tick 是否寻路计算失败
     * @param isSafeToCancel 现在取消/暂停是否安全
     */
    public PathTickContext(boolean calcFailed, boolean isSafeToCancel) {
        this(calcFailed, isSafeToCancel, null, null, null);
    }

    /**
     * 完整上下文。
     *
     * @param calcFailed           上一 tick 是否寻路计算失败
     * @param isSafeToCancel       现在取消/暂停是否安全
     * @param currentPathGoal      当前路径的规划目标，可空
     * @param currentPathDest      当前路径终点，可空
     * @param playerPos            玩家脚下方块坐标，可空
     */
    public PathTickContext(boolean calcFailed, boolean isSafeToCancel,
                           Goal currentPathGoal, BlockPos currentPathDest, BlockPos playerPos) {
        this.calcFailed = calcFailed;
        this.isSafeToCancel = isSafeToCancel;
        this.currentPathGoal = currentPathGoal;
        this.currentPathDest = currentPathDest;
        this.playerPos = playerPos;
    }

    /** 上一 tick 是否寻路计算失败。 */
    public boolean isCalcFailed() {
        return this.calcFailed;
    }

    /** 现在取消/暂停执行器是否安全。 */
    public boolean isSafeToCancel() {
        return this.isSafeToCancel;
    }

    /** 当前路径的规划目标，可能为 {@code null}。 */
    public Goal getCurrentPathGoal() {
        return this.currentPathGoal;
    }

    /** 当前路径终点，可能为 {@code null}。 */
    public BlockPos getCurrentPathDest() {
        return this.currentPathDest;
    }

    /** 玩家脚下方块坐标，可能为 {@code null}。 */
    public BlockPos getPlayerPos() {
        return this.playerPos;
    }

    /**
     * 玩家是否已在给定目标内（{@code playerPos} 或 {@code goal} 为空时返回 {@code false}）。
     */
    public boolean isPlayerInGoal(Goal goal) {
        return goal != null && this.playerPos != null && goal.isInGoal(this.playerPos);
    }

    /**
     * 复制一份，仅替换 {@code calcFailed}。
     */
    public PathTickContext withCalcFailed(boolean newCalcFailed) {
        if (newCalcFailed == this.calcFailed) {
            return this;
        }
        return new PathTickContext(newCalcFailed, this.isSafeToCancel,
                this.currentPathGoal, this.currentPathDest, this.playerPos);
    }

    @Override
    public String toString() {
        return "PathTickContext{calcFailed=" + this.calcFailed
                + ", isSafeToCancel=" + this.isSafeToCancel
                + ", currentPathGoal=" + this.currentPathGoal
                + ", currentPathDest=" + this.currentPathDest
                + ", playerPos=" + this.playerPos + "}";
    }
}
