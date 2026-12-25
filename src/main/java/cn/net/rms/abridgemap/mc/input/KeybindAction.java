package cn.net.rms.abridgemap.mc.input;

import cn.net.rms.abridgemap.compat.Keys;

/** One user action executed through the vanilla keybind backend (minimal map set). */
public enum KeybindAction {
    OPEN_MAP("open_map", "openMap", Keys.M);

    private final String translationSuffix;
    private final String configName;
    private final int vanillaDefaultKey;

    KeybindAction(
        final String translationSuffix,
        final String configName,
        final int vanillaDefaultKey
    ) {
        this.translationSuffix = translationSuffix;
        this.configName = configName;
        this.vanillaDefaultKey = vanillaDefaultKey;
    }

    String translationKey() {
        return "key.abridgemap." + translationSuffix;
    }

    String configName() {
        return configName;
    }

    int vanillaDefaultKey() {
        return vanillaDefaultKey;
    }
}
