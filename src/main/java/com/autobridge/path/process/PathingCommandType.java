package com.autobridge.path.process;

/**
 * {@link PathProcess} 每个 tick 交给 {@link ProcessManager} / {@code PathController} 的命令类型，
 * 语义设计参考 Baritone 的 {@code baritone.api.process.PathingCommandType}，并额外提供两个
 * AutoBridge 便捷值（{@link #SET_GOAL}、{@link #CANCEL}）。
 *
 * <p>每种类型在“接入方（后续 {@code PathController}）”侧应执行的动作见各枚举常量的 Javadoc。
 * 这里的约定是：<b>命令只描述“应该对目标/路径/暂停做什么”，不直接操作执行器</b>，
 * 由接入方按自身安全条件（{@code isSafeToCancel}）落地。
 *
 * <p>注意：Baritone 的 {@code CANCEL_AND_SET_GOAL} 即“取消当前路径并设置新目标后重新规划”，
 * 等价于常说的 cancel-and-repath；本枚举沿用 Baritone 命名，不另设同名值。
 */
public enum PathingCommandType {

    /**
     * 设置目标并寻路。目标为 {@code null} 时按“保持当前路径与当前目标不变”处理（对齐 Baritone）。
     *
     * <p>接入方：若 {@code goal != null} 且（目标与当前目标不同，或当前没有正在进行的计算/路径），
     * 则设置目标并开始（重新）寻路；目标未变化时应视为幂等、不要每 tick 重算。
     */
    SET_GOAL_AND_PATH(true),

    /**
     * 重新校验目标并寻路：目标没变就复用当前路径，只有“没有路径/没有进行中的计算”时才重新规划。
     *
     * <p>接入方：若当前既不在执行路径也没有正在进行的计算，则设置目标并寻路；否则什么都不用做
     * （配合 {@link ProcessManager#revalidateGoal(Goal, Goal, net.minecraft.util.math.BlockPos)}
     * 判断“路径终点曾满足旧目标、但已不满足新目标”时，可安全取消后重算）。
     */
    REVALIDATE_GOAL_AND_PATH(true),

    /**
     * 强制重新校验目标并寻路：目标为 {@code null}、目标与当前路径的目标不同、或当前路径终点已不满足新目标时，
     * 取消当前路径（安全时）并重新规划。
     *
     * <p>接入方：用
     * {@link ProcessManager#forceRevalidateGoal(Goal, Goal, net.minecraft.util.math.BlockPos)} 与
     * {@link ProcessManager#revalidateGoal(Goal, Goal, net.minecraft.util.math.BlockPos)} 决定是否软取消，
     * 然后设置目标并寻路。
     */
    FORCE_REVALIDATE_GOAL_AND_PATH(true),

    /**
     * 取消当前路径并设置新目标（= cancel and repath）：无条件把目标换成给定值（可为 {@code null}），
     * 并在安全时取消当前正在执行的路径。
     *
     * <p>接入方：先设置目标，再 {@code cancelSegmentIfSafe}（不安全时延后到可安全取消的 tick）。
     */
    CANCEL_AND_SET_GOAL(true),

    /**
     * 请求暂停：不改目标、不改路径，只是让执行器暂停推进（例如等界面关闭、等玩家腾出手）。
     *
     * <p>接入方：暂停执行器（保持目标和路径）。
     */
    REQUEST_PAUSE(false),

    /**
     * 设置目标并开始寻路，但寻路完成后暂停、不立刻执行（Baritone 的 {@code SET_GOAL_AND_PAUSE}）。
     *
     * <p>接入方：设置目标并寻路，然后进入暂停状态。
     */
    SET_GOAL_AND_PAUSE(true),

    /**
     * 让出控制权：本 process 这一 tick 不想做决定，请继续询问优先级更低的下一个 process。
     * 该值不会返回给接入方（{@link ProcessManager} 内部消费）。
     */
    DEFER(false),

    /**
     * 仅设置目标，不启动新寻路、也不取消正在进行的工作（AutoBridge 扩展值）。
     *
     * <p>接入方：只更新当前目标（{@code null} 表示清空目标）；已有路径/计算按各自规则继续或自然失效。
     */
    SET_GOAL(true),

    /**
     * 取消当前路径并清空目标（AutoBridge 扩展值）。
     *
     * <p>接入方：安全时取消当前路径、清空目标、停止推进；{@code goal} 应被忽略（通常为 {@code null}）。
     */
    CANCEL(false);

    private final boolean goalRelevant;

    PathingCommandType(boolean goalRelevant) {
        this.goalRelevant = goalRelevant;
    }

    /**
     * 该命令类型是否关心 {@link PathingCommand#getGoal()}（{@code false} 表示 goal 会被忽略，
     * 例如 {@link #REQUEST_PAUSE}、{@link #DEFER}、{@link #CANCEL}）。
     */
    public boolean isGoalRelevant() {
        return this.goalRelevant;
    }
}
