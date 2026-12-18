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

/** 寻路状态 HUD：Curve Studio 风格的浅紫白紧凑卡片。 */
public final class PathHud {

    private PathHud() {
    }

    private static final class Line {
        final String text;
        final int color;

        Line(String text, int color) {
            this.text = text;
            this.color = color;
        }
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

        boolean freeCamera = FreeCamera.isActive();
        boolean busy = controller.isBusy();
        boolean showBridge = ControlStatusHolder.isEnabled();
        String status = controller.getStatusText();

        // 空闲且没有任何状态时只显示一条紧凑胶囊
        if (!freeCamera && !busy && status.isEmpty() && !showBridge) {
            String text = "AUTO BRIDGE · 待机 · ] 面板";
            int w = client.textRenderer.getWidth(text) + 26;
            UiDraw.roundedRect(context, x, y, w, 20, 10, UiDraw.withAlpha(UiTheme.CARD, 0xEE));
            UiDraw.roundedRect(context, x, y, w, 20, 10, UiTheme.BORDER);
            UiDraw.roundedRect(context, x + 7, y + 6, 3, 8, 1, UiTheme.ACCENT);
            context.drawText(client.textRenderer, text, x + 14, y + 6, UiTheme.TEXT, false);
            return;
        }

        List<Line> lines = new ArrayList<>();
        String heading;
        int headingColor;
        int accent = UiTheme.ACCENT;

        if (freeCamera) {
            heading = "自由相机";
            headingColor = UiTheme.ACCENT;
            lines.add(new Line("WASD 移动 · " + client.options.jumpKey.getBoundKeyLocalizedText().getString()
                    + " 升 · " + client.options.sneakKey.getBoundKeyLocalizedText().getString()
                    + " 降 · " + client.options.sprintKey.getBoundKeyLocalizedText().getString() + " 加速", UiTheme.TEXT));
            lines.add(new Line(String.format(Locale.ROOT, "位置 %.1f, %.1f, %.1f",
                    FreeCamera.getInterpolatedX(1.0F), FreeCamera.getInterpolatedY(1.0F),
                    FreeCamera.getInterpolatedZ(1.0F)), UiTheme.TEXT));
            BlockPos target = FreeCamera.getTargetPreview();
            String hint = target == null ? "左键确认 · 右键/F4 取消"
                    : String.format(Locale.ROOT, "左键前往 (%d, %d, %d) · 右键取消",
                    target.getX(), target.getY(), target.getZ());
            lines.add(new Line(hint, UiTheme.ACCENT));
        } else {
            boolean paused = controller.isPaused();
            heading = "AUTO BRIDGE";
            headingColor = UiTheme.ACCENT;
            accent = paused ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.ACCENT);
            if (busy) {
                lines.add(new Line("任务  " + controller.getTaskLabel(), UiTheme.TEXT));
            }
            if (!status.isEmpty()) {
                lines.add(new Line("状态  " + status, paused ? UiTheme.DANGER : UiTheme.TEXT));
            }
            if (busy && controller.getCurrentPath() != null) {
                lines.add(new Line(String.format(Locale.ROOT, "路径  %d/%d · 节点 %,d",
                        controller.getPathIndex(), controller.getCurrentPath().size(), controller.getNodesExpanded()),
                        UiTheme.MUTED));
            }
            if (showBridge) {
                String ai;
                if (!ControlStatusHolder.isRunning()) {
                    ai = "AI 控制桥：未启动";
                } else if (ControlStatusHolder.isPaused()) {
                    ai = "AI 控制已暂停（K 恢复）";
                } else {
                    ai = "AI 控制桥：" + ControlStatusHolder.getUrl() + " · K 暂停";
                }
                lines.add(new Line(ai, ControlStatusHolder.isPaused() ? UiTheme.DANGER : UiTheme.MUTED));
            }
        }

        TextRenderer tr = client.textRenderer;
        int maxTextW = tr.getWidth(heading);
        for (Line line : lines) {
            maxTextW = Math.max(maxTextW, tr.getWidth(line.text));
        }
        int w = Math.min(330, Math.max(148, maxTextW + 24));
        PathController c = controller;
        boolean drawProgress = busy && !freeCamera && c.getCurrentPath() != null && !c.getCurrentPath().isEmpty();
        int h = 26 + lines.size() * 10 + (drawProgress ? 12 : 0) + 4;

        UiDraw.roundedRect(context, x, y + 2, w, h, 8, UiDraw.withAlpha(0x120E24, 0x1C));
        UiDraw.roundedRect(context, x, y, w, h, 8, UiTheme.BORDER);
        UiDraw.roundedRect(context, x + 1, y + 1, w - 2, h - 2, 7, UiTheme.TRANSLUCENT_CARD);
        UiDraw.roundedRect(context, x + 8, y + 8, 3, 10, 1, accent);

        context.drawText(tr, heading, x + 15, y + 8, headingColor, false);
        if (!freeCamera) {
            String badge = controller.isPaused() ? "已暂停" : (busy ? "运行中" : "待机");
            int badgeColor = controller.isPaused() ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.MUTED);
            int bw = tr.getWidth(badge);
            context.drawText(tr, badge, x + w - 10 - bw, y + 8, badgeColor, false);
        }

        int ly = y + 21;
        for (Line line : lines) {
            context.drawText(tr, UiDraw.trim(tr, line.text, w - 22), x + 11, ly, line.color, false);
            ly += 10;
        }
        if (drawProgress) {
            int total = c.getCurrentPath().size();
            float frac = total > 0 ? Math.min(1.0F, c.getPathIndex() / (float) total) : 0.0F;
            UiDraw.progressBar(context, x + 11, ly + 2, w - 22, 5, frac, accent);
        }
    }
}
