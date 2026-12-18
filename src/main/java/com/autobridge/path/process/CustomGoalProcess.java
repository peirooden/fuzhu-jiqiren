package com.autobridge.path.process;

import java.util.function.Supplier;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
/**
 * “任意目标”进程：接受任意 {@link Goal} 实现（{@link com.autobridge.path.GoalBlock}、
 * {@link com.autobridge.path.GoalNear}、{@link com.autobridge.path.GoalXZ}、{@link com.autobridge.path.GoalComposite}、
 * {@link com.autobridge.path.GoalGetToBlock} ……），状态机与 Baritone 的 {@code CustomGoalProcess} 对齐。
 *
 * <p>状态：
 * <ul>
 *   <li>{@link State#NONE}：空闲，不活跃；</li>
 *   <li>{@link State#GOAL_SET}：只设了目标（{@link #setGoal(Goal)}），没有请求寻路。此状态下每 tick 返回
 *       {@link PathingCommandType#CANCEL_AND_SET_GOAL}（把目标交给执行器、但不重新规划），
 *       直到调用 {@link #path()}；</li>
 *   <li>{@link State#PATH_REQUESTED}：调用过 {@link #path()}，下一 tick 返回一次
 *       {@link PathingCommandType#FORCE_REVALIDATE_GOAL_AND_PATH} 后进入 EXECUTING；</li>
 *   <li>{@link State#EXECUTING}：每 tick 返回 {@link PathingCommandType#SET_GOAL_AND_PATH}；
 *       寻路计算失败或（提供了玩家坐标 supplier 且）玩家已进入目标内 → 复位并返回
 *       {@link PathingCommandType#CANCEL}。</li>
 * </ul>
 *
 * <p>接入：
 * <pre>{@code
 * CustomGoalProcess custom = new CustomGoalProcess(() -> player.isOnGround() ? player.getBlockPos() : null);
 * custom.setGoalAndPath(new GoalXZ(x, z));   // 或 setGoal(...) 后再 path()
 * }</pre>
 */
public final class CustomGoalProcess implements PathProcess {

    /**
     * 进程状态机。
     */
    public enum State {
        /** 空闲。 */
        NONE,
        /** 已设置目标但未请求寻路。 */
        GOAL_SET,
        /** 已请求寻路，等待下一 tick 发起强制重算。 */
        PATH_REQUESTED,
        /** 正在按目标寻路/执行。 */
        EXECUTING
    }

    private final Supplier<BlockPos> playerPosSupplier;

    private Goal goal;

    /** 最近一次设置的目标（{@link #onLostControl()} 不清空，便于界面回显/重试）。 */
    private Goal mostRecentGoal;

    private State state = State.NONE;

    /**
     * 不带到达判定的构造。
     */
    public CustomGoalProcess() {
        this(null);
    }

    /**
     * @param playerPosSupplier 玩家脚下方块坐标提供者（可空；返回 {@code null} 表示本 tick 不判断到达）
     */
    public CustomGoalProcess(Supplier<BlockPos> playerPosSupplier) {
        this.playerPosSupplier = playerPosSupplier;
    }

    // ---------------------------------------------------------------- 外部入口

    /**
     * 设置目标但不请求寻路（状态进入 {@link State#GOAL_SET}）。{@code goal == null} 等价于取消任务。
     */
    public void setGoal(Goal goal) {
        this.goal = goal;
        this.mostRecentGoal = goal;
        if (goal == null) {
            this.state = State.NONE;
            return;
        }
        if (this.state == State.NONE) {
            this.state = State.GOAL_SET;
        } else if (this.state == State.EXECUTING) {
            this.state = State.PATH_REQUESTED;
        }
    }

    /**
     * 请求按当前目标开始（重新）寻路；没有目标时无效果。
     */
    public void path() {
        if (this.goal == null) {
            this.state = State.NONE;
            return;
        }
        this.state = State.PATH_REQUESTED;
    }

    /**
     * 便捷方法：{@link #setGoal(Goal)} + {@link #path()}。
     */
    public void setGoalAndPath(Goal goal) {
        setGoal(goal);
        if (goal != null) {
            path();
        }
    }

    /**
     * 取消：清空目标并回到 {@link State#NONE}。
     */
    public void cancel() {
        this.goal = null;
        this.state = State.NONE;
    }

    // ---------------------------------------------------------------- 查询

    /** 当前目标（可能为 {@code null}）。 */
    public Goal getGoal() {
        return this.goal;
    }

    /** 最近一次设置过的目标（{@link #onLostControl()} 不清空）。 */
    public Goal getMostRecentGoal() {
        return this.mostRecentGoal;
    }

    /** 当前状态。 */
    public State getState() {
        return this.state;
    }

    /** 是否处于 {@link State#EXECUTING}。 */
    public boolean isExecuting() {
        return this.state == State.EXECUTING;
    }

    // ---------------------------------------------------------------- PathProcess

    @Override
    public boolean isActive() {
        return this.state != State.NONE && this.goal != null;
    }

    @Override
    public String displayName() {
        switch (this.state) {
            case NONE:
                return "自定义目标（未激活）";
            case GOAL_SET:
                return "自定义目标（已设置未寻路） " + this.goal;
            case PATH_REQUESTED:
                return "自定义目标（准备寻路） " + this.goal;
            case EXECUTING:
            default:
                return "自定义目标 " + this.goal;
        }
    }

    @Override
    public PathingCommand onTick(PathTickContext context) {
        switch (this.state) {
            case NONE:
                return null;
            case GOAL_SET:
                return new PathingCommand(this.goal, PathingCommandType.CANCEL_AND_SET_GOAL);
            case PATH_REQUESTED: {
                PathingCommand command = new PathingCommand(this.goal, PathingCommandType.FORCE_REVALIDATE_GOAL_AND_PATH);
                this.state = State.EXECUTING;
                return command;
            }
            case EXECUTING:
            default: {
                if (context.isCalcFailed()) {
                    onLostControl();
                    return new PathingCommand(null, PathingCommandType.CANCEL);
                }
                if (this.goal == null || context.isPlayerInGoal(this.goal)) {
                    onLostControl(); // 已到达
                    return new PathingCommand(null, PathingCommandType.CANCEL);
                }
                return new PathingCommand(this.goal, PathingCommandType.SET_GOAL_AND_PATH);
            }
        }
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        return onTick(new PathTickContext(calcFailed, isSafeToCancel));
    }

    @Override
    public void onLostControl() {
        this.state = State.NONE;
        this.goal = null;
    }

    @Override
    public String toString() {
        return "CustomGoalProcess{state=" + this.state + ", goal=" + this.goal + "}";
    }
}
