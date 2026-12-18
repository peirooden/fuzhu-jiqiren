package com.autobridge.core;

import com.autobridge.mixin.EntityAccessor;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;

/**
 * 寻路/交互瞄准的连续时间平滑器。
 *
 * <p>模型：二阶临界阻尼弹簧（ζ=1）+ 目标角速度低通前馈，再对加速度与加加速度（jerk）做 S 曲线限幅。
 * 状态按渲染帧/客户端 tick 的真实 dt 推进（不按固定 20tps 步长、也不限制每 tick 最大角度），
 * 直接写玩家 yaw/pitch 及 prevYaw/prevPitch，避免只在 20Hz 跳变造成卡顿感。</p>
 *
 * <p>当需要精确物理控制俯仰（游泳水线控制）时使用 {@link #setYawTargetNoPitch(float)}，
 * 由调用方直接写 pitch；其余移动和挖掘/放置/开门瞄准使用 {@link #setTarget(float, float)}。</p>
 */
public final class SmoothAim {

    // 水平转向：临界阻尼弹簧 + 前馈，加速度/jerk 限幅
    private static final double YAW_OMEGA = 15.0D;
    private static final double YAW_ACCEL_MAX = 4000.0D;
    private static final double YAW_JERK_MAX = 120000.0D;
    private static final double YAW_VEL_MAX = 1600.0D;
    private static final double YAW_FF_TAU = 0.06D;
    private static final double YAW_FF_MAX = 260.0D;
    private static final double YAW_FF_JUMP_DEG = 25.0D;

    // 俯仰稍慢、更柔
    private static final double PITCH_OMEGA = 11.0D;
    private static final double PITCH_ACCEL_MAX = 2000.0D;
    private static final double PITCH_JERK_MAX = 60000.0D;
    private static final double PITCH_VEL_MAX = 700.0D;
    private static final double PITCH_FF_TAU = 0.08D;
    private static final double PITCH_FF_MAX = 180.0D;
    private static final double PITCH_FF_JUMP_DEG = 25.0D;

    private static final double TARGET_DT_MIN = 0.01D;
    private static final double TARGET_DT_MAX = 0.15D;
    private static final double FRAME_DT_MIN = 0.0005D;
    private static final double FRAME_DT_MAX = 0.05D;
    private static final long IDLE_RELEASE_NANOS = 1_500_000_000L;

    private static boolean active;
    private static boolean yawSmooth = true;
    private static boolean pitchSmooth = true;

    private static long lastStepNanos;
    private static long lastTargetNanos;
    private static long yawTargetChangeNanos;
    private static long pitchTargetChangeNanos;

    private static double yaw;
    private static double pitch;
    private static double yawVel;
    private static double pitchVel;
    private static double yawAcc;
    private static double pitchAcc;

    private static double targetYaw;
    private static double targetPitch;
    private static double targetYawVel;
    private static double targetPitchVel;

    private SmoothAim() {
    }

