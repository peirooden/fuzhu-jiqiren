package com.autobridge.creative;

import java.util.Locale;

/** 建筑施工时的创造模式供料方式。 */
public enum CreativeSupplyMode {
    /** 不启用创造供料，保持原有生存补给流程。 */
    OFF("关闭"),
    /** 创造模式直接拿取缺少的蓝图材料到背包，然后开始施工。 */
    INVENTORY("拿取材料并建造"),
    /** 创造模式拿取蓝图材料并自动放入当前维度已标记的补给箱。 */
    CHEST("材料放入标记箱");

    private final String displayName;

    CreativeSupplyMode(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public String configKey() {
        return name().toLowerCase(Locale.ROOT);
    }

    public CreativeSupplyMode next() {
        CreativeSupplyMode[] values = values();
        return values[(ordinal() + 1) % values.length];
    }

    public static CreativeSupplyMode parse(String raw, CreativeSupplyMode fallback) {
        if (raw == null) {
            return fallback;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (CreativeSupplyMode mode : values()) {
            if (mode.configKey().equals(normalized) || mode.name().equalsIgnoreCase(normalized)) {
                return mode;
            }
        }
        return fallback;
    }
}
