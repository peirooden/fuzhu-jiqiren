package com.autobridge.core;

import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;

/**
 * 「玩家实体朝向」与「屏幕画面朝向」的分离状态。
 *
 * <p>实体朝向（player yaw/pitch）= 模组算出的低头瞄准角 —— 服务端看到的、准星射线读的都是它；
 * 屏幕画面（{@code Camera}）= 玩家的自由视角（{@link com.autobridge.mixin.CameraMixin} 覆盖）。
 * 鼠标增量改道到自由视角（{@link com.autobridge.mixin.MouseMixin}），
 * WASD 输入按自由视角投影回实体朝向的基（{@link com.autobridge.mixin.ClientPlayerEntityMixin}）。
 */
public final class CameraSplit {

    /** 与 Entity#changeLookDirection 内部一致：角度 = 鼠标增量 × 0.15。 */
    private static final float LOOK_SCALE = 0.15F;

    private static boolean splitActive;

    private static float freeYaw;
    private static float freePitch;

    private CameraSplit() {
    }

    public static void begin(ClientPlayerEntity player) {
        if (splitActive) {
            return;
        }
        freeYaw = player.getYaw();
        freePitch = player.getPitch();
        splitActive = true;
    }

    /** 退出接管：把实体朝向设回自由视角，避免视角差在这一瞬间“啪”地弹回。 */
    public static void end(ClientPlayerEntity player) {
        if (!splitActive) {
            return;
        }
        splitActive = false;
        player.setYaw(freeYaw);
        player.setPitch(freePitch);
    }

    public static void reset() {
        splitActive = false;
    }

    public static boolean isSplitActive() {
        return splitActive;
    }

    public static void addMouseDelta(double deltaX, double deltaY) {
        freePitch = MathHelper.clamp(freePitch + (float) deltaY * LOOK_SCALE, -90.0F, 90.0F);
        freeYaw += (float) deltaX * LOOK_SCALE;
    }

    public static float getFreeYaw() {
        return freeYaw;
    }

    public static float getFreePitch() {
        return freePitch;
    }

    /**
     * 改写移动速度：用自由视角把按键意图算成世界方向，再投影回实体朝向的基，
     * 写进原版真正用来算移动的 {@code forwardSpeed/sidewaysSpeed}。
     *
     * <p>刻意<b>不改 input 本身</b>：原版的疾跑判定（{@code isWalking()} 看
     * {@code input.movementForward >= 0.8}）仍看到玩家真实的“按着前进”，
     * 所以大陀螺下实体朝向怎么转都不会让疾跑失效、速度也不会掉。
     */
    public static void applyMovementOverride(ClientPlayerEntity player) {
        if (!splitActive) {
            return;
        }
        Input input = player.input;
        if (input == null) {
            return;
        }
        float f = input.movementForward;
        float s = input.movementSideways;
        if (f == 0.0F && s == 0.0F) {
            return;
        }
        double fr = Math.toRadians(freeYaw);
        double er = Math.toRadians(player.getYaw());
        double sinF = Math.sin(fr);
        double cosF = Math.cos(fr);
        double sinE = Math.sin(er);
        double cosE = Math.cos(er);

        double wx = -sinF * f + cosF * s;
        double wz = cosF * f + sinF * s;

        double nf = -wx * sinE + wz * cosE;
        double ns = wx * cosE + wz * sinE;

        player.forwardSpeed = (float) nf;
        player.sidewaysSpeed = (float) ns;
    }
}
