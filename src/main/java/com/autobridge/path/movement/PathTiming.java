package com.autobridge.path.movement;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.ActionCosts;

/**
 * 轻量的“计划耗时 vs 实际耗时”记录器（移植 Soprano {@code pathing.path.MovementTimer} 的核心思路）。
 *
 * <p>只记录一条移动从第一次 tick 到成功完成之间的样本，用于以后校准 {@link ActionCosts} 里的基础代价。
 * 为保持轻量且不打扰执行，遵守以下规则（与 Soprano 相同）：
 * <ul>
 *   <li>同一时刻最多挂起一条移动：{@link #begin} 开启、{@link #finish} 收尾；</li>
 *   <li>用最近 16 条移动的<b>对象身份</b>判重：回退、重同步、落地水桶等让同一条移动重新开始时，
 *       它的缓存代价可能已被重算覆盖，不能当作一次全新的计划样本；</li>
 *   <li>只有从该移动自己的起点（{@code movement.from}）开始、且没有暂停/跳步（游戏刻差 == 执行器
 *       计数 {@code ticks}）、没有在使用物品/等待下落方块时才产出样本；</li>
 *   <li>成功时 {@code ticks == 0} 说明一开始就站在终点，没有可计时的运动，不计入。</li>
 * </ul>
 *
 * <p>本类不访问世界/玩家，不写日志/文件；样本保存在有界环形缓冲里，调用方可用
 * {@link #samples()} 读取最近样本做统计或调试输出。默认关闭记录时开销只有一次字段写入。
 * 现已由 {@link PathExecutor} 按 {@code PathingConfig.recordMovementTimings} 开关接入（默认关闭，
 * 仅做诊断记录），并在执行器内做低频汇总日志。
 *
 * <h2>接入方式（给 PathExecutor 的集成说明）</h2>
 * <pre>
 * // 字段： private final PathTiming timing = new PathTiming();
 * // 开始执行一条移动的第一次 update 前：
 * timing.begin(currentMove, playerPos, currentMove.getCostOrNaN(), recost,
 *              0, 0, player.isSprinting(), player.isTouchingWater(),
 *              player.getVelocity().x, player.getVelocity().z, player.isUsingItem(), gameTick);
 * // 若发生了“跳过当前段直接执行下一步”（如疾跑上台阶 hand-off）：
 * timing.afterSprint(ranMove);
 * // 该移动完成（推进 pathIndex）时：
 * timing.finish(finishedMove, ticksOnSegment, gameTick, player.isUsingItem(), false);
 * </pre>
 * 其中 {@code gameTick} 可直接用玩家 {@code age} / {@code tickCount}，{@code ticksOnSegment} 是该移动
 * 实际经过的 update tick 数（不含挖掘/放置/暂停的 tick，需与 gameTick 差值一致才会产出样本）。
 */
public final class PathTiming {

    /** 默认保留的最近样本数。 */
    public static final int DEFAULT_CAPACITY = 256;

    /** 用于判重的最近移动身份环大小（与 Soprano 相同）。 */
    private static final int SEEN_RING = 16;

    /** 水平速度平方低于该值视为“起步时几乎静止”（0.03 格/tick，步行是 0.2 格/tick）。 */
    public static final double STILL_SPEED_SQ = 0.03D * 0.03D;

    /** 一条移动的耗时样本。 */
    public static final class Sample {

        /** 移动种类（类名去掉 {@code Movement} 前缀，例如 Traverse / Ascend）。 */
        public final String kind;

        public final int dx;
        public final int dy;
        public final int dz;

        /** 搜索时缓存的原始移动代价（tick）；未知时为 NaN。 */
        public final double plannedCost;

        /** 实际经过的执行 tick 数。 */
        public final int actualTicks;

        /** 开始时按当前世界重算的代价（tick）；不可达或未知时为 -1。 */
        public final double recostCost;

        /** 开始时要挖的方块数（没有统计时 0）。 */
        public final int breaks;

        /** 开始时要放的方块数（没有统计时 0）。 */
        public final int places;

        /** 开始时是否在疾跑。 */
        public final boolean sprint;

        /** 开始时是否在水中。 */
        public final boolean water;

        /** 开始时水平速度是否接近静止。 */
        public final boolean still;

