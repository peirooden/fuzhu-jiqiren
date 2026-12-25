package com.autobridge.supply;

import com.autobridge.map.MapMarkerRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;

import java.util.ArrayList;
import java.util.List;

/** 把已标记补给箱注册为地图标记：地图层不直接依赖补给模块。 */
public final class SupplyMapMarkers {

    private SupplyMapMarkers() {
    }

    public static void register() {
        MapMarkerRegistry.register(new MapMarkerRegistry.Provider() {
            @Override
            public List<MapMarkerRegistry.Marker> markers(String dimension) {
                List<MapMarkerRegistry.Marker> out = new ArrayList<>();
                MinecraftClient client = MinecraftClient.getInstance();
                SupplyConfig.tick(client);
                if (!SupplyConfig.showMapMarkers) {
                    return out;
                }
                for (int i = 0; i < SupplyConfig.CHESTS.size(); i++) {
                    SupplyConfig.SupplyChest chest = SupplyConfig.CHESTS.get(i);
                    if (!chest.dimension().equals(dimension)) {
                        continue;
                    }
                    out.add(new MapMarkerRegistry.Marker(
                            chest.pos().getX(), chest.pos().getZ(), chest.displayName(i),
                            SupplyChestCache.get(chest.dimension(), chest.pos()) != null, chest));
                }
                return out;
            }

            @Override
            public boolean onRightClick(MapMarkerRegistry.Marker marker, Screen parent) {
                if (marker == null || !(marker.payload() instanceof SupplyConfig.SupplyChest chest)) {
                    return false;
                }
                MinecraftClient client = MinecraftClient.getInstance();
                if (client == null) {
                    return false;
                }
                client.setScreen(new SupplyChestPreviewScreen(parent, chest));
                return true;
            }
        });
    }
}
