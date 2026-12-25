package cn.net.rms.abridgemap.mc.render;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;

/**
 * Render-thread mutable RGBA8 texture backed by a CPU {@link NativeImage}.
 *
 * <p>Minecraft 26.4 removed {@code DynamicTexture} in favor of direct renderpearl {@code GpuTexture}
 * allocations paired with {@code NativeImage#writeToGpuTexture}. Wrapping that split here keeps
 * {@link TileTextureManager} and photo textures free of per-version texture lifecycle branches.
 */
public final class MutableTexture implements AutoCloseable {
    private final NativeImageBackedTexture backing;

    public MutableTexture(final String label, final int width, final int height) {
        this.backing = new NativeImageBackedTexture(width, height, false);
    }

    public NativeImage image() {
        return backing.getImage();
    }

    public void upload() {
        backing.upload();
    }

    /** Keep tile edges independent: repeat/linear state can leak from another texture or shader. */
    public void configureNearestClamp() {
        backing.setFilter(false, false);
        GlStateManager._bindTexture(backing.getGlId());
        GlStateManager._texParameter(3553, 10242, 33071);
        GlStateManager._texParameter(3553, 10243, 33071);
    }

    public void bind() {
        TextureBinds.bindTexture(backing.getGlId());
    }

    @Override
    public void close() {
        backing.close();
    }
}
