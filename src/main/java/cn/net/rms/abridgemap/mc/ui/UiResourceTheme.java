package cn.net.rms.abridgemap.mc.ui;

import cn.net.rms.abridgemap.compat.Ids;
import cn.net.rms.abridgemap.core.config.AbridgeMapConfig;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resource.ResourceManager;
import net.minecraft.util.Identifier;

/**
 * Resolves resource-pack UI overrides without making the renderers know pack provenance or
 * third-party atlas coordinates.
 *
 * <p>Project-native resources win over Xaero compatibility resources. A Xaero atlas is used when
 * it is supplied by a resource pack, but merely installing Xaero does not silently reskin this
 * mod. This keeps the normal AbridgeMap appearance stable while allowing an existing Xaero pack to
 * survive a migration unchanged.
 */
public final class UiResourceTheme {
    private static final int XAERO_ATLAS_SIZE = 256;
    private static final Identifier VANILLA_BUTTON_RESOURCE = Ids.of(
        "minecraft", "textures/gui/sprites/widget/button.png"
    );
    private static final Identifier XAERO_MINIMAP_FRAME = Ids.of(
        "xaerobetterpvp", "gui/minimap_frame.png"
    );
    private static final Identifier XAERO_MINIMAP_GUI = Ids.of(
        "xaerobetterpvp", "gui/guis.png"
    );
    private static final Identifier XAERO_WORLD_MAP_GUI = Ids.of(
        "xaeroworldmap", "gui/gui.png"
    );
    private static final Identifier ABRIDGE_SQUARE_FRAME = Ids.of(
        "abridgemap", "textures/gui/minimap_frame_square.png"
    );
    private static final Identifier ABRIDGE_CIRCLE_FRAME = Ids.of(
        "abridgemap", "textures/gui/minimap_frame_circle.png"
    );
    private static final Identifier ABRIDGE_PLAYER_MARKER = Ids.of(
        "abridgemap", "textures/gui/player_marker.png"
    );
    private static final Map<Identifier, UiIcon> XAERO_WORLD_MAP_ICONS = xaeroIcons();

    private static final Supplier<AbridgeMapConfig.ControlStyle> DEFAULT_CONTROL_STYLE_SUPPLIER =
        () -> AbridgeMapConfig.ControlStyle.AUTO;

    private boolean xaeroMinimapFrame;
    private boolean xaeroWorldMapGui;
    private boolean abridgemapSquareFrame;
    private boolean abridgemapCircleFrame;
    private boolean abridgemapPlayerMarker;
    private boolean xaeroPlayerMarker;
    private boolean vanillaButtonStyle;
    private Set<Identifier> overriddenAbridgeMapIcons = Set.of();
    private final Supplier<AbridgeMapConfig.ControlStyle> controlStyleSupplier;

    public UiResourceTheme() {
        this(DEFAULT_CONTROL_STYLE_SUPPLIER);
    }

    public UiResourceTheme(final Supplier<AbridgeMapConfig.ControlStyle> controlStyleSupplier) {
        this(false, false, false, false, Set.of(), controlStyleSupplier);
    }

    UiResourceTheme(
        final boolean xaeroMinimapFrame,
        final boolean xaeroWorldMapGui,
        final boolean abridgemapSquareFrame,
        final boolean abridgemapCircleFrame,
        final Set<Identifier> overriddenAbridgeMapIcons
    ) {
        this(
            xaeroMinimapFrame,
            xaeroWorldMapGui,
            abridgemapSquareFrame,
            abridgemapCircleFrame,
            overriddenAbridgeMapIcons,
            DEFAULT_CONTROL_STYLE_SUPPLIER
        );
    }

