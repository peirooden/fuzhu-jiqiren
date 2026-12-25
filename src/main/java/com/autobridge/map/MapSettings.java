package com.autobridge.map;

import cn.net.rms.abridgemap.AbridgeMapClient;
import cn.net.rms.abridgemap.core.config.AbridgeMapConfig;
import cn.net.rms.abridgemap.core.loadstate.FullscreenDisplayMode;
import com.autobridge.config.PathingConfig;

/**
 * 白紫设置页与地图配置之间的唯一适配层。
 *
 * <p>只暴露保留功能（基础地图、实体雷达、寻路叠加、结构标记、传送门标记）的设置，
 * 任何读写都经过 {@link AbridgeMapClient#config()} 与
 * {@link cn.net.rms.abridgemap.core.config.ConfigIo#save(AbridgeMapConfig)}，
 * 不暴露任何地图内部 Screen 或界面状态。</p>
 *
 * <p>全屏地图每帧直接读取同一个 {@link AbridgeMapConfig} 实例，所以这里修改字段并保存后
 * 重新打开（或已打开时下一帧）就立即生效，无需调用界面私有方法。</p>
 */
public final class MapSettings {

    private MapSettings() {
    }

    /** 地图配置是否已就绪（服务未初始化时为 false，各开关保持安全默认值）。 */
    public static boolean available() {
        return config() != null;
    }

    // ------------------------------------------------------------ 地图入口与叠加（PathingConfig）

    /** 地图入口（M 键 / 面板地图入口），保存在 PathingConfig.showMinimap。 */
    public static boolean mapEntryEnabled() {
        return PathingConfig.showMinimap;
    }

    public static void toggleMapEntry() {
        PathingConfig.showMinimap = !PathingConfig.showMinimap;
        PathingConfig.save();
    }

    /** 地图叠加当前寻路路径与目标标记。 */
    public static boolean pathOverlayEnabled() {
        return PathingConfig.minimapPath;
    }

    public static void togglePathOverlay() {
        PathingConfig.minimapPath = !PathingConfig.minimapPath;
        PathingConfig.save();
    }

    /** 地图显示 AutoBridge 性能统计。 */
    public static boolean statsOverlayEnabled() {
        return PathingConfig.minimapShowStats;
    }

    public static void toggleStatsOverlay() {
        PathingConfig.minimapShowStats = !PathingConfig.minimapShowStats;
        PathingConfig.save();
    }

    // ------------------------------------------------------------ 地图显示（AbridgeMapConfig）

    /** 全屏地图显示模式：false = 地形（TERRAIN），true = 群系（BIOME）。 */
    public static boolean biomeMode() {
        AbridgeMapConfig config = config();
        return config != null && config.fullscreenDisplayMode == FullscreenDisplayMode.BIOME;
    }

    public static String displayModeLabel() {
        return biomeMode() ? "群系" : "地形";
    }

    /** 在地形 / 群系之间切换显示模式（旧版 CHUNK_LOAD_STATE 视为地形）。 */
    public static void toggleDisplayMode() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.fullscreenDisplayMode = config.fullscreenDisplayMode == FullscreenDisplayMode.BIOME
                ? FullscreenDisplayMode.TERRAIN
                : FullscreenDisplayMode.BIOME;
        save(config);
    }

    /** 全屏地图区块网格。 */
    public static boolean chunkGridEnabled() {
        AbridgeMapConfig config = config();
        return config == null || config.fullmapChunkGrid;
    }

    public static void toggleChunkGrid() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.fullmapChunkGrid = !config.fullmapChunkGrid;
        save(config);
    }

    // ------------------------------------------------------------ 实体雷达

    public static boolean radarEnabled() {
        AbridgeMapConfig config = config();
        return config == null || config.radarEnabled;
    }

    public static void toggleRadar() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.radarEnabled = !config.radarEnabled;
        save(config);
    }

    public static boolean radarShowPlayers() {
        AbridgeMapConfig config = config();
        return config == null || config.radarShowPlayers;
    }

    public static void toggleRadarShowPlayers() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.radarShowPlayers = !config.radarShowPlayers;
        save(config);
    }

    public static boolean radarShowHostile() {
        AbridgeMapConfig config = config();
        return config == null || config.radarShowHostile;
    }

    public static void toggleRadarShowHostile() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.radarShowHostile = !config.radarShowHostile;
        save(config);
    }

    public static boolean radarShowPassive() {
        AbridgeMapConfig config = config();
        return config == null || config.radarShowPassive;
    }

    public static void toggleRadarShowPassive() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.radarShowPassive = !config.radarShowPassive;
        save(config);
    }

    public static boolean radarShowOther() {
        AbridgeMapConfig config = config();
        return config == null || config.radarShowOther;
    }

    public static void toggleRadarShowOther() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.radarShowOther = !config.radarShowOther;
        save(config);
    }

    // ------------------------------------------------------------ 结构标记

    /** 全屏地图可能存在的结构标记（predictionShowStructures）。 */
    public static boolean structureMarkersEnabled() {
        AbridgeMapConfig config = config();
        return config == null || config.predictionShowStructures;
    }

    public static void toggleStructureMarkers() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.predictionShowStructures = !config.predictionShowStructures;
        save(config);
    }

    // ------------------------------------------------------------ 传送门标记

    /** 传送门标记总开关（下界传送门 / 末地传送门 / 末地折跃门）。 */
    public static boolean portalMarkersEnabled() {
        AbridgeMapConfig config = config();
        return config == null || config.portalMarkersEnabled;
    }

    public static void togglePortalMarkers() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.portalMarkersEnabled = !config.portalMarkersEnabled;
        save(config);
    }

    /** 传送门图标牌（关闭时只保留区块高亮）。 */
    public static boolean portalIconsEnabled() {
        AbridgeMapConfig config = config();
        return config == null || config.portalIconsEnabled;
    }

    public static void togglePortalIcons() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.portalIconsEnabled = !config.portalIconsEnabled;
        save(config);
    }

    /** 全屏地图显示下界传送门。 */
    public static boolean netherPortalsVisible() {
        AbridgeMapConfig config = config();
        return config == null || config.fullscreenNetherPortalsVisible;
    }

    public static void toggleNetherPortalsVisible() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.fullscreenNetherPortalsVisible = !config.fullscreenNetherPortalsVisible;
        save(config);
    }

    /** 全屏地图显示末地折跃门。 */
    public static boolean endGatewaysVisible() {
        AbridgeMapConfig config = config();
        return config == null || config.fullscreenEndGatewaysVisible;
    }

    public static void toggleEndGatewaysVisible() {
        AbridgeMapConfig config = config();
        if (config == null) {
            return;
        }
        config.fullscreenEndGatewaysVisible = !config.fullscreenEndGatewaysVisible;
        save(config);
    }

    // ------------------------------------------------------------ 内部读写

    private static AbridgeMapConfig config() {
        try {
            AbridgeMapClient client = AbridgeMapClient.get();
            return client == null ? null : client.config();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static void save(AbridgeMapConfig config) {
        try {
            AbridgeMapClient client = AbridgeMapClient.get();
            if (client != null && client.configIo() != null) {
                client.configIo().save(config);
            }
        } catch (RuntimeException | LinkageError e) {
            // 内存里的配置已经改好：地图打开时仍然立即生效，下一次保存会一起落盘。
        }
    }
}
