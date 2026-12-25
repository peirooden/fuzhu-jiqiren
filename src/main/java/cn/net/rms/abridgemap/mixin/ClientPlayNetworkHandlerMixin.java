package cn.net.rms.abridgemap.mixin;

import cn.net.rms.abridgemap.mc.portal.PortalScanHandler;
import cn.net.rms.abridgemap.mc.snapshot.ChunkCaptureHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.ChunkDeltaUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.LightData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Packet hooks for chunk capture invalidation and portal scanning. */
@Mixin(ClientPlayNetworkHandler.class)
public abstract class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onBlockUpdate", at = @At("TAIL"))
    private void abridgemap$onBlockUpdate(final BlockUpdateS2CPacket packet, final CallbackInfo ci) {
        final BlockState state = packet.getState();
        ChunkCaptureHandler.blockDirty(
            packet.getPos().getX(), packet.getPos().getY(), packet.getPos().getZ(),
            Block.getRawIdFromState(state)
        );
        PortalScanHandler.blockUpdated(
            packet.getPos().getX(), packet.getPos().getY(), packet.getPos().getZ(), state
        );
    }

    @Inject(method = "onChunkDeltaUpdate", at = @At("TAIL"))
    private void abridgemap$onChunkDeltaUpdate(final ChunkDeltaUpdateS2CPacket packet, final CallbackInfo ci) {
        packet.visitUpdates((pos, state) -> {
            ChunkCaptureHandler.blockDirty(pos.getX(), pos.getY(), pos.getZ(), Block.getRawIdFromState(state));
            PortalScanHandler.blockUpdated(pos.getX(), pos.getY(), pos.getZ(), state);
        });
    }

    @Inject(method = "readLightData", at = @At("TAIL"))
    private void abridgemap$afterLightDataApplied(
        final int chunkX,
        final int chunkZ,
        final LightData lightData,
        final CallbackInfo ci
    ) {
        ChunkCaptureHandler.chunkDirty(chunkX, chunkZ);
    }
}