    UiResourceTheme(
        final boolean xaeroMinimapFrame,
        final boolean xaeroWorldMapGui,
        final boolean abridgemapSquareFrame,
        final boolean abridgemapCircleFrame,
        final Set<Identifier> overriddenAbridgeMapIcons,
        final Supplier<AbridgeMapConfig.ControlStyle> controlStyleSupplier
    ) {
        this.xaeroMinimapFrame = xaeroMinimapFrame;
        this.xaeroWorldMapGui = xaeroWorldMapGui;
        this.abridgemapSquareFrame = abridgemapSquareFrame;
        this.abridgemapCircleFrame = abridgemapCircleFrame;
        this.overriddenAbridgeMapIcons = Set.copyOf(overriddenAbridgeMapIcons);
        this.controlStyleSupplier = controlStyleSupplier;
    }

    public void reload(final ResourceManager manager) {
        // The client entrypoint runs before Minecraft assigns its resource manager. The registered
        // reload listener supplies the real manager during the initial resource load that follows.
        if (manager == null) {
            return;
        }
        final boolean xaeroMinimapLoaded = FabricLoader.getInstance().isModLoaded("xaerominimap");
        xaeroMinimapFrame = suppliedByResourcePack(manager, XAERO_MINIMAP_FRAME, xaeroMinimapLoaded);
        xaeroPlayerMarker = suppliedByResourcePack(manager, XAERO_MINIMAP_GUI, xaeroMinimapLoaded);
        xaeroWorldMapGui = suppliedByResourcePack(
            manager, XAERO_WORLD_MAP_GUI, FabricLoader.getInstance().isModLoaded("xaeroworldmap")
        );
        abridgemapSquareFrame = resourceCount(manager, ABRIDGE_SQUARE_FRAME) > 0;
        abridgemapCircleFrame = resourceCount(manager, ABRIDGE_CIRCLE_FRAME) > 0;
        abridgemapPlayerMarker = resourceCount(manager, ABRIDGE_PLAYER_MARKER) > 0;
        vanillaButtonStyle = resourceCount(manager, VANILLA_BUTTON_RESOURCE) > 1;

        final Set<Identifier> overridden = new HashSet<>();
        for (final Identifier icon : XAERO_WORLD_MAP_ICONS.keySet()) {
            if (resourceCount(manager, icon) > 1) {
                overridden.add(icon);
            }
        }
        overriddenAbridgeMapIcons = Set.copyOf(overridden);
    }

    public UiIcon icon(final Identifier abridgemapIcon) {
        if (!xaeroWorldMapGui || overriddenAbridgeMapIcons.contains(abridgemapIcon)) {
            return UiIcon.monochrome(abridgemapIcon);
        }
        return XAERO_WORLD_MAP_ICONS.getOrDefault(abridgemapIcon, UiIcon.monochrome(abridgemapIcon));
    }

    /** Vanilla button skin per the configured control style; AUTO defers to resource-pack override detection. */
    public boolean useVanillaButtonStyle() {
        final AbridgeMapConfig.ControlStyle style = controlStyleSupplier.get();
        if (style == null || style == AbridgeMapConfig.ControlStyle.AUTO) {
            return vanillaButtonStyle;
        }
        return style == AbridgeMapConfig.ControlStyle.VANILLA;
    }

    /** Optional player marker supplied only by an enabled resource pack. */
    public Optional<PlayerMarkerTexture> playerMarker() {
        if (abridgemapPlayerMarker) {
            return Optional.of(PlayerMarkerTexture.fullColor(ABRIDGE_PLAYER_MARKER));
        }
        if (xaeroPlayerMarker) {
            return Optional.of(PlayerMarkerTexture.xaero(XAERO_MINIMAP_GUI));
        }
        return Optional.empty();
    }

    static Identifier playerMarkerResource() {
        return ABRIDGE_PLAYER_MARKER;
    }

    static Identifier xaeroPlayerMarkerResource() {
        return XAERO_MINIMAP_GUI;
    }

    static Identifier vanillaButtonResource() {
        return VANILLA_BUTTON_RESOURCE;
    }

