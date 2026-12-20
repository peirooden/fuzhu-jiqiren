package com.autobridge.supply;

import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Ingredient;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.recipe.RecipeManager;
import net.minecraft.recipe.RecipeType;
import net.minecraft.recipe.ShapedRecipe;
import net.minecraft.recipe.ShapelessRecipe;
import net.minecraft.recipe.CraftingRecipe;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.collection.DefaultedList;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 服务器同步过来的工作台配方索引（客户端 {@link RecipeManager}）。
 *
 * <p>只收录可自动摆放的 {@link ShapedRecipe}/{@link ShapelessRecipe}，按输出物品分组；
 * 同时生成“可从合成表点选”的物品清单（配方输出 ∪ 配方原料，覆盖木板/工作台与原木/圆石等）。</p>
 */
public final class CraftingRecipeIndex {

    public record Cell(int col, int row, Ingredient ingredient) {
    }

    /** 单个可执行的工作台配方：有形状配方保留宽高与 flatten 的原料数组（含空位），无形状按顺序排列。 */
    public static final class CraftableRecipe {
        private final Identifier id;
        private final ItemStack result;
        private final boolean shaped;
        private final int width;
        private final int height;
        private final List<Ingredient> pattern;
        private final List<Ingredient> ingredients;
        private final List<Item> ingredientItems;

        private CraftableRecipe(Identifier id, ItemStack result, boolean shaped, int width, int height,
                                List<Ingredient> pattern, List<Ingredient> ingredients, List<Item> ingredientItems) {
            this.id = id;
            this.result = result.copy();
            this.shaped = shaped;
            this.width = width;
            this.height = height;
            this.pattern = pattern;
            this.ingredients = ingredients;
            this.ingredientItems = ingredientItems;
        }

        public Identifier id() {
            return id;
        }

        public ItemStack result() {
            return result.copy();
        }

        public Item resultItem() {
            return result.getItem();
        }

        public int resultCount() {
            return result.getCount();
        }

        public boolean shaped() {
            return shaped;
        }

        public int width() {
            return width;
        }

        public int height() {
            return height;
        }

        public List<Ingredient> ingredients() {
            return ingredients;
        }

        public List<Item> ingredientItems() {
            return ingredientItems;
        }

        public boolean fitsSmall() {
            if (shaped) {
                return width <= 2 && height <= 2;
            }
            return ingredients.size() <= 4;
        }

        public boolean fitsGrid(int gridSize) {
            if (shaped) {
                return width <= gridSize && height <= gridSize;
            }
            return ingredients.size() <= gridSize * gridSize;
        }

        /** 在指定大小的合成格里需要放的材料及相对位置（行优先）。 */
        public List<Cell> cellsForGrid(int gridSize) {
            List<Cell> cells = new ArrayList<>();
            if (shaped) {
                for (int row = 0; row < height; row++) {
                    for (int col = 0; col < width; col++) {
                        int idx = row * width + col;
                        if (idx < pattern.size() && !pattern.get(idx).isEmpty()) {
                            cells.add(new Cell(col, row, pattern.get(idx)));
                        }
                    }
                }
            } else {
                int idx = 0;
                for (Ingredient ingredient : ingredients) {
                    if (ingredient.isEmpty()) {
                        continue;
                    }
                    cells.add(new Cell(idx % gridSize, idx / gridSize, ingredient));
                    idx++;
                }
            }
            return cells;
        }
    }

    private final List<CraftableRecipe> all;
    private final Map<Item, List<CraftableRecipe>> byOutput;
    private final List<Item> selectableItems;
    private final Map<Ingredient, List<Item>> ingredientItemCache;

    private CraftingRecipeIndex(List<CraftableRecipe> all, Map<Item, List<CraftableRecipe>> byOutput,
                                List<Item> selectableItems, Map<Ingredient, List<Item>> ingredientItemCache) {
        this.all = all;
        this.byOutput = byOutput;
        this.selectableItems = selectableItems;
        this.ingredientItemCache = ingredientItemCache;
    }

    public List<CraftableRecipe> recipesFor(Item item) {
        return byOutput.getOrDefault(item, Collections.emptyList());
    }

    public List<Item> selectableItems() {
        return selectableItems;
    }

    public List<CraftableRecipe> all() {
        return all;
    }

    public List<Item> matchItems(Ingredient ingredient) {
        List<Item> cached = ingredientItemCache.get(ingredient);
        if (cached != null) {
            return cached;
        }
        LinkedHashSet<Item> items = new LinkedHashSet<>();
        if (ingredient != null && !ingredient.isEmpty()) {
            for (ItemStack stack : ingredient.getMatchingStacks()) {
                if (stack != null && !stack.isEmpty()) {
                    items.add(stack.getItem());
                }
            }
        }
        List<Item> list = new ArrayList<>(items);
        ingredientItemCache.put(ingredient, list);
        return list;
    }

