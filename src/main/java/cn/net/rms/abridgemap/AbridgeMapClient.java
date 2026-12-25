package cn.net.rms.abridgemap;

import cn.net.rms.abridgemap.bridge.GameBridge;
import cn.net.rms.abridgemap.core.cache.RegionCacheService;
import cn.net.rms.abridgemap.core.color.DaylightModel;
import cn.net.rms.abridgemap.core.config.ConfigIo;
import cn.net.rms.abridgemap.core.config.AbridgeMapConfig;
import cn.net.rms.abridgemap.core.portal.PortalService;
import cn.net.rms.abridgemap.core.predict.CorrectionStore;
import cn.net.rms.abridgemap.core.predict.PredictionState;
import cn.net.rms.abridgemap.core.predict.PredictionTileService;
import cn.net.rms.abridgemap.core.radar.RadarViewRange;
import cn.net.rms.abridgemap.core.store.MapWorldService;
import cn.net.rms.abridgemap.core.task.CpuTopology;
import cn.net.rms.abridgemap.core.task.CpuTopologyDetector;
import cn.net.rms.abridgemap.core.task.MapExecutors;
import cn.net.rms.abridgemap.core.task.SessionGuard;
import cn.net.rms.abridgemap.core.task.WorkerThreadPolicy;
import cn.net.rms.abridgemap.core.tile.TileService;
import cn.net.rms.abridgemap.mc.McGameBridge;
import cn.net.rms.abridgemap.mc.color.BiomeTintResolver;
import cn.net.rms.abridgemap.mc.color.ColorReloadListener;
import cn.net.rms.abridgemap.mc.color.SpriteColorSampler;
import cn.net.rms.abridgemap.mc.color.SyncedMaterialResolver;
import cn.net.rms.abridgemap.mc.input.Keybinds;
import cn.net.rms.abridgemap.mc.net.CompanionSession;
import cn.net.rms.abridgemap.mc.portal.PortalScanHandler;
import cn.net.rms.abridgemap.mc.portal.PortalScanService;
import cn.net.rms.abridgemap.mc.predict.ManualSeedService;
import cn.net.rms.abridgemap.mc.predict.PredictionBootstrap;
import cn.net.rms.abridgemap.mc.predict.PredictionPaletteBuilder;
import cn.net.rms.abridgemap.mc.predict.StructureMarkerService;
import cn.net.rms.abridgemap.mc.radar.EntityIconManager;
import cn.net.rms.abridgemap.mc.radar.EntityIconReloadListener;
import cn.net.rms.abridgemap.mc.radar.EntityRadarScanner;
import cn.net.rms.abridgemap.mc.render.TileTextureManager;
import cn.net.rms.abridgemap.mc.snapshot.ChunkCaptureService;
import cn.net.rms.abridgemap.mc.ui.DatapackBiomeNameService;
import cn.net.rms.abridgemap.mc.ui.PortalIconReloadListener;
import cn.net.rms.abridgemap.mc.ui.UiResourceReloadListener;
import cn.net.rms.abridgemap.mc.ui.UiResourceTheme;
import cn.net.rms.abridgemap.mc.ui.screen.FullscreenMapViewState;
import cn.net.rms.abridgemap.mc.world.LayerSelector;
import cn.net.rms.abridgemap.mc.world.McDaylightTracker;
import cn.net.rms.abridgemap.mc.world.WorldSessionTracker;
import cn.net.rms.abridgemap.nativepredict.GpuBackend;
import cn.net.rms.abridgemap.nativepredict.GpuBenchmark;
import cn.net.rms.abridgemap.nativepredict.GpuBenchmarkStore;
import cn.net.rms.abridgemap.nativepredict.NativeLib;
import cn.net.rms.abridgemap.nativepredict.PredictionBackend;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.resource.ResourceType;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Composition root for the retained map services: configuration and worker pools, the map
 * world / region cache, chunk capture, tile and prediction tiles, daylight and colour sampling,
 * the session bridge, layer selection, the entity radar, portal scanning, structure markers,
 * the map view state and the minimal keybind set.
 *
 * <p>Everything the AutoBridge Special cut removed (waypoints, annotations, measurement,
 * timeline, export/import, shared waypoints and companion networking, multi-world profiles,
 * player trail, death watcher, screenshots/photos, custom markers and the public API, chunk
 * load state, the HUD minimap, update checks, surveys and the fullscreen browser) is not
 * constructed, registered or ticked here.</p>
 */
