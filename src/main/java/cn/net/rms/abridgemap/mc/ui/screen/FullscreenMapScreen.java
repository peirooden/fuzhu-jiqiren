package cn.net.rms.abridgemap.mc.ui.screen;

import cn.net.rms.abridgemap.AbridgeMapClient;
import cn.net.rms.abridgemap.bridge.GameBridge;
import cn.net.rms.abridgemap.bridge.PlayerView;
import cn.net.rms.abridgemap.compat.Keys;
import cn.net.rms.abridgemap.compat.MinecraftAccess;
import cn.net.rms.abridgemap.compat.MouseButtons;
import cn.net.rms.abridgemap.compat.Texts;
import cn.net.rms.abridgemap.core.color.DaylightModel;
import cn.net.rms.abridgemap.core.config.AbridgeMapConfig;
import cn.net.rms.abridgemap.core.loadstate.FullscreenDisplayMode;
import cn.net.rms.abridgemap.core.model.DimensionId;
import cn.net.rms.abridgemap.core.model.MapLayer;
import cn.net.rms.abridgemap.core.model.TileKey;
import cn.net.rms.abridgemap.core.portal.PortalMarker;
import cn.net.rms.abridgemap.core.portal.PortalService;
import cn.net.rms.abridgemap.core.predict.BaselineSampler;
import cn.net.rms.abridgemap.core.predict.BiomeCandidateSearch;
import cn.net.rms.abridgemap.core.predict.NativeBaselineSampler;
import cn.net.rms.abridgemap.core.predict.PredictedTileKeys;
import cn.net.rms.abridgemap.core.predict.PredictionDimensions;
import cn.net.rms.abridgemap.core.predict.PredictionState;
import cn.net.rms.abridgemap.core.predict.PredictionTileService;
import cn.net.rms.abridgemap.core.predict.StructureIndex;
import cn.net.rms.abridgemap.core.pyramid.FramePlanner;
import cn.net.rms.abridgemap.core.radar.RadarEntry;
import cn.net.rms.abridgemap.core.radar.RadarViewRange;
import cn.net.rms.abridgemap.core.store.ColumnStore;
import cn.net.rms.abridgemap.core.store.MapWorld;
import cn.net.rms.abridgemap.core.store.MapWorldService;
import cn.net.rms.abridgemap.core.task.SessionGuard;
import cn.net.rms.abridgemap.core.tile.BiomeTileKeys;
import cn.net.rms.abridgemap.core.tile.TileService;
import cn.net.rms.abridgemap.core.util.Argb;
import cn.net.rms.abridgemap.core.util.TileMath;
import cn.net.rms.abridgemap.core.util.TileViewport;
import cn.net.rms.abridgemap.mc.net.CompanionSession;
import cn.net.rms.abridgemap.mc.predict.StructureMarkerService;
import cn.net.rms.abridgemap.mc.radar.EntityIconManager;
import cn.net.rms.abridgemap.mc.radar.EntityRadarScanner;
import cn.net.rms.abridgemap.mc.radar.RadarMarkerRenderer;
import cn.net.rms.abridgemap.mc.render.GuiShapes;
import cn.net.rms.abridgemap.mc.render.MapTileRenderer;
import cn.net.rms.abridgemap.mc.render.TextureBinds;
import cn.net.rms.abridgemap.mc.render.TileTextureManager;
import cn.net.rms.abridgemap.mc.ui.GuiDraw;
import cn.net.rms.abridgemap.mc.ui.PlayerMarkerRenderer;
import cn.net.rms.abridgemap.mc.ui.PortalMarkerRenderer;
import cn.net.rms.abridgemap.mc.ui.StructureMarkerRenderer;
import cn.net.rms.abridgemap.mc.ui.UiResourceTheme;
import cn.net.rms.abridgemap.mc.world.FullscreenMapLayerPolicy;
import cn.net.rms.abridgemap.mc.world.LayerSelector;
import com.autobridge.config.PathingConfig;
import com.autobridge.map.MapActionExecutor;
import com.autobridge.map.MapMarkerRegistry;
import com.autobridge.mining.MineMapExecutor;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalSurfaceXZ;
import com.autobridge.path.model.SurfaceNavigation;
import com.autobridge.path.PathController;
import com.autobridge.ui.UiTheme;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.CowEntity;
import net.minecraft.entity.passive.SheepEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

/**
 * Slimmed full-screen map surface: the vendored AbridgeMap tile pipeline plus only the features
 * AutoBridge Special keeps (terrain/biome tiles, entity radar icons, structure markers with
 * chest-loot preview, portal markers, the AutoBridge path/goal overlay, structure/biome search
 * entry points and the performance stats block). Waypoints, annotations, measurement, export,
 * timeline, world browsing, screenshots, chunk-load state and every settings page live
 * elsewhere (the white-purple AutoBridge settings screen) and are intentionally absent here.
 */
public final class FullscreenMapScreen extends AbridgeMapScreen {

    /** Whether {@code screen} is a map surface (this screen or a split screen embedding it). */
    public static boolean isMapScreen(final Screen screen) {
        return screen instanceof FullscreenMapScreen || screen instanceof SplitMapScreen;
    }

    private static final double DEFAULT_SCALE = 2.0;
    static final double ZOOM_STEP = 1.26;
    /** Wall-clock cost of the last {@link #renderContents} pass, for the control bridge stats. */
    private static volatile long lastMapRenderNanos;

    static final int MARGIN = 6;
    private static final int TOOL_HEIGHT = 18;
    private static final int TOOL_PADDING = 6;
    private static final int TOOL_GAP = 3;
    private static final int TOOLBAR_PAD = 3;
    private static final int STATUS_HEIGHT = 18;
    private static final int STATUS_SEPARATOR_WIDTH = 13;
    private static final double CLICK_DRAG_TOLERANCE_PX = 4.0;
    private static final double MIN_CHUNK_GRID_SPACING_PX = 6.0;
    private static final float RADAR_CULL_MARGIN = 8f;

    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int PLAYER_MARKER_COLOR = 0xFFFFFFFF;
    private static final int CHUNK_HIGHLIGHT_FILL = 0x22FFFFFF;
    private static final int CHUNK_HIGHLIGHT_BORDER = 0x66FFFFFF;
    private static final int MENU_ITEM_HEIGHT = 16;
    private static final int MENU_ITEM_GAP = 2;
    private static final int MENU_PADDING = 3;

    private static final int[] MENU_HOTKEY_KEYS = {
        Keys.DIGIT_1, Keys.DIGIT_2, Keys.DIGIT_3, Keys.DIGIT_4, Keys.DIGIT_5, Keys.DIGIT_6
    };

    private final KeyBinding openMapKey;
    final GameBridge gameBridge;
    private final MapWorldService mapWorlds;
    private final TileService tiles;
    private final TileTextureManager textures;
    private final FramePlanner framePlanner = new FramePlanner();
    private final FramePlanner backdropPlanner = new FramePlanner();
    private final SplitMapBlur embeddedBlur = new SplitMapBlur();
    final DaylightModel daylightModel;
    final PredictionState predictionState;
    final PredictionTileService predictionTiles;
    final FullscreenMapViewState viewState;
    final LayerSelector layerSelector;
    final AbridgeMapConfig config;
    final CompanionSession companion;
    private final EntityRadarScanner radarScanner;
    private final EntityIconManager radarIconManager;
    private final RadarViewRange radarViewRange;
    final StructureMarkerService structureMarkers;
    private final PortalService portals;
    final UiResourceTheme uiTheme;

    /** World point at the centre of the view; blocks-per-screen-pixel for {@link #scale}. */
    double centerX;
    double centerZ;
    double scale;

    private SplitMapLayout embeddedLayout;
    private boolean mapPointerPress;
    private boolean mapDragged;
    private double leftPressX;
    private double leftPressY;
    private StructureIndex.Marker hoveredStructure;

    private final List<ToolHit> toolHits = new ArrayList<>();
    private final List<MenuButton> menuButtons = new ArrayList<>();
    private int menuX;
    private int menuY;
    private int menuWidth;
    private int menuHeight;
    private int menuBlockX;
    private int menuBlockZ;
    private ColumnStore.SurfaceLookup menuGround = ColumnStore.SurfaceLookup.UNKNOWN;
    private StructureIndex.Marker menuStructure;
    private boolean menuOpen;

    public FullscreenMapScreen(final KeyBinding openMapKey) {
        super(Texts.literal("地图"));
        this.openMapKey = openMapKey;
        final AbridgeMapClient app = AbridgeMapClient.get();
        this.gameBridge = app.gameBridge();
        this.mapWorlds = app.mapWorlds();
        this.tiles = app.tileService();
        this.textures = app.tileTextureManager();
        this.daylightModel = app.daylightModel();
        this.predictionState = app.predictionState();
        this.predictionTiles = app.predictionTileService();
        this.viewState = app.fullscreenMapViewState();
        this.layerSelector = app.layerSelector();
        this.config = app.config();
        this.companion = app.companionSession();
        this.radarScanner = app.radarScanner();
        this.radarIconManager = app.entityIconManager();
        this.radarViewRange = app.radarViewRange();
        this.structureMarkers = app.structureMarkerService();
        this.portals = app.portalService();
        this.uiTheme = app.uiResourceTheme();

        final DimensionId dimension = gameBridge.session().dimension();
        final Optional<PlayerView> player = gameBridge.viewpoint();
        final FullscreenMapViewState.View initialView = viewState.viewForOpening(
            dimension,
            player.isPresent() ? player.get().x() : 0.0,
            player.isPresent() ? player.get().z() : 0.0,
            DEFAULT_SCALE
        );
        this.centerX = initialView.centerX();
        this.centerZ = initialView.centerZ();
        this.scale = config.clampFullscreenMapScale(initialView.scale());
    }

    @Override
    protected float revealStartScale() {
        return 0.96f;
    }

