package cn.net.rms.abridgemap.mc.ui.screen;

import cn.net.rms.abridgemap.compat.MouseButtons;
import cn.net.rms.abridgemap.mc.ui.GuiDraw;
import cn.net.rms.abridgemap.mc.ui.anim.PopupReveal;
import cn.net.rms.abridgemap.mc.ui.anim.PopupRevealFrame;
import cn.net.rms.abridgemap.mc.ui.anim.UiMotion;

/**
 * Interactive left-hand map pane shared by the structure picker and candidate browser: it
 * renders the embedded map, drags to pan and zooms under the cursor. The right-click action
 * menu lives on the fullscreen map only.
 */
final class SplitMapPane {
    private static final int PANEL_BACKGROUND = 0xB0101018;
    private static final int BLURRED_PANEL_BACKGROUND = 0x70101018;
    private static final int DIVIDER_COLOR = 0xB0454554;

    private final FullscreenMapScreen map;
    private boolean dragging;

    private final PopupReveal paneReveal = new PopupReveal();

    SplitMapPane(final FullscreenMapScreen map) {
        this.map = map;
        paneReveal.setOpen(true);
    }

    void render(
        final GuiDraw draw,
        final int mouseX,
        final int mouseY,
        final float tickDelta,
        final SplitMapLayout layout
    ) {
        map.renderEmbedded(draw, mouseX, mouseY, tickDelta, layout);
        paneReveal.tick(
            map.config.uiTransitionsEnabled,
            UiMotion.durationSeconds(map.config.uiTransitionSpeed)
        );
        try (PopupRevealFrame frame = PopupRevealFrame.slideOnly(
            draw, paneReveal.fadeVisible(map.config.uiTransitionsEnabled), paneReveal.eased(),
            -PopupRevealFrame.ANCHOR_SLIDE_PIXELS, 0f
        )) {
            final boolean blurred = map.renderEmbeddedPanelBlur(draw, layout);
            draw.fill(
                layout.panelLeft(), 0,
                layout.screenWidth(), layout.screenHeight(),
                blurred ? BLURRED_PANEL_BACKGROUND : PANEL_BACKGROUND
            );
        }
        draw.fill(
            layout.panelLeft(), 0,
            layout.panelLeft() + 1, layout.screenHeight(),
            DIVIDER_COLOR
        );
    }

    boolean mouseClicked(
        final double mouseX,
        final double mouseY,
        final int button,
        final SplitMapLayout layout
    ) {
        if (button != MouseButtons.LEFT || !layout.containsMap(mouseX, mouseY)) {
            return false;
        }
        dragging = true;
        return true;
    }

    boolean mouseDragged(
        final int button,
        final double deltaX,
        final double deltaY
    ) {
        if (button != MouseButtons.LEFT || !dragging) {
            return false;
        }
        map.panEmbedded(deltaX, deltaY);
        return true;
    }

    boolean mouseReleased(final int button) {
        if (button != MouseButtons.LEFT || !dragging) {
            return false;
        }
        dragging = false;
        return true;
    }

    boolean mouseScrolled(
        final double mouseX,
        final double mouseY,
        final double amount,
        final SplitMapLayout layout
    ) {
        if (amount == 0.0 || !layout.containsMap(mouseX, mouseY)) {
            return false;
        }
        return map.zoomEmbedded(mouseX, mouseY, amount, layout);
    }
}
