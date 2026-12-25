package com.autobridge.path.movement;

/**
 * 单条移动边（Movement）的执行状态，对齐 Baritone/Soprano 的 {@code MovementStatus}。
 *
 * <p>由 {@link Movement#tick(MoveContext)} 每 tick 更新；{@link PathExecutor} 根据返回值推进路径
 * （{@code SUCCESS}）或记录失败并触发局部重算（{@code FAILED}/{@code UNREACHABLE}）。
 */
public enum MovementStatus {

    /** 正在准备移动（对齐/开门/挖掉挡路方块等动作进行中）。 */
    PREPPING(false),

    /** 准备完成，等待开始移动。 */
    WAITING(false),

    /** 正在执行移动/放置/游泳/跑酷等动作。 */
    RUNNING(false),

    /** 已到达目标节点。 */
    SUCCESS(true),

    /** 当前世界/配置下该移动已不可达或无法完成。 */
    UNREACHABLE(true),

    /** 移动执行失败。 */
    FAILED(true),

    /** 被外部取消（预留给停止/换路径场景）。 */
    CANCELED(true);

    private final boolean complete;

    MovementStatus(boolean complete) {
        this.complete = complete;
    }

    public final boolean isComplete() {
        return this.complete;
    }
}