public final class AbridgeMapClient implements ClientModInitializer {
    private static AbridgeMapClient instance;

    private AbridgeMapConfig config;
    private ConfigIo configIo;
    private MapExecutors executors;
    private CpuTopology cpuTopology;
    private GpuBenchmark.BenchmarkContext autoBenchmarkContext;
    private SessionGuard sessionGuard;
    private WorldSessionTracker sessionTracker;
    private GameBridge gameBridge;
    private CompanionSession companionSession;
    private MapWorldService mapWorlds;
    private TileService tileService;
    private RegionCacheService regionCache;
    private SpriteColorSampler spriteColorSampler;
    private BiomeTintResolver biomeTintResolver;
    private SyncedMaterialResolver syncedMaterialResolver;
    private TileTextureManager tileTextureManager;
    private ChunkCaptureService chunkCapture;
    private RadarViewRange radarViewRange;
    private EntityRadarScanner radarScanner;
    private EntityIconManager entityIconManager;
    private UiResourceTheme uiResourceTheme;
    private FullscreenMapViewState fullscreenMapViewState;
    private LayerSelector layerSelector;
    private PortalService portalService;
    private PortalScanService portalScanService;
    private DaylightModel daylightModel;
    private McDaylightTracker daylightTracker;
    private PredictionState predictionState;
    private PredictionTileService predictionTileService;
    private PredictionBootstrap predictionBootstrap;
    private ManualSeedService manualSeedService;
    private PredictionPaletteBuilder predictionPaletteBuilder;
    private StructureMarkerService structureMarkerService;
    private DatapackBiomeNameService datapackBiomeNames;
    private CorrectionStore correctionStore;
    private Keybinds keybinds;

    public static AbridgeMapClient get() {
        return instance;
    }

    /**
     * Freshness window for reusing a cached CPU verdict without re-validating the device:
     * long enough that ordinary boots never re-measure, short enough that a changed GPU (or a
     * driver upgrade that flips the ranking) is re-benchmarked within a month.
     */
    private static final long AUTO_VERDICT_MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000;

    /** Idempotent start of the AUTO backend benchmark (first call per process runs). */
    public void ensureAutoBenchmark() {
        if (autoBenchmarkContext != null && config.predictionBackend == PredictionBackend.AUTO) {
            GpuBenchmark.runAsync(autoBenchmarkContext);
        }
    }

