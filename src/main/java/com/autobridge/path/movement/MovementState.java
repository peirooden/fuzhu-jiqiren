package com.autobridge.path.movement;

import java.util.EnumMap;
import java.util.Map;

/**
 * 单个 Movement 的可变执行状态（目标朝向、输入意图、状态机与失败信息），对齐 Soprano 的
 * {@code MovementState}，按本模组的输入架构（{@code InputArbiter}/{@code SmoothAim}/
 * {@code VanillaInteraction}）做了精简。
 *
 * <p>各 Movement 子类通过它记录本 tick 的状态与目标旋转；真正驱动输入仍沿用执行器现有的
 * {@code InputArbiter} / {@code SmoothAim} / {@code VanillaInteraction} API，保持既有行为不变。
 */
public final class MovementState {

    /** 输入意图分类（仅作状态记录/诊断，与真实按键解耦）。 */
    public enum Input {
        MOVE, SPRINT, JUMP, SNEAK, USE, BREAK
    }

    /** 目标旋转（对齐 Soprano {@code MovementState.MovementTarget}）。 */
    public static final class MovementTarget {

        public float yaw;
        public float pitch;
        private boolean hasRotation;
        private boolean forceRotations;

        public MovementTarget() {
        }

        public MovementTarget(float yaw, float pitch, boolean forceRotations) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.hasRotation = true;
            this.forceRotations = forceRotations;
        }

        public MovementTarget set(float yaw, float pitch, boolean forceRotations) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.hasRotation = true;
            this.forceRotations = forceRotations;
            return this;
        }

        public MovementTarget setYaw(float yaw) {
            this.yaw = yaw;
            this.hasRotation = true;
            return this;
        }

        public void clear() {
            this.yaw = 0.0F;
            this.pitch = 0.0F;
            this.hasRotation = false;
            this.forceRotations = false;
        }

        public boolean hasRotation() {
            return this.hasRotation;
        }

        public boolean hasToForceRotations() {
            return this.forceRotations;
        }
    }

    private MovementStatus status = MovementStatus.PREPPING;
    private final MovementTarget target = new MovementTarget();
    private final Map<Input, Boolean> inputState = new EnumMap<>(Input.class);
    private String failureReason;
    private boolean failureRecorded;
    private boolean failureHandled;
    private int tickCount;

    void beginTick() {
        this.tickCount++;
    }

    public MovementState setStatus(MovementStatus status) {
        this.status = status == null ? MovementStatus.PREPPING : status;
        return this;
    }

    public MovementStatus getStatus() {
        return this.status;
    }

    public MovementTarget getTarget() {
        return this.target;
    }

    public MovementState setTarget(float yaw, float pitch, boolean forceRotations) {
        this.target.set(yaw, pitch, forceRotations);
        return this;
    }

    public MovementState setYawTarget(float yaw) {
        this.target.setYaw(yaw);
        return this;
    }

    public MovementState setInput(Input input, boolean forced) {
        if (input != null) {
            this.inputState.put(input, forced);
        }
        return this;
    }

    public Map<Input, Boolean> getInputStates() {
        return this.inputState;
    }

    public void clearInputs() {
        this.inputState.clear();
    }

    public String getFailureReason() {
        return this.failureReason;
    }

    public MovementState fail(String reason) {
        this.failureReason = reason;
        this.status = MovementStatus.UNREACHABLE;
        return this;
    }

    public void markFailureRecorded() {
        this.failureRecorded = true;
    }

    public boolean isFailureRecorded() {
        return this.failureRecorded;
    }

    public void markFailureHandled() {
        this.failureHandled = true;
    }

    public boolean isFailureHandled() {
        return this.failureHandled;
    }

    public int getTickCount() {
        return this.tickCount;
    }

    void reset() {
        this.status = MovementStatus.PREPPING;
        this.target.clear();
        this.inputState.clear();
        this.failureReason = null;
        this.failureRecorded = false;
        this.failureHandled = false;
        this.tickCount = 0;
    }
}
