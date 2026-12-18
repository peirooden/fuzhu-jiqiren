package com.autobridge.api;

import net.minecraft.client.gui.screen.Screen;

/**
 * 界面回调：让下层模块请求打开界面，而不必反向依赖 {@code com.autobridge.ui}。
 *
 * <p>由装配根 {@code AutoBridgeClient} 注册实现；未注册时调用返回 {@code null}。
 */
public final class ScreenOpener {

    /** 打开界面工厂。 */
    public interface Opener {
        /** 创建寻路控制台界面；{@code page} 为初始分页。 */
        Screen createPathingPanel(int page);
    }

    private static volatile Opener opener;

    private ScreenOpener() {
    }

    public static void register(Opener value) {
        opener = value;
    }

    /** 返回寻路控制台实例；没有注册实现时返回 {@code null}。 */
    public static Screen createPathingPanel(int page) {
        Opener current = opener;
        return current == null ? null : current.createPathingPanel(page);
    }
}