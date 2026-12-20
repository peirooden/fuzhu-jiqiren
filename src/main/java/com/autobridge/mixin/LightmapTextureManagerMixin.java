package com.autobridge.mixin;

import com.autobridge.visual.VisualController;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.registry.entry.RegistryEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 让夜视在玩家没有真实夜视效果时也生效（参考 gamma-utils 的 MixinLightmapTextureManager）：
 * 原版只有 {@code hasStatusEffect(NIGHT_VISION)} 为真才会读取 {@code GameRenderer.getNightVisionStrength}，
 * 这里把该判断改为“模组夜视开启”也返回 true；强度本身由 {@code GameRendererMixin} 提供。
 */
@Mixin(LightmapTextureManager.class)
public abstract class LightmapTextureManagerMixin {

    @Redirect(method = "update",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/network/ClientPlayerEntity;hasStatusEffect(Lnet/minecraft/registry/entry/RegistryEntry;)Z",
                    ordinal = 0))
    private boolean autobridge$nightVision(ClientPlayerEntity player, RegistryEntry<StatusEffect> effect) {
        return VisualController.isNightVisionActive() || player.hasStatusEffect(effect);
    }
}
