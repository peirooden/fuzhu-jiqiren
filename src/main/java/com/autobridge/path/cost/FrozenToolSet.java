package com.autobridge.path.cost;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.entry.RegistryEntry;

/**
 * 冻结的“工具集”快照（参考 Baritone {@code utils.ToolSet}）：在主线程捕获快捷栏 0..8 格物品的副本与
 * 附魔/药水效果倍率，之后可在任意线程只读地估算“用最佳工具挖某方块每 tick 的破坏进度”。
 *
 * <p>与原版 {@code PlayerEntity.getBlockBreakingSpeed} 的对应关系：
 * <ol>
 *   <li>取最佳槽位的 {@link ItemStack#getMiningSpeedMultiplier(BlockState)}；</li>
 *   <li>基础速度 &gt; 1 时加上效率附魔加成 {@code level² + 1}（与原版一致）；</li>
 *   <li>乘以急迫/挖掘疲劳药水倍率；</li>
 *   <li>除以方块硬度，再除以 30（能正确掉落）或 100（需要工具但当前工具不对）；</li>
 *   <li>水下且无水下速掘（Aqua Affinity）时再除以 5。</li>
 * </ol>
 *
 * <p>本类不持有 {@link ClientPlayerEntity} 或任何世界引用；所有物品栈都是捕获时的 {@code copy()}。
 * 未捕获药水效果（默认倍率 1.0）或玩家为 {@code null} 时退化为“空手”估算。
 */
public final class FrozenToolSet {

    /** 与 {@code PathBlockRules} 的挖掘上限保持一致，避免黑曜石等给出天文数字。 */
    public static final double MAX_BREAK_TICKS = 2000.0D;

    private static final FrozenToolSet EMPTY = new FrozenToolSet(new Entry[9], 1.0D,
            true, false, 1.0D, 0.2D);

    /** 每个快捷栏槽位的冻结条目（空槽为 {@code null}）。 */
    private final Entry[] entries;

    /** 潮涌能量/急迫（取最大等级）与挖掘疲劳合并后的状态效果倍率（>= 0）。 */
    private final double digSpeedMultiplier;

    /** 捕获时是否接触地面（原版 !onGround 时挖掘速度再除以 5）。 */
    private final boolean onGround;

    /** 捕获时玩家眼睛是否浸入水中（原版只按眼睛位置判定水下减速）。 */
    private final boolean eyeUnderwater;

    /** 捕获时 block_break_speed 属性值（默认 1.0）。 */
    private final double blockBreakSpeed;

    /** 捕获时 submerged_mining_speed 属性值（默认 0.2；Aqua Affinity 时为 1.0）。 */
    private final double submergedMiningSpeed;

    private FrozenToolSet(Entry[] entries, double digSpeedMultiplier,
                          boolean onGround, boolean eyeUnderwater,
                          double blockBreakSpeed, double submergedMiningSpeed) {
        this.entries = entries;
        this.digSpeedMultiplier = Double.isFinite(digSpeedMultiplier) && digSpeedMultiplier >= 0.0D
                ? digSpeedMultiplier : 1.0D;
        this.onGround = onGround;
        this.eyeUnderwater = eyeUnderwater;
        this.blockBreakSpeed = Double.isFinite(blockBreakSpeed) && blockBreakSpeed >= 0.0D
                ? blockBreakSpeed : 1.0D;
        this.submergedMiningSpeed = Double.isFinite(submergedMiningSpeed) && submergedMiningSpeed >= 0.0D
                ? submergedMiningSpeed : 0.2D;
    }

    /** 空工具集（等同于空手）。 */
    public static FrozenToolSet empty() {
        return EMPTY;
    }

