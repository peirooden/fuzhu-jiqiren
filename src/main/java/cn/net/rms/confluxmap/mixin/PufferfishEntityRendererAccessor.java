package cn.net.rms.confluxmap.mixin;

import net.minecraft.client.render.entity.PufferfishEntityRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the three models vanilla switches by pufferfish inflation state. */
@Mixin(PufferfishEntityRenderer.class)
public interface PufferfishEntityRendererAccessor {
    @Accessor("smallModel")
    EntityModel<?> confluxmap$getSmallModel();

    @Accessor("mediumModel")
    EntityModel<?> confluxmap$getMediumModel();

    @Accessor("largeModel")
    EntityModel<?> confluxmap$getLargeModel();
}
