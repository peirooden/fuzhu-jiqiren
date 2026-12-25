package com.autobridge.path.process;

import java.util.function.Supplier;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalSurfaceXZ;
/**
 * “前往某个方块坐标”进程：持有一个目标 {@link BlockPos}，生成 {@link GoalBlock}（精确到达）
 * 或 {@link GoalNear}（到达指定半径内）。
 *
 * <p>设计参考 Baritone 的 {@code CustomGoalProcess} 状态机，但目标语义更简单（坐标 + 半径）。
 * 行为：
 * <ul>
 *   <li>调用 {@link #goTo(BlockPos)} 或 {@link #goNear(BlockPos, double)} 设置目标后变为活跃；</li>
 *   <li>第一个控制 tick 返回 {@link PathingCommandType#FORCE_REVALIDATE_GOAL_AND_PATH}（丢弃旧路径，
 *       按新目标重算），之后每 tick 返回 {@link PathingCommandType#SET_GOAL_AND_PATH}
 *       （目标未变时接入方应当幂等、不重算）；</li>
 *   <li>若构造时给了“玩家脚下方块坐标”的 supplier，且玩家已在目标内 → 认为到达：返回
 *       {@link PathingCommandType#CANCEL}（清空目标并停止）；</li>
 *   <li>寻路计算失败（{@code calcFailed}）→ 返回 {@link PathingCommandType#CANCEL} 并复位，
 *       避免在不可达目标上反复求解；</li>
 *   <li>被抢占/调用 {@link #onLostControl()} 时清空目标。</li>
 * </ul>
 *
 * <p>接入：{@code gotoProcess.goTo(new BlockPos(x, y, z))} 即可替代当前 {@code PathController.startGoto}；
 * 若需要“到达判定”，把“玩家着地时的脚下方块坐标”作为 supplier 传入（返回 {@code null} 表示暂时无法判断，
 * 例如玩家在空中/无玩家），避免半空掠过目标时被误判为到达。
 */
public final class GotoProcess implements PathProcess {

    private final Supplier<BlockPos> playerPosSupplier;

    private BlockPos target;

    /** 允许的到达半径；{@code <= 0} 表示必须精确站在目标方块上。 */
    private double radius;

    /** 目标 / 半径变化后，下一 tick 需要强制重算。 */
    private boolean forceRevalidate;

    /** 到达标记。 */
    private boolean arrived;

    /** 计算失败标记（等待 {@link #goTo} 重新设置目标才会再次活跃）。 */
    private boolean failed;

    /** 当前目标（由 target/radius 派生，{@code target == null} 时为 {@code null}）。 */
    private Goal goal;

    /** 是否为“地表模式”目标（用于显示/日志；目标解析为精确落点后仍保持该标记）。 */
    private boolean surface;

    /**
     * 不带到达判定的构造：任务结束由接入方（PathController）判断。
     */
    public GotoProcess() {
        this(null);
    }

    /**
     * @param playerPosSupplier 玩家脚下方块坐标的提供者（可空；返回 {@code null} 表示本 tick 无法判断到达）
     */
    public GotoProcess(Supplier<BlockPos> playerPosSupplier) {
        this.playerPosSupplier = playerPosSupplier;
    }

    // ---------------------------------------------------------------- 外部入口

    /**
     * 前往指定方块（必须精确到达该方块）。
     */
    public void goTo(BlockPos target) {
        setTarget(target, 0.0);
    }

    /**
     * 前往指定方块附近即可（停在半径 {@code radius} 内）。
     */
    public void goNear(BlockPos target, double radius) {
        setTarget(target, radius);
    }

    /**
     * 设置目标与到达半径；{@code target == null} 等价于取消（{@link PathingCommandType#CANCEL}）。
     *
     * @param radius 允许的 3D 距离半径；{@code <= 0} 表示精确到达（生成 {@link GoalBlock}）
     */
    public void setTarget(BlockPos target, double radius) {
        applyTarget(target, radius, false, null);
    }

    /**
     * 设置“寻路到地表”目标：目标区块未加载时只保存 X/Z 与预测地表脚位（{@link GoalSurfaceXZ}），
     * 等区块加载后由 {@link #setSurfaceTarget(BlockPos)} 解析为实际地表落点。
     *
     * @param predictedFeetY 地图预测的地表脚位 Y；未知时传 {@link GoalSurfaceXZ#UNKNOWN_Y}
     */
    public void goToSurface(int x, int z, int predictedFeetY) {
        int labelY = predictedFeetY == GoalSurfaceXZ.UNKNOWN_Y ? 64 : predictedFeetY;
        this.target = new BlockPos(x, labelY, z);
        this.radius = 0.0;
        this.arrived = false;
        this.failed = false;
        this.forceRevalidate = true;
        this.surface = true;
        this.goal = new GoalSurfaceXZ(x, z, predictedFeetY);
    }

