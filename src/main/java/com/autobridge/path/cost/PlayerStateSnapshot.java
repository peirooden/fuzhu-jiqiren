package com.autobridge.path.cost;

import com.autobridge.path.cost.PlayerStateSnapshot;

import java.util.function.Predicate;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.world.World;

import com.autobridge.path.model.PathBlockRules;

/**
 * 搜索开始时冻结的玩家/背包状态快照（不可变）。
 *
 * <p>所有 Minecraft 客户端状态只在 {@link #capture(ClientWorld, ClientPlayerEntity)} 中于主线程读取一次，
 * 之后搜索线程只读这些原始字段。字段含义：
 * <ul>
 *   <li>{@code foodLevel}：饥饿值（疾跑要求 &gt; 6）；</li>
 *   <li>{@code hasThrowaway}/{@code throwawayCount}：快捷栏 0..8 与副手是否有可放置的 {@link BlockItem}，
 *       与执行器 {@code PathController.ensureBlockInHand} 的判定范围一致（只查快捷栏 + 副手，不查背包）；
 *   <li>{@code hasWaterBucketInHotbar}：快捷栏/副手是否有水桶（水桶落地要求能立刻选中）；</li>
 *   <li>{@code hasWaterBucketInInventory}：任意背包格（含快捷栏/副手）是否有水桶；</li>
 *   <li>{@code inNether}：是否下界维度（下界禁用落地水桶）；</li>
 *   <li>{@code frostWalkerLevel}/{@code aquaAffinityLevel}/{@code respirationLevel}/{@code soulSpeedLevel}：装备附魔等级；</li>
 *   <li>{@code health}：捕获时生命值 + 伤害吸收，用于带伤坠落判定；</li>
 *   <li>{@code toolSet}：快捷栏工具集冻结副本（挖掘速度/最佳槽位）。</li>
 * </ul>
 */
