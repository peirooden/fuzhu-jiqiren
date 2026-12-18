package com.autobridge.api;

/**
 * 控制桥（HTTP/MCP）对外的状态查询接口。
 *
 * <p>HUD 与设置界面只读这些状态，不直接引用 {@code com.autobridge.control.ControlBridge}，
 * 避免 {@code ui} 与 {@code control} 互相依赖。
 */
public interface ControlStatus {

    /** 控制桥是否启用。 */
    boolean isEnabled();

    /** 服务是否已成功监听。 */
    boolean isRunning();

    /** AI 是否已暂停。 */
    boolean isPaused();

    /** 当前监听地址，未运行时为占位文本。 */
    String getUrl();

    /** 把界面上的配置改动写回并应用。 */
    void applyConfig();
}