    /**
     * 地表目标区块已加载：把目标更新为解析出的精确地表脚位。
     */
    public void setSurfaceTarget(BlockPos resolved) {
        if (resolved == null) {
            cancel();
            return;
        }
        applyTarget(resolved, 0.0, true, new GoalBlock(resolved.getX(), resolved.getY(), resolved.getZ()));
    }

    private void applyTarget(BlockPos target, double radius, boolean surface, Goal explicitGoal) {
        this.target = target;
        this.radius = (Double.isFinite(radius) && radius > 0.0) ? radius : 0.0;
        this.arrived = false;
        this.failed = false;
        this.forceRevalidate = true;
        this.surface = surface;
        if (target == null) {
            this.goal = null;
            return;
        }
        if (explicitGoal != null) {
            this.goal = explicitGoal;
            return;
        }
        this.goal = this.radius > 0.0
                ? new GoalNear(target.getX(), target.getY(), target.getZ(), this.radius)
                : new GoalBlock(target.getX(), target.getY(), target.getZ());
    }

    /**
     * 取消当前目标（等价于 {@link #setTarget(BlockPos, double)} 传 {@code null}）。
     */
    public void cancel() {
        setTarget(null, 0.0);
    }

    // ---------------------------------------------------------------- 查询

    /** 当前目标坐标；没有目标时为 {@code null}。 */
    public BlockPos getTarget() {
        return this.target;
    }

    /** 允许的到达半径；0 表示精确到达。 */
    public double getRadius() {
        return this.radius;
    }

    /** 当前目标对应的 {@link Goal}；没有目标时为 {@code null}。 */
    public Goal getGoal() {
        return this.goal;
    }

    /** 是否已判定到达（到达后 {@link #isActive()} 为 {@code false}）。 */
    public boolean isArrived() {
        return this.arrived;
    }

    /** 是否因寻路计算失败而终止（需要重新 {@link #goTo} 才会再活跃）。 */
    public boolean isFailed() {
        return this.failed;
    }

    // ---------------------------------------------------------------- PathProcess

    @Override
    public boolean isActive() {
        return this.target != null && !this.arrived && !this.failed;
    }

    @Override
    public String displayName() {
        if (this.target == null) {
            return "前往（未激活）";
        }
        String base = (this.surface ? "前往地表 (" : "前往 (")
                + this.target.getX() + ", " + this.target.getY() + ", " + this.target.getZ() + ")";
        if (this.surface && this.goal instanceof GoalSurfaceXZ surfaceGoal
                && !surfaceGoal.hasPreferredY()) {
            base = "前往地表 (" + this.target.getX() + ", ?, " + this.target.getZ() + ")";
        }
        if (this.radius > 0.0) {
            base += " 半径 " + this.radius;
        }
        if (this.arrived) {
            return base + "（已到达）";
        }
        if (this.failed) {
            return base + "（寻路失败）";
        }
        return base;
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (this.target == null || this.goal == null) {
            return null;
        }
        if (calcFailed) {
            this.failed = true;
            return new PathingCommand(null, PathingCommandType.CANCEL);
        }
        if (this.isPlayerAtGoal()) {
            this.arrived = true;
            return new PathingCommand(null, PathingCommandType.CANCEL);
        }
        if (this.forceRevalidate) {
            this.forceRevalidate = false;
            return new PathingCommand(this.goal, PathingCommandType.FORCE_REVALIDATE_GOAL_AND_PATH);
        }
        return new PathingCommand(this.goal, PathingCommandType.SET_GOAL_AND_PATH);
    }

    @Override
    public void onLostControl() {
        this.target = null;
        this.goal = null;
        this.radius = 0.0;
        this.surface = false;
        this.forceRevalidate = false;
        this.arrived = false;
        this.failed = false;
    }

    private boolean isPlayerAtGoal() {
        if (this.playerPosSupplier == null || this.goal == null) {
            return false;
        }
        BlockPos playerPos = this.playerPosSupplier.get();
        return playerPos != null && this.goal.isInGoal(playerPos);
    }

    @Override
    public String toString() {
        return "GotoProcess{goal=" + this.goal + ", arrived=" + this.arrived + ", failed=" + this.failed + "}";
    }
}
