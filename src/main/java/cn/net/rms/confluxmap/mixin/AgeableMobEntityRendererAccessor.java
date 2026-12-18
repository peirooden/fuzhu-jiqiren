package cn.net.rms.confluxmap.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** Exposes the model pair that vanilla switches by {@code LivingEntityRenderState#baby}. */
@Pseudo
@Mixin(targets = "net.minecraft.client.render.entity.AgeableMobEntityRenderer")
public interface AgeableMobEntityRendererAccessor {
}