    public static CraftingRecipeIndex build(ClientWorld world) {
        List<CraftableRecipe> all = new ArrayList<>();
        Map<Item, List<CraftableRecipe>> byOutput = new LinkedHashMap<>();
        LinkedHashSet<Item> selectable = new LinkedHashSet<>();
        Map<Ingredient, List<Item>> ingredientCache = new LinkedHashMap<>();
        if (world == null) {
            return new CraftingRecipeIndex(all, byOutput, new ArrayList<>(), ingredientCache);
        }
        RecipeManager manager = world.getRecipeManager();
        if (manager == null) {
            return new CraftingRecipeIndex(all, byOutput, new ArrayList<>(), ingredientCache);
        }
        List<RecipeEntry<CraftingRecipe>> entries;
        try {
            entries = manager.listAllOfType(RecipeType.CRAFTING);
        } catch (RuntimeException e) {
            entries = Collections.emptyList();
        }
        for (RecipeEntry<CraftingRecipe> entry : entries) {
            CraftingRecipe recipe = entry.value();
            ItemStack result;
            try {
                result = recipe.getResult(world.getRegistryManager());
            } catch (RuntimeException e) {
                continue;
            }
            if (result == null || result.isEmpty() || result.getItem() == net.minecraft.item.Items.AIR) {
                continue;
            }
            CraftableRecipe craftable = adapt(entry.id(), recipe, result, ingredientCache);
            if (craftable == null) {
                continue;
            }
            all.add(craftable);
            byOutput.computeIfAbsent(craftable.resultItem(), k -> new ArrayList<>()).add(craftable);
            selectable.add(craftable.resultItem());
            selectable.addAll(craftable.ingredientItems());
        }
        for (List<CraftableRecipe> recipes : byOutput.values()) {
            recipes.sort(Comparator
                    .comparingInt((CraftableRecipe r) -> r.shaped() ? 0 : 1)
                    .thenComparingInt(r -> r.ingredients().size())
                    .thenComparingInt(r -> -r.resultCount()));
        }
        List<Item> selectableList = new ArrayList<>();
        for (Item item : selectable) {
            if (item != null && item != net.minecraft.item.Items.AIR) {
                selectableList.add(item);
            }
        }
        selectableList.sort(Comparator.comparing(i -> i.getName().getString().toLowerCase()));
        return new CraftingRecipeIndex(all, byOutput, selectableList, ingredientCache);
    }

    private static CraftableRecipe adapt(Identifier id, CraftingRecipe recipe, ItemStack result,
                                         Map<Ingredient, List<Item>> ingredientCache) {
        List<Ingredient> ingredients = new ArrayList<>();
        LinkedHashSet<Item> ingredientItems = new LinkedHashSet<>();
        try {
            if (recipe instanceof ShapedRecipe shaped) {
                int w = shaped.getWidth();
                int h = shaped.getHeight();
                if (w <= 0 || h <= 0 || w > 3 || h > 3) {
                    return null;
                }
                DefaultedList<Ingredient> raw = shaped.getIngredients();
                if (raw == null || raw.size() < w * h) {
                    return null;
                }
                List<Ingredient> pattern = new ArrayList<>(w * h);
                for (int i = 0; i < w * h; i++) {
                    Ingredient ing = raw.get(i);
                    if (ing == null) {
                        ing = Ingredient.EMPTY;
                    }
                    pattern.add(ing);
                    if (!ing.isEmpty()) {
                        ingredients.add(ing);
                        ingredientItems.addAll(matchItemsForBuild(ing, ingredientCache));
                    }
                }
                if (ingredients.isEmpty()) {
                    return null;
                }
                return new CraftableRecipe(id, result, true, w, h, pattern, ingredients, new ArrayList<>(ingredientItems));
            }
            if (recipe instanceof ShapelessRecipe shapeless) {
                DefaultedList<Ingredient> raw = shapeless.getIngredients();
                if (raw == null) {
                    return null;
                }
                List<Ingredient> list = new ArrayList<>();
                for (Ingredient ing : raw) {
                    if (ing == null || ing.isEmpty()) {
                        continue;
                    }
                    list.add(ing);
                    ingredients.add(ing);
                    ingredientItems.addAll(matchItemsForBuild(ing, ingredientCache));
                }
                if (list.isEmpty() || list.size() > 9) {
                    return null;
                }
                return new CraftableRecipe(id, result, false, list.size(), 1,
                        Collections.emptyList(), list, new ArrayList<>(ingredientItems));
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static List<Item> matchItemsForBuild(Ingredient ingredient, Map<Ingredient, List<Item>> cache) {
        List<Item> cached = cache.get(ingredient);
        if (cached != null) {
            return cached;
        }
        LinkedHashSet<Item> items = new LinkedHashSet<>();
        for (ItemStack stack : ingredient.getMatchingStacks()) {
            if (stack != null && !stack.isEmpty() && stack.getItem() != net.minecraft.item.Items.AIR) {
                items.add(stack.getItem());
            }
        }
        List<Item> list = new ArrayList<>(items);
        cache.put(ingredient, list);
        return list;
    }

    // ---------------------------------------------------------------- cache

    private static ClientWorld cachedWorld;
    private static int cachedRecipeCount = -1;
    private static CraftingRecipeIndex cached;

    public static CraftingRecipeIndex get(ClientWorld world) {
        if (world == null) {
            return build(null);
        }
        int count = -1;
        try {
            RecipeManager manager = world.getRecipeManager();
            if (manager != null) {
                Collection<RecipeEntry<?>> values = manager.values();
                count = values == null ? -1 : values.size();
            }
        } catch (RuntimeException ignored) {
        }
        if (cached != null && cachedWorld == world && cachedRecipeCount == count) {
            return cached;
        }
        CraftingRecipeIndex built = build(world);
        cachedWorld = world;
        cachedRecipeCount = count;
        cached = built;
        return built;
    }

    public static void invalidate() {
        cachedWorld = null;
        cachedRecipeCount = -1;
        cached = null;
    }

    public static Item itemFromId(String raw) {
        if (raw == null) {
            return null;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null || !Registries.ITEM.containsId(id)) {
            return null;
        }
        return Registries.ITEM.get(id);
    }
}
