package cn.net.rms.confluxmap.mc.render;

import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;


import net.minecraft.client.render.BufferRenderer;
import org.joml.Matrix4f;

/**
 * One immediate-mode draw call, hiding how this Minecraft version starts and finishes a
 * tessellator batch.
 *
 * <p>1.21 rewrote the entry and exit of the batch - {@code Tessellator.getBuffer()} plus
 * {@code buffer.begin(..)} became {@code Tessellator.begin(..)}, per-vertex {@code next()}
 * disappeared, and {@code Tessellator.draw()} became
 * {@code BufferRenderer.drawWithGlobalProgram(buffer.end())} - while the vertex emission in
 * between stayed the same. Wrapping only the three changed points keeps every caller's geometry
 * as a single shared copy instead of one per version.
 *
 * <p>Render thread only, and not reentrant: the tessellator is a singleton, so a batch must be
 * {@link #draw() drawn} before the next one begins. A captured batch (see {@link #beginGui}) owns
 * its vertices instead of the tessellator's and is exempt from that.
 */
public final class Mesh {
    public enum Mode {
        TRIANGLES,
        TRIANGLE_STRIP,
        TRIANGLE_FAN,
        QUADS
    }



    private final BufferBuilder buffer;

    private Mesh(final BufferBuilder buffer) {
        this.buffer = buffer;
    }


    /** Starts a batch in {@code format}; finish it with {@link #draw()}. */
    public static Mesh begin(final Mode mode, final VertexFormat format) {
        return new Mesh(Tessellator.getInstance().begin(legacyMode(mode), format));
    }

    private static VertexFormat.DrawMode legacyMode(final Mode mode) {
        return switch (mode) {
            case TRIANGLES -> VertexFormat.DrawMode.TRIANGLES;
            case TRIANGLE_STRIP -> VertexFormat.DrawMode.TRIANGLE_STRIP;
            case TRIANGLE_FAN -> VertexFormat.DrawMode.TRIANGLE_FAN;
            case QUADS -> VertexFormat.DrawMode.QUADS;
        };
    }

    /**
     * Starts a batch of flat GUI-space geometry; finish it with {@code drawGui}.
     *
     * <p>1.21.6 turned the GUI retained-mode: a screen or HUD callback only records elements into
     * a {@code GuiRenderState}, and the renderer replays the whole list afterwards under its own
     * projection. A batch that draws itself on the spot there paints with the world pass' matrices
     * and is then covered by everything vanilla recorded, so from that version the vertices are
     * captured and handed to the state instead. Older versions - and canvas batches, which target
     * {@link OffscreenCanvas}' own framebuffer rather than the screen - still draw immediately.
     */
    public static Mesh beginGui(final Mode mode, final VertexFormat format) {
        return begin(mode, format);
    }

    /**
     * The vertex format for a textured quad carrying a per-vertex tint. 1.20.5 reordered the
     * elements (and renamed the constant accordingly), so callers must emit texture and colour
     * through {@link #tintedVertex} rather than ordering the calls themselves.
     */
    public static VertexFormat tintedTextureFormat() {
        return VertexFormats.POSITION_TEXTURE_COLOR;
    }

    /** Position-only vertex, for formats whose remaining elements the caller adds next. */
    public Mesh vertex(final Matrix4f model, final float x, final float y, final float z) {
        buffer.vertex(model, x, y, z);
        return this;
    }

    public Mesh texture(final float u, final float v) {
        buffer.texture(u, v);
        return this;
    }

    public Mesh color(final float r, final float g, final float b, final float a) {
        buffer.color(r, g, b, a);
        return this;
    }

    /** A complete vertex in {@link #tintedTextureFormat()}, emitted in this version's element order. */
    public Mesh tintedVertex(
        final Matrix4f model,
        final float x, final float y, final float z,
        final float u, final float v,
        final float r, final float g, final float b, final float a
    ) {
        vertex(model, x, y, z);
        texture(u, v);
        color(r, g, b, a);
        return next();
    }

    /** Ends the vertex under construction. A no-op where the buffer commits vertices itself. */
    public Mesh next() {
        return this;
    }

    /** Uploads and draws the batch. */
    public void draw() {
        BufferRenderer.drawWithGlobalProgram(buffer.end());
    }


}
