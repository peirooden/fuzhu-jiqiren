package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;

/**
 * 游泳卡住检测状态机（移植 Soprano {@code pathing.movement.SwimStall}）。
 *
 * <p>问题：游泳者被某个方块卡住时仍保持泳姿/疾跑，但位置几乎不动，最后只能等普通的移动超时。
 * 这里独立观察“到目标的水面/目标点距离”：
 * <ul>
 *   <li>连续 {@value #WINDOW} tick（1.5 秒）前进不足 {@value #MIN_PROGRESS} 格 → 判定卡住；</li>
 *   <li>若此刻允许下潜（有氧气、头顶有阻挡、下方仍是水）→ 输出 {@link Verdict#DIVE}，
 *       持续 {@value #DIVE_TICKS} tick 尝试从阻挡下方绕过去；</li>
 *   <li>下潜期间仍在前进 → 继续下潜并重置窗口；</li>
 *   <li>下潜结束仍无进展，或条件不允许下潜（脚位阻挡/下方没水/氧气不够）→ 输出
 *       {@link Verdict#GIVE_UP}，由执行器记录 {@code SwimStalls} 并局部重算；</li>
 *   <li>下潜途中条件消失（浮出水面/氧气不足/离开阻挡）但已经有进展 → 回到普通游泳并重新观察，
 *       没有进展则直接放弃。</li>
 * </ul>
 *
 * <p>状态机只依赖调用方喂入的距离和 {@code canDive} 布尔值，不访问世界/玩家，便于独立测试。
 * 方便的 {@link #tickToward(BlockPos, BlockPos, double, double, double, boolean, boolean)}}
 * 按 Soprano {@code Movement.watchSwimStall} 的口径由路径起终点与玩家脚底坐标算出距离。
 */
public final class SwimStallDetector {

    /** 观察窗口（tick，1.5 秒）。 */
    public static final int WINDOW = 30;

    /** 窗口内至少前进这么多格才算有进展（1 秒疾泳可游 5 格，0.1 格/1.5 秒属于被卡住）。 */
    public static final double MIN_PROGRESS = 0.1D;

    /** 单次下潜持续 tick 数。 */
    public static final int DIVE_TICKS = 20;

    /** 距目标中心水平距离小于该值：已经在目标上方/落点内，不再观察卡住。 */
    public static final double NEAR_DEST_DISTANCE = 0.3D;

    /** 玩家脚底比目标低这么多且当前没有在下潜：视为从上方掉进水里，等浮上来即可，不判卡住。 */
    public static final double SUNK_BELOW_DEST = 0.5D;

    /** 本 tick 给执行器的建议。 */
    public enum Verdict {
        /** 继续正常游泳（可能已在水面线，也可能在观察窗口内）。 */
        SWIM,
        /** 正在/开始下潜，绕过头部高度的阻挡。 */
        DIVE,
        /** 放弃这一移动：记录卡住边并局部重算。 */
        GIVE_UP
    }

    private double windowStart = Double.NaN;
    private int ticks;
    private int diveLeft;

    /** 当前是否处于下潜阶段（执行器据此把水线目标压到 dest 下方并暂停提前转向）。 */
    public boolean diving() {
        return this.diveLeft > 0;
    }

    /** 清空观察窗口与下潜状态（离开游泳、移动切换、位置被重置、到达近处时调用）。 */
    public void reset() {
        this.windowStart = Double.NaN;
        this.ticks = 0;
        this.diveLeft = 0;
    }

    /** 当前窗口起点的距离（{@code NaN} 表示尚未建立基准）。 */
    public double windowStart() {
        return this.windowStart;
    }

