package com.autobridge.control;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import com.autobridge.core.FreeCamera;
import com.autobridge.core.InputArbiter;
import com.autobridge.api.Services;

/**
 * 外部 AI（MCP）直接控制玩家移动/跳跃的输入层。
 *
 * <p>只写 {@link com.autobridge.core.InputArbiter} 和原版跳跃键，不碰 {@code Input} 本身。
 * 每 tick 在 {@code PathController} 之后执行，因此与寻路不会同时生效。</p>
 */
public final class AiControl {

    private static boolean forward;
    private static boolean backward;
    private static boolean left;
    private static boolean right;
    private static boolean jumpIntent;
    private static int jumpTicksLeft;
    private static boolean aiJumpPressed;

    private AiControl() {
    }

    public static void setIntent(boolean forward, boolean backward, boolean left, boolean right, boolean jump) {
        AiControl.forward = forward;
        AiControl.backward = backward;
        AiControl.left = left;
        AiControl.right = right;
        AiControl.jumpIntent = jump;
    }

    public static void jumpFor(int ticks) {
        jumpTicksLeft = Math.max(jumpTicksLeft, ticks);
    }

    public static void clearIntent(MinecraftClient client) {
        forward = false;
        backward = false;
        left = false;
        right = false;
        jumpIntent = false;
        jumpTicksLeft = 0;
        if (client != null) {
            releaseJump(client);
        }
        if (!Services.pathing().isBusy()) {
            com.autobridge.core.InputArbiter.clearMovement();
        }
    }

    public static void releaseJump(MinecraftClient client) {
        if (client == null) {
            aiJumpPressed = false;
            return;
        }
        if (aiJumpPressed) {
            client.options.jumpKey.setPressed(false);
            aiJumpPressed = false;
        }
    }

    public static boolean isForward() {
        return forward;
    }

    public static boolean isBackward() {
        return backward;
    }

    public static boolean isLeft() {
        return left;
    }

    public static boolean isRight() {
        return right;
    }

    public static boolean isJumpIntent() {
        return jumpIntent || jumpTicksLeft > 0;
    }

    public static int getJumpTicksLeft() {
        return jumpTicksLeft;
    }

    public static void tick(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) {
            clearIntent(client);
            return;
        }
        boolean blocked = ControlBridge.isPaused() || client.currentScreen != null
                || com.autobridge.core.FreeCamera.isActive();
        if (blocked) {
            releaseJump(client);
            if (!Services.pathing().isBusy()) {
                com.autobridge.core.InputArbiter.clearMovement();
            }
            return;
        }
        if (Services.pathing().isBusy()) {
            // 寻路接管移动：清掉直接移动意图，避免寻路结束后残留
            forward = false;
            backward = false;
            left = false;
            right = false;
            jumpIntent = false;
            jumpTicksLeft = 0;
            releaseJump(client);
            return;
        }

        double yawRad = Math.toRadians(player.getYaw());
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double wx = 0.0D;
        double wz = 0.0D;
        if (forward) {
            wx += forwardX;
            wz += forwardZ;
        }
        if (backward) {
            wx -= forwardX;
            wz -= forwardZ;
        }
        if (right) {
            wx += rightX;
            wz += rightZ;
        }
        if (left) {
            wx -= rightX;
            wz -= rightZ;
        }
        double len = Math.hypot(wx, wz);
        if (len > 1.0D) {
            wx /= len;
            wz /= len;
        }
        if (len > 1.0E-4D) {
            com.autobridge.core.InputArbiter.setMovement((float) wx, (float) wz);
        } else {
            com.autobridge.core.InputArbiter.clearMovement();
        }

        boolean wantJump = jumpIntent || jumpTicksLeft > 0;
        if (jumpTicksLeft > 0) {
            jumpTicksLeft--;
        }
        updateJumpKey(client, wantJump);
    }

    private static void updateJumpKey(MinecraftClient client, boolean wantJump) {
        if (wantJump) {
            if (!aiJumpPressed && !client.options.jumpKey.isPressed()) {
                client.options.jumpKey.setPressed(true);
                aiJumpPressed = true;
            }
        } else {
            releaseJump(client);
        }
    }
}
