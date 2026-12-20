package com.autobridge.mixin;

import com.autobridge.visual.VisualConfig;
import com.autobridge.visual.VisualController;
import net.minecraft.client.option.SimpleOption;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 接管原版亮度选项（{@code options.gamma}）的读写（参考 gamma-utils 的 MixinSimpleOption）：
 * 把本模组的伽马强度直接作为该选项的值返回/接收，绕过原版 0.0~1.0 的钳位，
 * 使亮度渲染（{@code LightmapTextureManager.update} 读取 {@code getGamma().getValue()}）真正应用高倍率伽马。
 */
@Mixin(SimpleOption.class)
public abstract class SimpleOptionMixin<T> {

    @Shadow
    @Final
    Text text;

    @Inject(method = "getValue", at = @At("HEAD"), cancellable = true)
    private void autobridge$getGammaValue(CallbackInfoReturnable<T> cir) {
        if (!VisualController.isGammaActive() || !this.autobridge$isGammaOption()) {
            return;
        }
        @SuppressWarnings("unchecked")
        T value = (T) (Object) Double.valueOf(VisualConfig.gamma);
        cir.setReturnValue(value);
    }

    @Inject(method = "setValue", at = @At("HEAD"), cancellable = true)
    private void autobridge$setGammaValue(T value, CallbackInfo ci) {
        if (!VisualController.isGammaActive() || !this.autobridge$isGammaOption()) {
            return;
        }
        if (value instanceof Double d) {
            VisualConfig.gamma = VisualConfig.clamp(d, VisualConfig.MIN_GAMMA, VisualConfig.MAX_GAMMA);
            VisualConfig.save();
        }
        ci.cancel();
    }

    @Unique
    private boolean autobridge$isGammaOption() {
        if (this.text == null) {
            return false;
        }
        return this.text.getContent() instanceof TranslatableTextContent content
                && "options.gamma".equals(content.getKey());
    }
}