    /**
     * 推进状态机一 tick。
     *
     * @param dist    当前到目标的距离（水平距离 + 向上爬岸高度，见 {@link #tickToward}）
     * @param canDive 此刻是否具备下潜条件（氧气足够、目标不高于起点、头顶有阻挡且下方至少两格是水）
     * @return 本 tick 的建议
     */
    public Verdict tick(double dist, boolean canDive) {
        if (Double.isNaN(this.windowStart)) {
            // 第一次观察：只建立基准，还没有可比较的进展
            this.windowStart = dist;
            this.ticks = 0;
            return Verdict.SWIM;
        }
        boolean progressed = this.windowStart - dist >= MIN_PROGRESS;
        if (this.diving()) {
            if (!canDive) {
                // 氧气不足（先浮上去换气）/ 已离开阻挡下方。这次下潜有进展就重新观察，否则说明下潜救不了
                this.diveLeft = 0;
                return this.startOver(dist, progressed);
            }
            if (--this.diveLeft > 0) {
                return Verdict.DIVE;
            }
            if (progressed) {
                // 仍在阻挡下方且确实在前移：继续下潜，并用当前位置重置窗口
                this.diveLeft = DIVE_TICKS;
                this.windowStart = dist;
                return Verdict.DIVE;
            }
            return Verdict.GIVE_UP;
        }
        if (progressed) {
            this.windowStart = dist;
            this.ticks = 0;
            return Verdict.SWIM;
        }
        if (++this.ticks < WINDOW) {
            return Verdict.SWIM;
        }
        if (!canDive) {
            // 阻挡在脚位、下方没有水、或没有余氧：下潜没意义，直接交给重算
            return Verdict.GIVE_UP;
        }
        this.diveLeft = DIVE_TICKS;
        this.windowStart = dist;
        this.ticks = 0;
        return Verdict.DIVE;
    }

    private Verdict startOver(double dist, boolean progressed) {
        if (!progressed) {
            return Verdict.GIVE_UP;
        }
        this.windowStart = dist;
        this.ticks = 0;
        return Verdict.SWIM;
    }

    /**
     * 按 Soprano {@code Movement.watchSwimStall} 的口径喂一帧玩家状态：
     * 只在水平移动时观察（同列上浮/下潜没有水平距离可看）；
     * 爬上岸的移动把“还差多少高度”计入距离（下潜本身不算进展）；
     * 已经到目标上方/落进目标下方等待上浮时重置并返回 {@link Verdict#SWIM}。
     *
     * @param src      当前移动起点（路径节点）
     * @param dest     当前移动终点（路径节点）
     * @param feetX    玩家脚底 X
     * @param feetY    玩家脚底 Y
     * @param feetZ    玩家脚底 Z
     * @param floating 玩家此刻是否处于悬浮泳姿（{@code isSwimming() && !onGround()}）
     * @param canDive  此刻是否满足下潜条件
     */
    public Verdict tickToward(BlockPos src, BlockPos dest,
                              double feetX, double feetY, double feetZ,
                              boolean floating, boolean canDive) {
        if (src == null || dest == null) {
            return Verdict.SWIM;
        }
        if (dest.getX() == src.getX() && dest.getZ() == src.getZ()) {
            return Verdict.SWIM; // 同列竖直移动没有水平进度可看
        }
        double flat = Math.hypot(dest.getX() + 0.5D - feetX, dest.getZ() + 0.5D - feetZ);
        // 爬上岸主要是贴着岸边往上走：只有目标比起点高时才把高度差计入“进展”，
        // 否则下潜会自己制造高度差、看起来像一直在前进
        double up = dest.getY() > src.getY() ? Math.max(0.0D, dest.getY() - feetY) : 0.0D;
        if (flat < NEAR_DEST_DISTANCE
                || (feetY < dest.getY() - SUNK_BELOW_DEST && !this.diving())) {
            // 已经在目标上方，或落水后沉到目标下方（等浮上来就能完成）：没有卡住可看
            this.reset();
            return Verdict.SWIM;
        }
        return this.tick(Math.hypot(flat, up), floating && canDive);
    }

    /**
     * 由路径起终点和玩家脚底坐标计算 {@link #tick(double, boolean)} 使用的距离
     * （不处理“已到目标上方/沉在目标下方”的重置条件；直接用 {@link #tickToward} 更完整）。
     */
    public static double distanceToDest(BlockPos src, BlockPos dest,
                                        double feetX, double feetY, double feetZ) {
        if (src == null || dest == null) {
            return Double.NaN;
        }
        double flat = Math.hypot(dest.getX() + 0.5D - feetX, dest.getZ() + 0.5D - feetZ);
        double up = dest.getY() > src.getY() ? Math.max(0.0D, dest.getY() - feetY) : 0.0D;
        return Math.hypot(flat, up);
    }

    @Override
    public String toString() {
        return "SwimStallDetector{windowStart=" + this.windowStart + ", ticks=" + this.ticks
                + ", diving=" + diving() + "}";
    }
}
