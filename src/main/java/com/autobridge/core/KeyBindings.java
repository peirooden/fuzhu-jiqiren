package com.autobridge.core;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * 寻路功能的按键绑定。
 *
 * <p>只在客户端初始化时调用一次 {@link #register()}。</p>
 */
public final class KeyBindings {

    public static final String CATEGORY = "category.autobridge.pathing";
    public static final String AI_CATEGORY = "category.autobridge.ai";

    /** 打开 / 关闭寻路面板（默认 ]）。 */
    public static KeyBinding panel;

    /** 前往准星所指方块的相邻位置（默认 V）。 */
    public static KeyBinding gotoCrosshair;

    /** 停止寻路（默认 Z）。 */
    public static KeyBinding stop;

    /** 跟随准星所指实体（默认未绑定）。 */
    public static KeyBinding followCrosshair;

    /** 自由相机选点（默认 F4）。 */
    public static KeyBinding freeCamera;

    /** 暂停/恢复 AI 控制（默认 K）。 */
    public static KeyBinding toggleAi;

    private KeyBindings() {
    }

    /** 注册全部按键（可重复调用，只注册一次）。 */
    public static void register() {
        if (panel != null) {
            return;
        }
        panel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.panel",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_BRACKET,
                CATEGORY));
        gotoCrosshair = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.goto_crosshair",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                CATEGORY));
        stop = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.stop",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_Z,
                CATEGORY));
        followCrosshair = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.follow_crosshair",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_UNKNOWN,
                CATEGORY));
        freeCamera = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.free_camera",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F4,
                CATEGORY));
        toggleAi = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobridge.toggle_ai",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                AI_CATEGORY));
    }
}
