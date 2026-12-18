package com.autobridge.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 全模组共享的日志器。
 *
 * <p>放在 {@code util} 叶子包里，让寻路、地图、界面等下层模块不必反向依赖装配根
 * {@code AutoBridgeClient}，从而打断它们之间的包级循环依赖。
 */
public final class Log {

    /** 模组统一日志器；名称与游戏日志中的前缀一致。 */
    public static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Special");

    /** 是否输出调试日志，由装配根按发行版设置。 */
    private static volatile boolean debugEnabled;

    private Log() {
    }

    public static void setDebugEnabled(boolean value) {
        debugEnabled = value;
    }

    /** 仅在调试开关打开时输出，避免热路径产生字符串拼接开销。 */
    public static void debug(String format, Object... args) {
        if (debugEnabled) {
            LOGGER.info(format, args);
        }
    }
}