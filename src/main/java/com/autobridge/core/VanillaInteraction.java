package com.autobridge.core;

import com.autobridge.mixin.KeyBindingAccessor;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;

/**
 * 自动化交互（挖掘/放置/开门）的原版按键输入驱动。
 *
 * <p>自动流程不直接调用 {@code ClientPlayerInteractionManager}，而是在本 tick 声明
 * “想按住攻击键 / 使用键 / 让准星使用实体朝向”，等所有 START_CLIENT_TICK 监听器跑完后，
 * 由 {@link #applyTick(MinecraftClient)} 写入原版按键状态。随后 {@code MinecraftClient.tick}
 * 会先刷新 {@code crosshairTarget}，再执行原版 {@code handleInputEvents}，由原版
 * {@code doAttack}/{@code handleBlockBreaking}/{@code doItemUse} 完成发包、粒子、挥手与冷却。</p>
 */
public final class VanillaInteraction {

    private static boolean wantAttack;
    private static boolean wantUse;
    private static boolean wantEntityAim;

    private static boolean attackHeld;
    private static boolean useHeld;

    private VanillaInteraction() {
    }

    /** 每 tick 最先调用：清空本 tick 的请求。 */
    public static void beginTick() {
        wantAttack = false;
        wantUse = false;
        wantEntityAim = false;
    }

    /** 请求本 tick 按住原版攻击键（原版会处理首击与持续挖掘）。 */
    public static void wantAttack() {
        wantAttack = true;
    }

    /** 请求本 tick 按住原版使用键（原版 4 tick 冷却与交互结果挥手都在 doItemUse 里）。 */
    public static void wantUse() {
        wantUse = true;
    }

    /** 请求准星射线按实体朝向（平滑瞄准后的玩家朝向）计算，而不是自由视角。 */
    public static void wantEntityAimCrosshair() {
        wantEntityAim = true;
    }

    public static boolean isEntityAimCrosshairActive() {
        return wantEntityAim;
    }

    /** 用当前实体朝向立即刷新原版 crosshairTarget（与 MinecraftClient.tick 里的调用等价）。 */
    public static void refreshCrosshair(MinecraftClient client) {
        if (client != null && client.gameRenderer != null && client.player != null && client.world != null) {
            client.gameRenderer.updateCrosshairTarget(1.0F);
        }
    }

    /** 每 tick 最后调用：把本 tick 的请求落到原版按键状态上。 */
    public static void applyTick(MinecraftClient client) {
        if (client == null || client.options == null || client.player == null || client.world == null
                || client.currentScreen != null || FreeCamera.isActive()
                || client.player.isDead() || client.player.isSpectator()) {
            releaseKeys(client);
            return;
        }
        KeyBinding attackKey = client.options.attackKey;
        KeyBinding useKey = client.options.useKey;

        if (wantAttack) {
            if (!attackHeld) {
                attackHeld = true;
                attackKey.setPressed(true);
                KeyBindingAccessor accessor = (KeyBindingAccessor) attackKey;
                if (accessor.autobridge$getTimesPressed() == 0) {
                    accessor.autobridge$setTimesPressed(1);
                }
            } else if (!attackKey.isPressed()) {
                attackKey.setPressed(true);
            }
        } else if (attackHeld) {
            attackHeld = false;
            attackKey.setPressed(false);
        }

        if (wantUse) {
            if (!useHeld) {
                useHeld = true;
                useKey.setPressed(true);
            } else if (!useKey.isPressed()) {
                useKey.setPressed(true);
            }
        } else if (useHeld) {
            useHeld = false;
            useKey.setPressed(false);
        }
    }

    /** 立即松开自动化按下的按键并清空本 tick 请求（停止寻路/进入自由相机/手动操作时调用）。 */
    public static void reset(MinecraftClient client) {
        beginTick();
        releaseKeys(client);
    }

    /** 立即松开按键但保留本 tick 已声明的准星模式？这里统一清空，避免残留。 */
    public static void releaseNow(MinecraftClient client) {
        beginTick();
        releaseKeys(client);
    }

    private static void releaseKeys(MinecraftClient client) {
        if (client != null && client.options != null) {
            if (attackHeld) {
                client.options.attackKey.setPressed(false);
            }
            if (useHeld) {
                client.options.useKey.setPressed(false);
            }
        }
        attackHeld = false;
        useHeld = false;
    }
}
