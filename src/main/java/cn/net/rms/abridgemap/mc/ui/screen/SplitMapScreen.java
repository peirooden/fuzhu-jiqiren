package cn.net.rms.abridgemap.mc.ui.screen;

import cn.net.rms.abridgemap.compat.MouseButtons;
import net.minecraft.text.Text;

/**
 * Host seam for screens that pair an interactive map pane with a control panel: owns
 * the pane and the drag handling every host shares; hosts move their own list on drags.
 */
abstract class SplitMapScreen extends AbridgeMapScreen {
    final SplitMapPane mapPane;
    boolean draggingScrollBar;
    double scrollBarGrabOffset;

    SplitMapScreen(final Text title, final FullscreenMapScreen map) {
        super(title);
        mapPane = new SplitMapPane(map);
    }

    /** Moves the host's list to the scroll position the dragged thumb stands for. */
    abstract void updateScrollFromMouse(final double mouseY);

    @Override
    public boolean mouseDragged(
        final double mouseX,
        final double mouseY,
        final int button,
        final double deltaX,
        final double deltaY
    ) {
        if (button == MouseButtons.LEFT && draggingScrollBar) {
            updateScrollFromMouse(mouseY);
            return true;
        }
        if (mapPane.mouseDragged(button, deltaX, deltaY)) {
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(final double mouseX, final double mouseY, final int button) {
        if (button == MouseButtons.LEFT && draggingScrollBar) {
            draggingScrollBar = false;
            return true;
        }
        if (mapPane.mouseReleased(button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }
}
