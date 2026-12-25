package com.autobridge.mixin;

import com.autobridge.core.CameraSplit;
import com.autobridge.core.FreeCamera;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.SmoothAim;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 {@code tickNewAi} 结尾（原版把 input 拷贝进 forwardSpeed/sidewaysSpeed 之后）：
 * <ol>
 *   <li>通过 {@link InputArbiter} 写入本 tick 的 forwardSpeed/sidewaysSpeed：
 *       寻路激活时用寻路的世界空间方向；否则走视角分离的自由视角投影；</li>
 *   <li>视角分离激活时让 renderYaw/renderPitch 跟随自由视角（原版 0.5 平滑），
 *       而不是跟随旋转/瞄准的实体朝向 —— 大陀螺下手部晃动与正常游戏一致。</li>
 * </ol>
 */
@Mixin(ClientPlayerEntity.class)
public class ClientPlayerEntityMixin {

    /** 原版记录“最近一次发给服务端的朝向”的字段；sendMovementPackets 只在朝向变化时更新它们。 */
    @Shadow
    private float lastYaw;

    @Shadow
    private float lastPitch;

    /** 移动包发送结束后记录服务端已知朝向，供 SmoothAim.isAimed 做同步门控。 */
    @Inject(method = "sendMovementPackets", at = @At("RETURN"))
    private void autobridge$recordSentRotation(CallbackInfo ci) {
        ClientPlayerEntity player = (ClientPlayerEntity) (Object) this;
        SmoothAim.onMovementPacketsSent(player.getId(), this.lastYaw, this.lastPitch);
    }

    /** 骑乘时原版不调用 sendMovementPackets，而是在 tick 开头直接发 LookAndOnGround。 */
    @Inject(method = "tick", at = @At("RETURN"))
    private void autobridge$recordVehicleSentRotation(CallbackInfo ci) {
        ClientPlayerEntity player = (ClientPlayerEntity) (Object) this;
        if (player.hasVehicle()) {
            SmoothAim.onMovementPacketsSent(player.getId(), player.getYaw(), player.getPitch());
        }
    }

    @Inject(method = "tickNewAi", at = @At("RETURN"))
    private void autobridge$afterTickNewAi(CallbackInfo ci) {
        ClientPlayerEntity player = (ClientPlayerEntity) (Object) this;
        if (player != MinecraftClient.getInstance().getCameraEntity()) {
            return;
        }
        if (FreeCamera.isActive()) {
            player.forwardSpeed = 0.0F;
            player.sidewaysSpeed = 0.0F;
            return;
        }
        SmoothAim.update();
        InputArbiter.applyMovement(player);
        if (!CameraSplit.isSplitActive()) {
            return;
        }

        float oldYaw = player.lastRenderYaw;
        float oldPitch = player.lastRenderPitch;
        player.renderYaw = oldYaw + (CameraSplit.getFreeYaw() - oldYaw) * 0.5F;
        player.renderPitch = oldPitch + (CameraSplit.getFreePitch() - oldPitch) * 0.5F;
    }

    /**
     * 在 tickMovement 内 Input.tick 之后、原版疾跑/跳跃判定之前注入：
     * 自动疾跑时补上“正在按前进”的 input 状态并强制进入疾跑；
     * 这样既不修改物理按键，也能让原版疾跑速度与疾跑跳跃 +0.2 水平加成生效。
     * 饥饿/碰撞是否取消疾跑仍交给原版后续逻辑判断。
     */
    @Inject(method = "tickMovement",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/input/Input;tick(ZF)V", shift = At.Shift.AFTER))
    private void autobridge$afterInputTick(CallbackInfo ci) {
        ClientPlayerEntity player = (ClientPlayerEntity) (Object) this;
        if (player != MinecraftClient.getInstance().getCameraEntity()) {
            return;
        }
        if (FreeCamera.isActive()) {
            return;
        }
        // 潜行时保留原版 input.tick 应用过的减速系数，不强制拉满前进输入。
        if ((InputArbiter.hasMovementOverride() || InputArbiter.isSprintingRequested())
                && !player.isSneaking()) {
            if (player.input != null) {
                player.input.movementForward = Math.max(player.input.movementForward, 1.0F);
            }
        }
        if (InputArbiter.isSprintingRequested()) {
            player.setSprinting(true);
        }
    }
}