    @Override
    protected void renderVanillaBackground(
        final DrawContext context,
        final int mouseX,
        final int mouseY,
        final float tickDelta
    ) {
        // The map covers the window; no vanilla dirt background is drawn underneath it.
    }

    @Override
    protected void init() {
        scale = config.clampFullscreenMapScale(scale);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        requestClose(null, this::releaseMapView);
    }

    /** Detaches the live map pipeline and persists the zoom; runs exactly once per close. */
    private void releaseMapView() {
        viewState.rememberScale(viewSession().dimension(), scale);
        tiles.clearViewport();
        predictionTiles.clearViewport();
        structureMarkers.flush();
        embeddedBlur.close();
        menuOpen = false;
        menuButtons.clear();
    }

    @Override
    public void removed() {
        embeddedBlur.close();
        super.removed();
    }

    @Override
    protected boolean isCloseInterruptKey(final int keyCode, final int scanCode) {
        return super.isCloseInterruptKey(keyCode, scanCode)
            || openMapKey != null && openMapKey.matchesKey(keyCode, scanCode);
    }

    // ------------------------------------------------------------------ view state

    int currentLod() {
        return TileMath.lodForScale(scale, this.config.mapQuality);
    }

    /** Wall-clock time of the last {@link #renderContents} pass in microseconds. */
    static double lastMapRenderMicros() {
        return lastMapRenderNanos / 1000.0D;
    }

    /** One centre-preserving zoom step for the control bridge. */
    boolean cycleZoomStep() {
        final double zoomedIn = config.clampFullscreenMapScale(scale / ZOOM_STEP);
        final double zoomedOut = config.clampFullscreenMapScale(scale * ZOOM_STEP);
        final double next;
        if (zoomedIn != scale) {
            next = zoomedIn;
        } else if (zoomedOut != scale) {
            next = zoomedOut;
        } else {
            return false;
        }
        scale = next;
        return true;
    }

    SessionGuard.Session viewSession() {
        return gameBridge.session();
    }

    boolean viewingLiveWorld() {
        return gameBridge.session().active();
    }

    boolean viewingLiveSession() {
        return gameBridge.session().active();
    }

    MapLayer viewLayer() {
        return FullscreenMapLayerPolicy.select(
            viewSession().dimension(), viewingLiveSession(), layerSelector.current().layer()
        );
    }

    FullscreenDisplayMode displayMode() {
        if (config.fullscreenDisplayMode == FullscreenDisplayMode.BIOME && !companion.biomeMapAllowed()) {
            return FullscreenDisplayMode.TERRAIN;
        }
        if (config.fullscreenDisplayMode == FullscreenDisplayMode.CHUNK_LOAD_STATE) {
            return FullscreenDisplayMode.TERRAIN;
        }
        return config.fullscreenDisplayMode;
    }

    boolean biomeMode() {
        return displayMode() == FullscreenDisplayMode.BIOME;
    }

    private MapWorld currentMapWorld() {
        return mapWorlds == null ? null : mapWorlds.current();
    }

    /** Whether seed prediction can paint the viewed dimension/layer right now. */
    boolean predictionActive(
        final MapLayer layer,
        final SessionGuard.Session session,
        final boolean biomeMode
    ) {
        final SessionGuard.Session live = gameBridge.session();
        return config.predictionEnabled
            && AbridgeMapClient.get().companionSession().predictionAllowed()
            && session.world().equals(live.world())
            && session.dimension().equals(live.dimension())
            && FullscreenMapLayerPolicy.predictionAllowed(session.dimension(), layer, biomeMode)
            && predictionState.predictable(session.dimension());
    }

    private static MapLayer surfaceLayerOf(final DimensionId dimension) {
        return dimension.equals(DimensionId.NETHER)
            ? MapLayer.NETHER_CEILING
            : dimension.equals(DimensionId.END) ? MapLayer.END_SURFACE : MapLayer.SURFACE;
    }

    /** Ground answer for one map column: captured surface/void first, predicted surface second. */
    ColumnStore.SurfaceLookup groundAt(final int blockX, final int blockZ) {
        final ColumnStore.SurfaceLookup captured = capturedGroundAt(blockX, blockZ);
        if (captured.known()) {
            return captured;
        }
        final MapLayer surfaceLayer = surfaceLayerOf(viewSession().dimension());
        final SessionGuard.Session session = viewSession();
        return surfaceLayer.equals(viewLayer()) && predictionActive(surfaceLayer, session, false)
            ? predictionTiles.predictedSurfaceAt(session.dimension(), currentLod(), blockX, blockZ)
            : ColumnStore.SurfaceLookup.UNKNOWN;
    }

    private ColumnStore.SurfaceLookup capturedGroundAt(final int blockX, final int blockZ) {
        final MapWorld mapWorld = currentMapWorld();
        if (mapWorld == null) {
            return ColumnStore.SurfaceLookup.UNKNOWN;
        }
        return mapWorld
            .store(surfaceLayerOf(viewSession().dimension()))
            .surfaceAt(blockX, blockZ);
    }

    // ------------------------------------------------------------------ search bridge

    int centerBlockX() {
        return (int) Math.floor(centerX);
    }

    int centerBlockZ() {
        return (int) Math.floor(centerZ);
    }

    SearchCenter searchCenter() {
        return SearchCenter.defaultCenter(
            gameBridge.viewpoint(), viewSession().dimension(), centerBlockX(), centerBlockZ()
        );
    }

    void focusStructure(final StructureIndex.Marker marker) {
        centerX = marker.blockX();
        centerZ = marker.blockZ();
        scale = config.clampFullscreenMapScale(Math.min(scale, DEFAULT_SCALE));
    }

    void focusBiome(final BiomeCandidateSearch.Candidate candidate) {
        centerX = candidate.blockX();
        centerZ = candidate.blockZ();
        scale = config.clampFullscreenMapScale(Math.min(scale, DEFAULT_SCALE));
    }

    ColumnStore biomeSearchStore() {
        final MapWorld world = currentMapWorld();
        final MapLayer layer = PredictionDimensions.layer(viewSession().dimension());
        return world == null || layer == null ? new ColumnStore() : world.store(layer);
    }

    BaselineSampler biomeSearchSampler(final DimensionId dimension) {
        if (!predictionState.cubiomesBacked(dimension)) {
            return null;
        }
        return new NativeBaselineSampler(
            predictionState.mcVersion(),
            predictionState.seed(),
            PredictionDimensions.nativeDim(dimension),
            predictionState.cubiomesFlags(dimension)
        );
    }

    // ------------------------------------------------------------------ rendering

    @Override
    protected void renderContents(final GuiDraw draw, final int mouseX, final int mouseY, final float tickDelta) {
        final long renderStartNanos = System.nanoTime();
        try {
            renderMap(draw, mouseX, mouseY, tickDelta);
        } finally {
            lastMapRenderNanos = System.nanoTime() - renderStartNanos;
        }
    }

    private void renderMap(final GuiDraw draw, final int mouseX, final int mouseY, final float tickDelta) {
        if (!companion.worldMapAllowed()) {
            return;
        }
        final MatrixStack matrices = draw.matrices();
        // Once per frame: the map screen owns the tile frame while it is the active surface.
        textures.joinFrame();
        tiles.setViewpoint((int) Math.floor(centerX), (int) Math.floor(centerZ));
        predictionTiles.setViewpoint((int) Math.floor(centerX), (int) Math.floor(centerZ));
        final Optional<PlayerView> radarObserver = viewingLiveSession()
            ? gameBridge.viewpoint(tickDelta)
            : Optional.empty();
        if (radarObserver.isPresent()) {
            final PlayerView observer = radarObserver.get();
            radarViewRange.setForAxisAlignedViewport(
                observer.x(), observer.z(), centerX, centerZ, width, height, scale
            );
        } else {
            radarViewRange.set(0);
        }

        GuiShapes.fillRect(matrices, 0, 0, width, height, UiTheme.MAP_BG);
        drawTiles(matrices, true);
        drawChunkGrid(matrices, mouseX, mouseY);
        drawStructures(draw, mouseX, mouseY);
        drawPortals(draw, mouseX, mouseY);
        AutoBridgeMapOverlay.drawMapMarkers(
            draw, this.textRenderer, width, height, centerX, centerZ, scale,
            mouseX, mouseY, viewSession().dimension().toString()
        );
        if (viewingLiveSession() && PathingConfig.minimapPath) {
            AutoBridgeMapOverlay.drawPath(draw, width, height, centerX, centerZ, scale);
        }
        drawRadar(draw, tickDelta, mouseX, mouseY);
        drawPlayerMarker(matrices, tickDelta);
        if (embeddedLayout == null) {
            drawDimensionLabel(draw);
            drawToolbar(draw, mouseX, mouseY);
            drawStatusBar(draw, mouseX, mouseY);
            drawMenu(draw, mouseX, mouseY);
        }
    }

    @Override
    protected void renderAfterWidgets(
        final GuiDraw draw,
        final int mouseX,
        final int mouseY,
        final float tickDelta
    ) {
        if (embeddedLayout == null && PathingConfig.minimapShowStats) {
            AutoBridgeMapOverlay.drawStats(draw, this.textRenderer, width, height);
        }
    }

