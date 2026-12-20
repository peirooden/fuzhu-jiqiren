package com.autobridge.mixin;

import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.SimpleOption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 跳过原版选项文件对 {@code gamma} 的读写（参考 gamma-utils 的 MixinGameOptions）：
 * 避免 options.txt 里的原版数值把本模组接管的伽马强度覆盖，也避免本模组的倍率值被写回后被原版钳位。
 * 伽马持久化由 {@code VisualConfig} 自己负责。
 */
@Mixin(GameOptions.class)
public abstract class GameOptionsMixin<T> {

    @Redirect(method = "acceptProfiledOptions",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/option/GameOptions$OptionVisitor;accept(Ljava/lang/String;Lnet/minecraft/client/option/SimpleOption;)V"))
    private void autobridge$skipGammaIO(GameOptions.OptionVisitor visitor, String key, SimpleOption<T> option) {
        if (!"gamma".equals(key)) {
            visitor.accept(key, option);
        }
    }
}
