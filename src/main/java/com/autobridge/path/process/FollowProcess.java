package com.autobridge.path.process;

import java.util.function.Supplier;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
/**
 * “跟随目标”进程：跟随一个会移动的目标点（通常是实体），每 tick 生成
 * {@link GoalNear}（保持半径）或 {@link GoalBlock}（直接走到目标本体）。
 *
 * <p>为了不依赖 Minecraft 实体类型、同时方便接现有跟随逻辑，目标位置以
 * {@code Supplier<BlockPos>} 回调提供（返回 {@code null} 表示目标丢失/不在本世界）。
 * 接入 {@code PathController} 时可以直接复用现有的 {@code followTargetId}：
 * <pre>{@code
 * followProcess.setRadius(PathingConfig.followRadius);
 * followProcess.followEntity(entity.getId(), () -> {
 *     Entity e = client.world.getEntityById(followTargetId);
 *     return (e == null || !e.isAlive()) ? null : e.getBlockPos();
 * });
 * }</pre>
 *
 * <p>行为（设计参考 Baritone 的 {@code FollowProcess}）：
 * <ul>
 *   <li>{@link #isActive()}：已设置目标回调，且此刻回调返回非空坐标；</li>
 *   <li>{@link #onTick}：回调返回 {@code null} → 视为目标丢失：复位并返回
 *       {@link PathingCommandType#CANCEL}；否则返回
 *       {@link PathingCommandType#REVALIDATE_GOAL_AND_PATH} + 当前 {@link GoalNear}/{@link GoalBlock}
 *       （接入方按目标是否移动决定是否重算，对齐 Baritone）；</li>
 *   <li>{@code calcFailed}：默认<b>不</b>放弃（目标在移动，下一 tick 常又有解）；可用
 *       {@link #setAbortOnCalcFailed(boolean)} 改为“失败即取消”；</li>
 *   <li>{@link #onLostControl()}：清空目标回调与目标 id（= 停止跟随）。</li>
 * </ul>
 *
 * <p>回调要求：廉价、无副作用、同一 tick 内多次调用应返回一致结果（{@link #isActive()} 与
 * {@link #onTick} 都可能调用它）。
 */
public final class FollowProcess implements PathProcess {

    private Supplier<BlockPos> targetSupplier;

    /** 跟随目标实体的 id（仅用于回显/与 PathController 对接；-1 表示未指定）。 */
    private int targetEntityId = -1;

    /** 跟随半径（{@link GoalNear}）；{@code <= 0} 时退化为 {@link GoalBlock}。 */
    private double radius;

    /** 是否直接走进目标本体（{@link GoalBlock}）而不保持半径。 */
    private boolean into;

    /** 寻路计算失败时是否放弃跟随（默认 {@code false}：移动目标下一 tick 通常又有解）。 */
    private boolean abortOnCalcFailed;

    /** 最近一次生成的目标 / 目标位置（供 HUD 与调试读取）。 */
    private Goal currentGoal;
    private BlockPos lastTargetPos;

    /**
     * @param radius 跟随半径（3D 距离）；{@code <= 0} 表示直接走到目标本体
     */
    public FollowProcess(double radius) {
        setRadius(radius);
    }

    // ---------------------------------------------------------------- 设置

    /**
     * 开始跟随一个由回调给出位置的目标。
     */
    public void follow(Supplier<BlockPos> targetSupplier) {
        this.targetSupplier = targetSupplier;
        this.targetEntityId = -1;
        this.currentGoal = null;
        this.lastTargetPos = null;
    }

    /**
     * 开始跟随一个实体（额外记录实体 id，便于与 {@code PathController.getFollowTargetId()} 对接）。
     */
    public void followEntity(int entityId, Supplier<BlockPos> targetSupplier) {
        follow(targetSupplier);
        this.targetEntityId = entityId;
    }

    /**
     * 停止跟随（等价于 {@link #onLostControl()}）。
     */
    public void stop() {
        onLostControl();
    }

    /** 跟随半径；{@code <= 0} 表示直接走到目标本体。 */
    public double getRadius() {
        return this.radius;
    }

    /** 设置跟随半径（{@code <= 0} 表示直接走到目标本体）。 */
    public void setRadius(double radius) {
        this.radius = (Double.isFinite(radius) && radius > 0.0) ? radius : 0.0;
    }

    /** 是否直接走到目标本体（忽略半径）。 */
    public boolean isInto() {
        return this.into;
    }

    /** 设置为 {@code true} 时直接走到目标本体（{@link GoalBlock}），忽略半径。 */
    public void setInto(boolean into) {
        this.into = into;
    }

    /** 寻路计算失败时是否放弃跟随（默认 {@code false}）。 */
    public boolean isAbortOnCalcFailed() {
        return this.abortOnCalcFailed;
    }

    /** 设置寻路计算失败时是否放弃跟随。 */
    public void setAbortOnCalcFailed(boolean abortOnCalcFailed) {
        this.abortOnCalcFailed = abortOnCalcFailed;
    }

    // ---------------------------------------------------------------- 查询

    /** 是否正在跟随（已设置回调）。 */
    public boolean isFollowing() {
        return this.targetSupplier != null;
    }

    /** 跟随目标实体 id；未指定时为 -1。 */
    public int getFollowTargetId() {
        return this.targetEntityId;
    }

    /** 最近一次生成的目标（可能为 {@code null}）。 */
    public Goal getCurrentGoal() {
        return this.currentGoal;
    }

    /** 最近一次看到的目标位置（可能为 {@code null}）。 */
    public BlockPos getLastTargetPos() {
        return this.lastTargetPos;
    }

    // ---------------------------------------------------------------- PathProcess

    @Override
    public boolean isActive() {
        return this.targetSupplier != null && this.targetSupplier.get() != null;
    }

    @Override
    public String displayName() {
        if (this.targetSupplier == null) {
            return "跟随（未激活）";
        }
        String who = this.targetEntityId >= 0 ? "实体#" + this.targetEntityId : "目标";
        if (this.lastTargetPos == null) {
            return "跟随 " + who;
        }
        String base = "跟随 " + who + " (" + this.lastTargetPos.getX() + ", " + this.lastTargetPos.getY()
                + ", " + this.lastTargetPos.getZ() + ")";
        return this.radius > 0.0 && !this.into ? base + " 半径 " + this.radius : base;
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (this.targetSupplier == null) {
            return null;
        }
        BlockPos targetPos = this.targetSupplier.get();
        if (targetPos == null) {
            onLostControl(); // 目标丢失
            return new PathingCommand(null, PathingCommandType.CANCEL);
        }
        this.lastTargetPos = targetPos;

        Goal goal;
        if (this.into || this.radius <= 0.0) {
            goal = new GoalBlock(targetPos.getX(), targetPos.getY(), targetPos.getZ());
        } else {
            goal = new GoalNear(targetPos.getX(), targetPos.getY(), targetPos.getZ(), this.radius);
        }
        this.currentGoal = goal;

        if (calcFailed && this.abortOnCalcFailed) {
            onLostControl();
            return new PathingCommand(null, PathingCommandType.CANCEL);
        }
        return new PathingCommand(goal, PathingCommandType.REVALIDATE_GOAL_AND_PATH);
    }

    @Override
    public void onLostControl() {
        this.targetSupplier = null;
        this.targetEntityId = -1;
        this.currentGoal = null;
        this.lastTargetPos = null;
    }

    @Override
    public String toString() {
        return "FollowProcess{entityId=" + this.targetEntityId + ", radius=" + this.radius
                + ", into=" + this.into + ", goal=" + this.currentGoal + "}";
    }
}
