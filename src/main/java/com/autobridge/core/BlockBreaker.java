package com.autobridge.core;

import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

/**
 * 共享的 Baritone 风格方块破坏器（{@code BlockBreakHelper} + {@code BaritonePlayerController} 的等价实现）。
 *
 * <p>不依赖原版攻击键，也不受界面打开影响：自己计算可见可及的面并用 {@link SmoothAim} 精确瞄准，
 * 首次调用 {@code ClientPlayerInteractionManager.attackBlock}，之后持续调用
 * {@code updateBlockBreakingProgress}；瞄准未到位时只等待、不取消已累积的破坏进度。
 * 挖掘期间通过 {@link #isControllingBreak()} 让 {@code MinecraftClientMixin} 跳过原版
 * {@code handleBlockBreaking} 的取消/重置逻辑。</p>
 *
 * <p>同一时刻只有一个实例处于活动状态；新目标会取消上一个实例的破坏。</p>
 */
public final class BlockBreaker {

    public enum Result {
        /** 目标已是空气（已挖掉或已消失）。 */
        BROKEN,
        /** 正在平滑转向目标面。 */
        AIMING,
        /** 准星已命中目标并驱动原版挖掘。 */
        ATTACKING,
        /** 当前眼睛位置/距离看不到目标的任何面。 */
        OUT_OF_REACH,
        /** 超过预期挖掘时间。 */
        TIMEOUT,
        /** 世界/玩家无效。 */
        NO_WORLD,
        /** 当前游戏模式/权限不允许破坏该方块（如冒险模式）。 */
        CANNOT_BREAK
    }

    private static final int BASE_TIMEOUT_TICKS = 400;
    private static final float AIM_TOLERANCE_DEG = 2.0F;

    private static BlockBreaker active;
    private static volatile boolean controllingBreak;

    private BlockPos target;
    private boolean started;
    private int ticks;
    private int maxTicks = BASE_TIMEOUT_TICKS;

    public static boolean isControllingBreak() {
        return controllingBreak;
    }

    public BlockPos target() {
        return this.target;
    }

    public boolean isStarted() {
        return this.started;
    }

    /** 取消当前目标的破坏并通知原版交互管理器停止挖掘。 */
    public void cancel() {
        boolean hadProgress = this.started;
        clearState();
        if (active == this) {
            active = null;
            controllingBreak = false;
        }
        if (hadProgress) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.interactionManager != null) {
                try {
                    client.interactionManager.cancelBlockBreaking();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    /** 等价于 {@link #cancel()}：复位全部内部状态。 */
    public void reset() {
        cancel();
        this.ticks = 0;
        this.maxTicks = BASE_TIMEOUT_TICKS;
    }

    /** 选最快工具后瞄准并破坏 {@code pos}。 */
    public Result tick(MinecraftClient client, ClientPlayerEntity player, BlockPos pos) {
        ClientWorld world = client == null ? null : client.world;
        if (world == null || player == null || pos == null) {
            cancel();
            return Result.NO_WORLD;
        }
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) {
            clearState();
            if (active == this) {
                active = null;
                controllingBreak = false;
            }
            return Result.BROKEN;
        }
        if (client.interactionManager == null) {
            cancel();
            return Result.NO_WORLD;
        }
        if (this.target == null || !this.target.equals(pos)) {
            cancel();
            this.target = pos.toImmutable();
            this.started = false;
            this.ticks = 0;
            double cost = PathBlockRules.breakCostTicks(player, world, pos);
            this.maxTicks = cost < 0.0D
                    ? BASE_TIMEOUT_TICKS
                    : Math.max(200, (int) Math.ceil(cost) + 120);
        }
        this.ticks++;
        if (this.ticks > this.maxTicks) {
            cancel();
            return Result.TIMEOUT;
        }

        if (player.isBlockBreakingRestricted(world, pos,
                client.interactionManager.getCurrentGameMode())) {
            cancel();
            return Result.CANNOT_BREAK;
        }
        activate();
        selectBestTool(player, world, pos);

        double reach = player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, world, pos, reach);
        if (aimed == null) {
            return Result.OUT_OF_REACH;
        }
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
        VanillaInteraction.wantEntityAimCrosshair();
        if (!SmoothAim.isAimed(AIM_TOLERANCE_DEG)) {
            return Result.AIMING;
        }
        VanillaInteraction.refreshCrosshair(client);
        HitResult hit = client.crosshairTarget;
        if (!(hit instanceof BlockHitResult blockHit) || !blockHit.getBlockPos().equals(pos)) {
            return Result.AIMING;
        }
        if (client.interactionManager == null) {
            return Result.NO_WORLD;
        }
        if (!this.started) {
            if (!client.interactionManager.attackBlock(pos, blockHit.getSide())) {
                cancel();
                return Result.CANNOT_BREAK;
            }
            this.started = true;
            player.swingHand(Hand.MAIN_HAND);
        } else if (client.interactionManager.updateBlockBreakingProgress(pos, blockHit.getSide())) {
            client.particleManager.addBlockBreakingParticles(pos, blockHit.getSide());
            player.swingHand(Hand.MAIN_HAND);
        }
        return Result.ATTACKING;
    }

    private void activate() {
        if (active != this) {
            if (active != null) {
                active.cancel();
            }
            active = this;
        }
        controllingBreak = true;
    }

    private void clearState() {
        this.target = null;
        this.started = false;
    }

    private static void selectBestTool(ClientPlayerEntity player, ClientWorld world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        PlayerInventory inv = player.getInventory();
        int original = inv.selectedSlot;
        int bestSlot = original;
        float bestDelta = state.calcBlockBreakingDelta(player, world, pos);
        for (int i = 0; i < 9; i++) {
            if (i == original) {
                continue;
            }
            inv.selectedSlot = i;
            float delta = state.calcBlockBreakingDelta(player, world, pos);
            if (delta > bestDelta) {
                bestDelta = delta;
                bestSlot = i;
            }
        }
        inv.selectedSlot = bestSlot;
    }
}
