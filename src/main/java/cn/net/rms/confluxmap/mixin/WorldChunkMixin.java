package cn.net.rms.confluxmap.mixin;

import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Keeps the mixin config target valid on the client-only build. Server chunk-summary dirty
 * tracking belongs to the removed companion module and is intentionally not wired here.
 */
@Mixin(WorldChunk.class)
public abstract class WorldChunkMixin {
}
