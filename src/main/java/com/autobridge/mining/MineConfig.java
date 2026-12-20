package com.autobridge.mining;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Properties;
import java.util.Set;

/**
 * 区域挖掘模块的独立配置（保存在 config/autobridge_mining.properties）。
 *
 * <p>与寻路/搭路配置分开，模块内部自洽；UI 与控制桥都通过 {@link MineConfig} 读写。
 */
public final class MineConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Mining");

    private static final String FILE_NAME = "autobridge_mining.properties";

    public static final int MIN_RADIUS = 2;
    public static final int MAX_RADIUS = 32;
    public static final int MIN_GOAL_UPDATE_INTERVAL = 1;
    public static final int MAX_GOAL_UPDATE_INTERVAL = 100;
    public static final int MIN_MAX_ORE_LOCATIONS = 8;
    public static final int MAX_MAX_ORE_LOCATIONS = 256;
    public static final long MIN_DROP_LOITER_MS = 0L;
    public static final long MAX_DROP_LOITER_MS = 5000L;
    public static final int MIN_TARGET_TOLERANCE_XZ = 0;
    public static final int MAX_TARGET_TOLERANCE_XZ = 32;
    public static final double MIN_SEARCH_WEIGHT = 1.0D;
    public static final double MAX_SEARCH_WEIGHT = 10.0D;

    /** 以挖掘起点为中心的水平半径（格）。 */
    public static int radius = 12;

    /** 目标过滤模式。 */
    public static MineFilter.Mode mode = MineFilter.Mode.ORES;

    /** 矿石模式下选中的矿种（可单独选择或自由组合多选；默认全选）。 */
    public static final Set<MineOre> selectedOres = EnumSet.allOf(MineOre.class);

    /** 挖掉方块后是否自动走到附近拾取掉落物。 */
    public static boolean collectDrops = true;

    /** 目标列表刷新间隔（tick，Baritone mineGoalUpdateInterval）。 */
    public static int mineGoalUpdateInterval = 5;

    /** 就近选目标的水平容差（格）：水平距离在最近候选 + 容差内时，优先更高的 Y。 */
    public static int targetToleranceXZ = 8;

    /** 挖矿快速搜索的加权 A* 启发式权重（1.0 = 标准 A*，越大越偏向目标方向）。 */
    public static double miningSearchWeight = 3.0D;

    /** 最多同时记住的矿点数量（Baritone mineMaxOreLocationsCount）。 */
    public static int mineMaxOreLocationsCount = 64;

    /** 寻路失败时拉黑最近的矿点并继续，而不是直接结束（Baritone blacklistClosestOnFailure）。 */
    public static boolean blacklistClosestOnFailure = true;

    /** 是否扫描掉落物为拾取目标（Baritone mineScanDroppedItems）。 */
    public static boolean mineScanDroppedItems = true;

    /** 挖掉矿点后在该位置停留等待掉落物的时长（毫秒，Baritone mineDropLoiterDurationMSThanksLouca）。 */
    public static long mineDropLoiterDurationMs = 250L;

    /** 只挖暴露在空气/透明方块旁的矿石（Baritone allowOnlyExposedOres）。 */
    public static boolean allowOnlyExposedOres = false;

    /** 是否按周围矿点/空气合并竖向目标列（Baritone forceInternalMining）。 */
    public static boolean forceInternalMining = true;

    private MineConfig() {
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            LOGGER.info("[AutoBridge Mining] no mining config yet, writing defaults to {}", path);
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Mining] failed to read mining config, using defaults: {}", e.toString());
            return;
        }
        radius = clamp(readInt(props, "radius", radius), MIN_RADIUS, MAX_RADIUS);
        MineFilter.Mode parsed = MineFilter.Mode.tryParse(props.getProperty("mode"));
        if (parsed != null) {
            mode = parsed;
        }
        String oresRaw = props.getProperty("ores");
        if (oresRaw != null) {
            selectedOres.clear();
            for (String part : oresRaw.split(",")) {
                MineOre ore = MineOre.tryParse(part);
                if (ore != null) {
                    selectedOres.add(ore);
                }
            }
        }
        collectDrops = readBool(props, "collectDrops", collectDrops);
        mineGoalUpdateInterval = clamp(readInt(props, "mineGoalUpdateInterval", mineGoalUpdateInterval),
                MIN_GOAL_UPDATE_INTERVAL, MAX_GOAL_UPDATE_INTERVAL);
        mineMaxOreLocationsCount = clamp(readInt(props, "mineMaxOreLocationsCount", mineMaxOreLocationsCount),
                MIN_MAX_ORE_LOCATIONS, MAX_MAX_ORE_LOCATIONS);
        targetToleranceXZ = clamp(readInt(props, "targetToleranceXZ", targetToleranceXZ),
                MIN_TARGET_TOLERANCE_XZ, MAX_TARGET_TOLERANCE_XZ);
        miningSearchWeight = clamp(readDouble(props, "miningSearchWeight", miningSearchWeight),
                MIN_SEARCH_WEIGHT, MAX_SEARCH_WEIGHT);
        blacklistClosestOnFailure = readBool(props, "blacklistClosestOnFailure", blacklistClosestOnFailure);
        mineScanDroppedItems = readBool(props, "mineScanDroppedItems", mineScanDroppedItems);
        mineDropLoiterDurationMs = clamp(readLong(props, "mineDropLoiterDurationMs", mineDropLoiterDurationMs),
                MIN_DROP_LOITER_MS, MAX_DROP_LOITER_MS);
        allowOnlyExposedOres = readBool(props, "allowOnlyExposedOres", allowOnlyExposedOres);
        forceInternalMining = readBool(props, "forceInternalMining", forceInternalMining);
        LOGGER.info("[AutoBridge Mining] mining config loaded: radius={} mode={} ores={} collectDrops={} "
                        + "updateInterval={} maxOres={} toleranceXZ={} searchWeight={} blacklistClosest={} scanDrops={} loiterMs={} exposedOnly={} internalMining={}",
                radius, mode.id(), selectedOres.size(), collectDrops,
                mineGoalUpdateInterval, mineMaxOreLocationsCount, targetToleranceXZ, miningSearchWeight,
                blacklistClosestOnFailure,
                mineScanDroppedItems, mineDropLoiterDurationMs, allowOnlyExposedOres, forceInternalMining);
        save();
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("radius", String.valueOf(radius));
        props.setProperty("mode", mode.id());
        props.setProperty("ores", selectedOresCsv());
        props.setProperty("collectDrops", String.valueOf(collectDrops));
        props.setProperty("mineGoalUpdateInterval", String.valueOf(mineGoalUpdateInterval));
        props.setProperty("mineMaxOreLocationsCount", String.valueOf(mineMaxOreLocationsCount));
        props.setProperty("targetToleranceXZ", String.valueOf(targetToleranceXZ));
        props.setProperty("miningSearchWeight", String.valueOf(miningSearchWeight));
        props.setProperty("blacklistClosestOnFailure", String.valueOf(blacklistClosestOnFailure));
        props.setProperty("mineScanDroppedItems", String.valueOf(mineScanDroppedItems));
        props.setProperty("mineDropLoiterDurationMs", String.valueOf(mineDropLoiterDurationMs));
        props.setProperty("allowOnlyExposedOres", String.valueOf(allowOnlyExposedOres));
        props.setProperty("forceInternalMining", String.valueOf(forceInternalMining));
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - area mining settings");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Mining] failed to write mining config: {}", e.toString());
        }
    }

    private static String selectedOresCsv() {
        StringBuilder sb = new StringBuilder();
        for (MineOre ore : MineOre.values()) {
            if (selectedOres.contains(ore)) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(ore.id());
            }
        }
        return sb.toString();
    }

    public static void cycleMode() {
        mode = mode == MineFilter.Mode.ORES ? MineFilter.Mode.ALL : MineFilter.Mode.ORES;
        save();
    }

    public static void toggleAllBlocksMode() {
        mode = mode == MineFilter.Mode.ALL ? MineFilter.Mode.ORES : MineFilter.Mode.ALL;
        save();
    }

    public static void setMode(MineFilter.Mode value) {
        if (value != null && mode != value) {
            mode = value;
            save();
        }
    }

    public static void toggleOre(MineOre ore) {
        if (ore == null) {
            return;
        }
        if (!selectedOres.remove(ore)) {
            selectedOres.add(ore);
        }
        save();
    }

    public static void selectOnlyOre(MineOre ore) {
        if (ore == null) {
            return;
        }
        selectedOres.clear();
        selectedOres.add(ore);
        save();
    }

    public static void selectAllOres() {
        selectedOres.addAll(EnumSet.allOf(MineOre.class));
        save();
    }

    public static void clearOres() {
        selectedOres.clear();
        save();
    }

    public static boolean hasSelectedOres() {
        return !selectedOres.isEmpty();
    }

    public static MineFilter buildFilter() {
        return MineFilter.of(mode, selectedOres);
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean readBool(Properties props, String key, boolean fallback) {
        String raw = props.getProperty(key);
        return raw == null ? fallback : Boolean.parseBoolean(raw.trim());
    }

    private static int readInt(Properties props, String key, int fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Mining] bad {} in mining config, keeping {}", key, fallback);
            return fallback;
        }
    }

    private static long readLong(Properties props, String key, long fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Mining] bad {} in mining config, keeping {}", key, fallback);
            return fallback;
        }
    }

    public static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double readDouble(Properties props, String key, double fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Mining] bad {} in mining config, keeping {}", key, fallback);
            return fallback;
        }
    }
}
