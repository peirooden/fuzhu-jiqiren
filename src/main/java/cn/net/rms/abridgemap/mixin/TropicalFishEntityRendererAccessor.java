package cn.net.rms.abridgemap.mixin;

import net.minecraft.client.render.entity.TropicalFishEntityRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.render.entity.model.TintableCompositeModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the model pair vanilla switches by tropical-fish body shape. */
@Mixin(TropicalFishEntityRenderer.class)
public interface TropicalFishEntityRendererAccessor {
    @Accessor("smallModel")
    TintableCompositeModel<?> abridgemap$getSmallModel();

    @Accessor("largeModel")
    TintableCompositeModel<?> abridgemap$getLargeModel();
}
