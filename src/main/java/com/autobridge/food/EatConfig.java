package com.autobridge.food;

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
 * 自动进食模块的独立配置（config/autobridge_eat.properties）。
 */
public final class EatConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Eat");
    private static final String FILE_NAME = "autobridge_eat.properties";

    public static final int MIN_THRESHOLD = 1;
    public static final int MAX_THRESHOLD = 19;

    public static boolean enabled = true;
    public static int threshold = 14;
    public static boolean allowHarmful = false;
    public static boolean allowInventorySwap = true;

    private EatConfig() {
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
            LOGGER.warn("[AutoBridge Eat] failed to read eat config, using defaults: {}", e.toString());
            return;
        }
        enabled = readBool(props, "enabled", enabled);
        threshold = clamp(readInt(props, "threshold", threshold), MIN_THRESHOLD, MAX_THRESHOLD);
        allowHarmful = readBool(props, "allowHarmful", allowHarmful);
        allowInventorySwap = readBool(props, "allowInventorySwap", allowInventorySwap);
        LOGGER.info("[AutoBridge Eat] eat config loaded: enabled={} threshold={} allowHarmful={} allowInventorySwap={}",
                enabled, threshold, allowHarmful, allowInventorySwap);
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("enabled", String.valueOf(enabled));
        props.setProperty("threshold", String.valueOf(threshold));
        props.setProperty("allowHarmful", String.valueOf(allowHarmful));
        props.setProperty("allowInventorySwap", String.valueOf(allowInventorySwap));
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - auto eat settings");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Eat] failed to write eat config: {}", e.toString());
        }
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
            LOGGER.warn("[AutoBridge Eat] bad {} in eat config, keeping {}", key, fallback);
            return fallback;
        }
    }
}
