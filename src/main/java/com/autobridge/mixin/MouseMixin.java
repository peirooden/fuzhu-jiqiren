package com.autobridge.mixin;

import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import net.minecraft.client.Mouse;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 鼠标增量改道到自由视角；未接管时原样放行。 */
@Mixin(Mouse.class)
public class MouseMixin {

    @Redirect(
            method = "updateMouse",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/network/ClientPlayerEntity;changeLookDirection(DD)V"
            )
    )
    private void autobridge$redirectLookDelta(ClientPlayerEntity player, double deltaX, double deltaY) {
        if (FreeCamera.isActive()) {
            FreeCamera.addMouseDelta(deltaX, deltaY);
        } else if (CameraSplit.isSplitActive()) {
            CameraSplit.addMouseDelta(deltaX, deltaY);
        } else {
            player.changeLookDirection(deltaX, deltaY);
        }
    }
}