    public Optional<MinimapFrame> minimapFrame(final boolean circle) {
        if (circle && abridgemapCircleFrame) {
            return Optional.of(MinimapFrame.overlay(ABRIDGE_CIRCLE_FRAME));
        }
        if (!circle && abridgemapSquareFrame) {
            return Optional.of(MinimapFrame.overlay(ABRIDGE_SQUARE_FRAME));
        }
        if (xaeroMinimapFrame) {
            if (circle) {
                return Optional.of(new MinimapFrame(
                    UiTextureRegion.atlas(
                        XAERO_MINIMAP_FRAME, 0, 210, 137, 4,
                        XAERO_ATLAS_SIZE, XAERO_ATLAS_SIZE
                    ),
                    Layout.XAERO_CIRCLE
                ));
            }
            return Optional.of(new MinimapFrame(
                UiTextureRegion.full(XAERO_MINIMAP_FRAME), Layout.XAERO_SQUARE
            ));
        }
        return Optional.empty();
    }

    private static boolean suppliedByResourcePack(
        final ResourceManager manager,
        final Identifier id,
        final boolean providingModLoaded
    ) {
        return isResourcePackOverride(resourceCount(manager, id), providingModLoaded);
    }


    static boolean isResourcePackOverride(
        final int resourceCount,
        final boolean providingModLoaded
    ) {
        return resourceCount > 0 && (!providingModLoaded || resourceCount > 1);
    }

    private static int resourceCount(final ResourceManager manager, final Identifier id) {
        return manager.getAllResources(id).size();
    }

    private static Map<Identifier, UiIcon> xaeroIcons() {
        final Map<Identifier, UiIcon> icons = new HashMap<>();
        mapNativeIcon(icons, "annotation_circle.png");
        mapNativeIcon(icons, "annotation_clear.png");
        mapNativeIcon(icons, "annotation_collapse.png");
        mapNativeIcon(icons, "annotation_drawing.png");
        mapNativeIcon(icons, "annotation_eraser.png");
        mapNativeIcon(icons, "annotation_freehand.png");
        mapNativeIcon(icons, "annotation_label.png");
        mapNativeIcon(icons, "annotation_line.png");
        mapNativeIcon(icons, "annotation_persistence.png");
        mapNativeIcon(icons, "annotation_persistence_transient.png");
        mapNativeIcon(icons, "annotation_rectangle.png");
        mapNativeIcon(icons, "annotation_redo.png");
        mapNativeIcon(icons, "annotation_select.png");
        mapNativeIcon(icons, "annotation_undo.png");
        mapNativeIcon(icons, "chunk_load_state.png");
        mapNativeIcon(icons, "chunk_load_state_off.png");
        mapNativeIcon(icons, "group_actions.png");
        mapNativeIcon(icons, "group_view.png");
        mapNativeIcon(icons, "map_biome.png");
        mapNativeIcon(icons, "map_biome_off.png");
        mapNativeIcon(icons, "map_terrain.png");
        mapNativeIcon(icons, "map_import.png");
        mapNativeIcon(icons, "measure.png");
        mapNativeIcon(icons, "end_gateway_visibility.png");
        mapNativeIcon(icons, "map_coordinate_jump.png");
        mapNativeIcon(icons, "map_loaded_range.png");
        mapNativeIcon(icons, "map_chunk_grid.png");
        mapNativeIcon(icons, "nether_portal_visibility.png");
        mapNativeIcon(icons, "screenshot_visibility.png");
        mapNativeIcon(icons, "structure_visibility.png");
        mapNativeIcon(icons, "structure_search.png");
        mapNativeIcon(icons, "structure_search_off.png");
        mapNativeIcon(icons, "waypoint_local.png");
        mapNativeIcon(icons, "waypoint_local_off.png");
        mapNativeIcon(icons, "waypoint_shared.png");
        mapNativeIcon(icons, "waypoint_shared_off.png");
        mapNativeIcon(icons, "waypoint_visible.png");
        mapNativeIcon(icons, "waypoint_hidden.png");
        mapNativeIcon(icons, "waypoint_share.png");
        mapNativeIcon(icons, "world_profile.png");
        mapXaeroIcon(icons, "group_waypoints.png", 213, 0, 16, 16);
        mapXaeroIcon(icons, "waypoint_manage.png", 213, 0, 16, 16);
        mapXaeroIcon(icons, "map_export.png", 133, 0, 16, 16);
        mapXaeroIcon(icons, "map_settings.png", 113, 0, 20, 20);
        return Map.copyOf(icons);
    }

