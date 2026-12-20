package com.autobridge.mixin;

import com.autobridge.core.BridgeController;
import com.autobridge.core.LedgeClamp;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.autobridge.api.Services;

/**
 * 原版边缘钳制 {@code clipAtLedge()} 的两个接管来源。
 *
 * <p>原版只在潜行时返回 true。这里让它在另外两种情况下也返回 true，
 * 从而<b>不潜行也能探出方块边缘而不掉下去</b>：
 * <ol>
 *   <li>{@link BridgeController#isClampActive()} —— 自动搭路（手动模式）的「不蹲搭」；</li>
 *   <li>{@link LedgeClamp#isActive()} —— 寻路执行器「走向边缘放置」时。</li>
 * </ol>
 *
 * <p>寻路用这个开关而不是直接按潜行键，是因为潜行会把移动速度压到 30%，
 * 每一次搭桥都要慢上三倍多；而边缘保护本身并不需要潜行姿态。
 */
@Mixin(PlayerEntity.class)
public class PlayerEntityClipMixin {

    @Inject(method = "clipAtLedge", at = @At("HEAD"), cancellable = true)
    private void autobridge$clampAtLedge(CallbackInfoReturnable<Boolean> cir) {
        BridgeController controller = (BridgeController) Services.bridging();
        if (controller != null && controller.isClampActive()) {
            cir.setReturnValue(true);
            return;
        }
        if (LedgeClamp.isActive()) {
            cir.setReturnValue(true);
        }
    }
}