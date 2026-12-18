package com.autobridge.ui;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

/** 自绘圆角卡片、按钮底、进度条、文字缩放等基础绘制工具。 */
public final class UiDraw {

    private UiDraw() {
    }

    public static int argb(int a, int r, int g, int b) {
        return (clamp(a) << 24) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
    }

    public static int rgb(int r, int g, int b) {
        return argb(255, r, g, b);
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    public static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clamp(alpha) << 24);
    }

    public static int fade(int color, float amount) {
        int a = (color >>> 24) & 0xFF;
        return withAlpha(color, Math.round(a * Math.max(0.0F, Math.min(1.0F, amount))));
    }

    public static int blend(int from, int to, float t) {
        if (t <= 0.0F) {
            return from;
        }
        if (t >= 1.0F) {
            return to;
        }
        int a = lerp((from >>> 24) & 0xFF, (to >>> 24) & 0xFF, t);
        int r = lerp((from >>> 16) & 0xFF, (to >>> 16) & 0xFF, t);
        int g = lerp((from >>> 8) & 0xFF, (to >>> 8) & 0xFF, t);
        int b = lerp(from & 0xFF, to & 0xFF, t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int lerp(int a, int b, float t) {
        return Math.round(a + (b - a) * t);
    }

    public static boolean inRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && my >= y && mx < x + w && my < y + h;
    }

    /** 填充圆角矩形（像素级阶梯圆角，颜色支持 ARGB 半透明）。 */
    public static void roundedRect(DrawContext ctx, int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int r = Math.max(0, Math.min(radius, Math.min(w, h) / 2));
        if (r == 0) {
            ctx.fill(x, y, x + w, y + h, color);
            return;
        }
        ctx.fill(x + r, y, x + w - r, y + h, color);
        ctx.fill(x, y + r, x + r, y + h - r, color);
        ctx.fill(x + w - r, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5D;
            int inset = (int) Math.ceil(r - Math.sqrt(Math.max(0.0D, (double) r * r - dy * dy)));
            int row = i;
            if (inset < r) {
                ctx.fill(x + inset, y + row, x + r, y + row + 1, color);
                ctx.fill(x + w - r, y + row, x + w - inset, y + row + 1, color);
                ctx.fill(x + inset, y + h - 1 - row, x + r, y + h - row, color);
                ctx.fill(x + w - r, y + h - 1 - row, x + w - inset, y + h - row, color);
            }
        }
    }

    public static void shadow(DrawContext ctx, int x, int y, int w, int h, int radius) {
        roundedRect(ctx, x, y + 3, w, h, radius, withAlpha(0x120E24, 0x16));
        roundedRect(ctx, x + 2, y + 1, w - 4, h, radius, withAlpha(0x120E24, 0x10));
    }

    public static void card(DrawContext ctx, int x, int y, int w, int h) {
        card(ctx, x, y, w, h, UiTheme.CARD);
    }

    public static void card(DrawContext ctx, int x, int y, int w, int h, int fill) {
        shadow(ctx, x, y, w, h, UiTheme.RADIUS_CARD);
        roundedRect(ctx, x, y, w, h, UiTheme.RADIUS_CARD, UiTheme.BORDER);
        roundedRect(ctx, x + 1, y + 1, w - 2, h - 2, Math.max(0, UiTheme.RADIUS_CARD - 1), fill);
    }

    public static void cardTitle(DrawContext ctx, TextRenderer tr, int x, int y, String title) {
        roundedRect(ctx, x, y + 1, 3, 11, 1, UiTheme.ACCENT);
        ctx.drawText(tr, title, x + 8, y, UiTheme.TEXT, false);
    }

    public static void cardTitle(DrawContext ctx, TextRenderer tr, net.minecraft.util.Identifier icon,
                                 int x, int y, String title) {
        cardTitle(ctx, tr, icon, x, y, title, UiTheme.ACCENT);
    }

    public static void cardTitle(DrawContext ctx, TextRenderer tr, net.minecraft.util.Identifier icon,
                                 int x, int y, String title, int iconColor) {
        if (icon != null) {
            UiIcons.draw(ctx, icon, x, y - 1, 12, iconColor);
            ctx.drawText(tr, title, x + 16, y, UiTheme.TEXT, false);
        } else {
            roundedRect(ctx, x, y + 1, 3, 11, 1, iconColor);
            ctx.drawText(tr, title, x + 8, y, UiTheme.TEXT, false);
        }
    }

    public static void progressBar(DrawContext ctx, int x, int y, int w, int h, float frac, int color) {
        float f = Math.max(0.0F, Math.min(1.0F, frac));
        roundedRect(ctx, x, y, w, h, h / 2, UiTheme.CHART_GRID);
        int fw = Math.round(w * f);
        if (fw > 0) {
            roundedRect(ctx, x, y, Math.max(Math.min(h, w), fw), h, h / 2, color);
        }
    }

    public static void chip(DrawContext ctx, TextRenderer tr, int x, int y, String text, int bg, int fg) {
        int w = tr.getWidth(text) + 12;
        int h = 16;
        roundedRect(ctx, x, y, w, h, 8, bg);
        ctx.drawText(tr, text, x + 6, y + (h - 8) / 2, fg, false);
    }

    public static void pillButton(DrawContext ctx, TextRenderer tr, int x, int y, int w, int h, String label,
                                  int fill, int fg, boolean disabled, int shadowColor) {
        if (!disabled && shadowColor != 0) {
            roundedRect(ctx, x, y + 2, w, h, h / 2, shadowColor);
        }
        roundedRect(ctx, x, y, w, h, h / 2, fill);
        int tw = tr.getWidth(label);
        ctx.drawText(tr, tr.trimToWidth(label, Math.max(0, w - 8)),
                x + Math.max(4, (w - tw) / 2), y + (h - 8) / 2, fg, false);
    }

    public static void ghostButton(DrawContext ctx, TextRenderer tr, int x, int y, int w, int h, String label,
                                   int fill, int fg) {
        roundedRect(ctx, x, y, w, h, h / 2, UiTheme.BORDER);
        roundedRect(ctx, x + 1, y + 1, w - 2, h - 2, Math.max(0, h / 2 - 1), fill);
        int tw = tr.getWidth(label);
        ctx.drawText(tr, tr.trimToWidth(label, Math.max(0, w - 8)),
                x + Math.max(4, (w - tw) / 2), y + (h - 8) / 2, fg, false);
    }

    public static void drawText(DrawContext ctx, TextRenderer tr, String text, int x, int y, int color) {
        ctx.drawText(tr, text, x, y, color, false);
    }

    public static void drawTextScaled(DrawContext ctx, TextRenderer tr, String text, int x, int y, float scale, int color) {
        ctx.getMatrices().push();
        ctx.getMatrices().translate(x, y, 0.0D);
        ctx.getMatrices().scale(scale, scale, 1.0F);
        ctx.drawText(tr, text, 0, 0, color, false);
        ctx.getMatrices().pop();
    }

    public static void scissor(DrawContext ctx, int x1, int y1, int x2, int y2) {
        ctx.enableScissor(Math.max(0, x1), Math.max(0, y1), Math.max(0, x2), Math.max(0, y2));
    }

    public static void unscissor(DrawContext ctx) {
        ctx.disableScissor();
    }

    public static String trim(TextRenderer tr, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        return tr.trimToWidth(text, maxWidth);
    }
}
