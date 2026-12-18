package com.autobridge.api;

/**
 * 跨模块服务的注册表，由装配根 {@code AutoBridgeClient} 在初始化时填充。
 *
 * <p>本类位于叶子包 {@code api}，自身不依赖任何其它模组包，因此上层模块引用它不会
 * 产生包级循环依赖。它只是把「谁实现了什么」这件事集中到一处，取代原先直接引用
 * {@code PathController.INSTANCE} 与 {@code AutoBridgeClient.CONTROLLER} 的做法。
 */
public final class Services {

    private static volatile PathingService pathing;

    private static volatile BridgingService bridging;

    private Services() {
    }

    public static void registerPathing(PathingService service) {
        pathing = service;
    }

    public static void registerBridging(BridgingService service) {
        bridging = service;
    }

    /** 寻路服务；未注册时抛出异常，说明装配根漏了注册。 */
    public static PathingService pathing() {
        PathingService current = pathing;
        if (current == null) {
            throw new IllegalStateException("PathingService 尚未注册");
        }
        return current;
    }

    /** 自动搭路服务；未注册时返回 {@code null}（搭路是可选能力）。 */
    public static BridgingService bridging() {
        return bridging;
    }

    /** 是否正在搭路；未注册搭路服务时视为否。 */
    public static boolean isBridging() {
        BridgingService current = bridging;
        return current != null && current.isBridging();
    }
}