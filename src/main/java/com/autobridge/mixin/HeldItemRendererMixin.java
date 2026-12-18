package com.autobridge.mixin;

import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第一人称手部渲染期间，把实体朝向临时换成自由视角。
 * 原版手部的跟随晃动用的是 {@code player.getYaw(tickDelta)/getPitch(tickDelta)} 与
 * {@code renderYaw/renderPitch}（已在 ClientPlayerEntityMixin 里改成跟随自由视角）；
 * 这里把 getYaw/getPitch 也统一成自由视角，手部观感与正常游戏一致，不受大陀螺/瞄准角影响。
 */
@Mixin(HeldItemRenderer.class)
public class HeldItemRendererMixin {

    @Unique
    private boolean autobridge$swapped;

    @Unique
    private ClientPlayerEntity autobridge$player;

    @Unique
    private float autobridge$savedPrevYaw;

    @Unique
    private float autobridge$savedYaw;

    @Unique
    private float autobridge$savedPrevPitch;

    @Unique
    private float autobridge$savedPitch;

    @Inject(
            method = "renderItem(FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider$Immediate;Lnet/minecraft/client/network/ClientPlayerEntity;I)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void autobridge$swapInFreeLook(float tickDelta, MatrixStack matrices,
                                           VertexConsumerProvider.Immediate vertexConsumers,
                                           ClientPlayerEntity player, int light, CallbackInfo ci) {
        this.autobridge$swapped = false;
        if (FreeCamera.isActive()) {
            ci.cancel();
            return;
        }
        if (!CameraSplit.isSplitActive() || player == null) {
            return;
        }
        EntityAccessor acc = (EntityAccessor) player;
        this.autobridge$savedPrevYaw = acc.autobridge$getPrevYaw();
        this.autobridge$savedYaw = acc.autobridge$getYaw();
        this.autobridge$savedPrevPitch = acc.autobridge$getPrevPitch();
        this.autobridge$savedPitch = acc.autobridge$getPitch();

        float fy = CameraSplit.getFreeYaw();
        float fp = CameraSplit.getFreePitch();
        acc.autobridge$setPrevYaw(fy);
        acc.autobridge$setYaw(fy);
        acc.autobridge$setPrevPitch(fp);
        acc.autobridge$setPitch(fp);

        this.autobridge$player = player;
        this.autobridge$swapped = true;
    }

    @Inject(
            method = "renderItem(FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider$Immediate;Lnet/minecraft/client/network/ClientPlayerEntity;I)V",
            at = @At("RETURN")
    )
    private void autobridge$restore(float tickDelta, MatrixStack matrices,
                                    VertexConsumerProvider.Immediate vertexConsumers,
                                    ClientPlayerEntity player, int light, CallbackInfo ci) {
        if (!this.autobridge$swapped || this.autobridge$player == null) {
            return;
        }
        EntityAccessor acc = (EntityAccessor) this.autobridge$player;
        acc.autobridge$setPrevYaw(this.autobridge$savedPrevYaw);
        acc.autobridge$setYaw(this.autobridge$savedYaw);
        acc.autobridge$setPrevPitch(this.autobridge$savedPrevPitch);
        acc.autobridge$setPitch(this.autobridge$savedPitch);
        this.autobridge$swapped = false;
        this.autobridge$player = null;
    }
}
