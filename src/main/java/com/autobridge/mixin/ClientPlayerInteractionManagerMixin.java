package com.autobridge.mixin;

import com.autobridge.supply.SupplyChestCache;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 记录最近一次右键（使用）交互的方块，用于判断打开的容器界面属于哪个已标记补给箱。 */
@Mixin(ClientPlayerInteractionManager.class)
public class ClientPlayerInteractionManagerMixin {

    @Inject(method = "interactBlock", at = @At("HEAD"))
    private void autobridge$rememberInteractBlock(ClientPlayerEntity player, Hand hand, BlockHitResult hitResult,
                                                  CallbackInfoReturnable<ActionResult> cir) {
        if (player != null && hitResult != null) {
            SupplyChestCache.rememberInteraction(player, hitResult.getBlockPos());
        }
    }
}
