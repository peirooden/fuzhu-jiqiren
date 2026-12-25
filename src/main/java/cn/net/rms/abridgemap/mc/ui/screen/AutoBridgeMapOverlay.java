package cn.net.rms.abridgemap.mc.ui.screen;

import cn.net.rms.abridgemap.mc.render.GuiShapes;
import cn.net.rms.abridgemap.mc.ui.GuiDraw;
import com.autobridge.config.PathingConfig;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalSurfaceXZ;
import com.autobridge.path.model.GoalXZ;
import com.autobridge.map.MapMarkerRegistry;
import com.autobridge.path.PathController;
import com.autobridge.ui.UiTheme;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.util.math.BlockPos;

/**
 * AutoBridge overlays drawn on top of the vendored AbridgeMap fullscreen map: the current
 * path/goal and the optional performance stats block. Only the fullscreen map screen
 * calls these (it has already checked the live session and config flags).
 */
final class AutoBridgeMapOverlay {
    private static final int GOAL_GOLD = 0xFFF59E0B;
    private static final int GOAL_WHITE = 0xFFFFFFFF;
    private static final int STATS_MARGIN = 6;
    private static final int MAX_OVERLAY_RECTS = 6000;

    private AutoBridgeMapOverlay() {
    }

    /**
     * Draws the active path (walked segments muted theme grey, remaining ones bright accent)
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
                    walked ? withAlpha(UiTheme.MUTED, 0x99) : UiTheme.ACCENT,
                    width, height
                );
            }
        }
        appendGoalMarker(rects, controller.getCurrentGoal(), width, height, centerX, centerZ, scale);
        if (!rects.isEmpty()) {
            GuiShapes.fillRects(draw.matrices(), rects);
        }
    }

    /** 绘制当前维度的扩展标记（带名称标签）；标签自动避让重叠，鼠标悬停的标记优先显示标签。 */
    static void drawMapMarkers(
        final GuiDraw draw,
        final TextRenderer font,
        final int width,
        final int height,
        final double centerX,
        final double centerZ,
        final double scale,
        final double mouseX,
        final double mouseY,
        final String dimension
    ) {
        if (font == null || dimension == null || width <= 0 || height <= 0
            || !(scale > 0.0) || !Double.isFinite(scale)) {
            return;
        }
        final List<GuiShapes.ColoredRect> rects = new ArrayList<>();
        final List<ChestLabel> labels = new ArrayList<>();
        final List<int[]> occupied = new ArrayList<>();
        for (final MapMarkerRegistry.Marker marker : MapMarkerRegistry.markers(dimension)) {
            final double px = width / 2.0 + (marker.blockX() + 0.5 - centerX) / scale;
            final double py = height / 2.0 + (marker.blockZ() + 0.5 - centerZ) / scale;
            if (px < -10.0 || px > width + 10.0 || py < -10.0 || py > height + 10.0) {
                continue;
            }
            final int ix = (int) Math.round(px);
            final int iy = (int) Math.round(py);
            final boolean highlighted = marker.highlighted();
            final int outline = highlighted ? UiTheme.ACCENT : 0xFF2B2B33;
            final int body = highlighted ? 0xFFF4B860 : 0xFFA8A39B;
            final int band = highlighted ? 0xFF8A4E16 : 0xFF666159;
            final int latch = highlighted ? UiTheme.ACCENT_DOWN : 0xFFD8D4CC;
            addRect(rects, new GuiShapes.ColoredRect(ix - 5, iy - 4, 11, 9, outline));
            addRect(rects, new GuiShapes.ColoredRect(ix - 4, iy - 3, 9, 7, body));
            addRect(rects, new GuiShapes.ColoredRect(ix - 4, iy - 1, 9, 1, band));
            addRect(rects, new GuiShapes.ColoredRect(ix - 1, iy - 1, 2, 2, latch));
            occupied.add(new int[]{ix - 5, iy - 4, ix + 6, iy + 5});
            final String text = marker.label() == null ? "" : marker.label();
            final int textWidth = text.isEmpty() ? 0 : font.getWidth(text);
            final boolean hovered = Math.abs(mouseX - px) <= 9.0 && Math.abs(mouseY - py) <= 9.0;
            final boolean onLabel = !text.isEmpty()
                && mouseX >= px + 5.0 && mouseX <= px + 12.0 + textWidth
                && mouseY >= py - 7.0 && mouseY <= py + 8.0;
            labels.add(new ChestLabel(text, ix, iy, hovered || onLabel));
        }
        if (!rects.isEmpty()) {
            GuiShapes.fillRects(draw.matrices(), rects);
        }
        final List<ChestLabel> chosen = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            final boolean hoveredPass = pass == 1;
            for (final ChestLabel label : labels) {
                if (label.text().isEmpty() || label.hovered() != hoveredPass) {
                    continue;
                }
                final int textWidth = font.getWidth(label.text());
                final int labelX = label.x() + 8;
                final int labelY = label.y() - 5;
                final int[] box = {
                    labelX - 2, labelY - 1,
                    labelX + textWidth + 3, labelY + font.fontHeight + 2
                };
                if (!hoveredPass) {
                    if (box[0] < 0 || box[2] > width || box[1] < 0 || box[3] > height
                        || intersectsAny(box, occupied)) {
                        continue;
                    }
                    occupied.add(box);
                }
                chosen.add(label);
            }
        }
        for (final ChestLabel label : chosen) {
            final int textWidth = font.getWidth(label.text());
            final int labelX = label.x() + 8;
            final int labelY = label.y() - 5;
            final int boxX = labelX - 2;
            final int boxY = labelY - 1;
            final int boxW = textWidth + 5;
            final int boxH = font.fontHeight + 3;
            fillRoundedPopup(
                draw, boxX, boxY, boxW, boxH, 3,
                label.hovered() ? UiTheme.ACCENT : withAlpha(UiTheme.BORDER_STRONG, 0xFF)
            );
            fillRoundedPopup(
                draw, boxX + 1, boxY + 1, boxW - 2, boxH - 2, 2,
                withAlpha(UiTheme.CARD, 0xF2)
            );
            draw.drawUiText(
                font, label.text(), labelX, labelY,
                label.hovered() ? UiTheme.ACCENT : UiTheme.TEXT
            );
        }
    }

    private static boolean intersectsAny(final int[] box, final List<int[]> occupied) {
        for (final int[] other : occupied) {
            if (box[0] < other[2] && box[2] > other[0] && box[1] < other[3] && box[3] > other[1]) {
                return true;
            }
        }
        return false;
    }

    private record ChestLabel(String text, int x, int y, boolean hovered) {
    }

    static MapMarkerRegistry.Marker mapMarkerAt(
        final TextRenderer font,
        final double mouseX,
        final double mouseY,
        final int width,
        final int height,
        final double centerX,
        final double centerZ,
        final double scale,
        final String dimension
    ) {
        if (dimension == null || !(scale > 0.0) || !Double.isFinite(scale)) {
            return null;
        }
        MapMarkerRegistry.Marker best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (final MapMarkerRegistry.Marker marker : MapMarkerRegistry.markers(dimension)) {
            final double px = width / 2.0 + (marker.blockX() + 0.5 - centerX) / scale;
            final double py = height / 2.0 + (marker.blockZ() + 0.5 - centerZ) / scale;
            final double dx = mouseX - px;
            final double dy = mouseY - py;
            final boolean onMarker = Math.abs(dx) <= 8.0 && Math.abs(dy) <= 8.0;
            final String text = marker.label() == null ? "" : marker.label();
            final int textWidth = font == null ? 0 : font.getWidth(text);
            final boolean onLabel = font != null
                && mouseX >= px + 6.0 && mouseX <= px + 12.0 + textWidth
                && mouseY >= py - 7.0 && mouseY <= py + 8.0;
            if (onMarker || onLabel) {
                final double distance = dx * dx + dy * dy;
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = marker;
                }
            }
        }
        return best;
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
        } else if (goal instanceof GoalSurfaceXZ surface) {
            gx = surface.getX();
            gz = surface.getZ();
        } else if (goal instanceof GoalXZ xz) {
            gx = xz.getX();
            gz = xz.getZ();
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
     * Small stats block under the AbridgeMap top-left labels (away from the right-side toolbar
     * and the bottom-left load-state legend), shown when {@code minimapShowStats} is on.
     */
    static void drawStats(final GuiDraw draw, final TextRenderer font, final int width, final int height) {
        if (!PathingConfig.minimapShowStats || width < 120 || height < 80) {
            return;
        }
        final JsonObject stats = AbridgeMapScreenActions.statsJson();
        final String line1 = "tiles " + stat(stats, "tiles")
            + " | radar " + stat(stats, "entities")
            + " | zoom " + stat(stats, "zoom")
            + " | FPS " + stat(stats, "fps");
        final String line2 = "render " + statMicros(stats, "mapRenderUs")
            + " | compose " + statMicros(stats, "lastComposeUs")
            + " | pending " + stat(stats, "composePending")
            + " | samples " + stat(stats, "samples");
        final float lineHeight = font.fontHeight + 2;
        final float textY = STATS_MARGIN + 4 * lineHeight;
        final int cardX = STATS_MARGIN;
        final int cardY = (int) textY - 4;
        final int cardW = Math.max(font.getWidth(line1), font.getWidth(line2)) + 12;
        final int cardH = (int) lineHeight + font.fontHeight + 8;
        drawCard(
            draw, cardX, cardY, cardW, cardH, 5,
            withAlpha(UiTheme.SIDEBAR, 0xE8), withAlpha(UiTheme.BORDER, 0xF0)
        );
        fillRounded(draw, cardX + 4, cardY + 4, 2, cardH - 8, 1, UiTheme.ACCENT, false);
        final float textX = cardX + 8;
        draw.drawUiText(font, line1, textX, textY, UiTheme.TEXT);
        draw.drawUiText(font, line2, textX, textY + lineHeight, withAlpha(UiTheme.MUTED, 0xFF));
    }

    private static int withAlpha(final int color, final int alpha) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
    }

    private static int fade(final int color, final float factor) {
        final int alpha = (color >>> 24) & 0xFF;
        return withAlpha(color, Math.round(alpha * Math.max(0f, Math.min(1f, factor))));
    }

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
        fillPixel(draw, x, y, width, height, color, popup);
    }

    /** 四角切 1px 的像素矩形。 */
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

    private static void fillRoundedPopup(
        final GuiDraw draw,
        final int x,
        final int y,
        final int width,
        final int height,
        final int radius,
        final int color
    ) {
        fillRounded(draw, x, y, width, height, radius, color, true);
    }

    private static void drawCard(
        final GuiDraw draw,
        final int x,
        final int y,
        final int width,
        final int height,
        final int radius,
        final int fill,
        final int border
    ) {
        if (width <= 0 || height <= 0) {
            return;
        }
        fillRect(draw, x + 2, y + height, x + width, y + height + 1, UiTheme.SHADOW, false);
        fillPixel(draw, x, y, width, height, border, false);
        if (width > 2 && height > 2) {
            fillPixel(draw, x + 1, y + 1, width - 2, height - 2, fill, false);
            if (width > 12 && height > 12) {
                fillRect(draw, x + 4, y + 1, x + width - 4, y + 3, UiTheme.BEVEL_LIGHT, false);
                fillRect(draw, x + 1, y + 4, x + 3, y + height - 4, UiTheme.BEVEL_LIGHT, false);
                fillRect(draw, x + 4, y + height - 3, x + width - 4, y + height - 1, UiTheme.BEVEL_DARK, false);
                fillRect(draw, x + width - 3, y + 4, x + width - 1, y + height - 4, UiTheme.BEVEL_DARK, false);
            }
        }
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
