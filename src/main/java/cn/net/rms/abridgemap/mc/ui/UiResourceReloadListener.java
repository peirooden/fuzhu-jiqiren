package cn.net.rms.abridgemap.mc.ui;

import cn.net.rms.abridgemap.AbridgeMapMod;
import cn.net.rms.abridgemap.compat.Ids;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.resource.ResourceManager;
import net.minecraft.util.Identifier;

/** Refreshes project-native and Xaero-compatible UI resource selection after F3+T. */
public final class UiResourceReloadListener implements SimpleSynchronousResourceReloadListener {
    private static final Identifier ID = Ids.of(AbridgeMapMod.ID, "ui_theme");

    private final UiResourceTheme theme;
    private final Runnable afterReload;

    public UiResourceReloadListener(final UiResourceTheme theme) {
        this(theme, () -> {});
    }

    public UiResourceReloadListener(final UiResourceTheme theme, final Runnable afterReload) {
        this.theme = theme;
        this.afterReload = afterReload;
    }

    @Override
    public Identifier getFabricId() {
        return ID;
    }

    @Override
    public void reload(final ResourceManager manager) {
        theme.reload(manager);
        afterReload.run();
    }
}
