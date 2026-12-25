package com.autobridge.ui;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** 自绘圆角输入框，支持占位符、聚焦边框、退格、Enter、粘贴。 */
public final class UiTextField {

    private static final int MAX_LENGTH_DEFAULT = 64;

    private int x;
    private int y;
    private int w = 100;
    private int h = 22;
    private String text = "";
    private String placeholder = "";
    private int maxLength = MAX_LENGTH_DEFAULT;
    private Predicate<Character> filter;
    private Consumer<String> changed;
    private Consumer<UiTextField> enter;
    private boolean focused;
    private boolean selectAll;
    private long blinkStart = System.currentTimeMillis();

    public UiTextField(String initial, String placeholder) {
        this.text = initial == null ? "" : initial;
        this.placeholder = placeholder == null ? "" : placeholder;
    }

    public void place(int x, int y, int w, int h) {
        this.x = x;
        this.y = y;
        this.w = Math.max(20, w);
        this.h = Math.max(16, h);
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int w() {
        return w;
    }

    public int h() {
        return h;
    }

    public String getText() {
        return text;
    }

    public void setText(String value) {
        String next = value == null ? "" : value;
        if (next.length() > maxLength) {
            next = next.substring(0, maxLength);
        }
        if (filter != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < next.length(); i++) {
                char c = next.charAt(i);
                if (filter.test(c)) {
                    sb.append(c);
                }
            }
            next = sb.toString();
        }
        this.text = next;
        this.selectAll = false;
        if (changed != null) {
            changed.accept(text);
        }
    }

    /** 下次输入直接替换全部内容（打开数量弹窗时全选）。 */
    public void selectAll() {
        this.selectAll = !this.text.isEmpty();
        this.blinkStart = System.currentTimeMillis();
    }

    public UiTextField maxLength(int maxLength) {
        this.maxLength = Math.max(1, maxLength);
        return this;
    }

    public UiTextField filter(Predicate<Character> filter) {
        this.filter = filter;
        return this;
    }

    public UiTextField onChange(Consumer<String> changed) {
        this.changed = changed;
        return this;
    }

    public UiTextField onEnter(Consumer<UiTextField> enter) {
        this.enter = enter;
        return this;
    }

    public boolean isFocused() {
        return focused;
    }

    public void setFocused(boolean focused) {
        if (focused && !this.focused) {
            blinkStart = System.currentTimeMillis();
        }
        if (!focused) {
            this.selectAll = false;
        }
        this.focused = focused;
    }

    public boolean contains(double mx, double my) {
        return UiDraw.inRect(mx, my, x, y, w, h);
    }

    public boolean mouseClicked(double mx, double my) {
        boolean hit = contains(mx, my);
        setFocused(hit);
        return hit;
    }

    public void render(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        boolean hover = contains(mouseX, mouseY);
        int border = focused ? UiTheme.ACCENT : (hover ? UiTheme.BORDER_STRONG : UiTheme.BORDER);
        UiDraw.roundedRect(ctx, x, y, w, h, 0, border);
        int fill = focused ? UiDraw.blend(UiTheme.FIELD, UiTheme.ACCENT, 0.16F) : UiTheme.FIELD;
        UiDraw.roundedRect(ctx, x + 1, y + 1, w - 2, h - 2, 0, fill);
        int pad = 6;
        int innerW = w - pad * 2;
        int ty = y + (h - 8) / 2;
        String display = text;
        int textW = tr.getWidth(display);
        if (!text.isEmpty() && selectAll) {
            int selW = Math.min(innerW, tr.getWidth(text)) + 6;
            UiDraw.roundedRect(ctx, x + 3, y + 3, selW, h - 6, 0, UiDraw.blend(fill, UiTheme.ACCENT, 0.45F));
        }
        if (text.isEmpty()) {
            ctx.drawText(tr, UiDraw.trim(tr, placeholder, innerW), x + pad, ty,
                    UiDraw.blend(UiTheme.FIELD, UiTheme.FIELD_TEXT, 0.55F), false);
        } else {
            while (tr.getWidth(display) > innerW && display.length() > 1) {
                display = display.substring(1);
            }
            ctx.drawText(tr, display, x + pad, ty, UiTheme.FIELD_TEXT, false);
        }
        if (focused && ((System.currentTimeMillis() - blinkStart) / 500L) % 2 == 0) {
            int cx = x + pad + Math.min(innerW - 1, textW + 1);
            ctx.fill(cx, y + 5, cx + 1, y + h - 5, UiTheme.FIELD_TEXT);
        }
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!focused) {
            return false;
        }
        if (keyCode == 259) { // backspace
            if (!text.isEmpty()) {
                if (selectAll) {
                    setText("");
                } else {
                    int cp = text.codePointBefore(text.length());
                    setText(text.substring(0, text.length() - Character.charCount(cp)));
                }
            }
            return true;
        }
        if (keyCode == 261) { // delete
            if (!text.isEmpty()) {
                setText(selectAll ? "" : text.substring(0, text.length() - 1));
            }
            return true;
        }
        if (keyCode == 257 || keyCode == 335) { // enter
            if (enter != null) {
                enter.accept(this);
            }
            return true;
        }
        if ((modifiers & 2) != 0 && keyCode == 86) { // ctrl+v
            // Clipboard paste is handled by charTyped in vanilla; this path is only a shortcut hint.
            return false;
        }
        return false;
    }

    public boolean charTyped(char chr, int modifiers) {
        if (!focused) {
            return false;
        }
        if (chr < 32 || chr == 127) {
            return false;
        }
        if (text.length() >= maxLength) {
            return true;
        }
        if (filter != null && !filter.test(chr)) {
            return true;
        }
        setText(selectAll ? String.valueOf(chr) : text + chr);
        blinkStart = System.currentTimeMillis();
        return true;
    }
}
