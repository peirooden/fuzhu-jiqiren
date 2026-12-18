package com.autobridge.config;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** AI/MCP 控制桥配置：config/autobridge_ai.properties。 */
public final class ControlBridgeConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Control");
    private static final String FILE_NAME = "autobridge_ai.properties";
    private static final int DEFAULT_PORT = 25601;

    public static boolean enabled = true;
    public static int port = DEFAULT_PORT;

    private ControlBridgeConfig() {
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            LOGGER.info("[AutoBridge Control] no config yet, writing defaults to {}", path);
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Control] failed to read config, using defaults: {}", e.toString());
            return;
        }
        String enabledRaw = props.getProperty("enabled");
        if (enabledRaw != null) {
            enabled = Boolean.parseBoolean(enabledRaw.trim());
        }
        String portRaw = props.getProperty("port");
        if (portRaw != null) {
            try {
                int parsed = Integer.parseInt(portRaw.trim());
                if (parsed >= 1024 && parsed <= 65535) {
                    port = parsed;
                } else {
                    LOGGER.warn("[AutoBridge Control] bad port {}, keeping {}", parsed, port);
                }
            } catch (NumberFormatException e) {
                LOGGER.warn("[AutoBridge Control] bad port in config, keeping {}", port);
            }
        }
        LOGGER.info("[AutoBridge Control] config loaded: enabled={} port={}", enabled, port);
        save();
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("enabled", String.valueOf(enabled));
        props.setProperty("port", String.valueOf(port));
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - AI/MCP control bridge");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Control] failed to write config: {}", e.toString());
        }
    }
}
