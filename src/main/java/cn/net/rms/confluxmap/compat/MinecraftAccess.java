package cn.net.rms.confluxmap.compat;

import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.resource.ResourceManager;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

/** Small access seams for Minecraft methods whose signatures changed after 1.17.1. */
public final class MinecraftAccess {
    private MinecraftAccess() {
    }

    public static int viewDistance(final MinecraftClient client) {
        return client.options.getViewDistance().getValue();
    }

    /** The client's selected language code (e.g. {@code "zh_cn"}). */
    public static String language(final MinecraftClient client) {
        return client.options.language;
    }

    /**
     * Identity of the current integrated server (null without one): lets callers cache
     * per-session values on the client thread and re-resolve when the instance changes.
     */
    public static Object singleplayerServerRef(final MinecraftClient client) {
        return client.getServer();
    }

    /**
     * The current singleplayer world's save root, or null on a dedicated connection. Read
     * on the client thread; the MCA backfill scanner resolves region files under it.
     */
    public static java.nio.file.Path singleplayerSaveRoot(final MinecraftClient client) {
        return client.getServer() == null
            ? null
            : client.getServer().getSavePath(net.minecraft.util.WorldSavePath.ROOT);
    }

    /**
     * The current singleplayer world's {@code datapacks} directory, or null on a dedicated
     * connection. Read on the client thread; the returned path stays valid for the whole
     * session. Datapack translations only ever exist server-side, and the companion stays
     * inactive in an unpublished singleplayer world, so the client reads the local level
     * itself instead of waiting for a network answer that never comes.
     */
    public static java.nio.file.Path singleplayerDatapacksDir(final MinecraftClient client) {
        return client.getServer() == null
            ? null
            : client.getServer().getSavePath(net.minecraft.util.WorldSavePath.DATAPACKS);
    }

    /**
     * The player's biome-blend radius in blocks: the tint at a position is averaged over the
     * square that many blocks around it, and 0 turns blending off entirely.
     */
    public static int biomeBlendRadius(final MinecraftClient client) {
        return client.options.getBiomeBlendRadius().getValue();
    }

    /**
     * Live video gamma. Tweakeroo Gamma Override deliberately writes through this vanilla
     * option, including values above the normal slider range, so no optional API is needed.
     */
    public static float gamma(final MinecraftClient client) {
        return client.options.getGamma().getValue().floatValue();
    }

    /** Whether the configured vanilla player-list key is currently held. */
    public static boolean isPlayerListKeyPressed(final MinecraftClient client) {
        return client.options.playerListKey.isPressed();
    }

    /** The active screen, whose owner moved from Minecraft to Gui in 26.2. */
    public static Screen screen(final MinecraftClient client) {
        return client.currentScreen;
    }

    /** Changes the active screen through the version-appropriate owner. */
    public static void setScreen(final MinecraftClient client, final Screen screen) {
        client.setScreen(screen);
    }

    /** Inventory-style screens also host JEI/REI overlays, so the minimap HUD must yield to them. */
    public static boolean isContainerScreen(final Screen screen) {
        return screen instanceof HandledScreen<?>;
    }

    /** Whether the full vanilla debug overlay is visible. */
    public static boolean isFullDebugOverlayVisible(final MinecraftClient client) {
        return client.getDebugHud().shouldShowDebugHud();
    }

    /**
     * Whether the player hid the vanilla HUD with F1. The state lived in the options until
     * 26.1 (hideGui) and moved to the Hud itself (26.2 toggles it, isHidden reports it), so
     * HUD-side mods must hide with it. Below 26.1 the HUD callback keeps running behind an open
     * screen while the GUI is hidden (1.17.1 skips it only with no screen open); from 26.1 a
     * hidden GUI runs no HUD element except behind an in-game-UI screen, so an element added
     * with {@code HudElementRegistry.addLast} (it rides the subtitles element) never runs then.
     */
    public static boolean isHudHidden(final MinecraftClient client) {
        return client.options.hudHidden;
    }

    public static void sendChatMessage(final MinecraftClient client, final String message) {
        if (client.getNetworkHandler() != null) {
            client.getNetworkHandler().sendChatMessage(message);
        }
    }

    /** Whether the server exposed at least one named command to this player's command tree. */
    public static boolean canSendCommand(final MinecraftClient client, final String... commandNames) {
        if (client == null || client.player == null) {
            return false;
        }
        final var root = commandRoot(client);
        if (root == null) {
            return false;
        }
        for (final String commandName : commandNames) {
            if (root.getChild(commandName) != null) {
                return true;
            }
        }
        return false;
    }

    /** Root command names currently exposed by the server's command tree. */
    public static java.util.List<String> rootCommandNames(final MinecraftClient client) {
        final var root = commandRoot(client);
        if (root == null) {
            return java.util.List.of();
        }
        return root.getChildren().stream()
            .map(com.mojang.brigadier.tree.CommandNode::getName)
            .toList();
    }

    private static com.mojang.brigadier.tree.RootCommandNode<?> commandRoot(final MinecraftClient client) {
        if (client == null || client.getNetworkHandler() == null) {
            return null;
        }
        final var dispatcher = client.getNetworkHandler().getCommandDispatcher();
        return dispatcher == null ? null : dispatcher.getRoot();
    }

    /** Sends one command without the leading slash through the version-appropriate chat path. */
    public static void sendCommand(final MinecraftClient client, final String command) {
        if (client.getNetworkHandler() != null) {
            client.getNetworkHandler().sendChatCommand(command);
        }
    }

    public static String playerName(final ServerPlayerEntity player) {
        return player.getName().getString();
    }

    public static InputStream openResource(final ResourceManager resources, final Identifier id)
        throws IOException {
        return resources.getResource(id)
            .orElseThrow(() -> new IOException("missing resource: " + id))
            .getInputStream();
    }

    /** True when the default pack or a loaded resource pack provides the resource. */
    public static boolean resourceExists(final ResourceManager resources, final Identifier id) {
        return resources.getResource(id).isPresent();
    }

    public static void sendSystemMessage(final ServerPlayerEntity player, final Text message) {
        player.sendMessage(message, false);
    }

    public static void sendFeedback(
        final ServerCommandSource source,
        final Text message,
        final boolean broadcastToOps
    ) {
        source.sendFeedback(() -> message, broadcastToOps);
    }

    public static boolean hasPermission(final ServerCommandSource source, final int level) {
        return source.hasPermissionLevel(level);
    }

    public static boolean hasPermission(final ServerPlayerEntity player, final int level) {
        return player.hasPermissionLevel(level);
    }
}
