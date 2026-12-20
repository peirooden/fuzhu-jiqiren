package com.autobridge.mixin;

import com.autobridge.core.CameraSplit;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.visual.VisualController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 准星射线（{@code crosshairTarget}）始终用玩家的自由视角，而不是实体朝向。
 *
 * <p>这样在大陀螺模式（实体朝向高速旋转）下，玩家自己的瞄准、方块高亮、左右键交互
 * （比如瞄准箱子右键打开）仍然按自己的视角来，不受旋转影响。
 * 自动搭路的放置使用它自己算出的真实射线命中（不读 crosshairTarget），所以也不受影响。
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Unique
    private boolean autobridge$swapped;

    @Unique
    private Entity autobridge$entity;

    @Unique
    private float autobridge$savedPrevYaw;

    @Unique
    private float autobridge$savedYaw;

    @Unique
    private float autobridge$savedPrevPitch;

    @Unique
    private float autobridge$savedPitch;

    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At("HEAD"))
    private void autobridge$updateSmoothAim(RenderTickCounter counter, boolean tick, CallbackInfo ci) {
        SmoothAim.update();
    }

    @Inject(method = "getNightVisionStrength", at = @At("HEAD"), cancellable = true)
    private static void autobridge$nightVision(LivingEntity entity, float tickDelta,
                                               CallbackInfoReturnable<Float> cir) {
        if (VisualController.isNightVisionActive()) {
            cir.setReturnValue(1.0F);
        }
    }

    @Inject(method = "updateCrosshairTarget(F)V", at = @At("HEAD"))
    private void autobridge$swapInFreeLook(float tickDelta, CallbackInfo ci) {
        this.autobridge$swapped = false;
        if (VanillaInteraction.isEntityAimCrosshairActive()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (!CameraSplit.isSplitActive() || client.player == null) {
            return;
        }
        Entity entity = client.getCameraEntity();
        if (entity == null || entity != client.player) {
            return;
        }
        EntityAccessor acc = (EntityAccessor) entity;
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

        this.autobridge$entity = entity;
        this.autobridge$swapped = true;
    }

    @Inject(method = "updateCrosshairTarget(F)V", at = @At("RETURN"))
    private void autobridge$restore(float tickDelta, CallbackInfo ci) {
        if (!this.autobridge$swapped || this.autobridge$entity == null) {
            return;
        }
        EntityAccessor acc = (EntityAccessor) this.autobridge$entity;
        acc.autobridge$setPrevYaw(this.autobridge$savedPrevYaw);
        acc.autobridge$setYaw(this.autobridge$savedYaw);
        acc.autobridge$setPrevPitch(this.autobridge$savedPrevPitch);
        acc.autobridge$setPitch(this.autobridge$savedPitch);
        this.autobridge$swapped = false;
        this.autobridge$entity = null;
    }
}