    /** 同时平滑 yaw 和 pitch（移动看路、挖掘、放置、开门）。 */
    public static void setTarget(float targetYawDeg, float targetPitchDeg) {
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        if (!pitchSmooth) {
            pitch = player.getPitch();
            pitchVel = 0.0D;
            pitchAcc = 0.0D;
            targetPitch = MathHelper.clamp(pitch, -90.0D, 90.0D);
            targetPitchVel = 0.0D;
            pitchTargetChangeNanos = now;
            pitchSmooth = true;
        }
        yawSmooth = true;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetPitch = MathHelper.clamp(targetPitchDeg, -90.0F, 90.0F);
            targetYawVel = 0.0D;
            targetPitchVel = 0.0D;
            yawTargetChangeNanos = now;
            pitchTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
            updatePitchTarget(targetPitchDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 只平滑 yaw，不改写俯仰（跑酷/下落等保持既有俯仰状态）。 */
    public static void setYawTarget(float targetYawDeg) {
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        yawSmooth = true;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetYawVel = 0.0D;
            yawTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 只平滑 yaw；俯仰由调用方直接逐 tick 控制（游泳水线/垂直物理），平滑器不再写 pitch。 */
    public static void setYawTargetNoPitch(float targetYawDeg) {
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        yawSmooth = true;
        pitchSmooth = false;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetYawVel = 0.0D;
            yawTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 释放平滑器（停止寻路/进入自由相机/手动改视角时调用），不再覆盖玩家朝向。 */
    public static void reset() {
        active = false;
        yawVel = 0.0D;
        pitchVel = 0.0D;
        yawAcc = 0.0D;
        pitchAcc = 0.0D;
        targetYawVel = 0.0D;
        targetPitchVel = 0.0D;
    }

    public static boolean isActive() {
        return active;
    }

    /** 当前平滑后的实际朝向是否已经对准目标（yaw、pitch 误差均不超过 toleranceDeg）。 */
    public static boolean isAimed(float toleranceDeg) {
        if (!active || currentPlayer() == null) {
            return true;
        }
        if (yawSmooth && Math.abs(MathHelper.wrapDegrees(targetYaw - yaw)) > toleranceDeg) {
            return false;
        }
        if (pitchSmooth && Math.abs(targetPitch - pitch) > toleranceDeg) {
            return false;
        }
        return true;
    }

    /** 每个渲染帧 + 客户端 tick 调用；用真实经过时间推进弹簧，输出写到玩家实体。 */
    public static void update() {
        if (!active) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        ClientPlayerEntity player = currentPlayer();
        if (player == null || client == null || client.world == null || FreeCamera.isActive()) {
            reset();
            return;
        }
        long now = System.nanoTime();
        if (now - lastTargetNanos > IDLE_RELEASE_NANOS) {
            active = false;
            return;
        }
        double dt = (now - lastStepNanos) / 1_000_000_000.0D;
        lastStepNanos = now;
        if (dt < FRAME_DT_MIN) {
            return;
        }
        if (dt > FRAME_DT_MAX) {
            dt = FRAME_DT_MAX;
        }
        if (yawSmooth) {
            stepYaw(dt);
        }
        if (pitchSmooth) {
            stepPitch(dt);
        }
        apply(player);
    }

    private static ClientPlayerEntity currentPlayer() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null || FreeCamera.isActive()) {
            return null;
        }
        return client.player;
    }

    private static void activate(ClientPlayerEntity player, long now) {
        active = true;
        yaw = MathHelper.wrapDegrees(player.getYaw());
        pitch = MathHelper.clamp(player.getPitch(), -90.0F, 90.0F);
        yawVel = 0.0D;
        pitchVel = 0.0D;
        yawAcc = 0.0D;
        pitchAcc = 0.0D;
        targetYaw = yaw;
        targetPitch = pitch;
        targetYawVel = 0.0D;
        targetPitchVel = 0.0D;
        yawSmooth = true;
        pitchSmooth = true;
        lastStepNanos = now;
        lastTargetNanos = now;
        yawTargetChangeNanos = now;
        pitchTargetChangeNanos = now;
    }

    private static void updateYawTarget(float newTargetDeg, long now) {
        double newTarget = MathHelper.wrapDegrees(newTargetDeg);
        double dtTarget = (now - yawTargetChangeNanos) / 1_000_000_000.0D;
        if (dtTarget < TARGET_DT_MIN) {
            targetYaw = newTarget;
            yawTargetChangeNanos = now;
            return;
        }
        dtTarget = Math.min(TARGET_DT_MAX, dtTarget);
        double d = MathHelper.wrapDegrees(newTarget - targetYaw);
        if (Math.abs(d) > YAW_FF_JUMP_DEG) {
            // 目标跳变（换节点 / 掉头 / 俯仰切瞄准）：不把跳变量当角速度前馈，否则会灌进上千°/s 的假速度并自转
            targetYawVel = 0.0D;
        } else {
            double rawVel = Math.abs(d) < 0.05D ? 0.0D : d / dtTarget;
            rawVel = clamp(rawVel, -YAW_FF_MAX, YAW_FF_MAX);
            double alpha = 1.0D - Math.exp(-dtTarget / YAW_FF_TAU);
            targetYawVel += (rawVel - targetYawVel) * alpha;
        }
        targetYaw = newTarget;
        yawTargetChangeNanos = now;
    }

    private static void updatePitchTarget(float newTargetDeg, long now) {
        double newTarget = MathHelper.clamp(newTargetDeg, -90.0D, 90.0D);
        double dtTarget = (now - pitchTargetChangeNanos) / 1_000_000_000.0D;
        if (dtTarget < TARGET_DT_MIN) {
            targetPitch = newTarget;
            pitchTargetChangeNanos = now;
            return;
        }
        dtTarget = Math.min(TARGET_DT_MAX, dtTarget);
        double d = newTarget - targetPitch;
        if (Math.abs(d) > PITCH_FF_JUMP_DEG) {
            targetPitchVel = 0.0D;
        } else {
            double rawVel = Math.abs(d) < 0.05D ? 0.0D : d / dtTarget;
            rawVel = clamp(rawVel, -PITCH_FF_MAX, PITCH_FF_MAX);
            double alpha = 1.0D - Math.exp(-dtTarget / PITCH_FF_TAU);
            targetPitchVel += (rawVel - targetPitchVel) * alpha;
        }
        targetPitch = newTarget;
        pitchTargetChangeNanos = now;
    }

    private static void stepYaw(double dt) {
        double err = MathHelper.wrapDegrees(targetYaw - yaw);
        if (Math.abs(err) < 0.01D && Math.abs(yawVel) < 0.05D && Math.abs(targetYawVel) < 0.2D) {
            yaw = targetYaw;
            yawVel = 0.0D;
            yawAcc = 0.0D;
            return;
        }
        double desiredAcc = YAW_OMEGA * YAW_OMEGA * err
                + 2.0D * YAW_OMEGA * (targetYawVel - yawVel);
        desiredAcc = clamp(desiredAcc, -YAW_ACCEL_MAX, YAW_ACCEL_MAX);
        double maxDeltaAcc = YAW_JERK_MAX * dt;
        yawAcc = clamp(yawAcc + clamp(desiredAcc - yawAcc, -maxDeltaAcc, maxDeltaAcc),
                -YAW_ACCEL_MAX, YAW_ACCEL_MAX);
        // 制动包络：速度不能超过在当前剩余角度内用最大加速度刹停的界限，防止冲过目标后绕圈
        double brakeCap = Math.min(YAW_VEL_MAX, Math.sqrt(2.0D * YAW_ACCEL_MAX * Math.abs(err)));
        yawVel = clamp(yawVel + yawAcc * dt, -brakeCap, brakeCap);
        yaw = MathHelper.wrapDegrees(yaw + yawVel * dt);
    }

    private static void stepPitch(double dt) {
        double err = targetPitch - pitch;
        if (Math.abs(err) < 0.01D && Math.abs(pitchVel) < 0.05D && Math.abs(targetPitchVel) < 0.2D) {
            pitch = targetPitch;
            pitchVel = 0.0D;
            pitchAcc = 0.0D;
            return;
        }
        double desiredAcc = PITCH_OMEGA * PITCH_OMEGA * err
                + 2.0D * PITCH_OMEGA * (targetPitchVel - pitchVel);
        desiredAcc = clamp(desiredAcc, -PITCH_ACCEL_MAX, PITCH_ACCEL_MAX);
        double maxDeltaAcc = PITCH_JERK_MAX * dt;
        pitchAcc = clamp(pitchAcc + clamp(desiredAcc - pitchAcc, -maxDeltaAcc, maxDeltaAcc),
                -PITCH_ACCEL_MAX, PITCH_ACCEL_MAX);
        double brakeCap = Math.min(PITCH_VEL_MAX, Math.sqrt(2.0D * PITCH_ACCEL_MAX * Math.abs(err)));
        pitchVel = clamp(pitchVel + pitchAcc * dt, -brakeCap, brakeCap);
        pitch += pitchVel * dt;
        if (pitch >= 90.0D) {
            pitch = 90.0D;
            if (pitchVel > 0.0D) {
                pitchVel = 0.0D;
            }
        } else if (pitch <= -90.0D) {
            pitch = -90.0D;
            if (pitchVel < 0.0D) {
                pitchVel = 0.0D;
            }
        }
    }

    private static void apply(ClientPlayerEntity player) {
        EntityAccessor accessor = (EntityAccessor) player;
        if (yawSmooth) {
            float outYaw = (float) MathHelper.wrapDegrees(yaw);
            accessor.autobridge$setPrevYaw(outYaw);
            accessor.autobridge$setYaw(outYaw);
            player.prevHeadYaw = outYaw;
            player.headYaw = outYaw;
            player.setHeadYaw(outYaw);
        }
        if (pitchSmooth) {
            float outPitch = (float) MathHelper.clamp(pitch, -90.0D, 90.0D);
            accessor.autobridge$setPrevPitch(outPitch);
            accessor.autobridge$setPitch(outPitch);
        }
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : Math.min(value, max);
    }
}
