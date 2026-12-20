package com.autobridge.core;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.attribute.EntityAttributes;

/**
 * 移动速度写入仲裁：每 tick 只有一个来源能写 forwardSpeed / sidewaysSpeed。
 * 当前优先级：寻路（世界空间移动向量） > 视角分离的按键投影（自动搭路/手动）。
 */
public final class InputArbiter {

    private static boolean overrideActive = false;

    private static float worldX = 0.0F;

    private static float worldZ = 0.0F;

    private static boolean sprintRequested = false;

    private InputArbiter() {
    }

    /** 由寻路执行器设置本 tick 的世界空间移动向量（模长 0..1）。 */
    public static void setMovement(float wx, float wz) {
        overrideActive = true;
        worldX = wx;
        worldZ = wz;
    }

    /** 请求/取消本 tick 的自动疾跑（由寻路执行器设置；原版饥饿/碰撞限制仍然生效）。 */
    public static void setSprinting(boolean want) {
        sprintRequested = want;
    }

    public static boolean isSprintingRequested() {
        return sprintRequested;
    }

    /** 清除寻路对移动速度的接管，交还给 CameraSplit 或原版。 */
    public static void clearMovement() {
        overrideActive = false;
        worldX = 0.0F;
        worldZ = 0.0F;
        sprintRequested = false;
    }

    public static boolean hasMovementOverride() {
        return overrideActive;
    }

    /** 仅在 ClientPlayerEntityMixin 的 tickNewAi RETURN 调用。 */
    public static void applyMovement(ClientPlayerEntity player) {
        if (overrideActive) {
            // 世界空间向量直接写入 forwardSpeed/sidewaysSpeed，绕过了原版 input.tick 的潜行减速；
            // 这里按原版 PLAYER_SNEAKING_SPEED 属性补上，使潜行时的速度与手动潜行一致。
            double speedScale = 1.0D;
            if (player.isSneaking()) {
                speedScale = player.getAttributeValue(EntityAttributes.PLAYER_SNEAKING_SPEED);
                if (!Double.isFinite(speedScale) || speedScale <= 0.0D) {
                    speedScale = 0.3D;
                }
            }
            double wx = worldX * speedScale;
            double wz = worldZ * speedScale;
            double er = Math.toRadians(player.getYaw());
            double sinE = Math.sin(er);
            double cosE = Math.cos(er);
            double nf = -wx * sinE + wz * cosE;
            double ns = wx * cosE + wz * sinE;
            player.forwardSpeed = (float) nf;
            player.sidewaysSpeed = (float) ns;
            return;
        }
        if (CameraSplit.isSplitActive()) {
            CameraSplit.applyMovementOverride(player);
        }
    }
}
