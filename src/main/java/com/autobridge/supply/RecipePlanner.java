package com.autobridge.supply;

import net.minecraft.item.Item;
import net.minecraft.recipe.Ingredient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯逻辑合成规划器：给定补给清单、玩家背包库存 + 当前箱子库存，算出
 * “从箱子里拿哪些物品”以及“按什么顺序合成几次”。
 *
 * <p>递归展开合成树（如：铁镐 ← 木板 + 木棍 + 铁锭；木板 ← 原木；木棍 ← 木板），
 * 支持任意形状/无形状配方、可选原料（标签匹配）、产量（原木→4 木板）、多目标共享库存。
 * 不访问世界，便于单元测试与复用。</p>
 */
public final class RecipePlanner {

    private static final int MAX_DEPTH = 6;
    private static final int MAX_CRAFT_TIMES = 4096;

    public static final class CraftStep {
        private final CraftingRecipeIndex.CraftableRecipe recipe;
        private final int times;

        public CraftStep(CraftingRecipeIndex.CraftableRecipe recipe, int times) {
            this.recipe = recipe;
            this.times = times;
        }

        public CraftingRecipeIndex.CraftableRecipe recipe() {
            return recipe;
        }

        public int times() {
            return times;
        }
    }

    public static final class Plan {
        private final Map<Item, Integer> chestTake;
        private final List<CraftStep> crafts;
        private final List<Item> unmet;

        private Plan(Map<Item, Integer> chestTake, List<CraftStep> crafts, List<Item> unmet) {
            this.chestTake = chestTake;
            this.crafts = crafts;
            this.unmet = unmet;
        }

        public Map<Item, Integer> chestTake() {
            return chestTake;
        }

        public List<CraftStep> crafts() {
            return crafts;
        }

        public List<Item> unmet() {
            return unmet;
        }

        public boolean isEmpty() {
            return chestTake.isEmpty() && crafts.isEmpty();
        }
    }

    private final CraftingRecipeIndex index;

    public RecipePlanner(CraftingRecipeIndex index) {
        this.index = index;
    }

    private static final class State {
        final Map<Item, Integer> inv = new HashMap<>();
        final Map<Item, Integer> chest = new HashMap<>();
        final Map<Item, Integer> chestTake = new HashMap<>();
        final List<CraftStep> crafts = new ArrayList<>();

        State(Map<Item, Integer> inv, Map<Item, Integer> chest) {
            copyInto(inv, this.inv);
            copyInto(chest, this.chest);
        }

        private State() {
        }

        static State from(State other) {
            State s = new State();
            copyInto(other.inv, s.inv);
            copyInto(other.chest, s.chest);
            copyInto(other.chestTake, s.chestTake);
            s.crafts.addAll(other.crafts);
            return s;
        }

        void adopt(State other) {
            inv.clear();
            inv.putAll(other.inv);
            chest.clear();
            chest.putAll(other.chest);
            chestTake.clear();
            chestTake.putAll(other.chestTake);
            crafts.clear();
            crafts.addAll(other.crafts);
        }