    /**
     * Draws the real tile grid and, when available for the viewed dimension/layer, the predicted
     * plane above it. A predicted tile is transparent where local authoritative data is newer.
     */
    private void drawTiles(final MatrixStack matrices, final boolean updateViewport) {
        final int lod = currentLod();
        final double pxPerBlock = 1.0 / scale;
        final TileViewport viewport = TileViewport.covering(centerX, centerZ, width, height, scale, lod);
        final int firstTileX = viewport.minTileX();
        final int lastTileX = viewport.maxTileX();
        final int firstTileZ = viewport.minTileZ();
        final int lastTileZ = viewport.maxTileZ();

        final SessionGuard.Session session = viewSession();
        final MapLayer layer = viewLayer();
        final String layerId = layer.cacheId();
        final boolean biomeMode = biomeMode();
        final boolean predictionActive = predictionActive(layer, session, biomeMode);
        final boolean preloadPaddedRing = updateViewport && predictionActive;
        if (updateViewport) {
            tiles.setViewport(layer, lod, firstTileX, lastTileX, firstTileZ, lastTileZ);
            if (predictionActive) {
                if (session.dimension().equals(DimensionId.NETHER)) {
                    predictionTiles.setNetherBiomeY(layerSelector.current().pivotY());
                }
                predictionTiles.setViewport(
                    session.dimension(), lod, firstTileX, lastTileX, firstTileZ, lastTileZ
                );
            } else {
                predictionTiles.clearViewport();
            }
        }

        final TileTextureManager drawTextures = textures;
        final List<TileKey> realSlots = new ArrayList<>();
        final List<TileKey> predictedSlots = predictionActive ? new ArrayList<>() : List.of();
        for (int tileZ = firstTileZ; tileZ <= lastTileZ; tileZ++) {
            for (int tileX = firstTileX; tileX <= lastTileX; tileX++) {
                final TileKey terrainKey = new TileKey(
                    session.world(), session.dimension(), layerId, lod, tileX, tileZ
                );
                final TileKey key = biomeMode ? BiomeTileKeys.toBiome(terrainKey) : terrainKey;
                realSlots.add(key);
                if (predictionActive) {
                    predictedSlots.add(PredictedTileKeys.toPredicted(key));
                }
            }
        }
        final FramePlanner planner = updateViewport ? framePlanner : backdropPlanner;
        final FramePlanner.FramePlan plan = planner.plan(
            realSlots, predictedSlots, drawTextures, predictionTiles::compositionCurrent
        );
        for (final TileKey key : plan.requests()) {
            if (PredictedTileKeys.isPredicted(key) || !drawTextures.resident(key)) {
                drawTextures.request(key);
            }
        }
        for (final TileKey key : plan.misses()) {
            if (PredictedTileKeys.isPredicted(key)) {
                predictionTiles.requestTileUrgently(key);
            }
        }

        TextureBinds.beginTexturedQuads();
        MapTileRenderer.draw(plan, drawTextures::bind, TextureBinds::beginTexturedQuads, op -> {
            final float screenX = (float) (width / 2.0 + (op.blockX() - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (op.blockZ() - centerZ) * pxPerBlock);
            final float quadSize = (float) (op.sizeBlocks() * pxPerBlock);
            if (op.plane() == FramePlanner.Plane.PREDICTED) {
                GuiShapes.drawTintedQuad(
                    matrices, screenX, screenY, quadSize, quadSize,
                    op.u0(), op.v0(), op.u1(), op.v1(), 0xFFFFFFFF
                );
            } else {
                GuiShapes.drawQuad(
                    matrices, screenX, screenY, quadSize, quadSize, op.u0(), op.v0(), op.u1(), op.v1()
                );
            }
        });

        if (preloadPaddedRing) {
            predictionTiles.preloadViewportPaddedRing(biomeMode ? layerId + "!biome" : layerId);
        }
    }

    /** Faint chunk-border lattice plus a highlight on the chunk under the cursor. */
    private void drawChunkGrid(final MatrixStack matrices, final int mouseX, final int mouseY) {
        if (!config.fullmapChunkGrid) {
            return;
        }
        final int chunkGridColor = Argb.withAlphaPercent(0x000000, config.fullmapChunkGridOpacity);
        final double pxPerBlock = 1.0 / scale;
        final double chunkSpacingPx = 16.0 * pxPerBlock;
        if (chunkSpacingPx < MIN_CHUNK_GRID_SPACING_PX) {
            return;
        }
        final int stride = Math.max(1, (int) Math.ceil(MIN_CHUNK_GRID_SPACING_PX / chunkSpacingPx));

        final int firstChunkX = TileMath.blockToChunk((int) Math.floor(centerX - width / 2.0 * scale));
        final int lastChunkX = TileMath.blockToChunk((int) Math.ceil(centerX + width / 2.0 * scale));
        for (int cx = Math.floorDiv(firstChunkX, stride) * stride; cx <= lastChunkX + 1; cx += stride) {
            final float screenX = (float) (width / 2.0 + (cx * 16.0 - centerX) * pxPerBlock);
            GuiShapes.fillRect(matrices, screenX, 0f, 1f, height, chunkGridColor);
        }
        final int firstChunkZ = TileMath.blockToChunk((int) Math.floor(centerZ - height / 2.0 * scale));
        final int lastChunkZ = TileMath.blockToChunk((int) Math.ceil(centerZ + height / 2.0 * scale));
        for (int cz = Math.floorDiv(firstChunkZ, stride) * stride; cz <= lastChunkZ + 1; cz += stride) {
            final float screenY = (float) (height / 2.0 + (cz * 16.0 - centerZ) * pxPerBlock);
            GuiShapes.fillRect(matrices, 0f, screenY, width, 1f, chunkGridColor);
        }
        drawHoveredChunkHighlight(matrices, mouseX, mouseY, pxPerBlock);
    }

    private void drawHoveredChunkHighlight(
        final MatrixStack matrices,
        final int mouseX,
        final int mouseY,
        final double pxPerBlock
    ) {
        final double hoverWorldX = centerX + (mouseX - width / 2.0) * scale;
        final double hoverWorldZ = centerZ + (mouseY - height / 2.0) * scale;
        final int chunkX = TileMath.blockToChunk((int) Math.floor(hoverWorldX));
        final int chunkZ = TileMath.blockToChunk((int) Math.floor(hoverWorldZ));
        final float screenX = (float) (width / 2.0 + (chunkX * 16.0 - centerX) * pxPerBlock);
        final float screenY = (float) (height / 2.0 + (chunkZ * 16.0 - centerZ) * pxPerBlock);
        final float sizePx = (float) (16.0 * pxPerBlock);
        GuiShapes.fillRect(matrices, screenX, screenY, sizePx, sizePx, CHUNK_HIGHLIGHT_FILL);
        GuiShapes.fillRect(matrices, screenX, screenY, sizePx, 1f, CHUNK_HIGHLIGHT_BORDER);
        GuiShapes.fillRect(matrices, screenX, screenY + sizePx - 1f, sizePx, 1f, CHUNK_HIGHLIGHT_BORDER);
        GuiShapes.fillRect(matrices, screenX, screenY, 1f, sizePx, CHUNK_HIGHLIGHT_BORDER);
        GuiShapes.fillRect(matrices, screenX + sizePx - 1f, screenY, 1f, sizePx, CHUNK_HIGHLIGHT_BORDER);
    }

    /** Predicted structure markers of the viewed dimension, plus hover label and menu target. */
    private void drawStructures(final GuiDraw draw, final int mouseX, final int mouseY) {
        hoveredStructure = null;
        if (!viewingLiveWorld()
            || !companion.structureSearchAllowed() || !config.predictionShowStructures
            || FullscreenZoomLabel.isAtOrBelow(scale, config.predictionStructureIconHideZoom)
            || !predictionState.seedKnown()) {
            return;
        }
        final int minX = (int) Math.floor(centerX - width / 2.0 * scale);
        final int maxX = (int) Math.ceil(centerX + width / 2.0 * scale);
        final int minZ = (int) Math.floor(centerZ - height / 2.0 * scale);
        final int maxZ = (int) Math.ceil(centerZ + height / 2.0 * scale);
        final double pxPerBlock = 1.0 / scale;
        final DimensionId dimension = viewSession().dimension();
        final java.util.EnumSet<StructureIndex.StructureType> visibleTypes =
            config.predictionStructureVisibility.visibleTypes(
                predictionState.mcVersion(),
                dimension,
                structureMarkers.availableTypes(dimension)
            );
        final int cellSize = StructureMarkerGrid.cellSize(scale);
        final List<StructureIndex.Marker> visibleMarkers = StructureMarkerGrid.select(
            structureMarkers.queryViewport(
                StructureMarkerGrid.minimum(minX, cellSize),
                StructureMarkerGrid.maximum(maxX, cellSize),
                StructureMarkerGrid.minimum(minZ, cellSize),
                StructureMarkerGrid.maximum(maxZ, cellSize),
                scale, visibleTypes
            ),
            cellSize
        );
        final float iconSize = config.predictionStructureIconSize;
        final float iconHalf = iconSize * 0.5f;
        final boolean borderEnabled = config.predictionStructureBorderEnabled;
        final int borderThickness = config.predictionStructureBorderThickness;
        final int candidateBorderArgb = config.predictionStructureCandidateBorderColor.argb();
        final int verifiedBorderArgb = config.predictionStructureVerifiedBorderColor.argb();
        double bestHoverDistance = Math.max(8.0, iconHalf);
        for (final StructureIndex.Marker marker : visibleMarkers) {
            final float screenX = (float) (width / 2.0 + (marker.blockX() - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (marker.blockZ() - centerZ) * pxPerBlock);
            final double hoverDistance = Math.hypot(mouseX - screenX, mouseY - screenY);
            if (hoverDistance <= bestHoverDistance) {
                bestHoverDistance = hoverDistance;
                hoveredStructure = marker;
            }
        }
        for (final StructureIndex.Marker marker : visibleMarkers) {
            final float screenX = (float) (width / 2.0 + (marker.blockX() - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (marker.blockZ() - centerZ) * pxPerBlock);
            if (screenX < -iconHalf || screenX > width + iconHalf
                || screenY < -iconHalf || screenY > height + iconHalf) {
                continue;
            }
            final boolean hovered = marker.equals(hoveredStructure);
            StructureMarkerRenderer.draw(
                draw, marker, screenX, screenY, hovered,
                iconSize, borderEnabled, borderThickness, candidateBorderArgb, verifiedBorderArgb
            );
            if (hovered) {
                final Text label = Texts.translatable(marker.translationKey());
                draw.drawTextWithShadow(
                    this.textRenderer, label, screenX + iconHalf + 1f, screenY - 4f, TEXT_COLOR
                );
            }
        }
    }

    /** Activated portal markers of the viewed dimension: chunk highlight plus hover-labelled icons. */
    private void drawPortals(final GuiDraw draw, final int mouseX, final int mouseY) {
        if (!viewingLiveWorld() || !config.portalMarkersEnabled) {
            return;
        }
        final List<PortalMarker> markers = portals.list(viewSession().dimension());
        if (markers.isEmpty()) {
            return;
        }
        final double pxPerBlock = 1.0 / scale;
        if (config.portalChunkHighlightEnabled) {
            final java.util.HashSet<Long> filledChunks = new java.util.HashSet<>();
            for (final PortalMarker marker : markers) {
                if (!filledChunks.add(((long) marker.chunkX() << 32) ^ marker.chunkZ() & 0xFFFFFFFFL)) {
                    continue;
                }
                final float left = (float) (width / 2.0 + (marker.chunkX() * 16.0 - centerX) * pxPerBlock);
                final float top = (float) (height / 2.0 + (marker.chunkZ() * 16.0 - centerZ) * pxPerBlock);
                final float sizePx = (float) (16.0 * pxPerBlock);
                if (sizePx < 2f || left > width || top > height || left + sizePx < 0f || top + sizePx < 0f) {
                    continue;
                }
                GuiShapes.fillRect(
                    draw.matrices(), left, top, sizePx, sizePx, config.portalHighlightColor.argb()
                );
            }
        }
        if (!config.portalIconsEnabled
            || FullscreenZoomLabel.isAtOrBelow(scale, config.portalIconHideZoom)) {
            return;
        }
        PortalMarker hovered = null;
        double bestHoverDistance = 8.0;
        for (final PortalMarker marker : markers) {
            if (!config.fullscreenPortalIconVisible(marker.kind())) {
                continue;
            }
            final float screenX = (float) (width / 2.0 + (marker.anchorX() + 0.5 - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (marker.anchorZ() + 0.5 - centerZ) * pxPerBlock);
            if (screenX < -16 || screenX > width + 16 || screenY < -16 || screenY > height + 16) {
                continue;
            }
            final double hoverDistance = Math.hypot(mouseX - screenX, mouseY - screenY);
            if (hoverDistance <= bestHoverDistance) {
                bestHoverDistance = hoverDistance;
                hovered = marker;
            }
        }
        for (final PortalMarker marker : markers) {
            if (!config.fullscreenPortalIconVisible(marker.kind())) {
                continue;
            }
            final float screenX = (float) (width / 2.0 + (marker.anchorX() + 0.5 - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (marker.anchorZ() + 0.5 - centerZ) * pxPerBlock);
            if (screenX < -16 || screenX > width + 16 || screenY < -16 || screenY > height + 16) {
                continue;
            }
            final boolean isHovered = marker.equals(hovered);
            PortalMarkerRenderer.draw(
                draw, marker.kind(), config.portalIconTexture(marker.kind()),
                screenX, screenY,
                config.portalIconSize, config.portalIconOpacity, isHovered
            );
            if (isHovered) {
                final Text label = Texts.translatable("abridgemap.portal." + marker.kind().blockId());
                draw.drawTextWithShadow(this.textRenderer, label, screenX + 10f, screenY - 4f, TEXT_COLOR);
            }
        }
    }

    /** Entity radar icons of the live world, projected with the map's own coordinates. */
    private void drawRadar(
        final GuiDraw draw,
        final float tickDelta,
        final int mouseX,
        final int mouseY
    ) {
        if (!viewingLiveWorld() || this.client.world == null) {
            return;
        }
        final Optional<PlayerView> playerView = gameBridge.viewpoint(tickDelta);
        if (playerView.isEmpty()) {
            return;
        }
        final PlayerView player = playerView.get();
        final double pxPerBlock = 1.0 / scale;
        final List<RadarMarkerRenderer.Marker> markers = new ArrayList<>();
        for (final RadarEntry entry : radarScanner.snapshot()) {
            double ex = entry.x();
            double ez = entry.z();
            int yDelta = entry.yDelta();
            final Entity live = this.client.world.getEntityById(entry.entityId());
            if (live != null) {
                ex = MathHelper.lerp(tickDelta, live.prevX, live.getX());
                ez = MathHelper.lerp(tickDelta, live.prevZ, live.getZ());
                yDelta = (int) Math.round(live.getY() - player.y());
            }
            final float screenX = (float) (width / 2.0 + (ex - centerX) * pxPerBlock);
            final float screenY = (float) (height / 2.0 + (ez - centerZ) * pxPerBlock);
            if (screenX < -RADAR_CULL_MARGIN || screenX > width + RADAR_CULL_MARGIN
                || screenY < -RADAR_CULL_MARGIN || screenY > height + RADAR_CULL_MARGIN) {
                continue;
            }
            markers.add(new RadarMarkerRenderer.Marker(
                entry, screenX, screenY, yDelta, live, false, false, null
            ));
        }
        RadarMarkerRenderer.drawAll(
            draw, this.client, config, radarIconManager, markers,
            RadarMarkerRenderer.Presentation.detailed(config.radarShowPlayerNames),
            marker -> true,
            1f
        );
    }

    /** Always north-locked: only the arrow rotates with the player's facing. */
    private void drawPlayerMarker(final MatrixStack matrices, final float tickDelta) {
        if (!viewingLiveSession()) {
            return;
        }
        final Optional<PlayerView> playerView = gameBridge.player(tickDelta);
        if (playerView.isEmpty()) {
            return;
        }
        final PlayerView player = playerView.get();
        final double pxPerBlock = 1.0 / scale;
        final float screenX = (float) (width / 2.0 + (player.x() - centerX) * pxPerBlock);
        final float screenY = (float) (height / 2.0 + (player.z() - centerZ) * pxPerBlock);
        PlayerMarkerRenderer.draw(
            this.client,
            matrices,
            uiTheme,
            config.playerMarkerStyle,
            screenX,
            screenY,
            player.yawDegrees() + 180f,
            PLAYER_MARKER_COLOR
        );
    }

    // ------------------------------------------------------------------ chrome (toolbar / status)

    private static int withAlpha(final int color, final int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    private static int fade(final int color, final float factor) {
        final int alpha = (color >>> 24) & 0xFF;
        return withAlpha(color, Math.round(alpha * Math.max(0f, Math.min(1f, factor))));
    }

    /** 原版 Minecraft 风格像素直角填充（忽略 radius 参数，保留调用兼容）。 */
    private static void fillRounded(
        final GuiDraw draw,
        final int x,
        final int y,
        final int width,
        final int height,
        final int radius,
        final int color,
        final boolean popup
    ) {
        fillRect(draw, x, y, x + width, y + height, color, popup);
    }

    private static void fillRect(
        final GuiDraw draw,
        final int x1,
        final int y1,
        final int x2,
        final int y2,
        final int color,
        final boolean popup
    ) {
        if (x2 <= x1 || y2 <= y1) {
            return;
        }
        if (popup) {
            draw.fillPopup(x1, y1, x2, y2, color);
        } else {
            draw.fill(x1, y1, x2, y2, color);
        }
    }

    /** 原版风格像素切口外框 + 内层倒角面板（map 工具条/菜单/卡片）。 */
    private static void drawProCard(
        final GuiDraw draw,
        final int x,
        final int y,
        final int width,
        final int height,
        final int radius,
        final int fill,
        final int border,
        final boolean shadow,
        final boolean popup
    ) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (shadow) {
            fillRect(draw, x + 2, y + height, x + width, y + height + 1, UiTheme.SHADOW, popup);
            fillRect(draw, x + width, y + 2, x + width + 1, y + height + 1, UiTheme.SHADOW, popup);
        }
        fillPixel(draw, x, y, width, height, border, popup);
        if (width > 2 && height > 2) {
            fillPixel(draw, x + 1, y + 1, width - 2, height - 2, fill, popup);
            if (width > 12 && height > 12) {
                fillRect(draw, x + 4, y + 1, x + width - 4, y + 3, UiTheme.BEVEL_LIGHT, popup);
                fillRect(draw, x + 1, y + 4, x + 3, y + height - 4, UiTheme.BEVEL_LIGHT, popup);
                fillRect(draw, x + 4, y + height - 3, x + width - 4, y + height - 1, UiTheme.BEVEL_DARK, popup);
                fillRect(draw, x + width - 3, y + 4, x + width - 1, y + height - 4, UiTheme.BEVEL_DARK, popup);
                fillRect(draw, x + 3, y + 3, x + 4, y + 4, UiTheme.BEVEL_LIGHT, popup);
                fillRect(draw, x + width - 4, y + 3, x + width - 3, y + 4, UiTheme.BEVEL_DARK, popup);
                fillRect(draw, x + 3, y + height - 4, x + 4, y + height - 3, UiTheme.BEVEL_DARK, popup);
                fillRect(draw, x + width - 4, y + height - 4, x + width - 3, y + height - 3, UiTheme.BEVEL_DARK, popup);
            }
        }
    }

    /** 四角各切 1px 的像素矩形。 */
    private static void fillPixel(
        final GuiDraw draw,
        final int x,
        final int y,
        final int width,
        final int height,
        final int color,
        final boolean popup
    ) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (width <= 2 || height <= 2) {
            fillRect(draw, x, y, x + width, y + height, color, popup);
            return;
        }
        int n = (width >= 10 && height >= 10) ? 2 : 1;
        if (width <= n * 2 || height <= n * 2) {
            n = 1;
        }
        for (int i = 0; i < n; i++) {
            int inset = n - i;
            fillRect(draw, x + inset, y + i, x + width - inset, y + i + 1, color, popup);
            fillRect(draw, x + inset, y + height - 1 - i, x + width - inset, y + height - i, color, popup);
        }
        fillRect(draw, x, y + n, x + width, y + height - n, color, popup);
    }

    private void drawDimensionLabel(final GuiDraw draw) {
        final DimensionId dimension = viewSession().dimension();
        final String name;
        final String english;
        if (dimension.equals(DimensionId.NETHER)) {
            name = "下界";
            english = "NETHER";
        } else if (dimension.equals(DimensionId.END)) {
            name = "末地";
            english = "END";
        } else {
            name = "主世界";
            english = "OVERWORLD";
        }
        final boolean biome = biomeMode();
        final String zh = name + " · " + (biome ? "群系" : "地形");
        final String en = english + " / " + (biome ? "BIOME" : "TERRAIN");
        final int zhWidth = this.textRenderer.getWidth(zh);
        final int enWidth = this.textRenderer.getWidth(en);
        final int heightPx = 18;
        final int toolbarLeft = toolbarLeft(toolLabels());
        final boolean showEn = MARGIN + 12 + zhWidth + 10 + enWidth + 7 <= toolbarLeft - 5;
        final int widthPx = 12 + zhWidth + (showEn ? 10 + enWidth : 0) + 7;
        final int x = MARGIN;
        final int y = MARGIN;
        drawProCard(
            draw, x, y, widthPx, heightPx, 6,
            UiTheme.TRANSLUCENT_CARD, withAlpha(UiTheme.BORDER, 0xF0), true, false
        );
        fillRounded(draw, x + 5, y + 4, 3, heightPx - 8, 1, UiTheme.ACCENT, false);
        final float textY = y + (heightPx - this.textRenderer.fontHeight) / 2f;
        draw.drawUiText(this.textRenderer, zh, x + 12, textY, UiTheme.TEXT);
        if (showEn) {
            final int sepX = x + 12 + zhWidth + 5;
            draw.fill(sepX, y + 4, sepX + 1, y + heightPx - 4, withAlpha(UiTheme.ACCENT, 0xAA));
            draw.drawUiText(
                this.textRenderer, en, sepX + 5, textY, withAlpha(UiTheme.MUTED, 0xFF)
            );
        }
    }

    private int toolbarLeft(final List<String> labels) {
        int total = 0;
        for (int index = 0; index < labels.size(); index++) {
            total += this.textRenderer.getWidth(labels.get(index)) + TOOL_PADDING * 2;
            if (index > 0) {
                total += TOOL_GAP;
            }
        }
        return width - MARGIN - total;
    }

    private void drawToolbar(final GuiDraw draw, final int mouseX, final int mouseY) {
        toolHits.clear();
        final List<String> labels = toolLabels();
        final boolean[] states = toolStates();
        final boolean[] enabled = toolEnabled();
        final int y = MARGIN;
        final int startX = toolbarLeft(labels);
        final int totalWidth = width - MARGIN - startX;
        drawProCard(
            draw, startX - TOOLBAR_PAD, y - TOOLBAR_PAD,
            totalWidth + TOOLBAR_PAD * 2, TOOL_HEIGHT + TOOLBAR_PAD * 2,
            7, UiTheme.TRANSLUCENT_CARD, withAlpha(UiTheme.BORDER, 0xF0), true, false
        );
        int x = startX;
        for (int index = 0; index < labels.size(); index++) {
            final String label = labels.get(index);
            final int labelWidth = this.textRenderer.getWidth(label);
            final int buttonWidth = labelWidth + TOOL_PADDING * 2;
            toolHits.add(new ToolHit(index, x, y, buttonWidth, TOOL_HEIGHT));
            final boolean hovered = mouseX >= x && mouseX < x + buttonWidth
                && mouseY >= y && mouseY < y + TOOL_HEIGHT;
            final boolean active = enabled[index] && states[index];
            final int fill;
            final int border;
            final int textColor;
            if (!enabled[index]) {
                fill = withAlpha(UiTheme.CARD_ALT, 0xB0);
                border = withAlpha(UiTheme.BORDER, 0x80);
                textColor = withAlpha(UiTheme.MUTED, 0xB0);
            } else if (active) {
                fill = hovered ? UiTheme.ACCENT_HOVER : UiTheme.ACCENT;
                border = hovered ? UiTheme.ACCENT_HOVER : UiTheme.ACCENT_DOWN;
                textColor = UiTheme.ON_ACCENT;
            } else if (hovered) {
                fill = UiTheme.ACCENT_DIM;
                border = UiTheme.ACCENT;
                textColor = UiTheme.TEXT;
            } else {
                fill = UiTheme.CARD_ALT;
                border = UiTheme.BORDER_STRONG;
                textColor = UiTheme.TEXT;
            }
            drawProCard(draw, x, y, buttonWidth, TOOL_HEIGHT, 4, fill, border, false, false);
            draw.drawUiText(
                this.textRenderer, label,
                x + (buttonWidth - labelWidth) / 2f,
                y + (TOOL_HEIGHT - this.textRenderer.fontHeight) / 2f,
                textColor
            );
            x += buttonWidth + TOOL_GAP;
        }
    }

    /** Toolbar entries in fixed order: display mode, structure search, biome search, portals, recenter, close. */
    private List<String> toolLabels() {
        final List<String> labels = new ArrayList<>();
        labels.add(biomeMode() ? "地形" : "群系");
        labels.add("结构搜索");
        labels.add("群系搜索");
        labels.add("下界门");
        labels.add("折跃门");
        labels.add("回中");
        labels.add("关闭");
        return labels;
    }

    private boolean[] toolStates() {
        return new boolean[] {
            biomeMode(),
            false,
            false,
            config.fullscreenNetherPortalsVisible,
            config.fullscreenEndGatewaysVisible,
            false,
            false
        };
    }

    private boolean[] toolEnabled() {
        final boolean seedKnown = predictionState.seedKnown();
        return new boolean[] {
            companion.biomeMapAllowed(),
            companion.structureSearchAllowed() && seedKnown,
            companion.biomeMapAllowed() && seedKnown,
            config.portalMarkersEnabled,
            config.portalMarkersEnabled,
            true,
            true
        };
    }

    private void clickTool(final int tool) {
        switch (tool) {
            case 0 -> {
                if (!companion.biomeMapAllowed()) {
                    return;
                }
                config.fullscreenDisplayMode = biomeMode()
                    ? FullscreenDisplayMode.TERRAIN : FullscreenDisplayMode.BIOME;
                saveConfig();
            }
            case 1 -> openSearch(MapSearchMode.STRUCTURE);
            case 2 -> openSearch(MapSearchMode.BIOME);
            case 3 -> {
                if (!config.portalMarkersEnabled) {
                    return;
                }
                config.fullscreenNetherPortalsVisible = !config.fullscreenNetherPortalsVisible;
                saveConfig();
            }
            case 4 -> {
                if (!config.portalMarkersEnabled) {
                    return;
                }
                config.fullscreenEndGatewaysVisible = !config.fullscreenEndGatewaysVisible;
                saveConfig();
            }
            case 5 -> centerOnPlayer();
            case 6 -> close();
            default -> {
            }
        }
    }

    private void centerOnPlayer() {
        if (this.client.player == null) {
            return;
        }
        centerX = this.client.player.getX();
        centerZ = this.client.player.getZ();
    }

    private void saveConfig() {
        final AbridgeMapClient app = AbridgeMapClient.get();
        if (app != null && app.configIo() != null) {
            app.configIo().save(config);
        }
    }

    private void openSearch(final MapSearchMode mode) {
        if (!predictionState.seedKnown()
            || mode == MapSearchMode.STRUCTURE && !companion.structureSearchAllowed()
            || mode == MapSearchMode.BIOME && !companion.biomeMapAllowed()) {
            return;
        }
        final DimensionId dimension = viewSession().dimension();
        MinecraftAccess.setScreen(
            MinecraftClient.getInstance(),
            new StructureSearchScreen(
                this, structureMarkers, dimension,
                new ArrayList<>(structureMarkers.availableTypes(dimension)), mode
            )
        );
    }

    private void drawStatusBar(final GuiDraw draw, final int mouseX, final int mouseY) {
        final int barTop = height - STATUS_HEIGHT;
        draw.fill(0, barTop, width, height, withAlpha(UiTheme.SIDEBAR, 0xEE));
        draw.fill(0, barTop, width, barTop + 1, withAlpha(UiTheme.BORDER, 0xFF));
        draw.fill(MARGIN, barTop, MARGIN + 18, barTop + 1, UiTheme.ACCENT);

        final String scaleValue = String.format(Locale.ROOT, "%.2f", scale);
        final String entitiesValue = Integer.toString(radarScanner.snapshot().size());
        final String playerValue;
        if (this.client.player != null) {
            playerValue = this.client.player.getBlockX() + " "
                + this.client.player.getBlockY() + " " + this.client.player.getBlockZ();
        } else {
            playerValue = null;
        }
        final int cursorBlockX = (int) Math.floor(centerX + (mouseX - width / 2.0) * scale);
        final int cursorBlockZ = (int) Math.floor(centerZ + (mouseY - height / 2.0) * scale);
        final String cursorValue = cursorBlockX + " " + cursorBlockZ;
        final String structureValue = hoveredStructure == null
            ? null : Texts.translatable(hoveredStructure.translationKey()).getString();
        final String hints = "左键拖动平移 · 滚轮缩放 · 右键动作 · R 回中";

        final int groupCount = 3 + (playerValue != null ? 1 : 0) + (structureValue != null ? 1 : 0);
        final boolean showEn = MARGIN + statusContentWidth(
            scaleValue, entitiesValue, playerValue, cursorValue, structureValue, hints,
            groupCount, true
        ) <= width - MARGIN;
        final boolean withEn = showEn;

        final float textY = barTop + (STATUS_HEIGHT - this.textRenderer.fontHeight) / 2f;
        int x = MARGIN;
        x = drawStatusGroup(draw, x, textY, "缩放", "ZOOM", scaleValue, UiTheme.TEXT, withEn);
        x = drawStatusSeparator(draw, x, barTop);
        x = drawStatusGroup(draw, x, textY, "实体", "RADAR", entitiesValue, UiTheme.TEXT, withEn);
        x = drawStatusSeparator(draw, x, barTop);
        if (playerValue != null) {
            x = drawStatusGroup(draw, x, textY, "玩家", "POS", playerValue, UiTheme.TEXT, withEn);
            x = drawStatusSeparator(draw, x, barTop);
        }
        x = drawStatusGroup(draw, x, textY, "光标", "CURSOR", cursorValue, UiTheme.TEXT, withEn);
        x = drawStatusSeparator(draw, x, barTop);
        if (structureValue != null) {
            x = drawStatusGroup(draw, x, textY, "结构", "STRUCT", structureValue, UiTheme.ACCENT, withEn);
            x = drawStatusSeparator(draw, x, barTop);
        }
        draw.drawUiText(this.textRenderer, hints, x, textY, fade(UiTheme.MUTED, 0.95f));
    }

    private int statusContentWidth(
        final String scaleValue,
        final String entitiesValue,
        final String playerValue,
        final String cursorValue,
        final String structureValue,
        final String hints,
        final int groupCount,
        final boolean withEn
    ) {
        int content = statusGroupWidth("缩放", "ZOOM", scaleValue, withEn)
            + statusGroupWidth("实体", "RADAR", entitiesValue, withEn)
            + statusGroupWidth("光标", "CURSOR", cursorValue, withEn)
            + groupCount * STATUS_SEPARATOR_WIDTH
            + this.textRenderer.getWidth(hints);
        if (playerValue != null) {
            content += statusGroupWidth("玩家", "POS", playerValue, withEn);
        }
        if (structureValue != null) {
            content += statusGroupWidth("结构", "STRUCT", structureValue, withEn);
        }
        return content;
    }

    private int statusGroupWidth(
        final String zhLabel,
        final String enLabel,
        final String value,
        final boolean withEn
    ) {
        int widthPx = this.textRenderer.getWidth(zhLabel);
        if (withEn) {
            widthPx += 3 + this.textRenderer.getWidth(enLabel);
        }
        return widthPx + 4 + this.textRenderer.getWidth(value);
    }

    private int drawStatusGroup(
        final GuiDraw draw,
        final int x,
        final float textY,
        final String zhLabel,
        final String enLabel,
        final String value,
        final int valueColor,
        final boolean withEn
    ) {
        int cx = x;
        draw.drawUiText(this.textRenderer, zhLabel, cx, textY, withAlpha(UiTheme.MUTED, 0xE6));
        cx += this.textRenderer.getWidth(zhLabel);
        if (withEn) {
            cx += 3;
            draw.drawUiText(this.textRenderer, enLabel, cx, textY, fade(UiTheme.ACCENT, 0.72f));
            cx += this.textRenderer.getWidth(enLabel);
        }
        cx += 4;
        draw.drawUiText(this.textRenderer, value, cx, textY, valueColor);
        return cx + this.textRenderer.getWidth(value);
    }

    private int drawStatusSeparator(final GuiDraw draw, final int x, final int barTop) {
        final int barX = x + 6;
        draw.fill(
            barX, barTop + 5, barX + 1, barTop + STATUS_HEIGHT - 5,
            fade(UiTheme.ACCENT, 0.65f)
        );
        return x + STATUS_SEPARATOR_WIDTH;
    }

    // ------------------------------------------------------------------ right-click menu

    private enum MenuAction {
        GOTO_SURFACE("寻路到地表"),
        GOTO("寻路到这里"),
        MINE_AREA("寻路并自动挖矿"),
        COPY_COORDS("复制坐标"),
        FOLLOW_ENTITY("跟随这个实体"),
        GOTO_ENTITY("前往实体位置"),
        KILL_ENTITY("击杀这个实体"),
        SHEAR_ENTITY("剪羊毛"),
        SHEAR_MISSING("剪羊毛（需要剪刀）"),
        MILK_ENTITY("挤奶"),
        MILK_MISSING("挤奶（需要空桶）"),
        LOOT("查看战利品");

        private final String label;

        MenuAction(final String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private record MenuButton(MenuAction action, int entityId, boolean enabled, String label) {
        MenuButton(final MenuAction action, final int entityId, final boolean enabled) {
            this(action, entityId, enabled, action.label());
        }
    }

    private record ToolHit(int index, int x, int y, int width, int height) {
        boolean contains(final double mouseX, final double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    private void openMenu(final double mouseX, final double mouseY) {
        menuButtons.clear();
        menuOpen = false;
        final MapMarkerRegistry.Marker markedMarker = AutoBridgeMapOverlay.mapMarkerAt(
            this.textRenderer, mouseX, mouseY, width, height, centerX, centerZ, scale,
            viewSession().dimension().toString()
        );
        if (markedMarker != null && MapMarkerRegistry.handleRightClick(
            markedMarker, MinecraftAccess.screen(MinecraftClient.getInstance()))) {
            return;
        }
        final double worldX = centerX + (mouseX - width / 2.0) * scale;
        final double worldZ = centerZ + (mouseY - height / 2.0) * scale;
        menuBlockX = (int) Math.floor(worldX);
        menuBlockZ = (int) Math.floor(worldZ);
        menuGround = groundAt(menuBlockX, menuBlockZ);
        menuStructure = hoveredStructure;
        final MinecraftClient client = MinecraftClient.getInstance();
        final boolean playerPresent = client.player != null;
        final Entity entity = radarEntityAt(mouseX, mouseY, width / 2.0, height / 2.0);
        final int entityId = entity == null ? -1 : entity.getId();
        if (entity != null) {
            final boolean valid = playerPresent && client.world != null
                && isValidMenuEntity(client, entity);
            menuButtons.add(new MenuButton(MenuAction.FOLLOW_ENTITY, entityId, valid));
            menuButtons.add(new MenuButton(MenuAction.GOTO_ENTITY, entityId, valid));
            if (entity instanceof LivingEntity) {
                menuButtons.add(new MenuButton(MenuAction.KILL_ENTITY, entityId, valid));
            }
            if (entity instanceof SheepEntity) {
                final boolean shears = playerPresent && client.player != null
                    && MapActionExecutor.hasHotbarItem(client.player, Items.SHEARS);
                menuButtons.add(new MenuButton(
                    shears ? MenuAction.SHEAR_ENTITY : MenuAction.SHEAR_MISSING, entityId,
                    shears && valid
                ));
            }
            if (entity instanceof CowEntity) {
                final boolean bucket = playerPresent && client.player != null
                    && MapActionExecutor.hasHotbarItem(client.player, Items.BUCKET);
                menuButtons.add(new MenuButton(
                    bucket ? MenuAction.MILK_ENTITY : MenuAction.MILK_MISSING, entityId,
                    bucket && valid
                ));
            }
        } else {
            final boolean canGoto = playerPresent && client.world != null
                && viewingLiveSession()
                && resolveStandableFeet(menuBlockX, menuBlockZ, menuGround) != null;
            if (surfaceNavigationActive()) {
                menuButtons.add(new MenuButton(
                    MenuAction.GOTO_SURFACE, -1, canSurfaceGoto(client), "寻路到地表"));
                menuButtons.add(new MenuButton(
                    MenuAction.GOTO, -1, canGoto, "精确寻路（原版）"));
            } else {
                menuButtons.add(new MenuButton(MenuAction.GOTO, -1, canGoto));
            }
            menuButtons.add(new MenuButton(MenuAction.MINE_AREA, -1, canGoto));
            menuButtons.add(new MenuButton(MenuAction.COPY_COORDS, -1, playerPresent));
        }
        if (menuStructure != null && structureMarkers.lootSupported(menuStructure.type())) {
            menuButtons.add(new MenuButton(MenuAction.LOOT, -1, viewingLiveSession()));
        }
        if (menuButtons.isEmpty()) {
            return;
        }
        int widest = 0;
        for (final MenuButton button : menuButtons) {
            widest = Math.max(widest, this.textRenderer.getWidth(button.label()));
        }
        final int hotkeyWidth = this.textRenderer.getWidth("1") + 6;
        menuWidth = widest + hotkeyWidth + MENU_PADDING * 2;
        menuHeight = MENU_PADDING * 2
            + menuButtons.size() * MENU_ITEM_HEIGHT
            + Math.max(0, menuButtons.size() - 1) * MENU_ITEM_GAP;
        menuX = placeMenuAxis((int) mouseX + 2, menuWidth, width);
        menuY = placeMenuAxis((int) mouseY + 2, menuHeight, height);
        menuOpen = true;
    }

    private static int placeMenuAxis(final int desired, final int size, final int viewport) {
        return Math.max(MARGIN, Math.min(desired, viewport - MARGIN - size));
    }

    private void drawMenu(final GuiDraw draw, final int mouseX, final int mouseY) {
        if (!menuOpen) {
            return;
        }
        drawProCard(
            draw, menuX, menuY, menuWidth, menuHeight, 6,
            withAlpha(UiTheme.CARD, 0xFA), withAlpha(UiTheme.BORDER_STRONG, 0xFF), true, true
        );
        // Subtle accent hairline along the top edge of the context card.
        fillRounded(
            draw, menuX + 6, menuY + 1, menuWidth - 12, 1, 0,
            fade(UiTheme.ACCENT, 0.55f), true
        );
        for (int index = 0; index < menuButtons.size(); index++) {
            final MenuButton button = menuButtons.get(index);
            final int itemX = menuX + MENU_PADDING;
            final int itemY = menuY + MENU_PADDING + index * (MENU_ITEM_HEIGHT + MENU_ITEM_GAP);
            final int itemWidth = menuWidth - MENU_PADDING * 2;
            final boolean hovered = button.enabled()
                && mouseX >= itemX && mouseX < itemX + itemWidth
                && mouseY >= itemY && mouseY < itemY + MENU_ITEM_HEIGHT;
            if (hovered) {
                drawProCard(
                    draw, itemX, itemY, itemWidth, MENU_ITEM_HEIGHT, 4,
                    withAlpha(UiTheme.ACCENT_DIM, 0xF2), fade(UiTheme.ACCENT, 0.72f), false, true
                );
                fillRounded(
                    draw, itemX, itemY + 2, 2, MENU_ITEM_HEIGHT - 4, 1,
                    UiTheme.ACCENT, true
                );
            }
            final int labelY = itemY + (MENU_ITEM_HEIGHT - this.textRenderer.fontHeight) / 2;
            final boolean missingItem = button.action() == MenuAction.SHEAR_MISSING
                || button.action() == MenuAction.MILK_MISSING;
            final int labelColor;
            if (!button.enabled()) {
                labelColor = missingItem
                    ? withAlpha(UiTheme.DANGER, 0xD8) : withAlpha(UiTheme.MUTED, 0xB8);
            } else {
                labelColor = hovered ? UiTheme.ACCENT : UiTheme.TEXT;
            }
            draw.drawUiText(
                this.textRenderer, button.label(), itemX + 2, labelY, labelColor
            );
            if (index < MENU_HOTKEY_KEYS.length) {
                final String digit = Integer.toString(index + 1);
                final int digitWidth = this.textRenderer.getWidth(digit);
                final int keyWidth = digitWidth + 2;
                final int keyHeight = 11;
                final int keyX = itemX + itemWidth - keyWidth - 1;
                final int keyY = itemY + (MENU_ITEM_HEIGHT - keyHeight) / 2;
                final boolean activeKey = hovered && button.enabled();
                drawProCard(
                    draw, keyX, keyY, keyWidth, keyHeight, 2,
                    activeKey
                        ? withAlpha(UiTheme.ACCENT_DIM, 0xF0)
                        : withAlpha(UiTheme.FIELD, 0xD8),
                    activeKey
                        ? fade(UiTheme.ACCENT, 0.68f)
                        : withAlpha(UiTheme.BORDER, 0xC0),
                    false, true
                );
                final int digitColor = !button.enabled()
                    ? withAlpha(UiTheme.MUTED, 0x80)
                    : activeKey ? UiTheme.ACCENT : withAlpha(UiTheme.MUTED, 0xFF);
                draw.drawUiText(
                    this.textRenderer, digit,
                    keyX + (keyWidth - digitWidth) / 2f,
                    keyY + (keyHeight - this.textRenderer.fontHeight) / 2f,
                    digitColor
                );
            }
        }
    }

    private void closeMenu() {
        menuOpen = false;
        menuButtons.clear();
        menuStructure = null;
    }

    private void clickMenu(final double mouseX, final double mouseY) {
        if (!menuOpen) {
            return;
        }
        final int itemWidth = menuWidth - MENU_PADDING * 2;
        final int itemX = menuX + MENU_PADDING;
        for (int index = 0; index < menuButtons.size(); index++) {
            final int itemY = menuY + MENU_PADDING + index * (MENU_ITEM_HEIGHT + MENU_ITEM_GAP);
            if (mouseX >= itemX && mouseX < itemX + itemWidth
                && mouseY >= itemY && mouseY < itemY + MENU_ITEM_HEIGHT) {
                final MenuButton button = menuButtons.get(index);
                if (button.enabled()) {
                    final StructureIndex.Marker lootTarget = menuStructure;
                    closeMenu();
                    runMenuAction(button.action(), button.entityId(), lootTarget);
                }
                return;
            }
        }
    }

    private void runMenuAction(
        final MenuAction action,
        final int entityId,
        final StructureIndex.Marker lootTarget
    ) {
        final MinecraftClient client = MinecraftClient.getInstance();
        switch (action) {
            case GOTO_SURFACE -> runGroundSurfaceGoto();
            case GOTO -> runGroundGoto();
            case MINE_AREA -> runGroundMine();
            case COPY_COORDS -> copyGroundCoords();
            case FOLLOW_ENTITY, GOTO_ENTITY, KILL_ENTITY, SHEAR_ENTITY, MILK_ENTITY ->
                runEntityAction(action, entityId);
            case SHEAR_MISSING, MILK_MISSING -> {
                // Greyed out by construction; the missing-item entries never run.
            }
            case LOOT -> {
                if (lootTarget != null) {
                    MinecraftAccess.setScreen(
                        client, StructureLootScreen.create(lootTarget, structureMarkers)
                    );
                }
            }
        }
    }

    private void runGroundGoto() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            return;
        }
        final BlockPos feet = resolveStandableFeet(menuBlockX, menuBlockZ, menuGround);
        if (feet == null) {
            notifyPlayer(client.player, "目标列没有可站立位置");
            return;
        }
        final PathController controller = PathController.INSTANCE;
        if (controller.startGoto(feet)) {
            notifyPlayer(client.player, "寻路到 (" + feet.getX() + ", " + feet.getY() + ", " + feet.getZ() + ")");
        } else {
            notifyPlayer(client.player, statusOr(controller, "无法寻路到该位置"));
        }
    }

    private boolean surfaceNavigationActive() {
        final MinecraftClient client = MinecraftClient.getInstance();
        return PathingConfig.surfaceNavigation && client != null && client.world != null
            && client.world.getRegistryKey() == World.OVERWORLD;
    }

    private boolean canSurfaceGoto(final MinecraftClient client) {
        if (client.player == null || client.world == null || !viewingLiveSession()
            || !surfaceNavigationActive()) {
            return false;
        }
        if (!client.world.getChunkManager().isChunkLoaded(menuBlockX >> 4, menuBlockZ >> 4)) {
            return true;
        }
        return SurfaceNavigation.resolveTarget(
            client.world, menuBlockX, menuBlockZ,
            PathingConfig.allowOpenDoors, PathingConfig.allowSwimming
        ) != null;
    }

    private void runGroundSurfaceGoto() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            return;
        }
        final int predictedFeetY = menuGround.known() && menuGround.surfaceY().isPresent()
            ? menuGround.surfaceY().getAsInt() + 1
            : GoalSurfaceXZ.UNKNOWN_Y;
        final PathController controller = PathController.INSTANCE;
        if (controller.startSurfaceGoto(menuBlockX, menuBlockZ, predictedFeetY)) {
            final Goal goal = controller.getCurrentGoal();
            if (goal instanceof GoalBlock gb) {
                notifyPlayer(client.player,
                    "寻路到地表 (" + gb.getX() + ", " + gb.getY() + ", " + gb.getZ() + ")");
            } else {
                notifyPlayer(client.player, "寻路到地表 (" + menuBlockX + ", " + menuBlockZ + ")");
            }
        } else {
            notifyPlayer(client.player, statusOr(controller, "无法寻路到该地表位置"));
        }
    }

    private void runGroundMine() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            return;
        }
        final BlockPos center;
        if (surfaceNavigationActive()) {
            if (client.world.getChunkManager().isChunkLoaded(menuBlockX >> 4, menuBlockZ >> 4)) {
                center = SurfaceNavigation.resolveTarget(
                    client.world, menuBlockX, menuBlockZ,
                    PathingConfig.allowOpenDoors, PathingConfig.allowSwimming
                );
                if (center == null) {
                    notifyPlayer(client.player, "目标附近没有可站立的表面落点，无法前往挖矿");
                    return;
                }
            } else {
                int predictedFeetY = menuGround.known() && menuGround.surfaceY().isPresent()
                    ? menuGround.surfaceY().getAsInt() + 1 : client.player.getBlockY();
                center = new BlockPos(menuBlockX, predictedFeetY, menuBlockZ);
            }
        } else {
            center = resolveStandableFeet(menuBlockX, menuBlockZ, menuGround);
            if (center == null) {
                notifyPlayer(client.player, "目标列没有可站立位置，无法前往挖矿");
                return;
            }
        }
        final String error = MineMapExecutor.INSTANCE.startAt(center);
        if (error == null) {
            notifyPlayer(
                client.player,
                "前往 (" + center.getX() + ", " + center.getY() + ", " + center.getZ() + ") 并自动挖矿"
            );
            close();
        } else {
            notifyPlayer(client.player, "无法开始地图挖矿：" + error);
        }
    }

    private void copyGroundCoords() {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) {
            return;
        }
        final BlockPos feet = resolveStandableFeet(menuBlockX, menuBlockZ, menuGround);
        final int y;
        if (feet != null) {
            y = feet.getY();
        } else if (menuGround.known() && menuGround.surfaceY().isPresent()) {
            y = menuGround.surfaceY().getAsInt() + 1;
        } else {
            y = 0;
        }
        final String text = menuBlockX + " " + y + " " + menuBlockZ;
        if (client.keyboard != null) {
            client.keyboard.setClipboard(text);
        }
        notifyPlayer(client.player, "已复制坐标: " + text);
    }

    private void runEntityAction(final MenuAction action, final int entityId) {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) {
            return;
        }
        final Entity entity = entityId < 0 ? null : client.world.getEntityById(entityId);
        if (!isValidMenuEntity(client, entity)) {
            notifyPlayer(client.player, "目标实体已不存在");
            return;
        }
        switch (action) {
            case FOLLOW_ENTITY -> {
                final PathController controller = PathController.INSTANCE;
                if (controller.startFollowEntity(entity)) {
                    notifyPlayer(client.player, "跟随 " + entity.getName().getString());
                } else {
                    notifyPlayer(client.player, statusOr(controller, "无法跟随该实体"));
                }
            }
            case GOTO_ENTITY -> {
                final PathController controller = PathController.INSTANCE;
                final BlockPos pos = entity.getBlockPos();
                if (controller.startGoto(pos)) {
                    notifyPlayer(
                        client.player,
                        "前往实体 (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")"
                    );
                } else {
                    notifyPlayer(client.player, statusOr(controller, "无法前往该实体"));
                }
            }
            case KILL_ENTITY -> {
                final boolean ok = entity instanceof LivingEntity
                    && MapActionExecutor.INSTANCE.startKill(entity);
                notifyPlayer(
                    client.player, ok ? "开始击杀 " + entity.getName().getString() : "无法击杀该实体"
                );
            }
            case SHEAR_ENTITY -> {
                final boolean ok = entity instanceof SheepEntity
                    && MapActionExecutor.INSTANCE.startShear(entity);
                notifyPlayer(client.player, ok ? "准备剪羊毛" : "无法对该羊剪羊毛");
            }
            case MILK_ENTITY -> {
                final boolean ok = entity instanceof CowEntity
                    && MapActionExecutor.INSTANCE.startMilk(entity);
                notifyPlayer(client.player, ok ? "准备挤奶" : "无法对该牛挤奶");
            }
            default -> {
            }
        }
    }

    private static boolean isValidMenuEntity(final MinecraftClient client, final Entity entity) {
        return entity != null
            && client.player != null
            && entity != client.player
            && !(entity instanceof PlayerEntity)
            && entity.isAlive()
            && !entity.isRemoved()
            && entity.getWorld() == client.world;
    }

    /** Finds the nearest standable feet cell in the target column around its ground answer. */
    private BlockPos resolveStandableFeet(
        final int blockX,
        final int blockZ,
        final ColumnStore.SurfaceLookup ground
    ) {
        final MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) {
            return null;
        }
        final World world = client.world;
        final int startY;
        if (ground != null && ground.known() && ground.surfaceY().isPresent()) {
            startY = ground.surfaceY().getAsInt() + 1;
        } else if (client.player != null) {
            startY = client.player.getBlockY();
        } else {
            return null;
        }
        if (!client.world.getChunkManager().isChunkLoaded(blockX >> 4, blockZ >> 4)) {
            // 远处未加载区块：直接用地图高度作为远距离寻路目标，玩家走近后由分段寻路接管
            return new BlockPos(blockX, startY, blockZ);
        }
        final int lowY = Math.max(startY - 32, world.getBottomY() + 1);
        for (int y = startY; y >= lowY; y--) {
            final BlockPos feet = new BlockPos(blockX, y, blockZ);
            if (isStandableFeet(world, feet)) {
                return feet;
            }
        }
        for (int y = startY + 1; y <= startY + 3; y++) {
            final BlockPos feet = new BlockPos(blockX, y, blockZ);
            if (isStandableFeet(world, feet)) {
                return feet;
            }
        }
        return null;
    }

    private static boolean isStandableFeet(final World world, final BlockPos feet) {
        return world.isInBuildLimit(feet)
            && world.isInBuildLimit(feet.up(1))
            && world.isInBuildLimit(feet.down(1))
            && PathBlockRules.canWalkThrough(world, feet, false)
            && PathBlockRules.canWalkThrough(world, feet.up(1), false)
            && PathBlockRules.canWalkOn(world, feet.down(1));
    }

    private static String statusOr(final PathController controller, final String fallback) {
        final String status = controller.getStatusText();
        return status == null || status.isEmpty() ? fallback : status;
    }

    private static void notifyPlayer(final ClientPlayerEntity player, final String message) {
        if (player != null && message != null && !message.isEmpty()) {
            player.sendMessage(Text.literal(message), true);
        }
    }

    /**
     * Finds the non-player radar entity under the cursor using the same projection as
     * {@link #drawRadar}; player entries and stale/removed entities are ignored.
     */
    Entity radarEntityAt(
        final double mouseX,
        final double mouseY,
        final double mapCenterX,
        final double mapCenterY
    ) {
        if (!viewingLiveSession() || !config.radarEnabled
            || this.client == null || this.client.world == null || this.client.player == null
            || !(scale > 0.0) || !Double.isFinite(scale)) {
            return null;
        }
        final double pxPerBlock = 1.0 / scale;
        final double hitRadius = Math.max(8.0, config.radarIconSize / 2.0 + 2.0);
        double bestDistance = Double.POSITIVE_INFINITY;
        Entity best = null;
        for (final RadarEntry entry : radarScanner.snapshot()) {
            if (entry.playerId() != null) {
                continue;
            }
            final Entity entity = this.client.world.getEntityById(entry.entityId());
            if (entity == null || entity == this.client.player || entity instanceof PlayerEntity
                || !entity.isAlive() || entity.isRemoved()) {
                continue;
            }
            final double screenX = mapCenterX + (entity.getX() - centerX) * pxPerBlock;
            final double screenY = mapCenterY + (entity.getZ() - centerZ) * pxPerBlock;
            final double distance = Math.hypot(mouseX - screenX, mouseY - screenY);
            if (distance <= hitRadius && distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ input

    private boolean overToolbar(final double mouseX, final double mouseY) {
        if (embeddedLayout != null) {
            return false;
        }
        for (final ToolHit hit : toolHits) {
            if (hit.contains(mouseX, mouseY)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(final int keyCode, final int scanCode, final int modifiers) {
        if (swallowWhileClosing(keyCode, scanCode)) {
            return true;
        }
        if (keyCode == Keys.ESCAPE && menuOpen) {
            closeMenu();
            return true;
        }
        if (keyCode == Keys.R && embeddedLayout == null) {
            centerOnPlayer();
            return true;
        }
        if (openMapKey != null && openMapKey.matchesKey(keyCode, scanCode)) {
            close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(final double mouseX, final double mouseY, final int button) {
        if (isClosing()) {
            return true;
        }
        if (menuOpen) {
            if (button == MouseButtons.RIGHT) {
                closeMenu();
                if (!overToolbar(mouseX, mouseY)) {
                    openMenu(mouseX, mouseY);
                }
            } else {
                clickMenu(mouseX, mouseY);
                closeMenu();
            }
            return true;
        }
        if (button == MouseButtons.RIGHT) {
            if (!overToolbar(mouseX, mouseY)) {
                openMenu(mouseX, mouseY);
            }
            return true;
        }
        if (button == MouseButtons.LEFT) {
            if (overToolbar(mouseX, mouseY)) {
                for (final ToolHit hit : toolHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        clickTool(hit.index());
                        return true;
                    }
                }
            }
            mapPointerPress = true;
            mapDragged = false;
            leftPressX = mouseX;
            leftPressY = mouseY;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(final double mouseX, final double mouseY, final int button) {
        if (isClosing()) {
            return true;
        }
        if (button == MouseButtons.LEFT && mapPointerPress) {
            mapPointerPress = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(
        final double mouseX,
        final double mouseY,
        final int button,
        final double deltaX,
        final double deltaY
    ) {
        if (button == MouseButtons.LEFT && mapPointerPress) {
            if (Math.hypot(mouseX - leftPressX, mouseY - leftPressY) >= CLICK_DRAG_TOLERANCE_PX) {
                mapDragged = true;
            }
            centerX -= deltaX * scale;
            centerZ -= deltaY * scale;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseScrolled(
        final double mouseX,
        final double mouseY,
        final double horizontalAmount,
        final double amount
    ) {
        if (isClosing()) {
            return true;
        }
        if (menuOpen) {
            closeMenu();
            return true;
        }
        if (amount == 0) {
            return false;
        }
        return zoomAt(mouseX, mouseY, width / 2.0, height / 2.0, amount);
    }

    private boolean zoomAt(
        final double mouseX,
        final double mouseY,
        final double viewportCenterX,
        final double viewportCenterY,
        final double amount
    ) {
        final double oldScale = scale;
        final double newScale = config.clampFullscreenMapScale(
            oldScale * (amount > 0 ? 1.0 / ZOOM_STEP : ZOOM_STEP)
        );
        if (newScale != oldScale) {
            final double cursorWorldX = centerX + (mouseX - viewportCenterX) * oldScale;
            final double cursorWorldZ = centerZ + (mouseY - viewportCenterY) * oldScale;
            centerX = cursorWorldX - (mouseX - viewportCenterX) * newScale;
            centerZ = cursorWorldZ - (mouseY - viewportCenterY) * newScale;
            scale = newScale;
        }
        return true;
    }

    // ------------------------------------------------------------------ embedded split-map pane

    void renderEmbedded(
        final GuiDraw draw,
        final int mouseX,
        final int mouseY,
        final float tickDelta,
        final SplitMapLayout layout
    ) {
        final int previousWidth = width;
        final int previousHeight = height;
        final double previousCenterX = centerX;
        final SplitMapLayout previousEmbeddedLayout = embeddedLayout;
        width = layout.mapRenderWidth();
        height = layout.mapHeight();
        centerX = layout.renderCenterX(centerX, scale);
        embeddedLayout = layout;
        final boolean pointerInside = layout.containsMap(mouseX, mouseY);
        final int mapMouseX = pointerInside ? mouseX : (int) layout.mapCenterX();
        final int mapMouseY = pointerInside ? mouseY : (int) layout.mapCenterY();
        try {
            renderContents(draw, mapMouseX, mapMouseY, tickDelta);
        } finally {
            embeddedLayout = previousEmbeddedLayout;
            centerX = previousCenterX;
            width = previousWidth;
            height = previousHeight;
        }
    }

    boolean renderEmbeddedPanelBlur(final GuiDraw draw, final SplitMapLayout layout) {
        if (!companion.worldMapAllowed()) {
            return false;
        }
        return embeddedBlur.render(
            draw, this.client, layout, matrices -> renderEmbeddedBackdrop(matrices, layout)
        );
    }

    private void renderEmbeddedBackdrop(final MatrixStack matrices, final SplitMapLayout layout) {
        final int previousWidth = width;
        final int previousHeight = height;
        final double previousCenterX = centerX;
        width = layout.mapRenderWidth();
        height = layout.mapHeight();
        centerX = layout.renderCenterX(centerX, scale);
        try {
            GuiShapes.fillRect(matrices, 0, 0, width, height, UiTheme.MAP_BG);
            textures.syncUploads();
            drawTiles(matrices, false);
        } finally {
            centerX = previousCenterX;
            width = previousWidth;
            height = previousHeight;
        }
    }

    void panEmbedded(final double deltaX, final double deltaY) {
        centerX -= deltaX * scale;
        centerZ -= deltaY * scale;
    }

    boolean zoomEmbedded(
        final double mouseX,
        final double mouseY,
        final double amount,
        final SplitMapLayout layout
    ) {
        return zoomAt(mouseX, mouseY, layout.mapCenterX(), layout.mapCenterY(), amount);
    }
}
