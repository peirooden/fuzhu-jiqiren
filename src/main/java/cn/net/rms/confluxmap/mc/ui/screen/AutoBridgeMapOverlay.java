package cn.net.rms.confluxmap.mc.ui.screen;

import cn.net.rms.confluxmap.mc.render.GuiShapes;
import cn.net.rms.confluxmap.mc.ui.GuiDraw;
import com.autobridge.config.PathingConfig;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.PathController;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.util.math.BlockPos;

/**
 * AutoBridge overlays drawn on top of the vendored Conflux fullscreen map: the current
 * path/goal and the optional performance stats block. Only the fullscreen map screen
 * calls these (it has already checked the live session and config flags).
 */
final class AutoBridgeMapOverlay {
    private static final int PATH_WALKED_COLOR = 0x99807D8C;
    private static final int PATH_PENDING_COLOR = 0xFF8B5CF6;
    private static final int GOAL_GOLD = 0xFFF59E0B;
    private static final int GOAL_WHITE = 0xFFFFFFFF;
    private static final int STATS_TEXT_COLOR = 0xFFFFFFFF;
    private static final int STATS_MARGIN = 6;
    private static final int MAX_OVERLAY_RECTS = 6000;

    private AutoBridgeMapOverlay() {
    }

    /**
     * Draws the active path (walked segments muted purple, remaining ones bright purple)
     * and the GoalBlock/GoalNear target cross. Coordinates use the fullscreen map's own
     * projection: {@code screenX = width / 2 + (worldX - centerX) / scale}. Everything is
     * batched into a single {@link GuiShapes#fillRects} call.
     */
    static void drawPath(
        final GuiDraw draw,
        final int width,
        final int height,
        final double centerX,
        final double centerZ,
        final double scale
    ) {
        if (!PathingConfig.minimapPath || width <= 0 || height <= 0
            || !(scale > 0.0) || !Double.isFinite(scale)) {
            return;
        }
        final PathController controller = PathController.INSTANCE;
        final List<GuiShapes.ColoredRect> rects = new ArrayList<>();
        final List<BlockPos> path = controller.getCurrentPath();
        if (path != null && path.size() >= 2 && controller.isBusy()) {
            final int index = controller.getPathIndex();
            final double pxPerBlock = 1.0 / scale;
            final double halfWidth = width / 2.0;
            final double halfHeight = height / 2.0;
            for (int i = 0; i < path.size() - 1 && rects.size() < MAX_OVERLAY_RECTS; i++) {
                final BlockPos a = path.get(i);
                final BlockPos b = path.get(i + 1);
                final double x1 = halfWidth + (a.getX() + 0.5 - centerX) * pxPerBlock;
                final double y1 = halfHeight + (a.getZ() + 0.5 - centerZ) * pxPerBlock;
                final double x2 = halfWidth + (b.getX() + 0.5 - centerX) * pxPerBlock;
                final double y2 = halfHeight + (b.getZ() + 0.5 - centerZ) * pxPerBlock;
                final boolean walked = i < index - 1;
                appendSegment(
                    rects, x1, y1, x2, y2,
                    walked ? 1.0f : 2.0f,
                    walked ? PATH_WALKED_COLOR : PATH_PENDING_COLOR,
                    width, height
                );
            }
        }
        appendGoalMarker(rects, controller.getCurrentGoal(), width, height, centerX, centerZ, scale);
        if (!rects.isEmpty()) {
            GuiShapes.fillRects(draw.matrices(), rects);
        }
    }

    /** Appends a clipped thick screen-space line segment as overlapping small rects. */
    private static void appendSegment(
        final List<GuiShapes.ColoredRect> rects,
        final double rawX1,
        final double rawY1,
        final double rawX2,
        final double rawY2,
        final float thickness,
        final int color,
        final int width,
        final int height
    ) {
        final double margin = thickness + 2.0;
        final double minX = -margin;
        final double minY = -margin;
        final double maxX = width + margin;
        final double maxY = height + margin;
        final double dx = rawX2 - rawX1;
        final double dy = rawY2 - rawY1;
        final double[] t = {0.0, 1.0};
        if (!clipTest(-dx, rawX1 - minX, t)
            || !clipTest(dx, maxX - rawX1, t)
            || !clipTest(-dy, rawY1 - minY, t)
            || !clipTest(dy, maxY - rawY1, t)
            || t[0] > t[1]) {
            return;
        }
        final double x1 = rawX1 + dx * t[0];
        final double y1 = rawY1 + dy * t[0];
        final double x2 = rawX1 + dx * t[1];
        final double y2 = rawY1 + dy * t[1];
        final double length = Math.hypot(x2 - x1, y2 - y1);
        if (length <= 0.0001) {
            return;
        }
        final double step = Math.max(0.75, thickness * 0.5);
        int steps = (int) Math.ceil(length / step);
        if (steps < 1) {
            steps = 1;
        }
        if (steps > 4096) {
            steps = 4096;
        }
        final float half = thickness * 0.5f;
        for (int i = 0; i <= steps; i++) {
            final double f = (double) i / steps;
            final float cx = (float) (x1 + (x2 - x1) * f);
            final float cy = (float) (y1 + (y2 - y1) * f);
            rects.add(new GuiShapes.ColoredRect(cx - half, cy - half, thickness, thickness, color));
            if (rects.size() >= MAX_OVERLAY_RECTS) {
                return;
            }
        }
    }