    @Override
    public void onInitializeClient() {
        instance = this;
        final MinecraftClient client = MinecraftClient.getInstance();

        configIo = new ConfigIo(
            FabricLoader.getInstance().getConfigDir().resolve(AbridgeMapMod.ID).resolve("config.json"),
            AbridgeMapMod.LOGGER
        );
        config = configIo.load();
        GpuBackend.configure(config.predictionBackend);
        final Path abridgemapRoot = FabricLoader.getInstance().getGameDir().resolve(AbridgeMapMod.ID);
        final Path cacheRoot = abridgemapRoot.resolve("cache");
        final Path portalRoot = abridgemapRoot.resolve("portals");
        // A failed load just leaves NativeLib.available() false and prediction permanently
        // disabled. Loading before the worker pool is created also lets topology detection ask
        // the library for CPU labels.
        NativeLib.init(abridgemapRoot);
        final GpuBenchmarkStore benchmarkStore =
            new GpuBenchmarkStore(cacheRoot.resolve("gpu-benchmark.json"), AbridgeMapMod.LOGGER);
        if (config.predictionBackend == PredictionBackend.AUTO && benchmarkStore.loadPrewarmVerdict(
                GpuBenchmark.key(GpuBenchmark.NO_DEVICE), AUTO_VERDICT_MAX_AGE_MILLIS).isPresent()) {
            GpuBackend.applyAutoVerdict(PredictionBackend.CPU);
            GpuBackend.configure(PredictionBackend.CPU);
            AbridgeMapMod.LOGGER.info("AUTO backend verdict from cache: CPU (prewarm; OpenCL skipped)");
        }
        // The GPU engine's OpenCL JIT starts compiling on a background thread from client start;
        // a CPU backend skips this entirely.
        GpuBackend.warmupAsync();
        cpuTopology = CpuTopologyDetector.defaults().detect();
        executors = new MapExecutors(
            WorkerThreadPolicy.resolve(config.workerThreadMode, config.workerThreadCount, cpuTopology)
        );
        autoBenchmarkContext = new GpuBenchmark.BenchmarkContext(
            benchmarkStore,
            () -> config.predictionBackend,
            WorkerThreadPolicy.resolve(
                AbridgeMapConfig.WorkerThreadMode.AUTO, 0, cpuTopology),
            GpuBenchmark.productionSeams(),
            AbridgeMapMod.LOGGER
        );
        if (config.predictionBackend == PredictionBackend.AUTO) {
            GpuBenchmark.runAsync(autoBenchmarkContext);
        }

        sessionGuard = new SessionGuard();
        gameBridge = new McGameBridge(client, sessionGuard);
        // No companion networking is registered: the handshake stays NONE, which keeps every
        // policy gate at its historical "allowed" default and the world identity on the plain
        // singleplayer/multiplayer fallback.
        companionSession = new CompanionSession();
        sessionTracker = new WorldSessionTracker(sessionGuard, companionSession);

        mapWorlds = new MapWorldService();
        daylightModel = new DaylightModel();
        tileService = new TileService(mapWorlds, executors, config, daylightModel);
        regionCache = new RegionCacheService(
            cacheRoot,
            mapWorlds, executors, tileService, AbridgeMapMod.LOGGER
        );
        tileService.bindRegionCache(regionCache);

        predictionState = new PredictionState();
        spriteColorSampler = new SpriteColorSampler(client);
        biomeTintResolver = new BiomeTintResolver(client);
        structureMarkerService = new StructureMarkerService(
            cacheRoot,
            predictionState,
            companionSession::structureSearchAllowed,
            executors
        );
        predictionTileService = new PredictionTileService(sessionGuard, predictionState, executors, tileService);
        predictionTileService.bindDaylightModel(daylightModel);
        predictionTileService.setMapColorStyle(config.mapColorStyle);
        predictionTileService.setVoidColumnColor(config.voidColumnColor);
        predictionTileService.setMapQuality(config.mapQuality);
        predictionTileService.setViewMode(config.predictionViewMode);
        predictionTileService.setServerPolicyAllowsPrediction(companionSession::predictionAllowed);
        correctionStore = new CorrectionStore(cacheRoot.resolve("prediction"));
        predictionTileService.bindCorrectionStore(correctionStore);
        syncedMaterialResolver = new SyncedMaterialResolver(
            client, spriteColorSampler, biomeTintResolver,
            predictionTileService.syncedMaterials()
        );
        predictionBootstrap = new PredictionBootstrap(
            client, predictionState, companionSession, config.predictionManualSeeds,
            syncedMaterialResolver::register
        );
        // Datapack biome names come from the local save's datapacks only; without companion
        // networking a dedicated server has no second source, so the remote request is a no-op.
        datapackBiomeNames = new DatapackBiomeNameService(client, () -> { });
        manualSeedService = new ManualSeedService(
            config,
            configIo,
            sessionGuard,
            client::isInSingleplayer,
            companionSession::isActive,
            this::refreshPredictionSource
        );
        predictionPaletteBuilder = new PredictionPaletteBuilder(client, predictionState, spriteColorSampler);
        tileTextureManager = new TileTextureManager(config, tileService, predictionTileService, daylightModel);
        layerSelector = new LayerSelector(client, config, gameBridge);
        chunkCapture = new ChunkCaptureService(
            client, gameBridge, config, mapWorlds, executors, tileService, predictionTileService,
            companionSession::serverViewDistance,
            regionCache, spriteColorSampler, biomeTintResolver, layerSelector
        );
        radarViewRange = new RadarViewRange();
        radarScanner = new EntityRadarScanner(
            client, config, radarViewRange, companionSession::entityRadarAllowed
        );
        entityIconManager = new EntityIconManager(executors.side());
        portalService = new PortalService(portalRoot, executors, AbridgeMapMod.LOGGER);
        portalScanService = new PortalScanService(client, config, portalService);
        PortalScanHandler.bind(portalScanService);
        uiResourceTheme = new UiResourceTheme(() -> config.controlStyle);
        fullscreenMapViewState = new FullscreenMapViewState();
        daylightTracker = new McDaylightTracker(
            client,
            config,
            daylightModel,
            mapWorlds,
            tileService,
            () -> {
                tileService.reloadLighting();
                predictionTileService.bumpLighting();
            }
        );

        // RegionCacheService owns the map-world rotation and final-flush boundary as one transition.
        sessionTracker.addListener(regionCache::onSessionChanged);
        sessionTracker.addListener(chunkCapture::onSessionChanged);
        sessionTracker.addListener(tileService::onSessionChanged);
        sessionTracker.addListener(radarScanner::onSessionChanged);
        sessionTracker.addListener(session -> gameBridge.runOnRenderThread(entityIconManager::onSessionChanged));
        sessionTracker.addListener(fullscreenMapViewState::onSessionChanged);
        sessionTracker.addListener(portalService::onSessionChanged);
        sessionTracker.addListener(portalScanService::onSessionChanged);
        sessionTracker.addListener(correctionStore::onSessionChanged);
        sessionTracker.addListener(datapackBiomeNames::onSessionChanged);
        sessionTracker.addListener(predictionBootstrap::onSessionChanged);
        sessionTracker.addListener(predictionPaletteBuilder::onSessionChanged);
        sessionTracker.addListener(predictionTileService::onSessionChanged);
        sessionTracker.addListener(structureMarkerService::onSessionChanged);
        sessionTracker.addListener(session -> gameBridge.runOnRenderThread(tileTextureManager::releaseAll));
        sessionTracker.register();

        chunkCapture.register();
        portalScanService.register();
        radarScanner.register();
        entityIconManager.register();
        daylightTracker.register();
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
            new ColorReloadListener(client, spriteColorSampler, () -> {
                predictionPaletteBuilder.refreshCurrentWorld();
                syncedMaterialResolver.refresh();
                reloadPredictionTiles();
            })
        );
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
            new EntityIconReloadListener(entityIconManager)
        );
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
            new UiResourceReloadListener(uiResourceTheme)
        );
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
            new PortalIconReloadListener()
        );
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
            datapackBiomeNames
        );

        keybinds = new Keybinds(config, configIo, layerSelector);

        ClientLifecycleEvents.CLIENT_STOPPING.register(client2 -> shutdown());
        AbridgeMapMod.LOGGER.info(
            "Map client services started ({} threads per pool, worker threads mode {}, cpu: {})",
            executors.tileThreads(), config.workerThreadMode.toString().toLowerCase(Locale.ROOT), cpuTopology.description()
        );
    }

    private void shutdown() {
        // Quitting mid-world fires no session tick, so close the complete session lifecycle here.
        sessionTracker.endSession();
        correctionStore.flush();
        configIo.save(config);
        entityIconManager.close();
        chunkCapture.close();
        datapackBiomeNames.shutdown();
        executors.shutdown(5000L);
    }

    public AbridgeMapConfig config() {
        return config;
    }

    public ConfigIo configIo() {
        return configIo;
    }

    public Keybinds keybinds() {
        return keybinds;
    }

    public MapExecutors executors() {
        return executors;
    }

    public SessionGuard sessionGuard() {
        return sessionGuard;
    }

    public WorldSessionTracker sessionTracker() {
        return sessionTracker;
    }

    public GameBridge gameBridge() {
        return gameBridge;
    }

    public MapWorldService mapWorlds() {
        return mapWorlds;
    }

    public TileService tileService() {
        return tileService;
    }

    public DaylightModel daylightModel() {
        return daylightModel;
    }

    public RegionCacheService regionCache() {
        return regionCache;
    }

    public ChunkCaptureService chunkCapture() {
        return chunkCapture;
    }

    public EntityRadarScanner radarScanner() {
        return radarScanner;
    }

    public RadarViewRange radarViewRange() {
        return radarViewRange;
    }

    public EntityIconManager entityIconManager() {
        return entityIconManager;
    }

    public TileTextureManager tileTextureManager() {
        return tileTextureManager;
    }

    public UiResourceTheme uiResourceTheme() {
        return uiResourceTheme;
    }

    /**
     * Forces a prediction-plane re-shade through the style epoch; no cache is cleared and
     * captured map textures remain resident.
     */
    public void reloadPredictionTiles() {
        predictionTileService.bumpMapColorStyle();
        AbridgeMapMod.LOGGER.info("Prediction tiles re-shaded");
    }

    /**
     * Restyles every rendered terrain plane after the shared colour style changes: both planes
     * re-shade in place through their style epochs.
     */
    public void onMapColorStyleChanged() {
        predictionTileService.setMapColorStyle(config.mapColorStyle);
        tileService.reloadMapColorStyle();
        AbridgeMapMod.LOGGER.info("Map color style changed to {}", config.mapColorStyle);
    }

    /** Restyles every rendered terrain plane after the void-column color changes. */
    public void onVoidColumnColorChanged() {
        predictionTileService.setVoidColumnColor(config.voidColumnColor);
        tileService.reloadVoidColumnColor();
        AbridgeMapMod.LOGGER.info("Void column color changed to {}", config.voidColumnColor);
    }

    /** Invalidates terrain planes after the Nether ceiling bedrock thickness toggle changes. */
    public void onNetherCeilingBedrockThicknessChanged() {
        tileService.invalidateCompositions();
        gameBridge.runOnRenderThread(tileTextureManager::releaseAll);
        if (chunkCapture != null) {
            chunkCapture.recaptureCurrentView();
        }
        AbridgeMapMod.LOGGER.info(
            "Nether ceiling bedrock thickness shading toggled to {}",
            config.showNetherCeilingBedrockThickness
        );
    }

    /** Re-resolves the active session's seed source after a local seed setting changes. */
    private void refreshPredictionSource() {
        final SessionGuard.Session session = sessionGuard.current();
        predictionBootstrap.onSessionChanged(session);
        predictionPaletteBuilder.onSessionChanged(session);
        predictionTileService.reloadAll();
        structureMarkerService.onSessionChanged(session);
        gameBridge.runOnRenderThread(tileTextureManager::releasePredicted);
    }

    public FullscreenMapViewState fullscreenMapViewState() {
        return fullscreenMapViewState;
    }

    public LayerSelector layerSelector() {
        return layerSelector;
    }

    public PortalService portalService() {
        return portalService;
    }

    public PortalScanService portalScanService() {
        return portalScanService;
    }

    public PredictionState predictionState() {
        return predictionState;
    }

    public PredictionTileService predictionTileService() {
        return predictionTileService;
    }

    public StructureMarkerService structureMarkerService() {
        return structureMarkerService;
    }

    public ManualSeedService manualSeedService() {
        return manualSeedService;
    }

    public CompanionSession companionSession() {
        return companionSession;
    }

    public DatapackBiomeNameService datapackBiomeNames() {
        return datapackBiomeNames;
    }
}
