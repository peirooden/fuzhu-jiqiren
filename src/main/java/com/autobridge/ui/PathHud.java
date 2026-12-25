package com.autobridge.ui;

import com.autobridge.config.BridgeConfig;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.FreeCamera;
import com.autobridge.path.PathController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import com.autobridge.api.ControlStatusHolder;

/** 寻路状态 HUD：Pro Console 风格的深色半透明紧凑卡片。 */
public final class PathHud {

    private PathHud() {
    }

    private record Line(String tag, String text, int color) {
    }

    public static void render(DrawContext context) {
        if (!PathingConfig.showHud) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.options.hudHidden) {
            return;
        }
        PathController controller = PathController.INSTANCE;
        int x = 6;
        int y = BridgeConfig.debugHud ? 104 : 6;
        TextRenderer tr = client.textRenderer;

        boolean freeCamera = FreeCamera.isActive();
        boolean busy = controller.isBusy();
        String status = controller.getStatusText();

        // 空闲且没有任何状态时只显示一条紧凑胶囊
        if (!freeCamera && !busy && status.isEmpty()) {
            String text = "PATHING · 待机 · ] 面板";
            int w = tr.getWidth(text) + 28;
            UiDraw.card(context, x, y, w, 20, UiTheme.TRANSLUCENT_CARD);
            UiDraw.pixelRect(context, x + 8, y + 8, 4, 4, UiTheme.ACCENT);
            context.drawText(tr, text, x + 16, y + 6, UiTheme.TEXT, false);
            return;
        }

        List<Line> lines = new ArrayList<>();
        String heading;
        String headingTag;
        int accent = UiTheme.ACCENT;
        String badge = null;
        int badgeColor = UiTheme.MUTED;

        if (freeCamera) {
            heading = "自由相机";
            headingTag = "CAMERA";
            accent = UiTheme.ACCENT;
            lines.add(new Line("MOVE", "WASD 移动 · " + client.options.jumpKey.getBoundKeyLocalizedText().getString()
                    + " 升 · " + client.options.sneakKey.getBoundKeyLocalizedText().getString()
                    + " 降 · " + client.options.sprintKey.getBoundKeyLocalizedText().getString() + " 加速", UiTheme.TEXT));
            lines.add(new Line("POS", String.format(Locale.ROOT, "%.1f, %.1f, %.1f",
                    FreeCamera.getInterpolatedX(1.0F), FreeCamera.getInterpolatedY(1.0F),
                    FreeCamera.getInterpolatedZ(1.0F)), UiTheme.TEXT));
            BlockPos target = FreeCamera.getTargetPreview();
            String hint = target == null ? "左键确认 · 右键/F4 取消"
                    : String.format(Locale.ROOT, "左键前往 (%d, %d, %d) · 右键取消",
                    target.getX(), target.getY(), target.getZ());
            lines.add(new Line(null, hint, UiTheme.ACCENT));
        } else {
            boolean paused = controller.isPaused();
            heading = "";
            headingTag = "PATHING";
            accent = paused ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.ACCENT);
            badge = paused ? "已暂停" : (busy ? "运行中" : "待机");
            badgeColor = paused ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.MUTED);
            if (busy) {
                lines.add(new Line("TASK", controller.getTaskLabel(), UiTheme.TEXT));
            }
            if (!status.isEmpty()) {
                lines.add(new Line("STATUS", status, paused ? UiTheme.DANGER : UiTheme.TEXT));
            }
            if (busy && controller.getCurrentPath() != null) {
                lines.add(new Line("PATH", String.format(Locale.ROOT, "%d/%d · 节点 %,d",
                        controller.getPathIndex(), controller.getCurrentPath().size(), controller.getNodesExpanded()),
                        UiTheme.MUTED));
            }
        }

        int headingW = tr.getWidth(heading) + 7 + tr.getWidth(headingTag);
        int badgeW = badge == null ? 0 : tr.getWidth(badge) + 12;
        int headerW = headingW + (badge == null ? 0 : badgeW + 8);
        int maxTextW = headerW;
        for (Line line : lines) {
            int lw = tr.getWidth(line.text()) + (line.tag() == null ? 0 : tr.getWidth(line.tag()) + 6);
            maxTextW = Math.max(maxTextW, lw);
        }
        int w = Math.min(340, Math.max(156, maxTextW + 24));
        boolean drawProgress = busy && !freeCamera && controller.getCurrentPath() != null
                && !controller.getCurrentPath().isEmpty();
        int h = 22 + lines.size() * 10 + (drawProgress ? 8 : 0);

        UiDraw.card(context, x, y, w, h, UiDraw.withAlpha(UiTheme.TRANSLUCENT_CARD, 0xF2));
        UiDraw.pixelRect(context, x + 1, y + 3, 3, h - 6, accent);

        int contentX = x + 11;
        int titleY = y + 6;
        int headingX = contentX;
        if (!heading.isEmpty()) {
            context.drawText(tr, heading, contentX, titleY, UiTheme.TEXT, false);
            headingX = contentX + tr.getWidth(heading) + 7;
        }
        if (!headingTag.isEmpty()) {
            context.drawText(tr, headingTag, headingX, titleY, UiTheme.MUTED, false);
        }
        if (badge != null) {
            drawStatusChip(context, tr, x + w - 8, titleY - 2, badge, badgeColor);
        }

        int ly = y + 19;
        int rightEdge = x + w - 11;
        for (Line line : lines) {
            int lx = contentX;
            if (line.tag() != null) {
                context.drawText(tr, line.tag(), lx, ly, UiTheme.MUTED, false);
                lx += tr.getWidth(line.tag()) + 6;
            }
            context.drawText(tr, UiDraw.trim(tr, line.text(), rightEdge - lx), lx, ly, line.color(), false);
            ly += 10;
        }
        if (drawProgress) {
            int total = controller.getCurrentPath().size();
            float frac = total > 0 ? Math.min(1.0F, controller.getPathIndex() / (float) total) : 0.0F;
            UiDraw.progressBar(context, contentX, ly + 2, w - 22, 4, frac, accent);
        }
    }

    private static void drawStatusChip(DrawContext context, TextRenderer tr, int rightX, int y,
                                       String text, int color) {
        int w = tr.getWidth(text) + 12;
        int h = 12;
        int cx = rightX - w;
        UiDraw.pixelRect(context, cx, y, w, h, UiTheme.BORDER_STRONG);
        UiDraw.pixelRect(context, cx + 1, y + 1, w - 2, h - 2, UiDraw.blend(UiTheme.CARD, color, 0.28F));
        context.drawText(tr, text, cx + 6, y + 2, color, false);
    }
}
