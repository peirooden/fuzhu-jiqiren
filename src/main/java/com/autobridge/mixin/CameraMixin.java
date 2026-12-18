package com.autobridge.mixin;

import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 渲染相机独立于实体朝向（第一人称 + 第三人称都生效）。
 *
 * <p>做法：在 {@code Camera.update} 执行期间，把实体朝向（含插值用的 prevYaw/prevPitch）
 * 临时换成自由视角，让原版自己把相机的位置（第三人称绕后的位置、遮挡裁剪）和朝向
 * 全部按自由视角算好；返回时再还原成模组的瞄准角。
 * 这样第一人称和第三人称（F5）的相机都跟随玩家的自由视角，而实体朝向/服务端看到的仍是瞄准角。
 */
@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    protected abstract void setPos(double x, double y, double z);

    @Shadow
    protected abstract void setRotation(float yaw, float pitch);

    @Shadow
    private boolean thirdPerson;

    @Unique
    private boolean autobridge$swapped;

    @Unique
    private float autobridge$savedPrevYaw;

    @Unique
    private float autobridge$savedYaw;

    @Unique
    private float autobridge$savedPrevPitch;

    @Unique
    private float autobridge$savedPitch;

    @Inject(
            method = "update(Lnet/minecraft/world/BlockView;Lnet/minecraft/entity/Entity;ZZF)V",
            at = @At("HEAD")
    )
    private void autobridge$swapInFreeLook(BlockView area, Entity focusedEntity, boolean thirdPerson,
                                           boolean inverseView, float tickDelta, CallbackInfo ci) {
        this.autobridge$swapped = false;
        if (FreeCamera.isActive()) {
            return;
        }
        if (!CameraSplit.isSplitActive() || focusedEntity == null) {
            return;
        }
        if (focusedEntity != MinecraftClient.getInstance().player) {
            return;
        }
        EntityAccessor accessor = (EntityAccessor) focusedEntity;
        this.autobridge$savedPrevYaw = accessor.autobridge$getPrevYaw();
        this.autobridge$savedYaw = accessor.autobridge$getYaw();
        this.autobridge$savedPrevPitch = accessor.autobridge$getPrevPitch();
        this.autobridge$savedPitch = accessor.autobridge$getPitch();

        float freeYaw = CameraSplit.getFreeYaw();
        float freePitch = CameraSplit.getFreePitch();
        accessor.autobridge$setPrevYaw(freeYaw);
        accessor.autobridge$setYaw(freeYaw);
        accessor.autobridge$setPrevPitch(freePitch);
        accessor.autobridge$setPitch(freePitch);
        this.autobridge$swapped = true;
    }

    @Inject(
            method = "update(Lnet/minecraft/world/BlockView;Lnet/minecraft/entity/Entity;ZZF)V",
            at = @At("RETURN")
    )
    private void autobridge$restoreAim(BlockView area, Entity focusedEntity, boolean thirdPerson,
                                       boolean inverseView, float tickDelta, CallbackInfo ci) {
        if (FreeCamera.isActive()) {
            this.setPos(FreeCamera.getInterpolatedX(tickDelta),
                    FreeCamera.getInterpolatedY(tickDelta),
                    FreeCamera.getInterpolatedZ(tickDelta));
            this.setRotation(FreeCamera.getYaw(), FreeCamera.getPitch());
            // 让世界渲染器把本地玩家当作第三人称实体正常绘制（否则第一人称会跳过自身模型）
            this.thirdPerson = true;
            return;
        }
        if (!this.autobridge$swapped || focusedEntity == null) {
            return;
        }
        EntityAccessor accessor = (EntityAccessor) focusedEntity;
        accessor.autobridge$setPrevYaw(this.autobridge$savedPrevYaw);
        accessor.autobridge$setYaw(this.autobridge$savedYaw);
        accessor.autobridge$setPrevPitch(this.autobridge$savedPrevPitch);
        accessor.autobridge$setPitch(this.autobridge$savedPitch);
        this.autobridge$swapped = false;
    }
}
