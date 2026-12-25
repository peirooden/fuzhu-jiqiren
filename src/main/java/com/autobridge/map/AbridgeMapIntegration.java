package com.autobridge.map;

import cn.net.rms.abridgemap.AbridgeMapClient;
import cn.net.rms.abridgemap.mc.input.KeybindAction;
import cn.net.rms.abridgemap.mc.ui.screen.AbridgeMapScreenActions;
import com.autobridge.config.PathingConfig;
import com.google.gson.JsonObject;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** AbridgeMap 全屏地图与 AutoBridge 控制桥 / 面板之间的适配门面。 */
public final class AbridgeMapIntegration {

    private AbridgeMapIntegration() {
    }

    /** AutoBridgeClient 已显式调用 AbridgeMapClient#onInitializeClient，这里不需要额外注册。 */
    public static void onInitialize() {
    }

    public static boolean openMap() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return false;
        }
        try {
            if (AbridgeMapScreenActions.isMapOpen()) {
                return true;
            }
            if (!PathingConfig.showMinimap) {
                ClientPlayerEntity player = client.player;
                if (player != null) {
                    player.sendMessage(Text.literal("地图入口已关闭（在 AutoBridge 设置中启用）"), true);
                }
                return false;
            }
            AbridgeMapClient abridgemap = AbridgeMapClient.get();
            if (abridgemap == null || abridgemap.keybinds() == null) {
                return false;
            }
            return abridgemap.keybinds().trigger(KeybindAction.OPEN_MAP);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 当前配置的“打开地图”键位名称；未绑定或地图服务未就绪时返回空串。 */
    public static String openMapKeyDisplayName() {
        try {
            AbridgeMapClient abridgemap = AbridgeMapClient.get();
            if (abridgemap == null || abridgemap.keybinds() == null) {
                return "";
            }
            String name = abridgemap.keybinds().openMapKeyDisplayName();
            return name == null ? "" : name;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 当前按键事件是否匹配已配置（可在原版控制中修改）的打开地图键位。 */
    public static boolean matchesOpenMapKey(int keyCode, int scanCode) {
        try {
            AbridgeMapClient abridgemap = AbridgeMapClient.get();
            return abridgemap != null && abridgemap.keybinds() != null
                    && abridgemap.keybinds().matchesOpenMapKey(keyCode, scanCode);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 地图设置页已迁移到白紫 UI：AbridgeMap 自带的地图设置界面已删除，这里保留空实现只为兼容
     * 旧调用点（面板上的“打开 AbridgeMap 地图设置”入口应改走白紫设置页）。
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
            AbridgeMapClient abridgemap = AbridgeMapClient.get();
            if (abridgemap == null || abridgemap.chunkCapture() == null) {
                return;
            }
            abridgemap.chunkCapture().markDirty(pos.getX() >> 4, pos.getZ() >> 4);
        } catch (RuntimeException e) {
            // 地图服务尚未初始化或已关闭时静默忽略
        }
    }

    public static void handleMapAction(int button) {
        try {
            switch (button) {
                case 0 -> AbridgeMapScreenActions.centerOnPlayer();
                case 1 -> AbridgeMapScreenActions.toggleDisplayMode();
                case 2 -> AbridgeMapScreenActions.toggleChunkGrid();
                case 3 -> AbridgeMapScreenActions.cycleZoom();
                case 4 -> AbridgeMapScreenActions.toggleRadar();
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
            JsonObject stats = AbridgeMapScreenActions.statsJson();
            return stats != null ? stats : new JsonObject();
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }
}