    static Set<Identifier> auditedIconIds() {
        return XAERO_WORLD_MAP_ICONS.keySet();
    }

    private static void mapNativeIcon(final Map<Identifier, UiIcon> icons, final String abridgemapFile) {
        final Identifier texture = abridgemapIcon(abridgemapFile);
        icons.put(texture, UiIcon.monochrome(texture));
    }

    private static void mapXaeroIcon(
        final Map<Identifier, UiIcon> icons,
        final String abridgemapFile,
        final int x,
        final int y,
        final int width,
        final int height
    ) {
        icons.put(
            abridgemapIcon(abridgemapFile),
            UiIcon.fullColor(
                UiTextureRegion.atlas(
                    XAERO_WORLD_MAP_GUI, x, y, width, height,
                    XAERO_ATLAS_SIZE, XAERO_ATLAS_SIZE
                )
            )
        );
    }

    private static Identifier abridgemapIcon(final String file) {
        return Ids.of("abridgemap", "textures/gui/" + file);
    }

    /** Texture-region geometry and coloring rules for one resource-pack player marker. */
    public record PlayerMarkerTexture(
        UiTextureRegion texture,
        float x,
        float y,
        float width,
        float height,
        float rotationOffset,
        boolean tintWithFallbackColor,
        float outlineOffsetY
    ) {
        private static final float ABRIDGE_SIZE = 16f;
        // Xaero's 0.5 UI transform combines with its default 0.75 arrow transform.
        private static final float XAERO_DEFAULT_RENDER_SCALE = 0.375f;

        public static PlayerMarkerTexture fullColor(final Identifier texture) {
            return new PlayerMarkerTexture(
                UiTextureRegion.full(texture),
                -ABRIDGE_SIZE / 2f,
                -ABRIDGE_SIZE / 2f,
                ABRIDGE_SIZE,
                ABRIDGE_SIZE,
                0f,
                false,
                0f
            );
        }

        private static PlayerMarkerTexture xaero(final Identifier texture) {
            return new PlayerMarkerTexture(
                UiTextureRegion.atlas(
                    texture, 49, 0, 26, 28, XAERO_ATLAS_SIZE, XAERO_ATLAS_SIZE
                ),
                -13f * XAERO_DEFAULT_RENDER_SCALE,
                -6f * XAERO_DEFAULT_RENDER_SCALE,
                26f * XAERO_DEFAULT_RENDER_SCALE,
                28f * XAERO_DEFAULT_RENDER_SCALE,
                180f,
                true,
                1f
            );
        }
    }

    public record MinimapFrame(UiTextureRegion texture, Layout layout) {
        private static final int XAERO_SQUARE_CONTENT_INSET = 4;

        public static MinimapFrame overlay(final Identifier texture) {
            return new MinimapFrame(UiTextureRegion.full(texture), Layout.OVERLAY);
        }

        /**
         * Insets the map beneath frame artwork that extends four GUI pixels outside Xaero's map
         * rectangle. Full-overlay and circular layouts already define their own clipping shape.
         */
        public int contentInset() {
            return layout == Layout.XAERO_SQUARE ? XAERO_SQUARE_CONTENT_INSET : 0;
        }
    }

    public enum Layout {
        OVERLAY,
        XAERO_SQUARE,
        XAERO_CIRCLE
    }
}
