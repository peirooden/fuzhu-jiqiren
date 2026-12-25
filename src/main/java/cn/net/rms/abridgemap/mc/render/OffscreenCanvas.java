package cn.net.rms.abridgemap.mc.render;

import cn.net.rms.abridgemap.compat.Ids;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.SimpleFramebuffer;
import net.minecraft.client.util.Window;
import org.lwjgl.opengl.GL11;
import net.minecraft.client.gl.PostEffectProcessor;

import com.mojang.blaze3d.systems.VertexSorter;
import org.joml.Matrix4f;

/**
 * Off-screen RGBA render target for HUD elements that need real geometric
 * clipping (the circular minimap). Content is drawn into the canvas in canvas
 * pixel units, then sampled back as a texture by arbitrarily-shaped geometry -
 * unlike destination-alpha masking this works regardless of the main
 * framebuffer's alpha/depth state. Render thread only.
 *
 * <p>The canvas projection matches whatever the active version's GUI renderer
 * expects to see around the drawn plane, and modern versions restore the exact
 * projection and vertex sorter that were active on entry.
 */
public final class OffscreenCanvas {
    private Framebuffer framebuffer;
    private int widthPx;
    private int heightPx;
    private PostEffectProcessor blurEffect;

    /** Bind + clear to transparent; sets an ortho projection in canvas pixel units. */
    public void begin(final int sizePx) {
        beginInternal(sizePx, true);
    }

    /** Rectangular variant used by full-width GUI effects. */
    public void begin(final int widthPx, final int heightPx) {
        beginInternal(widthPx, heightPx, true);
    }

    /** Binds the canvas without clearing it, for persistent texture-atlas updates. */
    public void beginPreserving(final int sizePx) {
        beginInternal(sizePx, false);
    }

    private void beginInternal(final int sizePx, final boolean clear) {
        beginInternal(sizePx, sizePx, clear);
    }

    private void beginInternal(final int widthPx, final int heightPx, final boolean clear) {
        final boolean created = framebuffer == null
            || framebuffer.textureWidth != widthPx
            || framebuffer.textureHeight != heightPx;
        if (created) {
            close();
            framebuffer = new SimpleFramebuffer(
                widthPx, heightPx, false, MinecraftClient.IS_SYSTEM_MAC
            );
            this.widthPx = widthPx;
            this.heightPx = heightPx;
        }
        if (created || clear) {
            framebuffer.setClearColor(0f, 0f, 0f, 0f);
            framebuffer.clear(MinecraftClient.IS_SYSTEM_MAC);
        }
        framebuffer.beginWrite(true);
        RenderSystem.backupProjectionMatrix();
        // Persistent atlases are filled from the client tick, outside any GUI pass, so the
        // global model-view still holds whatever the world pass left in it. Canvas geometry is
        // already in canvas pixels and needs none of it.
        RenderSystem.getModelViewStack().pushMatrix().identity();
        RenderSystem.applyModelViewMatrix();
        setProjection(canvasProjection(widthPx, heightPx));
    }

    /** Modern GUI rendering culls map quads unless the canvas uses the same downward Y axis. */
    private static Matrix4f canvasProjection(final int sizePx) {
        return canvasProjection(sizePx, sizePx);
    }

    private static Matrix4f canvasProjection(final int widthPx, final int heightPx) {
        return ortho(0f, widthPx, heightPx, 0f);
    }

    /** Local depth used while the persistent radar atlas is filled from a client tick. */
    public static float atlasDrawPlaneZ() {
        return 0f;
    }

    /**
     * Orthographic projection over the canvas' depth range. 1.19.4 swapped Minecraft's matrix
     * type for JOML's; the argument order (left, right, bottom, top, near, far) is the same in
     * both, so only the constructing call differs. Modern GUI rendering puts its draw plane at
     * z=-11000, so the far plane has to reach past it or every canvas quad is depth-clipped.
     */
    private static Matrix4f ortho(final float left, final float right, final float bottom, final float top) {
        // The canvas installs its own identity model-view, so the depth range only has to cover
        // the z=0 plane every canvas quad sits on.
        return new Matrix4f().setOrtho(left, right, bottom, top, -1000f, 1000f);
    }

    /** 1.20 made the projection carry an explicit vertex sort order; flat GUI geometry sorts by Z. */
    private void setProjection(final Matrix4f projection) {
        RenderSystem.setProjectionMatrix(projection, VertexSorter.BY_Z);
    }

    /** Unbind; restores the main framebuffer and vanilla's GUI projection. */
    public void end(final MinecraftClient client) {
        framebuffer.endWrite();
        client.getFramebuffer().beginWrite(true);
        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.restoreProjectionMatrix();
    }

    /** Binds the canvas contents for sampling; row 0 is the BOTTOM (flip V when sampling). */
    public void bindTexture() {
        TextureBinds.bindTexture(framebuffer.getColorAttachment());
    }

    /** Binds the canvas with bilinear filtering for scaled GUI effects. */
    public void bindTextureLinear() {
        framebuffer.setTexFilter(GL11.GL_LINEAR);
        TextureBinds.bindTexture(framebuffer.getColorAttachment());
    }

    /** Applies Minecraft's menu-style separable box blur to this canvas in place. */
    public boolean applyMenuBlur(final MinecraftClient client) throws IOException {
        if (blurEffect == null) {
            blurEffect = createMenuBlurEffect(client);
            blurEffect.setupDimensions(widthPx, heightPx);
        }
        blurEffect.setUniforms(
            "Radius", client.options.getMenuBackgroundBlurrinessValue()
        );
        blurEffect.render(0f);
        client.getFramebuffer().beginWrite(false);
        return true;
    }

    private
        PostEffectProcessor
        createMenuBlurEffect(final MinecraftClient client) throws IOException {
        return new
            PostEffectProcessor(
            client.getTextureManager(), client.getResourceManager(), framebuffer,
            Ids.of("minecraft", "shaders/post/blur.json")
        );
    }

    public void close() {
        if (blurEffect != null) {
            blurEffect.close();
            blurEffect = null;
        }
        if (framebuffer != null) {
            framebuffer.delete();
            framebuffer = null;
            widthPx = 0;
            heightPx = 0;
        }
    }

    public int size() {
        return widthPx;
    }
}
