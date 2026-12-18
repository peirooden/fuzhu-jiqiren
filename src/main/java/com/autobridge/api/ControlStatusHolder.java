package com.autobridge.api;

/**
 * 控制桥状态的注入点。
 *
 * <p>{@code ControlBridge} 是静态工具类，界面层通过本类读取状态，
 * 从而不必 import {@code com.autobridge.control}，打断 {@code ui} 与
 * {@code control} 的包级循环依赖。装配根初始化时注册实现。
 */
public final class ControlStatusHolder {

    private static volatile ControlStatus status;

    private ControlStatusHolder() {
    }

    public static void register(ControlStatus value) {
        status = value;
    }

    private static ControlStatus get() {
        ControlStatus current = status;
        if (current == null) {
            throw new IllegalStateException("ControlStatus 尚未注册");
        }
        return current;
    }

    public static boolean isEnabled() {
        ControlStatus s = status;
        return s != null && s.isEnabled();
    }

    public static boolean isRunning() {
        ControlStatus s = status;
        return s != null && s.isRunning();
    }

    public static boolean isPaused() {
        ControlStatus s = status;
        return s != null && s.isPaused();
    }

    public static String getUrl() {
        ControlStatus s = status;
        return s == null ? "" : s.getUrl();
    }

    public static void applyConfig() {
        get().applyConfig();
    }
}