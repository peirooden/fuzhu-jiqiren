package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * 执行器的<b>全部</b>可变状态：当前执行阶段、路径索引、容错计数（偏离宽限 / 回退 / 段超时 / 卡住）、
 * 挖掘-放置-开门动作状态、强制跳跃/潜行标记、当前移动与疾跑决策。
 *
 * <p>集中到一个对象里有两个目的：
 * <ol>
 *   <li>{@code PathController} 不再散落几十个执行期字段，只保留“任务/规划/异步搜索”状态；</li>
 *   <li>局部重算、暂停、停止、切换世界时的复位有了唯一的入口（{@link #resetAll()} /
 *       {@link #resetReplay()} / {@link #onNewPath(int, BlockPos)}），不会漏清某个标记。</li>
 * </ol>
 *
 * <p>{@link #isSafeToCancel()} 的语义与原 {@code PathController} 完全一致：挖掘 / 放置 / 立柱 /
 * 开门这些“不可中断动作”进行中一律不安全（Baritone {@code Movement.safeToCancel} 的等价放宽：
 * 搬运类动作在动作做完前不接受换路径）。
 */
public final class ExecutionState {

    /** 执行器当前动作阶段（显式状态机，便于局部重算时统一复位与诊断输出）。 */
    public enum Phase {
        IDLE, MOVING, BREAKING, PLACING, OPENING_DOOR, PARKOUR, CLIMBING, SWIMMING, FALLING
    }

    // ---------------------------------------------------------------- 路径推进 / 阶段

    /** 当前执行阶段。 */
    public Phase phase = Phase.IDLE;

    /** 当前正在前往的路径节点下标（{@code path[pathIndex]}）。 */
    public int pathIndex = 0;

    /** 当前路径段已经执行了多少 tick（不含挖掘/放置/开门的 tick）。 */
    public int segmentTicks = 0;

    /** {@link #segmentTicks} 当前计的是哪个 pathIndex，变化时自动清零。 */
    public int segmentIndex = -1;

    // ---------------------------------------------------------------- 卡住检测

    /** 位置连续没有明显位移的 tick 数。 */
    public int stuckTicks = 0;

    public boolean stuckAnchorValid = false;
    public double stuckAnchorX;
    public double stuckAnchorY;
    public double stuckAnchorZ;

    /** 上一 tick 的玩家方块坐标。 */
    public BlockPos lastPos;

    // ---------------------------------------------------------------- 偏离 / 回退 / 重算计数

    /** 横向偏离路径（在容忍值以上）已持续的 tick。 */
    public int ticksAway = 0;

    /** 同一路径段上回退到已走过节点的次数。 */
    public int backtracks = 0;

    /** 检测“退回一步又立刻前进、再退回”的来回振荡，避免 pathIndex 无限抖动。 */
    public int lastBacktrackFrom = -1;
    public int lastBacktrackTo = -1;
    public long lastBacktrackMillis = 0L;
    public int oscillationBacktracks = 0;

    /** 局部重算次数（上限 {@code MAX_LOCAL_REPLANS}）。 */
    public int localReplans = 0;

    /** 连续没有推进就再次局部重算的次数（上限 {@code MAX_REPLAN_STREAK}）。 */
    public int replanStreak = 0;

    /** 动作失败次数（保留字段，与原实现一致）。 */
    public int actionFailures = 0;

    // ---------------------------------------------------------------- 挖掘

    public BlockPos breakingPos;
    public Direction breakingSide = Direction.UP;
    public int breakingTicks = 0;
    public int breakingMaxTicks = 400;
    public boolean breakingStarted = false;

    // ---------------------------------------------------------------- 开门

    public BlockPos openingDoorPos;
    public int openingDoorTicks = 0;

    // ---------------------------------------------------------------- 放置 / 立柱

    public BlockPos placingPos;
    public boolean placingPillar = false;
    public int placingTicks = 0;
    public int placeCooldownTicks = 0;

    /**
     * 放置时为了找可见角度/安全站位而离开当前路径段：在真正推进节点或重算前暂停
     * {@code snapToValidSegment} 回退与偏离判定，避免“移开找角度 → 被判定回退 → 再前进”的循环。
     */
    public boolean placementRelocating = false;

    // ---------------------------------------------------------------- 输入接管标记

    /** 寻路自己按下了跳跃键（要在结束/暂停时松开）。 */
    public boolean forcedJump = false;

    /** 寻路自己按下了潜行键（要在结束/暂停时松开）。 */
    public boolean forcedPathSneak = false;

    // ---------------------------------------------------------------- 当前移动 / 前瞻 / 疾跑

    /** 当前正在执行的移动（每 tick 由执行器按世界状态重新分类）。 */
    public PathMove currentMove;

    /** 下一步（找不到时为 {@code null}）。 */
    public PathMove nextMove;

    /** 本 tick 是否请求自动疾跑（由 {@code SprintPlanner} 给出）。 */
    public boolean sprintRequested = false;

    /** 上一次“前瞻重算”触发的游戏刻（时间戳毫秒），用于限流。 */
    public long lastLookaheadReplanMillis = 0L;

    /** 上一次警告过的前瞻失效键（避免每 tick 重复输出日志）。 */
    public String lastLookaheadWarnKey = "";

    /**
     * 本次任务已经因“成本前瞻”触发过多少次局部重算：上限见
     * {@code MovementLookahead.MAX_LOOKAHEAD_REPLANS}。前瞻只是优化手段，
     * 达到上限后就不再由它触发重算（避免世界反复变化时把重算计数刷爆/任务被停掉）。
     */
    public int lookaheadReplans = 0;

    // ---------------------------------------------------------------- 查询

    /**
     * 现在取消/暂停/换路径是否安全：挖掘、放置（含立柱）、开门动作进行中都不安全。
     */
    public boolean isSafeToCancel() {
        return this.breakingPos == null
                && this.placingPos == null
                && !this.placingPillar
                && this.openingDoorPos == null;
    }

    /** 当前是否处于“不可中断动作”阶段。 */
    public boolean isBusyAction() {
        return this.phase == Phase.BREAKING || this.phase == Phase.PLACING || this.phase == Phase.OPENING_DOOR;
    }

    /**
     * 成本前瞻能不能接管并请求重算：
     * <ul>
     *   <li>必须 {@link #isSafeToCancel()}（挖/放/立柱/开门中不可打断）；</li>
     *   <li>跑酷（正在起跳/空中）与下落（正在空中）阶段也不打扰——Baritone 的
     *       {@code MovementParkour.safeToCancel()} 同样是 {@code false}。</li>
     * </ul>
     */
    public boolean isLookaheadSafe() {
        if (!this.isSafeToCancel()) {
            return false;
        }
        return this.phase == Phase.IDLE
                || this.phase == Phase.MOVING
                || this.phase == Phase.CLIMBING
                || this.phase == Phase.SWIMMING;
    }

    // ---------------------------------------------------------------- 复位

    /** 路径段计时清零。 */
    public void resetSegmentClock() {
        this.segmentTicks = 0;
    }

    /**
     * 换到新路径/新下标：复位段计时、偏离宽限、回退计数、卡住 tick，清掉当前移动。
     * 与原 {@code PathController} 在同步/异步搜索结果落地时的赋值一一对应。
     */
    public void onNewPath(int newIndex, BlockPos playerPos) {
        this.pathIndex = newIndex;
        this.segmentIndex = -1;
        this.segmentTicks = 0;
        this.phase = Phase.IDLE;
        this.stuckTicks = 0;
        this.lastPos = playerPos;
        this.ticksAway = 0;
        this.backtracks = 0;
        this.placementRelocating = false;
        this.currentMove = null;
        this.nextMove = null;
        this.sprintRequested = false;
    }

    /**
     * 清空执行器容错状态（重算计数、偏离宽限、回退次数、路径段计时）。
     */
    public void resetReplay() {
        this.replanStreak = 0;
        this.ticksAway = 0;
        this.backtracks = 0;
        this.segmentTicks = 0;
        this.segmentIndex = -1;
    }

    /**
     * 彻底复位（相当于原 {@code PathController.resetAll} 里属于执行器的部分）：
     * 动作状态由调用方随后调用 {@code PathExecutor.stopExecutionActions} 清理，
     * 这里只清计数与标记。
     */
    public void resetAll() {
        this.phase = Phase.IDLE;
        this.pathIndex = 0;
        this.localReplans = 0;
        this.replanStreak = 0;
        this.ticksAway = 0;
        this.backtracks = 0;
        this.segmentTicks = 0;
        this.segmentIndex = -1;
        this.stuckTicks = 0;
        this.placementRelocating = false;
        this.stuckAnchorValid = false;
        this.lastPos = null;
        this.lastBacktrackFrom = -1;
        this.lastBacktrackTo = -1;
        this.lastBacktrackMillis = 0L;
        this.oscillationBacktracks = 0;
        this.actionFailures = 0;
        this.currentMove = null;
        this.nextMove = null;
        this.sprintRequested = false;
        this.lastLookaheadReplanMillis = 0L;
        this.lastLookaheadWarnKey = "";
        this.lookaheadReplans = 0;
    }

    /** 走到一个新节点：放宽重算计数/宽限（原 {@code advanceAlongPath} 里的记账）。 */
    public void onSegmentProgress() {
        this.localReplans = Math.max(0, this.localReplans - 1);
        this.replanStreak = 0;
        this.backtracks = 0;
        this.ticksAway = 0;
        this.segmentTicks = 0;
        this.placementRelocating = false;
    }

    @Override
    public String toString() {
        return "ExecutionState{phase=" + this.phase
                + ", index=" + this.pathIndex
                + ", move=" + this.currentMove
                + ", safeToCancel=" + this.isSafeToCancel() + "}";
    }
}
