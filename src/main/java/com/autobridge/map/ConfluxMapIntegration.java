package com.autobridge.map;

import cn.net.rms.confluxmap.ConfluxMapClient;
import cn.net.rms.confluxmap.mc.input.KeybindAction;
import cn.net.rms.confluxmap.mc.ui.screen.ConfluxMapScreenActions;
import com.autobridge.config.PathingConfig;
import com.google.gson.JsonObject;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** Conflux 全屏地图与 AutoBridge 控制桥 / 面板之间的适配门面。 */
public final class ConfluxMapIntegration {

    private ConfluxMapIntegration() {
    }

    /** AutoBridgeClient 已显式调用 ConfluxMapClient#onInitializeClient，这里不需要额外注册。 */
    public static void onInitialize() {
    }

    public static boolean openMap() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return false;
        }
        try {
            if (ConfluxMapScreenActions.isMapOpen()) {
                return true;
            }
            if (!PathingConfig.showMinimap) {
                ClientPlayerEntity player = client.player;
                if (player != null) {
                    player.sendMessage(Text.literal("地图入口已关闭（在 AutoBridge 设置中启用）"), true);
                }
                return false;
            }
            ConfluxMapClient conflux = ConfluxMapClient.get();
            if (conflux == null || conflux.keybinds() == null) {
                return false;
            }
            return conflux.keybinds().trigger(KeybindAction.OPEN_MAP);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 地图设置页已迁移到白紫 UI：Conflux 自带的地图设置界面已删除，这里保留空实现只为兼容
     * 旧调用点（面板上的“打开 Conflux 地图设置”入口应改走白紫设置页）。
     */
    @Deprecated
    public static void openSettings() {
    }

    public static void markBlockChanged(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return;
        }
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || world != client.world) {
                return;
            }
            ConfluxMapClient conflux = ConfluxMapClient.get();
            if (conflux == null || conflux.chunkCapture() == null) {
                return;
            }
            conflux.chunkCapture().markDirty(pos.getX() >> 4, pos.getZ() >> 4);
        } catch (RuntimeException e) {
            // 地图服务尚未初始化或已关闭时静默忽略
        }
    }

    public static void handleMapAction(int button) {
        try {
            switch (button) {
                case 0 -> ConfluxMapScreenActions.centerOnPlayer();
                case 1 -> ConfluxMapScreenActions.toggleDisplayMode();
                case 2 -> ConfluxMapScreenActions.toggleChunkGrid();
                case 3 -> ConfluxMapScreenActions.cycleZoom();
                case 4 -> ConfluxMapScreenActions.toggleRadar();
                case 5 -> {
                    PathingConfig.minimapPath = !PathingConfig.minimapPath;
                    PathingConfig.save();
                }
                case 6 -> {
                    PathingConfig.minimapShowStats = !PathingConfig.minimapShowStats;
                    PathingConfig.save();
                }
                default -> {
                }
            }
        } catch (RuntimeException e) {
            // 地图未打开或服务不可用时由 statsJson 返回空统计
        }
    }

    public static JsonObject statsJson() {
        try {
            JsonObject stats = ConfluxMapScreenActions.statsJson();
            return stats != null ? stats : new JsonObject();
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }
}
