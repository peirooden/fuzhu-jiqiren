package com.autobridge.config;

import com.autobridge.Edition;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class BridgeConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge");
    private static final String FILE_NAME = "autobridge_special.properties";

    public static final double[] EDGE_MARGIN_STEPS = {0.03D, 0.08D, 0.15D, 0.22D, 0.30D};

    /** 自动搭路的启动方式（A / E / B / C）。 */
    public enum StartMode {
        /** A：玩家自己按潜行键 + 站在边缘 + 手持方块 → 启动。 */
        SNEAK_EDGE("蹲在边缘启动"),
        /** E：同 A，但要连续蹲住 2 tick 才启动。 */
        SNEAK_HOLD("蹲住启动"),
        /** B：双击潜行键切换接管开/关。 */
        DOUBLE_SNEAK("双击潜行切换"),
        /** C：专用按键切换接管开/关。 */
        KEYBIND("专用按键切换");

        private final String displayName;

        StartMode(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        /** 手势类启动（A/E）空闲超时后自动结束；切换类（B/C）由玩家显式开关。 */
        public boolean usesTimeout() {
            return this == SNEAK_EDGE || this == SNEAK_HOLD;
        }
    }

    public static StartMode startMode = StartMode.SNEAK_EDGE;

    /** C 模式专用按键的 GLFW key code，-1 = 未绑定。 */
    public static int toggleKeyCode = -1;

    /** 搭路姿态 / 防掉落方式。 */
    public enum Stance {
        /** 蹲搭：自动按住原版潜行键（0.3 倍速 + 原版潜行防掉）。 */
        SNEAK("蹲搭"),
        /** 不蹲搭：不按潜行键，用原版边缘钳制防掉（保持站立/快速移动）。 */
        NO_SNEAK("不蹲搭");

        private final String displayName;

        Stance(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public static Stance stance = Stance.SNEAK;

    /** 大陀螺模式。 */
    public enum SpinMode {
        /** 关闭。 */
        OFF("关闭"),
        /** 实体朝向高速旋转（服务端/其他玩家也看到旋转）；第一人称手部按自由视角渲染。 */
        ENTITY("实体旋转"),
        /** 只在本地渲染玩家模型时加旋转偏移，实体朝向不变（服务端/他人看到正常朝向）。 */
        VISUAL("仅视觉");

        private final String displayName;

        SpinMode(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public static SpinMode spinMode = SpinMode.OFF;

    public static boolean autoMode = true;

    public static boolean debugHud = Edition.DEV;

    public static int idleTimeoutTicks = 20;

    public static double edgeMargin = 0.03D;

    public static double edgeHoldSpeed = 0.3D;

    public static int placeCooldownTicks = 1;

    private BridgeConfig() {
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            LOGGER.info("[AutoBridge Special] no config yet, writing defaults to {}", path);
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Special] failed to read config, using defaults: {}", e.toString());
            return;
        }

        autoMode = readBool(props, "autoMode", autoMode);
        String spinRaw = props.getProperty("spinMode");
        if (spinRaw != null) {
            if ("true".equalsIgnoreCase(spinRaw)) {
                spinMode = SpinMode.ENTITY;
            } else if ("false".equalsIgnoreCase(spinRaw)) {
                spinMode = SpinMode.OFF;
            } else {
                try {
                    spinMode = SpinMode.valueOf(spinRaw);
                } catch (IllegalArgumentException e) {
                    LOGGER.warn("[AutoBridge Special] bad spinMode in config, keeping {}", spinMode);
                }
            }
        }
        debugHud = readBool(props, "debugHud", debugHud);
        idleTimeoutTicks = readInt(props, "idleTimeoutTicks", idleTimeoutTicks);
        edgeMargin = readDouble(props, "edgeMargin", edgeMargin);
        edgeHoldSpeed = readDouble(props, "edgeHoldSpeed", edgeHoldSpeed);
        placeCooldownTicks = readInt(props, "placeCooldownTicks", placeCooldownTicks);

        String startModeRaw = props.getProperty("startMode");
        if (startModeRaw != null) {
            try {
                startMode = StartMode.valueOf(startModeRaw);
            } catch (IllegalArgumentException e) {
                LOGGER.warn("[AutoBridge Special] bad startMode in config, keeping {}", startMode);
            }
        }
        toggleKeyCode = readInt(props, "toggleKeyCode", toggleKeyCode);

        String stanceRaw = props.getProperty("stance");
        if (stanceRaw != null) {
            try {
                stance = Stance.valueOf(stanceRaw);
            } catch (IllegalArgumentException e) {
                LOGGER.warn("[AutoBridge Special] bad stance in config, keeping {}", stance);
            }
        }

        LOGGER.info("[AutoBridge Special] config loaded: auto={} hud={} startMode={} toggleKey={} stance={} idleTimeout={}tick edgeMargin={} holdSpeed={}",
                autoMode, debugHud, startMode, toggleKeyCode, stance, idleTimeoutTicks, edgeMargin, edgeHoldSpeed);

        save();
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("autoMode", String.valueOf(autoMode));
        props.setProperty("spinMode", spinMode.name());
        props.setProperty("debugHud", String.valueOf(debugHud));
        props.setProperty("idleTimeoutTicks", String.valueOf(idleTimeoutTicks));
        props.setProperty("edgeMargin", String.valueOf(edgeMargin));
        props.setProperty("edgeHoldSpeed", String.valueOf(edgeHoldSpeed));
        props.setProperty("placeCooldownTicks", String.valueOf(placeCooldownTicks));
        props.setProperty("startMode", startMode.name());
        props.setProperty("toggleKeyCode", String.valueOf(toggleKeyCode));
        props.setProperty("stance", stance.name());
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - personal research edition");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Special] failed to write config: {}", e.toString());
        }
    }

    public static void cycleStartMode() {
        StartMode[] all = StartMode.values();
        startMode = all[(startMode.ordinal() + 1) % all.length];
        save();
    }

    public static void setToggleKeyCode(int code) {
        toggleKeyCode = code;
        save();
    }

    public static void cycleStance() {
        Stance[] all = Stance.values();
        stance = all[(stance.ordinal() + 1) % all.length];
        save();
    }

    public static void cycleSpinMode() {
        SpinMode[] all = SpinMode.values();
        spinMode = all[(spinMode.ordinal() + 1) % all.length];
        save();
    }

    public static void cycleEdgeMargin() {
        int idx = 0;
        for (int i = 0; i < EDGE_MARGIN_STEPS.length; i++) {
            if (Math.abs(EDGE_MARGIN_STEPS[i] - edgeMargin) < 1.0E-6D) {
                idx = i;
                break;
            }
        }
        edgeMargin = EDGE_MARGIN_STEPS[(idx + 1) % EDGE_MARGIN_STEPS.length];
        save();
    }

    private static boolean readBool(Properties props, String key, boolean fallback) {
        String raw = props.getProperty(key);
        return raw == null ? fallback : Boolean.parseBoolean(raw);
    }

    private static int readInt(Properties props, String key, int fallback) {
        try {
            return Integer.parseInt(props.getProperty(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Special] bad {} in config, keeping {}", key, fallback);
            return fallback;
        }
    }

    private static double readDouble(Properties props, String key, double fallback) {
        try {
            return Double.parseDouble(props.getProperty(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Special] bad {} in config, keeping {}", key, fallback);
            return fallback;
        }
    }
}
