package cn.net.rms.abridgemap.mc.ui.screen;

import cn.net.rms.abridgemap.AbridgeMapClient;
import cn.net.rms.abridgemap.core.config.AbridgeMapConfig;
import cn.net.rms.abridgemap.core.loadstate.FullscreenDisplayMode;
import cn.net.rms.abridgemap.core.store.MapWorld;
import cn.net.rms.abridgemap.core.store.MapWorldService;
import com.google.gson.JsonObject;
import java.util.Locale;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;

/**
 * Entry points the AutoBridge control bridge uses to drive the open map (recenter, display
 * mode, chunk grid, zoom, radar) and read its statistics. Kept in the AbridgeMap screen package
 * so it can reach the map screen's view state without exposing it publicly at runtime; nothing
 * here may depend on the AutoBridge integration facade to avoid a dependency cycle.
 */
public final class AbridgeMapScreenActions {
    private AbridgeMapScreenActions() {
    }

    /** Whether the current screen is the map surface. */
    public static boolean isMapOpen() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return false;
        }
        final Screen screen = client.currentScreen;
        return screen != null && FullscreenMapScreen.isMapScreen(screen);
    }

    /** Centers the open map on the player. */
    public static boolean centerOnPlayer() {
        try {
            final MinecraftClient client = MinecraftClient.getInstance();
            final FullscreenMapScreen map = currentMap();
            if (client == null || map == null || client.player == null || map.isClosing()) {
                return false;
            }
            map.centerX = client.player.getX();
            map.centerZ = client.player.getZ();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Toggles the base plane between TERRAIN and BIOME. */
    public static boolean toggleDisplayMode() {
        final AbridgeMapClient app = AbridgeMapClient.get();
        if (app == null || app.config() == null) {
            return false;
        }
        final AbridgeMapConfig config = app.config();
        config.fullscreenDisplayMode = config.fullscreenDisplayMode == FullscreenDisplayMode.BIOME
            ? FullscreenDisplayMode.TERRAIN
            : FullscreenDisplayMode.BIOME;
        saveConfig(app, config);
        return true;
    }

    /** Toggles the chunk grid overlay. */
    public static boolean toggleChunkGrid() {
        final AbridgeMapClient app = AbridgeMapClient.get();
        if (app == null || app.config() == null) {
            return false;
        }
        final AbridgeMapConfig config = app.config();
        config.fullmapChunkGrid = !config.fullmapChunkGrid;
        saveConfig(app, config);
        return true;
    }

    /** One centre-preserving zoom step on the open map. Returns whether it ran. */
    public static boolean cycleZoom() {
        final FullscreenMapScreen map = currentMap();
        if (map == null || map.isClosing()) {
            return false;
        }
        return map.cycleZoomStep();
    }

    /** Toggles the radar overlay. */
    public static boolean toggleRadar() {
        final AbridgeMapClient app = AbridgeMapClient.get();
        if (app == null || app.config() == null) {
            return false;
        }
        final AbridgeMapConfig config = app.config();
        config.radarEnabled = !config.radarEnabled;
        saveConfig(app, config);
        return true;
    }

    /**
     * Statistics object preserving every legacy minimap key. Values come from the AbridgeMap
     * services when available; on any fault the already-populated defaults are returned so
     * callers never see a missing key.
     */
    public static JsonObject statsJson() {
        final JsonObject out = new JsonObject();
        out.addProperty("tiles", 0);
        out.addProperty("samples", 0L);
        out.addProperty("avgSampleUs", 0.0D);
        out.addProperty("maxSampleUs", 0.0D);
        out.addProperty("composes", 0L);
        out.addProperty("lastComposeUs", 0.0D);
        out.addProperty("entities", 0);
        out.addProperty("zoom", "2.000");
        out.addProperty("uiActive", false);
        out.addProperty("texInit", false);
        out.addProperty("mapRenderUs", 0.0D);
        out.addProperty("composePending", false);
        out.addProperty("fps", 0);
        try {
            final MinecraftClient client = MinecraftClient.getInstance();
            final AbridgeMapClient app = AbridgeMapClient.get();
            out.addProperty("uiActive", isMapOpen());
            out.addProperty("texInit", app != null);
            if (client != null) {
                out.addProperty("fps", client.getCurrentFps());
            }
            final FullscreenMapScreen map = currentMap();
            out.addProperty(
                "zoom",
                map != null ? String.format(Locale.ROOT, "%.3f", map.scale) : "2.000"
            );
            out.addProperty("mapRenderUs", FullscreenMapScreen.lastMapRenderMicros());
            if (app != null) {
                if (app.tileService() != null) {
                    out.addProperty(
                        "composePending", app.tileService().pendingUploadCount() > 0
                    );
                }
                if (app.radarScanner() != null) {
                    out.addProperty("entities", app.radarScanner().snapshot().size());
                }
                final MapWorldService mapWorlds = app.mapWorlds();
                final MapWorld world = mapWorlds == null ? null : mapWorlds.current();
                if (world != null) {
                    out.addProperty("tiles", world.totalRegions());
                }
                if (app.chunkCapture() != null) {
                    out.addProperty("samples", app.chunkCapture().storedSnapshotCount());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Every legacy key already holds a safe default.
        }
        return out;
    }

    private static void saveConfig(final AbridgeMapClient app, final AbridgeMapConfig config) {
        try {
            if (app.configIo() != null) {
                app.configIo().save(config);
            }
        } catch (RuntimeException ignored) {
            // Best effort: the in-memory config already changed.
        }
    }

    private static FullscreenMapScreen currentMap() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return null;
        }
        return client.currentScreen instanceof FullscreenMapScreen map ? map : null;
    }
}
