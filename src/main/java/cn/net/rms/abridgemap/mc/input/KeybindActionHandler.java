package cn.net.rms.abridgemap.mc.input;

import cn.net.rms.abridgemap.compat.MinecraftAccess;
import cn.net.rms.abridgemap.AbridgeMapClient;
import cn.net.rms.abridgemap.mc.ui.screen.FullscreenMapScreen;
import com.autobridge.config.PathingConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.text.Text;

/** Executes the map keybind actions, independent of which input backend triggered them. */
final class KeybindActionHandler {
    private final KeyBinding vanillaOpenMapKey;

    KeybindActionHandler(final KeyBinding vanillaOpenMapKey) {
        this.vanillaOpenMapKey = vanillaOpenMapKey;
    }

    boolean trigger(final KeybindAction action) {
        if (action == KeybindAction.OPEN_MAP) {
            return toggleMapScreen();
        }
        return false;
    }

    private boolean toggleMapScreen() {
        final MinecraftClient client = MinecraftClient.getInstance();
        final Screen current = MinecraftAccess.screen(client);
        if (current instanceof FullscreenMapScreen) {
            current.close();
            return true;
        }
        if (client.player == null || !AbridgeMapClient.get().sessionGuard().current().active()) {
            return false;
        }
        if (!PathingConfig.showMinimap) {
            client.player.sendMessage(Text.literal("地图入口已关闭（在 AutoBridge 设置中启用）"), true);
            return false;
        }
        // Any existing screen (including the AutoBridge panel) is replaced here; the old
        // screen's removed() callback runs its own cleanup as part of the screen switch.
        MinecraftAccess.setScreen(client, new FullscreenMapScreen(vanillaOpenMapKey));
        return true;
    }
}
