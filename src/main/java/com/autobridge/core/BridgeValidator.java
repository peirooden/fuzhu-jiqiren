package com.autobridge.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;

public final class BridgeValidator {

    private BridgeValidator() {
    }

    public record Result(boolean ok, String reason, BlockPos placePos) {

        public static Result fail(String reason) {
            return new Result(false, reason, null);
        }

        public static Result pass(BlockPos placePos) {
            return new Result(true, "OK", placePos);
        }
    }

    public static Hand bridgingHand(ClientPlayerEntity player) {
        if (player.getMainHandStack().getItem() instanceof BlockItem) {
            return Hand.MAIN_HAND;
        }
        if (player.getOffHandStack().getItem() instanceof BlockItem) {
            return Hand.OFF_HAND;
        }
        return null;
    }

    public static boolean isHoldingBlock(ClientPlayerEntity player) {
        return bridgingHand(player) != null;
    }

    public static String heldDescription(ClientPlayerEntity player) {
        Hand hand = bridgingHand(player);
        if (hand == null) {
            return "空";
        }
        return player.getStackInHand(hand).getItem() + (hand == Hand.OFF_HAND ? "(副手)" : "");
    }

    /**
     * 用原版 {@link ItemPlacementContext} 校验这次真实射线命中：算出来的放置格必须正好是
     * 目标格，且放置合法。注意这里<b>不</b>拒绝“与玩家碰撞箱部分重叠”——原版潜行贴边搭路
     * 本来就是往自己探出去的那一格放，这是完全合法的原版行为。
     */
    public static Result validate(MinecraftClient client, BridgeAim.Aim aim, BlockHitResult hit) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) {
            return Result.fail("无玩家或世界");
        }
        if (client.currentScreen != null) {
            return Result.fail("有界面打开");
        }
        if (player.isSpectator()) {
            return Result.fail("旁观者模式");
        }
        Hand hand = bridgingHand(player);
        if (hand == null) {
            return Result.fail("主手和副手都不是方块物品");
        }
        if (aim == null || hit == null) {
            return Result.fail("没有有效瞄准");
        }
        if (!hit.getBlockPos().equals(aim.support()) || hit.getSide() != aim.side()) {
            return Result.fail("射线命中与目标面不一致");
        }

        ItemStack stack = player.getStackInHand(hand);
        ItemPlacementContext context = new ItemPlacementContext(player, hand, stack, hit);
        if (!context.canPlace()) {
            return Result.fail("原版 canPlace 判定不可放置");
        }
        BlockPos placePos = context.getBlockPos();
        if (!placePos.equals(aim.target())) {
            return Result.fail("原版会放到 " + shortPos(placePos) + "，期望 " + shortPos(aim.target()));
        }

        return Result.pass(placePos);
    }

    private static String shortPos(BlockPos pos) {
        return "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }
}
