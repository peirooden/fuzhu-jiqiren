package com.autobridge.core;

import com.autobridge.path.model.PathBlockRules;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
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
        if (PathBlockRules.isBridgePlaceable(player.getMainHandStack())) {
            return Hand.MAIN_HAND;
        }
        if (PathBlockRules.isBridgePlaceable(player.getOffHandStack())) {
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
        Hand hand = null;
        ClientPlayerEntity player = client == null ? null : client.player;
        if (player != null) {
            hand = bridgingHand(player);
        }
        return validateInternal(client, aim, hit, hand, "主手和副手都不是方块物品");
    }

    /**
     * 建筑施工专用校验：允许任意可放置的 {@link BlockItem}（栅栏、门、台阶、告示牌等），
     * 不再套用搭路垫脚方块的过滤规则。
     */
    public static Result validateBuild(MinecraftClient client, BridgeAim.Aim aim, BlockHitResult hit) {
        ClientPlayerEntity player = client == null ? null : client.player;
        Hand hand = null;
        if (player != null) {
            if (isBuildPlacementStack(player.getMainHandStack())) {
                hand = Hand.MAIN_HAND;
            } else if (isBuildPlacementStack(player.getOffHandStack())) {
                hand = Hand.OFF_HAND;
            }
        }
        return validateInternal(client, aim, hit, hand, "主手和副手都不是可放置物品");
    }

    /**
     * 施工放置校验（带蓝图目标状态）：液体源要求手持对应满桶（水桶/熔岩桶），
     * 普通方块仍要求任意 BlockItem；不会因为目标是流体而拒绝。
     */
    public static Result validateBuild(MinecraftClient client, BridgeAim.Aim aim, BlockHitResult hit,
                                       net.minecraft.block.BlockState desired) {
        ClientPlayerEntity player = client == null ? null : client.player;
        boolean pour = com.autobridge.build.PlaceRules.fluidSource(desired);
        Item needed = pour ? com.autobridge.build.PlaceRules.bucketFor(desired) : null;
        Hand hand = null;
        if (player != null) {
            if (matchesBuildStack(player.getMainHandStack(), pour, needed)) {
                hand = Hand.MAIN_HAND;
            } else if (matchesBuildStack(player.getOffHandStack(), pour, needed)) {
                hand = Hand.OFF_HAND;
            }
        }
        String noItem = pour ? "主手和副手都不是对应的流体桶" : "主手和副手都不是可放置物品";
        if (hand == null) {
            return Result.fail(noItem);
        }
        if (pour) {
            if (!neededMatchesPoured(player, hand, desired)) {
                return Result.fail("手持物品不是对应流体桶");
            }
            if (client.world == null || client.currentScreen != null || player.isSpectator()) {
                return Result.fail("当前无法倒液");
            }
            if (aim == null || hit == null) {
                return Result.fail("没有有效瞄准");
            }
            if (!hit.getBlockPos().equals(aim.support()) || hit.getSide() != aim.side()) {
                return Result.fail("射线命中与目标面不一致");
            }
            ItemStack stack = player.getStackInHand(hand);
            net.minecraft.block.BlockState poured = com.autobridge.build.PlaceRules.pours(stack);
            if (poured == null || poured.getBlock() != desired.getBlock()) {
                return Result.fail("手持物品不是对应流体桶");
            }
            BlockPos placePos = hit.getBlockPos().offset(hit.getSide());
            if (!placePos.equals(aim.target())) {
                return Result.fail("倒液位置会落到 " + shortPos(placePos) + "，期望 " + shortPos(aim.target()));
            }
            net.minecraft.block.BlockState cellState = client.world.getBlockState(placePos);
            if (!com.autobridge.build.PlaceRules.pourInto(cellState, desired)) {
                return Result.fail("目标格无法倒入液体");
            }
            return Result.pass(placePos);
        }
        return validateInternal(client, aim, hit, hand, noItem);
    }

    private static boolean matchesBuildStack(ItemStack stack, boolean pour, Item needed) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (pour) {
            return needed != null && stack.getItem() == needed;
        }
        return isBuildPlacementStack(stack);
    }

    private static boolean neededMatchesPoured(ClientPlayerEntity player, Hand hand,
                                               net.minecraft.block.BlockState desired) {
        if (player == null || desired == null) {
            return false;
        }
        Item bucket = com.autobridge.build.PlaceRules.bucketFor(desired);
        return bucket != null && player.getStackInHand(hand).getItem() == bucket;
    }

    private static boolean isBuildPlacementStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        return item instanceof BlockItem || item == Items.WATER_BUCKET || item == Items.LAVA_BUCKET;
    }

    private static Result validateInternal(MinecraftClient client, BridgeAim.Aim aim, BlockHitResult hit,
                                           Hand hand, String noItemReason) {
        ClientPlayerEntity player = client == null ? null : client.player;
        if (player == null || client.world == null) {
            return Result.fail("无玩家或世界");
        }
        if (client.currentScreen != null) {
            return Result.fail("有界面打开");
        }
        if (player.isSpectator()) {
            return Result.fail("旁观者模式");
        }
        if (hand == null) {
            return Result.fail(noItemReason);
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