        Sample(String kind, int dx, int dy, int dz, double plannedCost, int actualTicks,
               double recostCost, int breaks, int places,
               boolean sprint, boolean water, boolean still) {
            this.kind = kind;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.plannedCost = plannedCost;
            this.actualTicks = actualTicks;
            this.recostCost = recostCost;
            this.breaks = breaks;
            this.places = places;
            this.sprint = sprint;
            this.water = water;
            this.still = still;
        }

        /** 计划代价是否已知且为有限正数。 */
        public boolean hasPlannedCost() {
            return Double.isFinite(this.plannedCost) && this.plannedCost > 0.0D;
        }

        @Override
        public String toString() {
            return "Timing{" + this.kind + " d=(" + this.dx + "," + this.dy + "," + this.dz + ")"
                    + ", planned=" + (Double.isFinite(this.plannedCost)
                            ? String.format("%.1f", this.plannedCost) : "?")
                    + ", actual=" + this.actualTicks
                    + ", recost=" + (this.recostCost >= 0.0D
                            ? String.format("%.1f", this.recostCost) : "?")
                    + ", breaks=" + this.breaks + ", places=" + this.places
                    + (this.sprint ? ", sprint" : "")
                    + (this.water ? ", water" : "")
                    + (this.still ? ", still" : "") + "}";
        }
    }

    private boolean enabled;
    private Movement pending;
    private final Movement[] seen = new Movement[SEEN_RING];
    private int seenAt;
    private long startGameTick;
    private double planned;
    private double recost;
    private int breaks;
    private int places;
    private boolean sprint;
    private boolean water;
    private boolean still;
    private final int capacity;
    private final ArrayDeque<Sample> samples;

    /** 默认关闭记录（纯记账，不影响行为；需要时调用 {@link #setEnabled(boolean)} 打开）。 */
    public PathTiming() {
        this(DEFAULT_CAPACITY);
    }

    public PathTiming(int capacity) {
        this.capacity = Math.max(1, capacity);
        this.samples = new ArrayDeque<>(Math.min(this.capacity, 64));
    }

    /** 打开/关闭记录；关闭时立即忘掉挂起的移动（不产生样本）。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            this.pending = null;
        }
    }

    public boolean isEnabled() {
        return this.enabled;
    }

    /** 丢弃当前挂起的移动但不产生样本（执行器取消/重算/切换移动时调用）。 */
    public void abandon() {
        this.pending = null;
    }

    /** 清空所有状态与样本（切换任务/世界/停用时调用）。 */
    public void clear() {
        this.pending = null;
        for (int i = 0; i < this.seen.length; i++) {
            this.seen[i] = null;
        }
        this.seenAt = 0;
        this.samples.clear();
    }

    /**
     * 开始记录一条移动（完整版：调用方已知要挖/要放的方块数和水平速度分量）。
     *
     * @param movement       当前正在执行的移动（可为 null，等价于只清掉挂起项）
     * @param playerFeet     玩家当前脚所在节点；必须等于 {@code movement.from} 才会计时
     * @param plannedCost    搜索时缓存的原始代价（{@code movement.getCostOrNaN()}）
     * @param recheckedCost  当前世界下重算的代价；不可达/未知传 {@link ActionCosts#COST_INF}
     * @param breaks         开始时要挖的方块数
     * @param places         开始时要放的方块数
     * @param sprint         开始时是否疾跑
     * @param water          开始时是否在水中
     * @param motionX        玩家当前水平速度 X
     * @param motionZ        玩家当前水平速度 Z
     * @param usingItem      玩家是否正在使用物品（吃东西/拉弓会改变移速，不计时）
     * @param gameTick       当前游戏刻（玩家 tickCount/age）
     */
    public void begin(Movement movement, BlockPos playerFeet, double plannedCost, double recheckedCost,
                      int breaks, int places, boolean sprint, boolean water,
                      double motionX, double motionZ, boolean usingItem, long gameTick) {
        this.pending = null;
        if (!this.enabled || movement == null) {
            return;
        }
        // 同一条移动之前开始过（回退/重同步/落地后又回到起点）：它的缓存代价可能被重算覆盖，跳过
        boolean again = false;
        for (Movement previous : this.seen) {
            again |= previous == movement;
        }
        this.seen[this.seenAt] = movement;
        this.seenAt = (this.seenAt + 1) % this.seen.length;
        if (again) {
            return;
        }
        // 不是从自己起点开始执行（跳步、重同步、疾跑衔接跳过一格）：只计了半段，样本会显得偏快
        if (playerFeet == null || !playerFeet.equals(movement.from)) {
            return;
        }
        if (usingItem) {
            return;
        }
        this.planned = Double.isFinite(plannedCost) ? plannedCost : Double.NaN;
        this.recost = Double.isFinite(recheckedCost) && recheckedCost < ActionCosts.COST_INF
                ? recheckedCost : -1.0D;
        this.breaks = Math.max(0, breaks);
        this.places = Math.max(0, places);
        this.sprint = sprint;
        this.water = water;
        this.still = motionX * motionX + motionZ * motionZ < STILL_SPEED_SQ;
        this.startGameTick = gameTick;
        this.pending = movement;
    }

