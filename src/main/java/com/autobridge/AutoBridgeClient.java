package com.autobridge;

import cn.net.rms.abridgemap.AbridgeMapClient;
import com.autobridge.config.BridgeConfig;
import com.autobridge.config.ControlBridgeConfig;
import com.autobridge.config.PathingConfig;
import com.autobridge.build.BuildConfig;
import com.autobridge.build.BuildPathingConfig;
import com.autobridge.build.BuildManager;
import com.autobridge.control.AiControl;
import com.autobridge.control.ControlBridge;
import com.autobridge.core.BridgeController;
import com.autobridge.core.FreeCamera;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.food.AutoEat;
import com.autobridge.food.EatConfig;
import com.autobridge.map.AbridgeMapIntegration;
import com.autobridge.map.MapActionExecutor;
import com.autobridge.mining.MineConfig;
import com.autobridge.mining.MineMapExecutor;
import com.autobridge.supply.CraftingRecipeIndex;
import com.autobridge.supply.SupplyChestCache;
import com.autobridge.supply.SupplyConfig;
import com.autobridge.supply.SupplyMapMarkers;
import com.autobridge.path.PathController;
import com.autobridge.path.world.WorldCacheService;
import com.autobridge.util.DebugHud;
import com.autobridge.core.KeyBindings;
import com.autobridge.ui.MineRenderer;
import com.autobridge.visual.VisualConfig;
import com.autobridge.ui.PathHud;
import com.autobridge.ui.PathRenderer;
import com.autobridge.ui.PathingPanelScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AutoBridgeClient implements ClientModInitializer {

    public static final String MOD_ID = "autobridge_special";

    /** 兼容旧调用的日志入口；实际实现已下移到 {@link com.autobridge.util.Log}。 */
    public static final Logger LOGGER = com.autobridge.util.Log.LOGGER;

    public static final BridgeController CONTROLLER = new BridgeController();

    /** 兼容旧调用；实现已下移到 {@link com.autobridge.util.Log}。 */
    public static void debug(String format, Object... args) {
        com.autobridge.util.Log.debug(format, args);
    }

    @Override
    public void onInitializeClient() {
        com.autobridge.util.Log.setDebugEnabled(Edition.DEV);
        BridgeConfig.load();
        PathingConfig.load();
        com.autobridge.ui.UiTheme.applySkinByName(PathingConfig.uiSkin);
        BuildConfig.load();
        BuildPathingConfig.load();
        MineConfig.load();
        EatConfig.load();
        VisualConfig.load();
        SupplyConfig.load();
        SupplyChestCache.load();
        SupplyMapMarkers.register();
        ControlBridgeConfig.load();
        new AbridgeMapClient().onInitializeClient();
        AbridgeMapIntegration.onInitialize();
        KeyBindings.register();
        PathRenderer.register();
        MineRenderer.register();

        // 服务注册：下层模块通过 api.Services 访问，不再直接引用实现类
        com.autobridge.api.Services.registerPathing(PathController.INSTANCE);
        com.autobridge.api.Services.registerBridging(CONTROLLER);
        com.autobridge.api.ScreenOpener.register(page -> new PathingPanelScreen(null, page));
        com.autobridge.api.ControlStatusHolder.register(ControlBridge.STATUS_ADAPTER);

        ClientTickEvents.START_CLIENT_TICK.register(client -> VanillaInteraction.beginTick());
        ClientTickEvents.START_CLIENT_TICK.register(SupplyChestCache::tick);
        ClientTickEvents.START_CLIENT_TICK.register(FreeCamera::tick);
        ClientTickEvents.START_CLIENT_TICK.register(ControlBridge::tickStart);
        ClientTickEvents.START_CLIENT_TICK.register(MineMapExecutor.INSTANCE::tick);
        ClientTickEvents.START_CLIENT_TICK.register(CONTROLLER::tickStart);
        ClientTickEvents.START_CLIENT_TICK.register(PathController.INSTANCE::tickStart);
        ClientTickEvents.START_CLIENT_TICK.register(AiControl::tick);
        ClientTickEvents.START_CLIENT_TICK.register(VanillaInteraction::applyTick);
        ClientTickEvents.END_CLIENT_TICK.register(CONTROLLER::tickEnd);
        ClientTickEvents.END_CLIENT_TICK.register(client -> BuildManager.tick(client));
        ClientTickEvents.END_CLIENT_TICK.register(MapActionExecutor.INSTANCE::tick);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try {
                if (client != null && client.world != null && client.player != null) {
                    WorldCacheService.getInstance().tickCapture(client.world, client.player);
                }
            } catch (RuntimeException e) {
                LOGGER.debug("[AutoBridge Special] world cache tick failed: {}", e.toString());
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            ControlBridge.stop();
            SupplyChestCache.save();
            try {
                WorldCacheService.getInstance().shutdown();
            } catch (RuntimeException e) {
                LOGGER.warn("[AutoBridge Special] world cache shutdown failed: {}", e.toString());
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            AutoEat.INSTANCE.reset(client);
            MineMapExecutor.INSTANCE.reset();
            CraftingRecipeIndex.invalidate();
            SupplyChestCache.save();
            BuildManager.onWorldChanged();
            try {
                WorldCacheService.getInstance().shutdown();
            } catch (RuntimeException e) {
                LOGGER.warn("[AutoBridge Special] world cache disconnect save failed: {}", e.toString());
            }
        });
        HudRenderCallback.EVENT.register((context, tickCounter) -> DebugHud.render(context));
        HudRenderCallback.EVENT.register((context, tickCounter) -> PathHud.render(context));

        ControlBridge.start();

        LOGGER.info("[AutoBridge Special] {} loaded: CLIENT-ONLY. Fully automatic bridging, camera split, no sneak.",
                Edition.TITLE);
    }
}