public record PlayerStateSnapshot(
        int foodLevel,
        boolean hasThrowaway,
        int throwawayCount,
        boolean hasWaterBucketInHotbar,
        boolean hasWaterBucketInInventory,
        boolean inNether,
        int frostWalkerLevel,
        int aquaAffinityLevel,
        int respirationLevel,
        boolean onGround,
        boolean eyeUnderwater,
        double blockBreakSpeed,
        double submergedMiningSpeed,
        FrozenToolSet toolSet,
        /** 捕获时生命值 + 伤害吸收（半颗心），用于判断能否承受带伤害的坠落。 */
        double health,
        /** 靴子上的灵魂疾行（Soul Speed）附魔等级，0 表示没有。 */
        int soulSpeedLevel) {

    /** 兼容旧 14 参构造器：默认满血 20、无灵魂疾行。 */
    public PlayerStateSnapshot(int foodLevel,
                               boolean hasThrowaway,
                               int throwawayCount,
                               boolean hasWaterBucketInHotbar,
                               boolean hasWaterBucketInInventory,
                               boolean inNether,
                               int frostWalkerLevel,
                               int aquaAffinityLevel,
                               int respirationLevel,
                               boolean onGround,
                               boolean eyeUnderwater,
                               double blockBreakSpeed,
                               double submergedMiningSpeed,
                               FrozenToolSet toolSet) {
        this(foodLevel, hasThrowaway, throwawayCount, hasWaterBucketInHotbar, hasWaterBucketInInventory,
                inNether, frostWalkerLevel, aquaAffinityLevel, respirationLevel, onGround, eyeUnderwater,
                blockBreakSpeed, submergedMiningSpeed, toolSet, 20.0D, 0);
    }

    /** 空手/无物品的默认状态（用于 {@code player == null} 或离线测试）。 */
    public static PlayerStateSnapshot empty() {
        return new PlayerStateSnapshot(20, false, 0, false, false, false, 0, 0, 0,
                true, false, 1.0D, 0.2D, FrozenToolSet.empty(), 20.0D, 0);
    }

    /**
     * 在主线程捕获玩家状态（不保留玩家/世界引用）。
     */
    public static PlayerStateSnapshot capture(ClientWorld world, ClientPlayerEntity player) {
        return capture(world, player, stack -> true);
    }

    /**
     * 在主线程捕获玩家状态，并只统计满足 {@code throwawayAllowed} 的可放置方块。
     * 挖矿任务用它排除当前要采集的资源掉落物（如原木），防止把目标物品当垫脚方块放置后又重新挖掉。
     */
    public static PlayerStateSnapshot capture(ClientWorld world, ClientPlayerEntity player,
                                              Predicate<ItemStack> throwawayAllowed) {
        if (player == null) {
            return empty();
        }
        Predicate<ItemStack> allowed = throwawayAllowed == null ? stack -> true : throwawayAllowed;
        int foodLevel = player.getHungerManager().getFoodLevel();
        boolean inNether = world != null && world.getRegistryKey() != null
                && world.getRegistryKey().getValue() != null
                && world.getRegistryKey().getValue().equals(World.NETHER.getValue());
        PlayerInventory inventory = player.getInventory();
        int hotbarSize = Math.min(9, inventory.main.size());
        int throwawayCount = 0;
        boolean waterBucketHotbar = false;

        for (int i = 0; i < hotbarSize; i++) {
            ItemStack stack = inventory.main.get(i);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            if (PathBlockRules.isBridgePlaceable(stack) && allowed.test(stack)) {
                throwawayCount += Math.max(1, stack.getCount());
            }
            if (stack.isOf(Items.WATER_BUCKET)) {
                waterBucketHotbar = true;
            }
        }
        ItemStack offhand = player.getOffHandStack();
        if (offhand != null && !offhand.isEmpty()) {
            if (PathBlockRules.isBridgePlaceable(offhand) && allowed.test(offhand)) {
                throwawayCount += Math.max(1, offhand.getCount());
            }
            if (offhand.isOf(Items.WATER_BUCKET)) {
                waterBucketHotbar = true;
            }
        }

        boolean waterBucketInventory = waterBucketHotbar;
        if (!waterBucketInventory) {
            for (int i = hotbarSize; i < inventory.main.size(); i++) {
                ItemStack stack = inventory.main.get(i);
                if (stack != null && !stack.isEmpty() && stack.isOf(Items.WATER_BUCKET)) {
                    waterBucketInventory = true;
                    break;
                }
            }
        }

        int frostWalker = 0;
        int aquaAffinity = 0;
        int respiration = 0;
        int soulSpeed = 0;
        EquipmentSlot[] armorSlots = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};
        for (EquipmentSlot slot : armorSlots) {
            ItemStack stack = player.getEquippedStack(slot);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            frostWalker = Math.max(frostWalker, FrozenToolSet.getEnchantLevel(stack, Enchantments.FROST_WALKER));
            aquaAffinity = Math.max(aquaAffinity, FrozenToolSet.getEnchantLevel(stack, Enchantments.AQUA_AFFINITY));
            respiration = Math.max(respiration, FrozenToolSet.getEnchantLevel(stack, Enchantments.RESPIRATION));
            if (slot == EquipmentSlot.FEET) {
                // 灵魂疾行只对靴子生效（Soprano CalculationContext.soulSpeedLevel）
                soulSpeed = FrozenToolSet.getEnchantLevel(stack, Enchantments.SOUL_SPEED);
            }
        }

        double health = 20.0D;
        try {
            double value = player.getHealth() + player.getAbsorptionAmount();
            if (Double.isFinite(value) && value >= 0.0D) {
                health = value;
            }
        } catch (RuntimeException ignored) {
        }

        boolean onGround = player.isOnGround();
        boolean eyeUnderwater = player.isSubmergedInWater();
        double blockBreakSpeed = 1.0D;
        double submergedMiningSpeed = 0.2D;
        try {
            double value = player.getAttributeValue(EntityAttributes.PLAYER_BLOCK_BREAK_SPEED);
            if (Double.isFinite(value) && value >= 0.0D) {
                blockBreakSpeed = value;
            }
        } catch (RuntimeException ignored) {
        }
        try {
            double value = player.getAttributeValue(EntityAttributes.PLAYER_SUBMERGED_MINING_SPEED);
            if (Double.isFinite(value) && value >= 0.0D) {
                submergedMiningSpeed = value;
            }
        } catch (RuntimeException ignored) {
        }
        if (aquaAffinity > 0) {
            // Aqua Affinity 在原版会通过 submerged_mining_speed 属性把水下速度恢复为 1；
            // 若环境/属性同步未体现，附魔等级兜底为 1.0。
            submergedMiningSpeed = Math.max(submergedMiningSpeed, 1.0D);
        }
        FrozenToolSet toolSet = FrozenToolSet.capture(player, aquaAffinity, onGround, eyeUnderwater,
                blockBreakSpeed, submergedMiningSpeed);
        return new PlayerStateSnapshot(
                foodLevel,
                throwawayCount > 0,
                throwawayCount,
                waterBucketHotbar,
                waterBucketInventory,
                inNether,
                frostWalker,
                aquaAffinity,
                respiration,
                onGround,
                eyeUnderwater,
                blockBreakSpeed,
                submergedMiningSpeed,
                toolSet,
                health,
                soulSpeed);
    }

    /** 疾跑饥饿条件（原版要求饥饿值 &gt; 6）。 */
    public boolean hasSprintHunger() {
        return this.foodLevel > 6;
    }

    /** 状态是否包含任何可放置方块。 */
    public boolean canPlaceSomething() {
        return this.hasThrowaway;
    }
}
