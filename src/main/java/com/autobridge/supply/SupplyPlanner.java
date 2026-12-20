package com.autobridge.supply;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 自动补给页使用的库存聚合与启动前规划预览（基于已标记箱子缓存 + 当前背包 + 合成表）。 */
public final class SupplyPlanner {

    public record ChestStock(int configIndex, SupplyConfig.SupplyChest chest, Map<Item, Integer> counts) {
    }

    public record SourceLine(String chestLabel, int count) {
    }

    public record CraftLine(Item item, int totalOutput, int times) {
    }

    public record Preview(Map<Item, Integer> take,
                          Map<Item, List<SourceLine>> takeByChest,
                          List<CraftLine> crafts,
                          List<Item> unmet,
                          boolean needsBigGrid) {

        public boolean isEmpty() {
            return this.take.isEmpty() && this.crafts.isEmpty() && this.unmet.isEmpty();
        }
    }

    private SupplyPlanner() {
    }

    public static Map<Item, Integer> playerCounts(ClientPlayerEntity player) {
        Map<Item, Integer> counts = new LinkedHashMap<>();
        if (player == null) {
            return counts;
        }
        for (ItemStack stack : player.getInventory().main) {
            if (!stack.isEmpty()) {
                counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        for (ItemStack stack : player.getInventory().offHand) {
            if (!stack.isEmpty()) {
                counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    /** 指定维度的已标记补给箱缓存库存（未缓存的箱子不参与预览，其他维度不参与）。 */
    public static List<ChestStock> cachedChestStocks(String dimension) {
        List<ChestStock> out = new ArrayList<>();
        for (int i = 0; i < SupplyConfig.CHESTS.size(); i++) {
            SupplyConfig.SupplyChest chest = SupplyConfig.CHESTS.get(i);
            if (dimension != null && !chest.dimension().equals(dimension)) {
                continue;
            }
            SupplyChestCache.CachedInventory inv = SupplyChestCache.get(chest.dimension(), chest.pos());
            if (inv == null) {
                continue;
            }
            Map<Item, Integer> counts = new LinkedHashMap<>();
            for (ItemStack stack : inv.stacks()) {
                if (!stack.isEmpty()) {
                    counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
                }
            }
            out.add(new ChestStock(i, chest, counts));
        }
        return out;
    }

    /** 兼容调用：不按维度过滤。 */
    public static List<ChestStock> cachedChestStocks() {
        return cachedChestStocks(null);
    }

    public static Map<Item, Integer> aggregate(List<ChestStock> stocks) {
        Map<Item, Integer> out = new LinkedHashMap<>();
        if (stocks == null) {
            return out;
        }
        for (ChestStock stock : stocks) {
            for (Map.Entry<Item, Integer> entry : stock.counts().entrySet()) {
                if (entry.getKey() != null && entry.getValue() > 0) {
                    out.merge(entry.getKey(), entry.getValue(), Integer::sum);
                }
            }
        }
        return out;
    }

    public static Map<Item, List<SourceLine>> sources(List<ChestStock> stocks) {
        Map<Item, List<SourceLine>> out = new LinkedHashMap<>();
        if (stocks == null) {
            return out;
        }
        for (ChestStock stock : stocks) {
            String label = stock.chest().displayName(stock.configIndex());
            for (Map.Entry<Item, Integer> entry : stock.counts().entrySet()) {
                if (entry.getKey() != null && entry.getValue() > 0) {
                    out.computeIfAbsent(entry.getKey(), k -> new ArrayList<>())
                            .add(new SourceLine(label, entry.getValue()));
                }
            }
        }
        return out;
    }

    public static Preview plan(ClientPlayerEntity player, CraftingRecipeIndex index,
                               List<SupplyConfig.SupplyItem> wishes, List<ChestStock> stocks) {
        Map<Item, Integer> playerStock = playerCounts(player);
        Map<Item, Integer> aggregate = aggregate(stocks);
        List<SupplyConfig.SupplyItem> targets = RecipePlanner.additionalTargets(playerStock, wishes);
        RecipePlanner planner = new RecipePlanner(index);
        RecipePlanner.Plan plan = planner.plan(playerStock, aggregate, targets);
        List<ChestStock> ordered = new ArrayList<>(stocks == null ? List.of() : stocks);
        if (player != null) {
            ordered.sort(Comparator.comparingDouble(s -> s.chest().pos().getSquaredDistance(player.getBlockPos())));
        }
        Map<Item, Integer> take = new LinkedHashMap<>(plan.chestTake());
        Map<Item, List<SourceLine>> takeByChest = new LinkedHashMap<>();
        for (Map.Entry<Item, Integer> entry : take.entrySet()) {
            int remaining = entry.getValue();
            List<SourceLine> lines = new ArrayList<>();
            for (ChestStock stock : ordered) {
                if (remaining <= 0) {
                    break;
                }
                int available = stock.counts().getOrDefault(entry.getKey(), 0);
                int allocated = Math.min(remaining, available);
                if (allocated > 0) {
                    lines.add(new SourceLine(
                            stock.chest().displayName(stock.configIndex()), allocated));
                    remaining -= allocated;
                }
            }
            takeByChest.put(entry.getKey(), lines);
        }
        List<CraftLine> crafts = new ArrayList<>();
        boolean needsBigGrid = false;
        for (RecipePlanner.CraftStep step : plan.crafts()) {
            if (step == null || step.recipe() == null || step.times() <= 0) {
                continue;
            }
            if (!step.recipe().fitsSmall()) {
                needsBigGrid = true;
            }
            crafts.add(new CraftLine(step.recipe().resultItem(),
                    step.recipe().resultCount() * step.times(), step.times()));
        }
        return new Preview(take, takeByChest, crafts, new ArrayList<>(plan.unmet()), needsBigGrid);
    }

    /** 仅用已缓存库存（+合成表）最多能凑出多少个该物品。 */
    public static int craftableAmount(Item item, CraftingRecipeIndex index, Map<Item, Integer> stock) {
        if (item == null || index == null || stock == null || stock.isEmpty()
                || index.recipesFor(item).isEmpty()) {
            return 0;
        }
        RecipePlanner planner = new RecipePlanner(index);
        int lo = 0;
        int hi = SupplyConfig.MAX_COUNT;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            RecipePlanner.Plan plan = planner.plan(Collections.emptyMap(), stock,
                    List.of(new SupplyConfig.SupplyItem(item, mid)));
            if (plan.unmet().isEmpty()) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /** 选品/编辑数量上限：缓存总量与可合成量取较大值；两者都为 0 时按合成表物品允许到 9999。 */
    public static int quantityCap(Item item, CraftingRecipeIndex index, Map<Item, Integer> stock, int current) {
        int cached = stock == null || item == null ? 0 : Math.max(0, stock.getOrDefault(item, 0));
        int craftable = craftableAmount(item, index, stock);
        int cap = cached <= 0 && craftable <= 0
                ? SupplyConfig.MAX_COUNT
                : Math.max(cached, craftable);
        cap = Math.max(1, Math.min(SupplyConfig.MAX_COUNT, cap));
        return Math.max(cap, Math.max(0, current));
    }
}
