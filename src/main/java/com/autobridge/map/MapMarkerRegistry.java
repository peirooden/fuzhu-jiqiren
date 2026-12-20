package com.autobridge.map;

import net.minecraft.client.gui.screen.Screen;

import java.util.ArrayList;
import java.util.List;

/** 地图自定义标记扩展点：功能模块注册 Provider，地图层只负责投影绘制与转发右键。 */
public final class MapMarkerRegistry {

    public record Marker(int blockX, int blockZ, String label, boolean highlighted, Object payload) {
    }

    public interface Provider {
        List<Marker> markers(String dimension);

        boolean onRightClick(Marker marker, Screen parent);
    }

    private static final List<Provider> PROVIDERS = new ArrayList<>();

    private MapMarkerRegistry() {
    }

    public static void register(Provider provider) {
        if (provider != null && !PROVIDERS.contains(provider)) {
            PROVIDERS.add(provider);
        }
    }

    public static List<Marker> markers(String dimension) {
        List<Marker> out = new ArrayList<>();
        if (dimension == null) {
            return out;
        }
        for (Provider provider : PROVIDERS) {
            List<Marker> markers = provider.markers(dimension);
            if (markers != null) {
                out.addAll(markers);
            }
        }
        return out;
    }

    public static boolean handleRightClick(Marker marker, Screen parent) {
        if (marker == null) {
            return false;
        }
        for (Provider provider : PROVIDERS) {
            if (provider.onRightClick(marker, parent)) {
                return true;
            }
        }
        return false;
    }
}
