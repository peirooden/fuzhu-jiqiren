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

    /** 原版 Minecraft 风格像素切口矩形：大面板切 2px 角，小控件切 1px 角。 */
    public static void pixelRect(DrawContext ctx, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w <= 2 || h <= 2) {
            ctx.fill(x, y, x + w, y + h, color);
            return;
        }
        int n = (w >= 10 && h >= 10) ? 2 : 1;
        if (w <= n * 2 || h <= n * 2) {
            n = 1;
        }
        // 阶梯像素切口
        for (int i = 0; i < n; i++) {
            int inset = n - i;
            ctx.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            ctx.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, color);
        }
        ctx.fill(x, y + n, x + w, y + h - n, color);
    }

    /** 原版 Minecraft 风格直角像素矩形（忽略 radius 参数，保留旧调用兼容）。 */
    public static void roundedRect(DrawContext ctx, int x, int y, int w, int h, int radius, int color) {
        pixelRect(ctx, x, y, w, h, color);
    }

    public static void shadow(DrawContext ctx, int x, int y, int w, int h, int radius) {
        if (w <= 2 || h <= 2) {
            return;
        }
        ctx.fill(x + 2, y + h, x + w, y + h + 1, UiTheme.SHADOW);
        ctx.fill(x + w, y + 2, x + w + 1, y + h + 1, UiTheme.SHADOW);
    }

    public static void card(DrawContext ctx, int x, int y, int w, int h) {
        card(ctx, x, y, w, h, UiTheme.CARD);
    }

    public static void card(DrawContext ctx, int x, int y, int w, int h, int fill) {
        if (w <= 0 || h <= 0) {
            return;
        }
        // 原版面板：像素切口外框 + 内层切角 + 2px 高光/阴影倒角
        pixelRect(ctx, x, y, w, h, UiTheme.BORDER);
        if (w > 2 && h > 2) {
            pixelRect(ctx, x + 1, y + 1, w - 2, h - 2, fill);
            if (w > 12 && h > 12) {
                ctx.fill(x + 4, y + 1, x + w - 4, y + 3, UiTheme.BEVEL_LIGHT);
                ctx.fill(x + 1, y + 4, x + 3, y + h - 4, UiTheme.BEVEL_LIGHT);
                ctx.fill(x + 4, y + h - 3, x + w - 4, y + h - 1, UiTheme.BEVEL_DARK);
                ctx.fill(x + w - 3, y + 4, x + w - 1, y + h - 4, UiTheme.BEVEL_DARK);
                // 角部像素点缀，让边缘阶梯更明显
                ctx.fill(x + 3, y + 3, x + 4, y + 4, UiTheme.BEVEL_LIGHT);
                ctx.fill(x + w - 4, y + 3, x + w - 3, y + 4, UiTheme.BEVEL_DARK);
                ctx.fill(x + 3, y + h - 4, x + 4, y + h - 3, UiTheme.BEVEL_DARK);
                ctx.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, UiTheme.BEVEL_DARK);
            }
        }
    }

    public static void divider(DrawContext ctx, int x, int y, int w) {
        ctx.fill(x, y, x + w, y + 1, UiTheme.BORDER_STRONG);
        ctx.fill(x, y + 1, x + w, y + 2, UiTheme.BEVEL_LIGHT);
    }

    public static void cardTitle(DrawContext ctx, TextRenderer tr, int x, int y, String title) {
        roundedRect(ctx, x, y + 1, 3, 11, 1, UiTheme.ACCENT);
        ctx.drawText(tr, title, x + 8, y, UiTheme.TEXT, false);
    }

    /** Pro Console 卡片标题：主中文标题 + 英文小字副标。 */
    public static void cardTitle(DrawContext ctx, TextRenderer tr, int x, int y, String title, String english) {
        roundedRect(ctx, x, y + 1, 3, 11, 1, UiTheme.ACCENT);
        ctx.drawText(tr, title, x + 8, y, UiTheme.TEXT, false);
        if (english != null && !english.isEmpty()) {
            int titleW = tr.getWidth(title);
            ctx.drawText(tr, " " + english, x + 11 + titleW, y + 1, UiTheme.MUTED, false);
        }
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

    /** Pro Console 图标标题：中文主标题 + 小号英文副标。 */
    public static void cardTitle(DrawContext ctx, TextRenderer tr, net.minecraft.util.Identifier icon,
                                 int x, int y, String title, String english, int iconColor) {
        if (icon != null) {
            UiIcons.draw(ctx, icon, x, y - 1, 12, iconColor);
            ctx.drawText(tr, title, x + 16, y, UiTheme.TEXT, false);
            if (english != null && !english.isEmpty()) {
                drawTextScaled(ctx, tr, english, x + 16 + tr.getWidth(title) + 7, y + 2, 0.72F, UiTheme.MUTED);
            }
        } else {
            roundedRect(ctx, x, y + 1, 3, 11, 1, iconColor);
            ctx.drawText(tr, title, x + 8, y, UiTheme.TEXT, false);
        }
    }

    public static void progressBar(DrawContext ctx, int x, int y, int w, int h, float frac, int color) {
        float f = Math.max(0.0F, Math.min(1.0F, frac));
        ctx.fill(x - 1, y - 1, x + w + 1, y + h + 1, UiTheme.BORDER);
        ctx.fill(x, y, x + w, y + h, UiTheme.CHART_GRID);
        int fw = Math.round(w * f);
        if (fw > 0) {
            ctx.fill(x, y, x + Math.max(2, fw), y + h, color);
            if (h > 2) {
                ctx.fill(x, y, x + Math.max(2, fw), y + 1, UiTheme.BEVEL_LIGHT);
            }
        }
    }

    public static void chip(DrawContext ctx, TextRenderer tr, int x, int y, String text, int bg, int fg) {
        int w = tr.getWidth(text) + 10;
        int h = 14;
        ctx.fill(x, y, x + w, y + h, UiTheme.BORDER_STRONG);
        ctx.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        ctx.drawText(tr, text, x + 5, y + (h - 8) / 2, fg, false);
    }

    /** 原版风格按钮：像素切口外框 + 左上高光 + 右下暗边。 */
    private static void drawVanillaButton(DrawContext ctx, int x, int y, int w, int h, int fill) {
        if (w <= 0 || h <= 0) {
            return;
        }
        pixelRect(ctx, x, y, w, h, UiTheme.BORDER);
        if (w > 2 && h > 2) {
            pixelRect(ctx, x + 1, y + 1, w - 2, h - 2, fill);
            if (w > 12 && h > 12) {
                ctx.fill(x + 4, y + 1, x + w - 4, y + 3, UiTheme.BEVEL_LIGHT);
                ctx.fill(x + 1, y + 4, x + 3, y + h - 4, UiTheme.BEVEL_LIGHT);
                ctx.fill(x + 4, y + h - 3, x + w - 4, y + h - 1, UiTheme.BEVEL_DARK);
                ctx.fill(x + w - 3, y + 4, x + w - 1, y + h - 4, UiTheme.BEVEL_DARK);
            }
        }
    }

    public static void pillButton(DrawContext ctx, TextRenderer tr, int x, int y, int w, int h, String label,
                                  int fill, int fg, boolean disabled, int shadowColor) {
        drawVanillaButton(ctx, x, y, w, h, disabled ? UiTheme.CARD_ALT : fill);
        int tw = tr.getWidth(label);
        String shown = tr.trimToWidth(label, Math.max(0, w - 8));
        int textX = x + Math.max(4, (w - tw) / 2);
        int textY = y + (h - 8) / 2;
        ctx.drawText(tr, shown, textX, textY, fg, true);
    }

    public static void ghostButton(DrawContext ctx, TextRenderer tr, int x, int y, int w, int h, String label,
                                   int fill, int fg) {
        drawVanillaButton(ctx, x, y, w, h, fill);
        int tw = tr.getWidth(label);
        String shown = tr.trimToWidth(label, Math.max(0, w - 8));
        int textX = x + Math.max(4, (w - tw) / 2);
        int textY = y + (h - 8) / 2;
        ctx.drawText(tr, shown, textX, textY, fg, true);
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
