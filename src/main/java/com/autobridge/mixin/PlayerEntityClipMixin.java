package com.autobridge.mixin;

import com.autobridge.core.BridgeController;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.autobridge.api.Services;

/**
 * 「不蹲搭」时的原版边缘钳制：只接管 {@code clipAtLedge()} 的返回值。
 * 原版移动（{@code adjustMovementForSneaking}）本来就看它来防走落边缘；
 * 返回 true 后，玩家不潜行也能享受原版边缘保护（保持站立姿态与正常速度）。
 */
@Mixin(PlayerEntity.class)
public class PlayerEntityClipMixin {

    @Inject(method = "clipAtLedge", at = @At("HEAD"), cancellable = true)
    private void autobridge$clampAtLedge(CallbackInfoReturnable<Boolean> cir) {
        BridgeController controller = (BridgeController) Services.bridging();
        if (controller != null && controller.isClampActive()) {
            cir.setReturnValue(true);
        }
    }
}