    /** 简化版开始记录：没有要挖/要放的方块计数。 */
    public void begin(Movement movement, BlockPos playerFeet, double plannedCost, double recheckedCost,
                      boolean sprint, boolean water, double motionX, double motionZ,
                      boolean usingItem, long gameTick) {
        this.begin(movement, playerFeet, plannedCost, recheckedCost, 0, 0,
                sprint, water, motionX, motionZ, usingItem, gameTick);
    }

    /** 最简开始记录：按静止、非疾跑、非水中、无使用物品处理。 */
    public void begin(Movement movement, BlockPos playerFeet, double plannedCost, double recheckedCost,
                      long gameTick) {
        this.begin(movement, playerFeet, plannedCost, recheckedCost, 0, 0,
                false, false, 0.0D, 0.0D, false, gameTick);
    }

    /**
     * 疾跑衔接/跳步在 {@code shouldSprintNextTick} 里先执行了下一步的 update 并计了一次 tick；
     * 外层的 {@code ticksOnCurrent} 又会为这一步加一，导致它与游戏刻的差值从此相差 1。
     * 如果当前挂起的不是这一帧真正运行的移动，直接丢弃挂起状态。
     */
    public void afterSprint(Movement ran) {
        if (this.pending != ran) {
            this.pending = null;
        }
    }

    /**
     * 一条移动报告成功时调用。
     *
     * @param movement     刚刚完成的移动
     * @param ticks        执行器统计的该移动 update tick 数
     * @param gameTick     当前游戏刻（必须与 {@link #begin} 时同一时钟）
     * @param usingItem    结束时玩家是否在使用物品
     * @param heldForFall  该移动是否曾因等待下落方块而空转（这些 tick 不应计入样本）
     * @return 是否真的产出了一个样本
     */
    public boolean finish(Movement movement, int ticks, long gameTick,
                          boolean usingItem, boolean heldForFall) {
        if (this.pending != movement) {
            return false;
        }
        this.pending = null;
        if (!this.enabled || movement == null) {
            return false;
        }
        // 期间漏掉了 update（暂停、等待下落方块、衔接跳过、被外部接管）：游戏刻差对不上执行器计数
        if (gameTick - this.startGameTick != ticks) {
            return false;
        }
        // 一开始就站在终点（ticks == 0）没有运动可计时
        if (ticks <= 0 || heldForFall || usingItem) {
            return false;
        }
        Sample sample = new Sample(kindOf(movement), movement.dx(), movement.dy(), movement.dz(),
                this.planned, ticks, this.recost, this.breaks, this.places,
                this.sprint, this.water, this.still);
        while (this.samples.size() >= this.capacity) {
            this.samples.removeFirst();
        }
        this.samples.addLast(sample);
        return true;
    }

    /** 简化版完成记录。 */
    public boolean finish(Movement movement, int ticks, long gameTick) {
        return this.finish(movement, ticks, gameTick, false, false);
    }

    /** 最近样本的副本（从旧到新）。 */
    public List<Sample> samples() {
        return new ArrayList<>(this.samples);
    }

    public int sampleCount() {
        return this.samples.size();
    }

    public Sample lastSample() {
        return this.samples.peekLast();
    }

    private static String kindOf(Movement movement) {
        String name = movement.getClass().getSimpleName();
        if (name.isEmpty()) {
            return movement.type != null ? movement.type.name() : "Unknown";
        }
        if (name.startsWith("Movement") && name.length() > "Movement".length()) {
            return name.substring("Movement".length());
        }
        return name;
    }

    @Override
    public String toString() {
        return "PathTiming{enabled=" + this.enabled + ", pending=" + this.pending
                + ", samples=" + this.samples.size() + "}";
    }
}
