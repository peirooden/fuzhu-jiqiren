package com.autobridge.visual;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 视觉增强模块（夜视 + 伽马值）的独立配置（config/autobridge_visual.properties）。
 *
 * <p>伽马值不再受原版亮度设置 0.0~1.0 的限制：参考 gamma-utils 的做法，
 * 用 Mixin 接管 {@code SimpleOption.getValue/setValue}（仅限 {@code options.gamma}），
 * 直接返回这里保存的强度值（1.0 = 原版“明亮”，15.0 = 同类模组的 1500% 上限）。
 */
public final class VisualConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Visual");
    private static final String FILE_NAME = "autobridge_visual.properties";
    /** 配置格式版本：旧版（无此字段）伽马被原版钳位在 0~1，升级后直接重置为拉满。 */
    private static final String SCHEMA_KEY = "gammaSchema";
    private static final int CURRENT_SCHEMA = 2;

    public static final double MIN_GAMMA = 0.0D;
    /** 伽马强度上限（1500%，与 gamma-utils 最大限制一致）。 */
    public static final double MAX_GAMMA = 15.0D;

    /** 夜视（全亮渲染）。 */
    public static boolean nightVision = true;

    /** 是否接管原版亮度选项（关闭后使用原版亮度值）。 */
    public static boolean gammaEnabled = true;

    /** 伽马强度（默认拉满）。 */
    public static double gamma = MAX_GAMMA;

    private VisualConfig() {
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Visual] failed to read visual config, using defaults: {}", e.toString());
            return;
        }
        int schema = readInt(props, SCHEMA_KEY, 0);
        nightVision = readBool(props, "nightVision", nightVision);
        gammaEnabled = readBool(props, "gammaEnabled", gammaEnabled);
        if (schema < CURRENT_SCHEMA) {
            // 旧配置的伽马范围最大 1.0（等于原版拉满，暗处没有明显效果），升级后重置为拉满。
            gamma = MAX_GAMMA;
        } else {
            gamma = clamp(readDouble(props, "gamma", gamma), MIN_GAMMA, MAX_GAMMA);
        }
        LOGGER.info("[AutoBridge Visual] visual config loaded: nightVision={} gammaEnabled={} gamma={}",
                nightVision, gammaEnabled, gamma);
        save();
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty(SCHEMA_KEY, String.valueOf(CURRENT_SCHEMA));
        props.setProperty("nightVision", String.valueOf(nightVision));
        props.setProperty("gammaEnabled", String.valueOf(gammaEnabled));
        props.setProperty("gamma", String.valueOf(gamma));
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - visual settings (night vision / gamma)");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Visual] failed to write visual config: {}", e.toString());
        }
    }

    public static double clamp(double value, double min, double max) {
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
            return fallback;
        }
    }

    private static double readDouble(Properties props, String key, double fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Visual] bad {} in visual config, keeping {}", key, fallback);
            return fallback;
        }
    }
}
