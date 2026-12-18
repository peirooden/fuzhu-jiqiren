package com.autobridge.api;

/**
 * 自动搭路模块对外暴露的接口。
 *
 * <p>寻路、HUD、控制桥、渲染 mixin 只需要读取搭路状态或请求停止，不引用
 * {@code com.autobridge.core.BridgeController} 的具体实现，从而避免
 * 寻路包与 {@code core} 包互相依赖。
 */
public interface BridgingService {

    /** 是否已经接管（正在搭路）。 */
    boolean isBridging();

    /** 状态文本，供 HUD / 控制桥回报。 */
    String getStateText();

    /** 已确认放置成功的方块数。 */
    int getConfirmedPlaceCount();

    /** 实体旋转模式下的目标 yaw，渲染时用于对齐。 */
    float getSpinYaw();

    /** 实体旋转模式下的目标 pitch。 */
    float getSpinPitch();

    /** 由外部请求停止搭路；reason 会显示在状态文本里。 */
    void stopFromControl(String reason);
}