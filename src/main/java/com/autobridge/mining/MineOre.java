package com.autobridge.mining;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;

import java.util.Locale;

/**
 * 区域挖掘可选矿种（独立枚举，UI/配置/过滤共用）。
 *
 * <p>每个矿种包含稳定的配置 id、中文名、图标、方块匹配规则和掉落物匹配规则；
 * 用户在挖矿页可单独选择，也可自由组合多选。主世界矿石按原版方块标签匹配（自动覆盖深板岩变种）。</p>
 */
public enum MineOre {
    COAL("coal", "煤矿", Items.COAL_ORE, Items.COAL),
    IRON("iron", "铁矿", Items.IRON_ORE, Items.RAW_IRON),
    COPPER("copper", "铜矿", Items.COPPER_ORE, Items.RAW_COPPER),
    GOLD("gold", "金矿", Items.GOLD_ORE, Items.RAW_GOLD),
    REDSTONE("redstone", "红石", Items.REDSTONE_ORE, Items.REDSTONE),
    LAPIS("lapis", "青金石", Items.LAPIS_ORE, Items.LAPIS_LAZULI),
    DIAMOND("diamond", "钻石", Items.DIAMOND_ORE, Items.DIAMOND),
    EMERALD("emerald", "绿宝石", Items.EMERALD_ORE, Items.EMERALD),
    QUARTZ("quartz", "下界石英", Items.NETHER_QUARTZ_ORE, Items.QUARTZ),
    NETHER_GOLD("nether_gold", "下界金矿", Items.NETHER_GOLD_ORE, Items.GOLD_NUGGET),
    ANCIENT_DEBRIS("ancient_debris", "远古残骸", Items.ANCIENT_DEBRIS, Items.ANCIENT_DEBRIS);

    private final String id;
    private final String label;
    private final Item icon;
    private final Item drop;

    MineOre(String id, String label, Item icon, Item drop) {
        this.id = id;
        this.label = label;
        this.icon = icon;
        this.drop = drop;
    }

    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    public Item icon() {
        return icon;
    }

    public boolean matches(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        return switch (this) {
            case COAL -> state.isIn(BlockTags.COAL_ORES);
            case IRON -> state.isIn(BlockTags.IRON_ORES);
            case COPPER -> state.isIn(BlockTags.COPPER_ORES);
            case GOLD -> state.isIn(BlockTags.GOLD_ORES);
            case REDSTONE -> state.isIn(BlockTags.REDSTONE_ORES);
            case LAPIS -> state.isIn(BlockTags.LAPIS_ORES);
            case DIAMOND -> state.isIn(BlockTags.DIAMOND_ORES);
            case EMERALD -> state.isIn(BlockTags.EMERALD_ORES);
            case QUARTZ -> state.isOf(Blocks.NETHER_QUARTZ_ORE);
            case NETHER_GOLD -> state.isOf(Blocks.NETHER_GOLD_ORE);
            case ANCIENT_DEBRIS -> state.isOf(Blocks.ANCIENT_DEBRIS);
        };
    }

    public boolean matchesDrop(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return stack.isOf(this.drop) || stack.isOf(this.icon);
    }

    public static MineOre tryParse(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        for (MineOre ore : values()) {
            if (ore.id.equals(normalized)) {
                return ore;
            }
        }
        return null;
    }

    public static String allIdsCsv() {
        StringBuilder sb = new StringBuilder();
        for (MineOre ore : values()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(ore.id);
        }
        return sb.toString();
    }
}
