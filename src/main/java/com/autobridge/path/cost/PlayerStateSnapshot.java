package com.autobridge.path.cost;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.world.World;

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
 *   <li>{@code frostWalkerLevel}/{@code aquaAffinityLevel}/{@code respirationLevel}：装备附魔等级；</li>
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
        FrozenToolSet toolSet) {

    /** 空手/无物品的默认状态（用于 {@code player == null} 或离线测试）。 */
    public static PlayerStateSnapshot empty() {
        return new PlayerStateSnapshot(20, false, 0, false, false, false, 0, 0, 0, FrozenToolSet.empty());
    }

    /**
     * 在主线程捕获玩家状态（不保留玩家/世界引用）。
     */
    public static PlayerStateSnapshot capture(ClientWorld world, ClientPlayerEntity player) {
        if (player == null) {
            return empty();
        }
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
            if (stack.getItem() instanceof BlockItem) {
                throwawayCount += Math.max(1, stack.getCount());
            }
            if (stack.isOf(Items.WATER_BUCKET)) {
                waterBucketHotbar = true;
            }
        }
        ItemStack offhand = player.getOffHandStack();
        if (offhand != null && !offhand.isEmpty()) {
            if (offhand.getItem() instanceof BlockItem) {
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
        EquipmentSlot[] armorSlots = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};
        for (EquipmentSlot slot : armorSlots) {
            ItemStack stack = player.getEquippedStack(slot);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            frostWalker = Math.max(frostWalker, FrozenToolSet.getEnchantLevel(stack, Enchantments.FROST_WALKER));
            aquaAffinity = Math.max(aquaAffinity, FrozenToolSet.getEnchantLevel(stack, Enchantments.AQUA_AFFINITY));
            respiration = Math.max(respiration, FrozenToolSet.getEnchantLevel(stack, Enchantments.RESPIRATION));
        }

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
                FrozenToolSet.capture(player));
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