        private static void copyInto(Map<Item, Integer> src, Map<Item, Integer> dst) {
            for (Map.Entry<Item, Integer> e : src.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    dst.put(e.getKey(), e.getValue());
                }
            }
        }
    }

    /**
     * 把“本次要拿 N 个”的补给清单换算成规划器的绝对目标：最终库存至少达到
     * {@code baseline(物品初始数量) + N}，因此背包现有数量不会抵扣本次要拿的数量。
     */
    public static List<SupplyConfig.SupplyItem> additionalTargets(Map<Item, Integer> baseline,
                                                                  List<SupplyConfig.SupplyItem> wishes) {
        List<SupplyConfig.SupplyItem> targets = new ArrayList<>();
        if (wishes == null) {
            return targets;
        }
        for (SupplyConfig.SupplyItem wish : wishes) {
            if (wish == null || wish.item() == null || wish.count() <= 0) {
                continue;
            }
            int base = baseline == null ? 0 : Math.max(0, baseline.getOrDefault(wish.item(), 0));
            targets.add(new SupplyConfig.SupplyItem(wish.item(), base + wish.count()));
        }
        return targets;
    }

    public Plan plan(Map<Item, Integer> playerStock, Map<Item, Integer> chestStock,
                     List<SupplyConfig.SupplyItem> wishes) {
        if (wishes == null || wishes.isEmpty()) {
            return new Plan(Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
        }
        State state = new State(playerStock == null ? Collections.emptyMap() : playerStock,
                chestStock == null ? Collections.emptyMap() : chestStock);
        List<Item> unmet = new ArrayList<>();
        for (SupplyConfig.SupplyItem wish : wishes) {
            if (wish == null || wish.item() == null || wish.count() <= 0) {
                continue;
            }
            boolean ok = ensure(state, wish.item(), wish.count(), 0, Collections.emptySet());
            if (!ok || state.inv.getOrDefault(wish.item(), 0) < wish.count()) {
                unmet.add(wish.item());
            }
        }
        return new Plan(new HashMap<>(state.chestTake), new ArrayList<>(state.crafts), unmet);
    }

    /**
     * 保证模拟库存 inv 中至少有 count 个 item：先从箱子直接补，再递归合成缺额。
     * 直接取箱子的部分在失败时也保留（尽量拿走已有物品）。
     */
    private boolean ensure(State state, Item item, int count, int depth, Set<Item> visiting) {
        if (count <= 0) {
            return true;
        }
        int have = state.inv.getOrDefault(item, 0);
        if (have < count) {
            int chestHave = state.chest.getOrDefault(item, 0);
            int take = Math.min(count - have, chestHave);
            if (take > 0) {
                state.chest.put(item, chestHave - take);
                state.inv.put(item, have + take);
                state.chestTake.merge(item, take, Integer::sum);
            }
        }
        if (state.inv.getOrDefault(item, 0) >= count) {
            return true;
        }
        if (depth >= MAX_DEPTH || visiting.contains(item)) {
            return false;
        }
        List<CraftingRecipeIndex.CraftableRecipe> recipes = index.recipesFor(item);
        if (recipes.isEmpty()) {
            return false;
        }
        Set<Item> nextVisiting = new HashSet<>(visiting);
        nextVisiting.add(item);
        int missing = count - state.inv.getOrDefault(item, 0);
        for (CraftingRecipeIndex.CraftableRecipe recipe : recipes) {
            int out = recipe.resultCount();
            if (out <= 0) {
                continue;
            }
            int times = (missing + out - 1) / out;
            if (times <= 0 || times > MAX_CRAFT_TIMES) {
                continue;
            }
            State trial = State.from(state);
            boolean ok = true;
            for (Ingredient ingredient : recipe.ingredients()) {
                if (ingredient == null || ingredient.isEmpty()) {
                    continue;
                }
                List<Item> choices = new ArrayList<>(index.matchItems(ingredient));
                if (choices.isEmpty()) {
                    ok = false;
                    break;
                }
                final State sortBase = trial;
                choices.sort((a, b) -> Integer.compare(available(sortBase, b), available(sortBase, a)));
                State applied = null;
                for (Item choice : choices) {
                    State attempt = State.from(trial);
                    if (!ensure(attempt, choice, times, depth + 1, nextVisiting)) {
                        continue;
                    }
                    int got = attempt.inv.getOrDefault(choice, 0);
                    if (got < times) {
                        continue;
                    }
                    if (got == times) {
                        attempt.inv.remove(choice);
                    } else {
                        attempt.inv.put(choice, got - times);
                    }
                    applied = attempt;
                    break;
                }
                if (applied == null) {
                    ok = false;
                    break;
                }
                trial = applied;
            }
            if (!ok) {
                continue;
            }
            trial.inv.merge(item, times * out, Integer::sum);
            trial.crafts.add(new CraftStep(recipe, times));
            if (trial.inv.getOrDefault(item, 0) >= count) {
                state.adopt(trial);
                return true;
            }
        }
        return false;
    }

    private static int available(State state, Item item) {
        return state.inv.getOrDefault(item, 0) + state.chest.getOrDefault(item, 0);
    }

    // ---------------------------------------------------------------- simulation helpers

    /** 玩家背包 + 箱子可提供数量的快速合计（用于 UI/状态文案）。 */
    public static Map<Item, Integer> mergeStock(Map<Item, Integer> a, Map<Item, Integer> b) {
        Map<Item, Integer> merged = new HashMap<>();
        if (a != null) {
            for (Map.Entry<Item, Integer> e : a.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    merged.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        if (b != null) {
            for (Map.Entry<Item, Integer> e : b.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    merged.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        return merged;
    }
}
