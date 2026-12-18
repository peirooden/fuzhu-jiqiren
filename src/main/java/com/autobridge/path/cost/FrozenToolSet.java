package com.autobridge.path.cost;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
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

    private static final FrozenToolSet EMPTY = new FrozenToolSet(new Entry[9], 1.0D);

    /** 每个快捷栏槽位的冻结条目（空槽为 {@code null}）。 */
    private final Entry[] entries;

    /** 急迫/挖掘疲劳合并后的药水倍率（>= 0）。 */
    private final double digSpeedMultiplier;

    private FrozenToolSet(Entry[] entries, double digSpeedMultiplier) {
        this.entries = entries;
        this.digSpeedMultiplier = Double.isFinite(digSpeedMultiplier) && digSpeedMultiplier > 0.0D
                ? digSpeedMultiplier : 1.0D;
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
        return new FrozenToolSet(entries, potionMultiplier(player));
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
        return new FrozenToolSet(entries, digSpeedMultiplier);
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
        double best = bareHandDelta(state, hardness);
        int bestSlot = -1;
        for (int i = 0; i < this.entries.length; i++) {
            Entry entry = this.entries[i];
            if (entry == null) {
                continue;
            }
            double delta = this.entryDelta(entry, state, hardness);
            if (delta > best + 1.0E-12D) {
                best = delta;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    /**
     * 最佳工具对该方块每 tick 的破坏进度（原版 {@code calcBlockBreakingDelta} 的 delta，越大越快）。
     * 不可破坏（硬度 &lt; 0）返回 {@code -1}；硬度为 0 返回 {@link Double#POSITIVE_INFINITY}。
     */
    public double getBestDelta(BlockState state) {
        return getBestDelta(state, false, true);
    }

    /**
     * 同上，但可指定是否处于水下以及是否有水下速掘（Aqua Affinity）。
     * 原版在水下且无该附魔时速度除以 5。
     */
    public double getBestDelta(BlockState state, boolean underwater, boolean hasAquaAffinity) {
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
        double best = bareHandDelta(state, hardness);
        for (Entry entry : this.entries) {
            if (entry == null) {
                continue;
            }
            double delta = this.entryDelta(entry, state, hardness);
            if (delta > best) {
                best = delta;
            }
        }
        if (underwater && !hasAquaAffinity) {
            best /= 5.0D;
        }
        return best;
    }

    /**
     * 挖掉该方块需要的 tick 数（{@code ceil(1 / delta)}，上限 {@value #MAX_BREAK_TICKS}）；
     * 不可破坏返回 {@code -1}，硬度 0 或瞬间破坏返回 {@code 1}。
     */
    public double miningTicks(BlockState state) {
        return miningTicks(state, false, true);
    }

    /**
     * 同上；{@code underwater && !hasAquaAffinity} 时按原版增加 5 倍耗时。
     */
    public double miningTicks(BlockState state, boolean underwater, boolean hasAquaAffinity) {
        double delta = getBestDelta(state, underwater, hasAquaAffinity);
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

    private double bareHandDelta(BlockState state, double hardness) {
        double speed = 1.0D * this.digSpeedMultiplier;
        boolean harvest = !state.isToolRequired();
        return speed / hardness / (harvest ? 30.0D : 100.0D);
    }

    private double entryDelta(Entry entry, BlockState state, double hardness) {
        double speed = entry.stack.getMiningSpeedMultiplier(state);
        if (!Double.isFinite(speed)) {
            return 0.0D;
        }
        if (speed > 1.0D && entry.efficiencyLevel > 0) {
            speed += (double) entry.efficiencyLevel * (double) entry.efficiencyLevel + 1.0D;
        }
        speed *= this.digSpeedMultiplier;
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
        double multiplier = 1.0D;
        StatusEffectInstance haste = player.hasStatusEffect(StatusEffects.HASTE)
                ? player.getStatusEffect(StatusEffects.HASTE) : null;
        if (haste != null) {
            multiplier *= 1.0D + (haste.getAmplifier() + 1) * 0.2D;
        }
        StatusEffectInstance fatigue = player.hasStatusEffect(StatusEffects.MINING_FATIGUE)
                ? player.getStatusEffect(StatusEffects.MINING_FATIGUE) : null;
        if (fatigue != null) {
            switch (fatigue.getAmplifier()) {
                case 0 -> multiplier *= 0.3D;
                case 1 -> multiplier *= 0.09D;
                case 2 -> multiplier *= 0.0027D;
                default -> multiplier *= 0.00081D;
            }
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
        return "FrozenToolSet{slots=" + parts + ", digSpeedMultiplier=" + this.digSpeedMultiplier + "}";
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
