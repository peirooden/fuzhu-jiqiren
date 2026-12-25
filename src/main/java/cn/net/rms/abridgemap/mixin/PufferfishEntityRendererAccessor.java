package cn.net.rms.abridgemap.mixin;

import net.minecraft.client.render.entity.PufferfishEntityRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the three models vanilla switches by pufferfish inflation state. */
@Mixin(PufferfishEntityRenderer.class)
public interface PufferfishEntityRendererAccessor {
    @Accessor("smallModel")
    EntityModel<?> abridgemap$getSmallModel();

    @Accessor("mediumModel")
    EntityModel<?> abridgemap$getMediumModel();

    @Accessor("largeModel")
    EntityModel<?> abridgemap$getLargeModel();
}
