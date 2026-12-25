package cn.net.rms.abridgemap.compat;

import cn.net.rms.abridgemap.mc.ui.widget.AbridgeMapTextButton;
import java.util.function.Consumer;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

/** Small construction and layout seam for widget API changes across Minecraft versions. */
public final class Widgets {
    private Widgets() {
    }

    public static ButtonWidget button(
        final int x,
        final int y,
        final int width,
        final int height,
        final Text message,
        final ButtonWidget.PressAction onPress
    ) {
        return new AbridgeMapTextButton(x, y, width, height, message, onPress);
    }

    public static int x(final ClickableWidget widget) {
        return widget.getX();
    }

    public static int y(final ClickableWidget widget) {
        return widget.getY();
    }

    public static void setX(final ClickableWidget widget, final int x) {
        widget.setX(x);
    }

    public static void setY(final ClickableWidget widget, final int y) {
        widget.setY(y);
    }

    public static boolean isVisible(final ClickableWidget widget) {
        return widget.visible;
    }

    public static void setVisible(final ClickableWidget widget, final boolean visible) {
        widget.visible = visible;
    }

    /**
     * Whether the widget is hovered or keyboard-focused.
     *
     * <p>In 1.17.1 Yarn {@code ClickableWidget#isHovered()} ({@code method_25367}) already returns
     * {@code hovered || focused} and remaps to Mojang's {@code isHoveredOrFocused()} through 26.3;
     * 26.4 removed that composite method, so this seam composes {@code isHovered() || isFocused()}
     * directly on 26.4+.
     */
    public static boolean isHoveredOrFocused(final ClickableWidget widget) {
        return widget.isHovered();
    }

    public static void tick(final TextFieldWidget field) {
    }

    public static void setText(final TextFieldWidget field, final String text) {
        field.setText(text);
    }

    public static String text(final TextFieldWidget field) {
        return field.getText();
    }

    public static void setChangedListener(
        final TextFieldWidget field,
        final Consumer<String> listener
    ) {
        field.setChangedListener(listener);
    }

    public static void unfocus(final TextFieldWidget field) {
    }
}
