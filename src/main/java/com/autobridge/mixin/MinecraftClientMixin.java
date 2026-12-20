package com.autobridge.mixin;

import com.autobridge.core.BlockBreaker;
import com.autobridge.core.FreeCamera;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 自由相机期间接管鼠标左右键：左键确认相机位置，右键取消；并屏蔽攻击/挖掘/使用物品。 */
@Mixin(MinecraftClient.class)
public class MinecraftClientMixin {

    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    private void autobridge$confirmFreeCamera(CallbackInfoReturnable<Boolean> cir) {
        if (FreeCamera.isActive()) {
            FreeCamera.confirmTarget(MinecraftClient.getInstance());
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void autobridge$cancelFreeCamera(CallbackInfo ci) {
        if (FreeCamera.isActive()) {
            FreeCamera.cancel(MinecraftClient.getInstance());
            ci.cancel();
        }
    }

    @Inject(method = "handleBlockBreaking", at = @At("HEAD"), cancellable = true)
    private void autobridge$blockBreaking(boolean breaking, CallbackInfo ci) {
        if (FreeCamera.isActive() || BlockBreaker.isControllingBreak()) {
            ci.cancel();
        }
    }
}
