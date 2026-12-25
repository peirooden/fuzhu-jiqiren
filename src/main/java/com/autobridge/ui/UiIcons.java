package com.autobridge.ui;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;

/** AbridgeMap 风格的白色 alpha 遮罩图标（运行时按主题色染色）。 */
public final class UiIcons {

    private static final String NAMESPACE = "autobridge_special";
    private static final String BASE = "textures/gui/abridgemap/";

    public static final Identifier NAV_GOTO = tex("map_coordinate_jump");
    public static final Identifier NAV_ENTITIES = tex("group_view");
    public static final Identifier NAV_CAMERA = tex("screenshot_visibility");
    public static final Identifier NAV_MODULES = tex("map_chunk_grid");
    public static final Identifier NAV_SETTINGS = tex("map_settings");

    public static final Identifier TARGET = tex("map_coordinate_jump");
    public static final Identifier TIMELINE = tex("map_timeline");
    public static final Identifier SETTINGS = tex("map_settings");
    public static final Identifier CAMERA = tex("screenshot_visibility");
    public static final Identifier ACTIONS = tex("group_actions");
    public static final Identifier MEASURE = tex("measure");
    public static final Identifier VIEW = tex("group_view");
    public static final Identifier TERRAIN = tex("map_terrain");
    public static final Identifier BIOME = tex("map_biome");
    public static final Identifier GRID = tex("map_chunk_grid");
    public static final Identifier EXPLORE = tex("map_biome");
    public static final Identifier RANGE = tex("map_loaded_range");
    public static final Identifier WAYPOINT = tex("waypoint_local");
    public static final Identifier SEARCH = tex("structure_search");
    public static final Identifier TIMINGS = tex("chunk_timings");
    public static final Identifier EXPORT = tex("map_export");

    public static final Identifier PLAYER_MARKER = Identifier.of(NAMESPACE, BASE + "markers/player_marker_modern.png");
    public static final Identifier PLAYER_MARKER_TRADITIONAL = Identifier.of(NAMESPACE, BASE + "markers/player_marker_traditional.png");

    private UiIcons() {
    }

    private static Identifier tex(String name) {
        return Identifier.of(NAMESPACE, BASE + name + ".png");
    }

    /** 绘制 64×64 遮罩图标并染成 argb 颜色（会自动恢复 shader color）。 */
    public static void draw(DrawContext ctx, Identifier texture, int x, int y, int size, int argb) {
        if (texture == null || size <= 0) {
            return;
        }
        float a = ((argb >>> 24) & 0xFF) / 255.0F;
        float r = ((argb >>> 16) & 0xFF) / 255.0F;
        float g = ((argb >>> 8) & 0xFF) / 255.0F;
        float b = (argb & 0xFF) / 255.0F;
        ctx.setShaderColor(r, g, b, a);
        ctx.drawTexture(texture, x, y, size, size, 0.0F, 0.0F, 64, 64, 64, 64);
        ctx.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    public static Identifier featureIcon(String id) {
        return switch (id == null ? "" : id) {
            case "mining" -> MEASURE;
            case "explore" -> EXPLORE;
            case "build" -> TERRAIN;
            case "farm" -> GRID;
            case "elytra" -> WAYPOINT;
            case "entity" -> VIEW;
            case "visual" -> VIEW;
            case "supply" -> ACTIONS;
            default -> SEARCH;
        };
    }
}
