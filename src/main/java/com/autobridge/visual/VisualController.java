package com.autobridge.visual;

/**
 * 视觉增强模块的运行期控制：为夜视/伽马 Mixin 提供开关状态。
 */
public final class VisualController {

    private VisualController() {
    }

    /** 夜视（全亮渲染）是否生效；由 {@code GameRendererMixin} / {@code LightmapTextureManagerMixin} 查询。 */
    public static boolean isNightVisionActive() {
        return VisualConfig.nightVision;
    }

    /** 是否接管原版亮度选项（options.gamma）；由 {@code SimpleOptionMixin} 查询。 */
    public static boolean isGammaActive() {
        return VisualConfig.gammaEnabled;
    }
}
