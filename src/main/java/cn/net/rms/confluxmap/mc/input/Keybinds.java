package cn.net.rms.confluxmap.mc.input;

import cn.net.rms.confluxmap.core.config.ConfigIo;
import cn.net.rms.confluxmap.core.config.ConfluxConfig;
import cn.net.rms.confluxmap.mc.world.LayerSelector;
import java.util.EnumMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;

/**
 * Vanilla keybind backend for the minimal map shortcut set: only {@code open_map} (default M),
 * which opens/closes the map. Every other Conflux shortcut belonged to a removed feature.
 */
public final class Keybinds {
    static final String CATEGORY_TRANSLATION_KEY = "key.category.confluxmap.controls";

    public static final String CATEGORY = "key.categories.confluxmap";

    private final Map<KeybindAction, KeyBinding> vanillaBindings = new EnumMap<>(KeybindAction.class);
    private final KeybindActionHandler actionHandler;

    public Keybinds(final ConfluxConfig config, final ConfigIo configIo, final LayerSelector layerSelector) {
        for (final KeybindAction action : KeybindAction.values()) {
            vanillaBindings.put(action, registerTranslation(action.translationKey(), action.vanillaDefaultKey()));
        }
        actionHandler = new KeybindActionHandler(vanillaBindings.get(KeybindAction.OPEN_MAP));
        ClientTickEvents.END_CLIENT_TICK.register(client -> poll());
    }

    private static KeyBinding registerTranslation(final String translationKey, final int key) {
        return KeyBindingHelper.registerKeyBinding(
            new KeyBinding(translationKey, InputUtil.Type.KEYSYM, key, CATEGORY)
        );
    }

    /** Current player-facing binding for the map screen; empty when it is not bound. */
    public String openMapKeyDisplayName() {
        final KeyBinding binding = vanillaBindings.get(KeybindAction.OPEN_MAP);
        return binding == null || binding.isUnbound()
            ? ""
            : binding.getBoundKeyLocalizedText().getString();
    }

    /** Executes one action programmatically; the AutoBridge integration routes its open request here. */
    public boolean trigger(final KeybindAction action) {
        return actionHandler.trigger(action);
    }

    private void poll() {
        for (final KeybindAction action : KeybindAction.values()) {
            final KeyBinding binding = vanillaBindings.get(action);
            if (binding == null) {
                continue;
            }
            while (binding.wasPressed()) {
                actionHandler.trigger(action);
            }
        }
    }
}
