package com.autobridge.core;

/**
 * 寻路专用的「原版边缘钳制」开关。
 *
 * <h2>为什么需要它</h2>
 * 搭桥时身体必须探出方块边缘，侧面才可见（见 {@code PathExecutor} 的放置几何说明）。
 * 探出去而不掉下去，靠的是原版 {@code clipAtLedge()}。
 * <p>原版只在<b>潜行</b>时让 {@code clipAtLedge()} 返回 true。潜行的代价是速度掉到 30%，
 * 搭桥会变得很慢。
 *
 * <p>所以这里提供一个独立开关：由 {@code PlayerEntityClipMixin} 读取，
 * 让寻路在执行「走向边缘」这一步时，<b>不按潜行键也能获得边缘保护</b>，
 * 保持站立姿态与正常速度。
 *
 * <h2>与 {@code BridgeController} 的关系</h2>
 * 自动搭路（手动模式下蹲触发的那套）有自己的 {@code clampActive}，两者互不干扰：
 * 那个服务于「玩家自己走过去」的场景，这个服务于「寻路引擎驱动位移」的场景。
 * 任一为 true，{@code clipAtLedge()} 都返回 true。
 *
 * <h2>线程约定</h2>
 * 只在客户端主线程读写（寻路 tick 与玩家移动在同一个线程）。
 */
public final class LedgeClamp {

    /** 本 tick 是否请求边缘保护。由寻路执行器每 tick 重新设置。 */
    private static boolean active;

    private LedgeClamp() {
    }

    /** 请求/取消本 tick 的边缘保护。 */
    public static void setActive(boolean want) {
        active = want;
    }

    /** 当前是否请求边缘保护（供 mixin 读取）。 */
    public static boolean isActive() {
        return active;
    }

    /** 停止寻路时调用，确保不会残留。 */
    public static void reset() {
        active = false;
    }
}