    /** Liang-Barsky half-space test; updates the param interval {@code t}. */
    private static boolean clipTest(final double p, final double q, final double[] t) {
        if (p == 0.0) {
            return q >= 0.0;
        }
        final double r = q / p;
        if (p < 0.0) {
            if (r > t[1]) {
                return false;
            }
            if (r > t[0]) {
                t[0] = r;
            }
        } else {
            if (r < t[0]) {
                return false;
            }
            if (r < t[1]) {
                t[1] = r;
            }
        }
        return true;
    }

    /** Golden cross with a white centre, matching the retired minimap's goal marker. */
    private static void appendGoalMarker(
        final List<GuiShapes.ColoredRect> rects,
        final Goal goal,
        final int width,
        final int height,
        final double centerX,
        final double centerZ,
        final double scale
    ) {
        if (goal == null) {
            return;
        }
        final int gx;
        final int gz;
        if (goal instanceof GoalBlock block) {
            gx = block.getX();
            gz = block.getZ();
        } else if (goal instanceof GoalNear near) {
            gx = near.getX();
            gz = near.getZ();
        } else {
            return;
        }
        final double px = width / 2.0 + (gx + 0.5 - centerX) / scale;
        final double py = height / 2.0 + (gz + 0.5 - centerZ) / scale;
        if (px < -8.0 || px > width + 8.0 || py < -8.0 || py > height + 8.0) {
            return;
        }
        final int ix = (int) Math.round(px);
        final int iy = (int) Math.round(py);
        addRect(rects, new GuiShapes.ColoredRect(ix - 3, iy, 7, 1, GOAL_GOLD));
        addRect(rects, new GuiShapes.ColoredRect(ix, iy - 3, 1, 7, GOAL_GOLD));
        addRect(rects, new GuiShapes.ColoredRect(ix - 1, iy - 1, 3, 3, GOAL_WHITE));
    }

    private static void addRect(final List<GuiShapes.ColoredRect> rects, final GuiShapes.ColoredRect rect) {
        if (rects.size() < MAX_OVERLAY_RECTS) {
            rects.add(rect);
        }
    }

    /**
     * Small stats block under the Conflux top-left labels (away from the right-side toolbar
     * and the bottom-left load-state legend), shown when {@code minimapShowStats} is on.
     */
    static void drawStats(final GuiDraw draw, final TextRenderer font, final int width, final int height) {
        if (!PathingConfig.minimapShowStats || width < 120 || height < 80) {
            return;
        }
        final JsonObject stats = ConfluxMapScreenActions.statsJson();
        final String line1 = "tiles " + stat(stats, "tiles")
            + " | radar " + stat(stats, "entities")
            + " | zoom " + stat(stats, "zoom")
            + " | FPS " + stat(stats, "fps");
        final String line2 = "render " + statMicros(stats, "mapRenderUs")
            + " | compose " + statMicros(stats, "lastComposeUs")
            + " | pending " + stat(stats, "composePending")
            + " | samples " + stat(stats, "samples");
        final float x = STATS_MARGIN;
        final float lineHeight = font.fontHeight + 2;
        final float y = STATS_MARGIN + 4 * lineHeight;
        draw.drawTextWithShadow(font, line1, x, y, STATS_TEXT_COLOR);
        draw.drawTextWithShadow(font, line2, x, y + lineHeight, STATS_TEXT_COLOR);
    }

    private static String stat(final JsonObject stats, final String key) {
        try {
            return stats.has(key) ? stats.get(key).getAsString() : "?";
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private static String statMicros(final JsonObject stats, final String key) {
        try {
            return String.format(Locale.ROOT, "%.0f us", stats.get(key).getAsDouble());
        } catch (RuntimeException e) {
            return "?";
        }
    }
}
