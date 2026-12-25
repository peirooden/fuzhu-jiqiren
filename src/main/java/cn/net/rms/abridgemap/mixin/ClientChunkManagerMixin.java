package cn.net.rms.abridgemap.mixin;

import cn.net.rms.abridgemap.mc.portal.PortalScanHandler;
import cn.net.rms.abridgemap.mc.snapshot.ChunkCaptureHandler;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientChunkManager.class)
public abstract class ClientChunkManagerMixin {
    @Inject(method = "loadChunkFromPacket", at = @At("RETURN"))
    private void abridgemap$onChunkLoaded(final CallbackInfoReturnable<WorldChunk> cir) {
        final WorldChunk chunk = cir.getReturnValue();
        if (chunk != null) {
            ChunkCaptureHandler.chunkLoaded(chunk.getPos().x, chunk.getPos().z);
            PortalScanHandler.chunkLoaded(chunk);
        }
    }
}
