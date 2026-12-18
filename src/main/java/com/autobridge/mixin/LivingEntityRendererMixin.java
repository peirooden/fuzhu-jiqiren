package com.autobridge.mixin;

import com.autobridge.config.BridgeConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.autobridge.api.Services;

/**
 * 「仅视觉」大陀螺：只在渲染本地玩家模型时，临时把实体朝向/头身朝向换成旋转角 + 低头 45°，
 * 渲染完立刻还原。实体真实朝向完全不变（服务端/其他玩家看到正常朝向，手部/交互也不受影响）。
 */
@Mixin(LivingEntityRenderer.class)
public class LivingEntityRendererMixin {

    @Unique
    private boolean autobridge$swapped;

    @Unique
    private LivingEntity autobridge$entity;

    @Unique
    private float autobridge$savedPrevYaw;

    @Unique
    private float autobridge$savedYaw;

    @Unique
    private float autobridge$savedPrevPitch;

    @Unique
    private float autobridge$savedPitch;

    @Unique
    private float autobridge$savedPrevHeadYaw;

    @Unique
    private float autobridge$savedHeadYaw;

    @Unique
    private float autobridge$savedPrevBodyYaw;

    @Unique
    private float autobridge$savedBodyYaw;

    @Inject(
            method = "render(Lnet/minecraft/entity/LivingEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at = @At("HEAD")
    )
    private void autobridge$spinModel(LivingEntity entity, float yaw, float tickDelta,
                                      MatrixStack matrices, VertexConsumerProvider vertexConsumers,
                                      int light, CallbackInfo ci) {
        this.autobridge$swapped = false;
        if (BridgeConfig.spinMode != BridgeConfig.SpinMode.VISUAL) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || entity != client.player) {
            return;
        }
        EntityAccessor acc = (EntityAccessor) entity;
        this.autobridge$savedPrevYaw = acc.autobridge$getPrevYaw();
        this.autobridge$savedYaw = acc.autobridge$getYaw();
        this.autobridge$savedPrevPitch = acc.autobridge$getPrevPitch();
        this.autobridge$savedPitch = acc.autobridge$getPitch();
        this.autobridge$savedPrevHeadYaw = entity.prevHeadYaw;
        this.autobridge$savedHeadYaw = entity.headYaw;
        this.autobridge$savedPrevBodyYaw = entity.prevBodyYaw;
        this.autobridge$savedBodyYaw = entity.bodyYaw;

        float sy = Services.bridging().getSpinYaw();
        float sp = Services.bridging().getSpinPitch();
        acc.autobridge$setPrevYaw(sy);
        acc.autobridge$setYaw(sy);
        acc.autobridge$setPrevPitch(sp);
        acc.autobridge$setPitch(sp);
        entity.prevHeadYaw = sy;
        entity.headYaw = sy;
        entity.prevBodyYaw = sy;
        entity.bodyYaw = sy;

        this.autobridge$entity = entity;
        this.autobridge$swapped = true;
    }

    @Inject(
            method = "render(Lnet/minecraft/entity/LivingEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at = @At("RETURN")
    )
    private void autobridge$restore(LivingEntity entity, float yaw, float tickDelta,
                                    MatrixStack matrices, VertexConsumerProvider vertexConsumers,
                                    int light, CallbackInfo ci) {
        if (!this.autobridge$swapped || this.autobridge$entity == null) {
            return;
        }
        LivingEntity target = this.autobridge$entity;
        EntityAccessor acc = (EntityAccessor) target;
        acc.autobridge$setPrevYaw(this.autobridge$savedPrevYaw);
        acc.autobridge$setYaw(this.autobridge$savedYaw);
        acc.autobridge$setPrevPitch(this.autobridge$savedPrevPitch);
        acc.autobridge$setPitch(this.autobridge$savedPitch);
        target.prevHeadYaw = this.autobridge$savedPrevHeadYaw;
        target.headYaw = this.autobridge$savedHeadYaw;
        target.prevBodyYaw = this.autobridge$savedPrevBodyYaw;
        target.bodyYaw = this.autobridge$savedBodyYaw;
        this.autobridge$swapped = false;
        this.autobridge$entity = null;
    }
}
