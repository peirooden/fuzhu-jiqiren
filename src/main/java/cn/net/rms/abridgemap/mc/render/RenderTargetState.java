package cn.net.rms.abridgemap.mc.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.Window;

/**
 * Tracks where this mod's GUI-space batches render: the overridden draw target, the active
 * scissor rectangle (framebuffer pixels plus, on 1.21.8+, the scaled GUI units the recorded
 * GUI pass clips in), and the GUI element list the game is currently collecting.
 * {@link OffscreenCanvas} retargets draws at its own framebuffer through
 * {@link #setDrawTarget}; {@link Mesh} reads the state back when it finishes a batch,
 * and on 26.3 resolves pipelines through {@link #compiled} because a render pass only
 * accepts pipelines the game's fallback cache has already compiled.
 */
public final class RenderTargetState {

    private RenderTargetState() {
    }




    /**
     * Enables the GL scissor test for a rectangle given in GUI (scaled) coordinates,
     * converting to framebuffer pixels via the window's current scale factor.
     */
    public static void enableScissor(
        final MinecraftClient client,
        final int guiX,
        final int guiY,
        final int guiWidth,
        final int guiHeight
    ) {
        final Window window = client.getWindow();
        final double scale = window.getScaleFactor();
        final int fbHeight = window.getFramebufferHeight();
        final int x = (int) Math.round(guiX * scale);
        final int w = (int) Math.round(guiWidth * scale);
        final int h = (int) Math.round(guiHeight * scale);
        final int y = fbHeight - (int) Math.round((guiY + guiHeight) * scale);
        RenderSystem.enableScissor(x, y, w, h);
    }

    /** Enables scissoring in the pixel coordinates of the currently bound off-screen target. */
    public static void enableTargetScissor(
        final int targetX,
        final int targetY,
        final int width,
        final int height,
        final int targetHeight
    ) {
        final int flippedY = targetScissorY(targetY, height, targetHeight);
        RenderSystem.enableScissor(targetX, flippedY, width, height);
    }

    static int targetScissorY(final int targetY, final int height, final int targetHeight) {
        return targetHeight - targetY - height;
    }

    public static void disableScissor() {
        RenderSystem.disableScissor();
    }
}
