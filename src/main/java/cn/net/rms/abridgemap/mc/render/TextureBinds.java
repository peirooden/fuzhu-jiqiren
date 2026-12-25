package cn.net.rms.abridgemap.mc.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Identifier;

/**
 * The texture binding this mod's GUI-space batches sample. Before 1.21.5 that is the live
 * {@code RenderSystem.setShaderTexture} slot; from 1.21.8 on, recorded GUI elements carry
 * their own TextureSetup, so the bound view also has to survive here until the batch is
 * finished - {@link Mesh} reads it back through {@link #guiTextureSetup}.
 */
public final class TextureBinds {

    private TextureBinds() {
    }

    /** Selects the flat position+texture shader and standard alpha blending, for textured GUI quads. */
    public static void beginTexturedQuads() {
        GuiShapes.useTextureShader();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
    }

    public static void bindTexture(final int glId) {
        RenderSystem.setShaderTexture(0, glId);
    }



    /**
     * Binds an already-vanilla-managed texture (player skin, mob texture, etc.) by identifier.
     *
     * <p>Core shaders sample what {@code RenderSystem.setShaderTexture} points at, not the
     * legacy {@code TextureManager} bind - using the latter leaves unit 0 on whatever was
     * drawn last (map tiles), which is exactly the "icons show dark terrain" bug.
     */
    public static void bindTexture(final MinecraftClient client, final Identifier id) {
        RenderSystem.setShaderTexture(0, id);
    }
}
