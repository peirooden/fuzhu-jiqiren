package com.autobridge.path.process;

import java.util.Objects;

import com.autobridge.path.model.Goal;
/**
 * {@link PathProcess#onTick} 的返回值：目标（可为 {@code null}）+ 命令类型。
 *
 * <p>与 Baritone 的 {@code PathingCommand} 一一对应，但字段私有 + getter（对齐本项目风格）。
 * {@code goal == null} 的语义由 {@link PathingCommandType} 决定，例如：
 * <ul>
 *   <li>{@link PathingCommandType#SET_GOAL_AND_PATH} + {@code null}：保持当前目标/路径不变；</li>
 *   <li>{@link PathingCommandType#CANCEL_AND_SET_GOAL} + {@code null}：取消路径并把目标清空；</li>
 *   <li>{@link PathingCommandType#FORCE_REVALIDATE_GOAL_AND_PATH} + {@code null}：目标失效，取消后清空。</li>
 * </ul>
 */
public final class PathingCommand {

    /** 目标，可能为 {@code null}（见类注释）。 */
    private final Goal goal;

    /** 命令类型，永不为 {@code null}。 */
    private final PathingCommandType commandType;

    /**
     * @param goal        目标，允许 {@code null}
     * @param commandType 命令类型，不能为 {@code null}
     * @throws NullPointerException {@code commandType == null}
     */
    public PathingCommand(Goal goal, PathingCommandType commandType) {
        this.goal = goal;
        this.commandType = Objects.requireNonNull(commandType, "commandType");
    }

    /**
     * 目标，可能为 {@code null}。
     */
    public Goal getGoal() {
        return this.goal;
    }

    /**
     * 命令类型，永不为 {@code null}。
     */
    public PathingCommandType getCommandType() {
        return this.commandType;
    }

    /**
     * 是否带有非空目标。
     */
    public boolean hasGoal() {
        return this.goal != null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PathingCommand other)) {
            return false;
        }
        return this.commandType == other.commandType && Objects.equals(this.goal, other.goal);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.commandType, this.goal);
    }

    @Override
    public String toString() {
        return this.commandType + " " + this.goal;
    }
}