    /**
     * 在主线程捕获玩家快捷栏与药水效果（不保留玩家引用）。
     */
    public static FrozenToolSet capture(ClientPlayerEntity player) {
        if (player == null) {
            return EMPTY;
        }
        int aquaAffinity = 0;
        EquipmentSlot[] armorSlots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (EquipmentSlot slot : armorSlots) {
            ItemStack stack = player.getEquippedStack(slot);
            aquaAffinity = Math.max(aquaAffinity, getEnchantLevel(stack, Enchantments.AQUA_AFFINITY));
        }
        double blockBreakSpeed = 1.0D;
        double submergedMiningSpeed = 0.2D;
        try {
            double value = player.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.PLAYER_BLOCK_BREAK_SPEED);
            if (Double.isFinite(value) && value >= 0.0D) {
                blockBreakSpeed = value;
            }
        } catch (RuntimeException ignored) {
        }
        try {
            double value = player.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.PLAYER_SUBMERGED_MINING_SPEED);
            if (Double.isFinite(value) && value >= 0.0D) {
                submergedMiningSpeed = value;
            }
        } catch (RuntimeException ignored) {
        }
        if (aquaAffinity > 0) {
            submergedMiningSpeed = Math.max(submergedMiningSpeed, 1.0D);
        }
        return capture(player, aquaAffinity, player.isOnGround(), player.isSubmergedInWater(),
                blockBreakSpeed, submergedMiningSpeed);
    }

    /**
     * 完整捕获：工具栏、状态效果倍率以及玩家环境（是否落地/眼睛是否泡水/属性）一并冻结。
     */
    public static FrozenToolSet capture(ClientPlayerEntity player, int aquaAffinityLevel,
                                        boolean onGround, boolean eyeUnderwater,
                                        double blockBreakSpeed, double submergedMiningSpeed) {
        if (player == null) {
            return EMPTY;
        }
        double effectiveSubmerged = Double.isFinite(submergedMiningSpeed) && submergedMiningSpeed >= 0.0D
                ? submergedMiningSpeed : 0.2D;
        if (aquaAffinityLevel > 0) {
            effectiveSubmerged = Math.max(effectiveSubmerged, 1.0D);
        }
        Entry[] entries = new Entry[9];
        PlayerInventory inv = player.getInventory();
        int hotbarSize = Math.min(9, inv.main.size());
        for (int i = 0; i < hotbarSize; i++) {
            ItemStack stack = inv.main.get(i);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            ItemStack copy = stack.copy();
            entries[i] = new Entry(copy,
                    getEnchantLevel(copy, Enchantments.EFFICIENCY),
                    getEnchantLevel(copy, Enchantments.SILK_TOUCH) > 0);
        }
        return new FrozenToolSet(entries, potionMultiplier(player), onGround, eyeUnderwater,
                blockBreakSpeed, effectiveSubmerged);
    }

    /**
     * 离线/单测工厂：直接由一组物品栈（会被 {@code copy()}，最多 9 个）与药水倍率构造。
     *
     * @param hotbarStacks     快捷栏 0..8 的物品（可为 {@code null} 元素或空栈）
     * @param digSpeedMultiplier 急迫/挖掘疲劳倍率（{@code <= 0} 或非有限值按 1.0 处理）
     */
    public static FrozenToolSet ofStacks(List<ItemStack> hotbarStacks, double digSpeedMultiplier) {
        Entry[] entries = new Entry[9];
        if (hotbarStacks != null) {
            int n = Math.min(9, hotbarStacks.size());
            for (int i = 0; i < n; i++) {
                ItemStack stack = hotbarStacks.get(i);
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                ItemStack copy = stack.copy();
                entries[i] = new Entry(copy,
                        getEnchantLevel(copy, Enchantments.EFFICIENCY),
                        getEnchantLevel(copy, Enchantments.SILK_TOUCH) > 0);
            }
        }
        return new FrozenToolSet(entries, digSpeedMultiplier, true, false, 1.0D, 0.2D);
    }

    /** 捕获时的急迫/挖掘疲劳倍率。 */
    public double digSpeedMultiplier() {
        return this.digSpeedMultiplier;
    }

    /** 该槽位是否有可用的冻结物品。 */
    public boolean hasItem(int slot) {
        return slot >= 0 && slot < this.entries.length && this.entries[slot] != null;
    }

    /**
     * 最佳槽位索引（0..8）：按对该方块的破坏进度选最大者；空手更好时返回 {@code -1}。
     */
    public int getBestSlot(BlockState state) {
        if (state == null) {
            return -1;
        }
        double hardness = hardnessOf(state);
        if (hardness <= 0.0D) {
            return -1; // 硬度 0（瞬间破坏）或 < 0（不可破坏）：工具不再重要
        }
        double best = bareHandDelta(state, hardness, false, 1.0D, true, 1.0D);
        int bestSlot = -1;
        for (int i = 0; i < this.entries.length; i++) {
            Entry entry = this.entries[i];
            if (entry == null) {
                continue;
            }
            double delta = this.entryDelta(entry, state, hardness, false, 1.0D, true, 1.0D);
            if (delta > best + 1.0E-12D) {
                best = delta;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    /**
     * 最佳工具对该方块每 tick 的破坏进度（原版 {@code calcBlockBreakingDelta} 的 delta，越大越快）。
     * 使用捕获时冻结的状态效果、眼睛是否泡水、是否落地与属性值；
     * 不可破坏（硬度 &lt; 0）返回 {@code -1}；硬度为 0 返回 {@link Double#POSITIVE_INFINITY}。
     */
    public double getBestDelta(BlockState state) {
        return computeBestDelta(state, this.eyeUnderwater, this.submergedMiningSpeed,
                this.onGround, this.blockBreakSpeed);
    }

    /**
     * 兼容旧接口：显式指定是否水下及是否有水下速掘（其余环境取捕获值）。
     * 原版公式：眼睛在水下且无 Aqua Affinity 时乘 submerged_mining_speed（默认 0.2）。
     */
    public double getBestDelta(BlockState state, boolean underwater, boolean hasAquaAffinity) {
        double submerged = underwater ? (hasAquaAffinity ? 1.0D : 0.2D) : 1.0D;
        return computeBestDelta(state, underwater, submerged, this.onGround, this.blockBreakSpeed);
    }

    private double computeBestDelta(BlockState state, boolean underwater, double submergedSpeed,
                                    boolean onGround, double blockBreakSpeed) {
        if (state == null) {
            return -1.0D;
        }
        double hardness = hardnessOf(state);
        if (hardness < 0.0D) {
            return -1.0D;
        }
        if (hardness == 0.0D) {
            return Double.POSITIVE_INFINITY;
        }
        double best = bareHandDelta(state, hardness, underwater, submergedSpeed, onGround, blockBreakSpeed);
        for (Entry entry : this.entries) {
            if (entry == null) {
                continue;
            }
            double delta = this.entryDelta(entry, state, hardness,
                    underwater, submergedSpeed, onGround, blockBreakSpeed);
            if (delta > best) {
                best = delta;
            }
        }
        return best;
    }

    /**
     * 挖掉该方块需要的 tick 数（{@code ceil(1 / delta)}，上限 {@value #MAX_BREAK_TICKS}）；
     * 默认使用捕获时冻结的完整玩家状态；不可破坏返回 {@code -1}，硬度 0 或瞬间破坏返回 {@code 1}。
     */
    public double miningTicks(BlockState state) {
        return miningTicksFromDelta(getBestDelta(state));
    }

    /**
     * 兼容旧接口：显式指定水下/水下速掘覆盖，其余环境（落地、属性、状态效果）取捕获值。
     */
    public double miningTicks(BlockState state, boolean underwater, boolean hasAquaAffinity) {
        return miningTicksFromDelta(getBestDelta(state, underwater, hasAquaAffinity));
    }

    private static double miningTicksFromDelta(double delta) {
        if (delta < 0.0D) {
            return -1.0D;
        }
        if (!Double.isFinite(delta)) {
            return 1.0D; // 硬度 0：瞬间破坏
        }
        if (delta <= 0.0D) {
            return -1.0D;
        }
        double ticks = Math.ceil(1.0D / delta);
        if (!Double.isFinite(ticks)) {
            return -1.0D;
        }
        return Math.min(ticks, MAX_BREAK_TICKS);
    }

    /** 按原版 {@code PlayerEntity.getBlockBreakingSpeed} 顺序应用环境倍率（效率已在调用前处理）。 */
    private double applyEnvironment(double speed, boolean underwater, double submergedSpeed,
                                    boolean onGround, double blockBreakSpeed) {
        speed *= this.digSpeedMultiplier; // 急迫/潮涌能量 -> 挖掘疲劳
        speed *= blockBreakSpeed;         // player.block_break_speed
        if (underwater) {
            speed *= submergedSpeed;      // player.submerged_mining_speed（Aqua Affinity 已反映为 1）
        }
        if (!onGround) {
            speed /= 5.0D;                // 原版 !onGround：/= 5.0F
        }
        return speed;
    }

    private double bareHandDelta(BlockState state, double hardness,
                                 boolean underwater, double submergedSpeed,
                                 boolean onGround, double blockBreakSpeed) {
        double speed = applyEnvironment(1.0D, underwater, submergedSpeed, onGround, blockBreakSpeed);
        boolean harvest = !state.isToolRequired();
        return speed / hardness / (harvest ? 30.0D : 100.0D);
    }

    private double entryDelta(Entry entry, BlockState state, double hardness,
                              boolean underwater, double submergedSpeed,
                              boolean onGround, double blockBreakSpeed) {
        double speed = entry.stack.getMiningSpeedMultiplier(state);
        if (!Double.isFinite(speed)) {
            return 0.0D;
        }
        if (speed > 1.0D && entry.efficiencyLevel > 0) {
            speed += (double) entry.efficiencyLevel * (double) entry.efficiencyLevel + 1.0D;
        }
        speed = applyEnvironment(speed, underwater, submergedSpeed, onGround, blockBreakSpeed);
        boolean harvest = !state.isToolRequired() || entry.stack.isSuitableFor(state);
        return speed / hardness / (harvest ? 30.0D : 100.0D);
    }

    /**
     * 读取物品栈上某个附魔的等级（没有时为 0）。不依赖注册表查找，直接遍历物品栈的附魔组件。
     */
    public static int getEnchantLevel(ItemStack stack, RegistryKey<Enchantment> key) {
        if (stack == null || stack.isEmpty() || key == null) {
            return 0;
        }
        ItemEnchantmentsComponent enchantments = stack.getEnchantments();
        if (enchantments == null || enchantments.isEmpty()) {
            return 0;
        }
        int best = 0;
        for (RegistryEntry<Enchantment> entry : enchantments.getEnchantments()) {
            if (entry.matchesKey(key)) {
                int level = enchantments.getLevel(entry);
                if (level > best) {
                    best = level;
                }
            }
        }
        return best;
    }

    /** 方块硬度；调用 {null, null} 可能对少数依赖位置的自定义方块抛异常，此时按不可破坏（-1）处理。 */
    public static double hardnessOf(BlockState state) {
        if (state == null) {
            return -1.0D;
        }
        try {
            float hardness = state.getHardness(null, null);
            return hardness;
        } catch (RuntimeException e) {
            return -1.0D;
        }
    }

    private static double potionMultiplier(ClientPlayerEntity player) {
        if (player == null) {
            return 1.0D;
        }
        double multiplier = 1.0D;
        int hasteAmplifier = -1;
        if (player.hasStatusEffect(StatusEffects.HASTE)) {
            hasteAmplifier = Math.max(hasteAmplifier,
                    player.getStatusEffect(StatusEffects.HASTE).getAmplifier());
        }
        if (player.hasStatusEffect(StatusEffects.CONDUIT_POWER)) {
            hasteAmplifier = Math.max(hasteAmplifier,
                    player.getStatusEffect(StatusEffects.CONDUIT_POWER).getAmplifier());
        }
        if (hasteAmplifier >= 0) {
            // 原版 StatusEffectUtil.hasHaste/getHasteAmplifier：急迫与潮涌能量取最大等级
            multiplier *= 1.0D + (hasteAmplifier + 1) * 0.2D;
        }
        StatusEffectInstance fatigue = player.hasStatusEffect(StatusEffects.MINING_FATIGUE)
                ? player.getStatusEffect(StatusEffects.MINING_FATIGUE) : null;
        if (fatigue != null) {
            // 与 1.21.1 PlayerEntity.getBlockBreakingSpeed 的 tableswitch 一致
            multiplier *= switch (fatigue.getAmplifier()) {
                case 0 -> 0.3D;
                case 1 -> 0.09D;
                case 2 -> 0.0027D;
                default -> 8.1E-4D;
            };
        }
        return multiplier;
    }

    @Override
    public String toString() {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < this.entries.length; i++) {
            Entry entry = this.entries[i];
            if (entry != null) {
                parts.add(i + ":" + entry.stack.getItem() + (entry.efficiencyLevel > 0
                        ? " eff" + entry.efficiencyLevel : "") + (entry.silkTouch ? " silk" : ""));
            }
        }
        return "FrozenToolSet{slots=" + parts
                + ", digSpeedMultiplier=" + this.digSpeedMultiplier
                + ", onGround=" + this.onGround
                + ", eyeUnderwater=" + this.eyeUnderwater
                + ", blockBreakSpeed=" + this.blockBreakSpeed
                + ", submergedMiningSpeed=" + this.submergedMiningSpeed + "}";
    }

    private static final class Entry {
        final ItemStack stack;
        final int efficiencyLevel;
        final boolean silkTouch;

        Entry(ItemStack stack, int efficiencyLevel, boolean silkTouch) {
            this.stack = stack;
            this.efficiencyLevel = Math.max(0, efficiencyLevel);
            this.silkTouch = silkTouch;
        }
    }
}
