package com.autobridge.supply;

import com.autobridge.core.WorldScope;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 已标记补给箱的库存缓存（config/autobridge_supply_cache.properties）。
 *
 * <p>每次玩家或自动补给打开一个已标记的箱子时，读取容器槽位并更新对应条目的缓存；
 * 容器界面打开期间也会持续同步（自动补给取物后缓存会反映剩余数量）。地图右键预览与
 * 补给页面可以直接读取缓存，无需再次打开箱子。</p>
 */
public final class SupplyChestCache {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Supply");
    private static final String WORLD_DIR_NAME = "autobridge_supply";
    private static final String WORLD_CACHE_FILE = "cache.properties";

    private static final String KEY_PREFIX = "chest.";
    private static final int SAVE_INTERVAL_TICKS = 40;

    public static final class CachedInventory {
        private final int size;
        private final List<ItemStack> stacks;
        private final long updatedAt;

        private CachedInventory(int size, List<ItemStack> stacks, long updatedAt) {
            this.size = size;
            this.stacks = stacks;
            this.updatedAt = updatedAt;
        }

        public int size() {
            return this.size;
        }

        public ItemStack stack(int slot) {
            if (slot < 0 || slot >= this.stacks.size()) {
                return ItemStack.EMPTY;
            }
            return this.stacks.get(slot);
        }

        public List<ItemStack> stacks() {
            return this.stacks;
        }

        public long updatedAt() {
            return this.updatedAt;
        }

        public boolean hasAnyItem() {
            for (ItemStack stack : this.stacks) {
                if (!stack.isEmpty()) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Map<String, CachedInventory> CACHE = new LinkedHashMap<>();

    private static boolean loaded;
    private static boolean dirty;
    private static String activeWorldKey = "";

    private static String lastInteractDimension;
    private static BlockPos lastInteractPos;

    private static Screen trackedScreen;
    private static List<SupplyConfig.SupplyChest> trackedChests = List.of();
    private static String trackedDimension;
    private static int ticksSinceSave;

    private SupplyChestCache() {
    }

    private static Path worldCachePath() {
        return WorldScope.resolveWorldFile(
                FabricLoader.getInstance().getConfigDir().resolve(WORLD_DIR_NAME),
                activeWorldKey, WORLD_CACHE_FILE);
    }

    private static String key(String dimension, BlockPos pos) {
        return dimension + "|" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static void ensureLoaded() {
        if (!loaded) {
            load();
        }
    }

    public static void load() {
        loaded = true;
        activeWorldKey = "";
        dirty = false;
        CACHE.clear();
        trackedScreen = null;
        trackedChests = List.of();
        trackedDimension = null;
        ticksSinceSave = 0;
        lastInteractPos = null;
        lastInteractDimension = null;
    }

    /** 存档/服务器切换时保存旧世界缓存、清空内存并加载新世界缓存文件。 */
    public static void switchWorld(String worldKey) {
        String next = worldKey == null ? "" : worldKey;
        if (loaded && next.equals(activeWorldKey)) {
            return;
        }
        if (loaded && dirty && !activeWorldKey.isEmpty()) {
            save();
        }
        activeWorldKey = next;
        loaded = true;
        dirty = false;
        CACHE.clear();
        trackedScreen = null;
        trackedChests = List.of();
        trackedDimension = null;
        ticksSinceSave = 0;
        lastInteractPos = null;
        lastInteractDimension = null;
        if (activeWorldKey.isEmpty()) {
            return;
        }
        Path path = worldCachePath();
        if (path == null || !Files.exists(path)) {
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Supply] failed to read supply cache: {}", e.toString());
            return;
        }
        for (String name : props.stringPropertyNames()) {
            if (!name.startsWith(KEY_PREFIX)) {
                continue;
            }
            String chestKey = name.substring(KEY_PREFIX.length());
            CachedInventory inv = parseInventory(props.getProperty(name));
            if (inv != null) {
                CACHE.put(chestKey, inv);
            }
        }
        LOGGER.info("[AutoBridge Supply] supply chest cache loaded: world={} entries={}",
                activeWorldKey, CACHE.size());
    }

    public static void save() {
        if (activeWorldKey.isEmpty()) {
            dirty = false;
            return;
        }
        Path path = worldCachePath();
        if (path == null) {
            dirty = false;
            return;
        }
        Properties props = new Properties();
        for (Map.Entry<String, CachedInventory> entry : CACHE.entrySet()) {
            CachedInventory inv = entry.getValue();
            StringBuilder sb = new StringBuilder();
            sb.append("size=").append(inv.size).append(";updated=").append(inv.updatedAt);
            for (int slot = 0; slot < inv.stacks.size(); slot++) {
                ItemStack stack = inv.stacks.get(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                Item item = stack.getItem();
                Identifier id = Registries.ITEM.getId(item);
                if (id == null) {
                    continue;
                }
                sb.append(';').append(slot).append('|').append(id).append('|').append(stack.getCount());
            }
            props.setProperty(KEY_PREFIX + entry.getKey(), sb.toString());
        }
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            try (OutputStream out = Files.newOutputStream(path)) {
                props.store(out, "AutoBridge Special - cached supply chest inventories for this world");
            }
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Supply] failed to write supply cache: {}", e.toString());
        }
        dirty = false;
    }

    private static CachedInventory parseInventory(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int size = 0;
        long updatedAt = 0L;
        Map<Integer, ItemStack> filled = new LinkedHashMap<>();
        for (String part : raw.split(";")) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            if (token.startsWith("size=")) {
                try {
                    size = Integer.parseInt(token.substring(5).trim());
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (token.startsWith("updated=")) {
                try {
                    updatedAt = Long.parseLong(token.substring(8).trim());
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            String[] fields = token.split("\\|");
            if (fields.length != 3) {
                continue;
            }
            try {
                int slot = Integer.parseInt(fields[0].trim());
                Identifier id = Identifier.tryParse(fields[1].trim());
                int count = Integer.parseInt(fields[2].trim());
                if (slot < 0 || id == null || !Registries.ITEM.containsId(id) || count <= 0) {
                    continue;
                }
                ItemStack stack = new ItemStack(Registries.ITEM.get(id), count);
                filled.put(slot, stack);
            } catch (NumberFormatException ignored) {
            }
        }
        if (size <= 0) {
            for (int slot : filled.keySet()) {
                size = Math.max(size, slot + 1);
            }
        }
        if (size <= 0) {
            return null;
        }
        size = Math.min(size, 54);
        List<ItemStack> stacks = new ArrayList<>(size);
        for (int slot = 0; slot < size; slot++) {
            stacks.add(filled.getOrDefault(slot, ItemStack.EMPTY));
        }
        return new CachedInventory(size, stacks, updatedAt);
    }

    /** 读取某个已标记补给箱的缓存库存；没有缓存时返回 {@code null}。 */
    public static CachedInventory get(String dimension, BlockPos pos) {
        if (dimension == null || pos == null) {
            return null;
        }
        ensureLoaded();
        return CACHE.get(key(dimension, pos));
    }

    public static void remove(String dimension, BlockPos pos) {
        if (dimension == null || pos == null) {
            return;
        }
        ensureLoaded();
        if (CACHE.remove(key(dimension, pos)) != null) {
            save();
        }
    }

    /** 由交互 Mixin 记录最近一次右键（使用）的方块位置与维度。 */
    public static void rememberInteraction(ClientPlayerEntity player, BlockPos pos) {
        if (player == null || pos == null || player.getWorld() == null) {
            return;
        }
        lastInteractPos = pos.toImmutable();
        lastInteractDimension = player.getWorld().getRegistryKey().getValue().toString();
    }

    /**
     * 客户端 tick 调用：检测当前打开的容器界面是否对应已标记箱子，持续缓存其库存，
     * 并在关闭或间隔保存到磁盘。
     */
    public static void tick(MinecraftClient client) {
        if (client == null) {
            return;
        }
        SupplyConfig.tick(client);
        ensureLoaded();
        Screen screen = client.currentScreen;
        if (screen != trackedScreen) {
            flushIfDirty();
            trackedScreen = screen;
            trackedChests = List.of();
            trackedDimension = null;
            ticksSinceSave = 0;
            if (screen instanceof HandledScreen<?> hs
                    && hs.getScreenHandler() instanceof GenericContainerScreenHandler handler) {
                attach(client, handler);
            }
            return;
        }
        if (!trackedChests.isEmpty()
                && screen instanceof HandledScreen<?> hs
                && hs.getScreenHandler() instanceof GenericContainerScreenHandler handler) {
            capture(handler, trackedChests, trackedDimension, false);
            ticksSinceSave++;
            if (ticksSinceSave >= SAVE_INTERVAL_TICKS) {
                ticksSinceSave = 0;
                flushIfDirty();
            }
        }
    }

    private static void flushIfDirty() {
        if (dirty) {
            save();
        }
    }

    private static void attach(MinecraftClient client, GenericContainerScreenHandler handler) {
        if (client.player == null || client.world == null
                || lastInteractPos == null || lastInteractDimension == null) {
            return;
        }
        String dimension = client.player.getWorld().getRegistryKey().getValue().toString();
        if (!lastInteractDimension.equals(dimension)) {
            return;
        }
        List<SupplyConfig.SupplyChest> matched = matchingChests(dimension, lastInteractPos, client.world);
        if (matched.isEmpty()) {
            return;
        }
        trackedChests = matched;
        trackedDimension = dimension;
        capture(handler, matched, dimension, true);
    }

    private static List<SupplyConfig.SupplyChest> matchingChests(String dimension, BlockPos interacted, World world) {
        List<SupplyConfig.SupplyChest> exact = new ArrayList<>();
        for (SupplyConfig.SupplyChest chest : SupplyConfig.CHESTS) {
            if (chest.dimension().equals(dimension) && chest.pos().equals(interacted)) {
                exact.add(chest);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        BlockState openedState = world.getBlockState(interacted);
        if (!openedState.isOf(Blocks.CHEST) && !openedState.isOf(Blocks.TRAPPED_CHEST)) {
            return List.of();
        }
        // 大箱子：标记的是其中一半，玩家/自动补给右键的是相邻的另一半
        List<SupplyConfig.SupplyChest> adjacent = new ArrayList<>();
        for (SupplyConfig.SupplyChest chest : SupplyConfig.CHESTS) {
            if (!chest.dimension().equals(dimension)) {
                continue;
            }
            BlockPos pos = chest.pos();
            if (pos.getY() != interacted.getY()) {
                continue;
            }
            int dx = Math.abs(pos.getX() - interacted.getX());
            int dz = Math.abs(pos.getZ() - interacted.getZ());
            BlockState markedState = world.getBlockState(pos);
            boolean sameChestType = (openedState.isOf(Blocks.CHEST) && markedState.isOf(Blocks.CHEST))
                    || (openedState.isOf(Blocks.TRAPPED_CHEST) && markedState.isOf(Blocks.TRAPPED_CHEST));
            if (dx + dz == 1 && sameChestType) {
                adjacent.add(chest);
            }
        }
        return adjacent;
    }

    private static void capture(GenericContainerScreenHandler handler, List<SupplyConfig.SupplyChest> chests,
                                String dimension, boolean force) {
        int size = Math.max(0, handler.slots.size() - 36);
        if (size <= 0) {
            return;
        }
        List<ItemStack> stacks = new ArrayList<>(size);
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = handler.getSlot(slot).getStack();
            stacks.add(stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
        long now = System.currentTimeMillis();
        for (SupplyConfig.SupplyChest chest : chests) {
            String chestKey = key(chest.dimension(), chest.pos());
            CachedInventory previous = CACHE.get(chestKey);
            if (force || previous == null || !sameStacks(previous, size, stacks)) {
                CACHE.put(chestKey, new CachedInventory(size, stacks, now));
                dirty = true;
            }
        }
    }

    private static boolean sameStacks(CachedInventory previous, int size, List<ItemStack> stacks) {
        if (previous.size != size || previous.stacks.size() != stacks.size()) {
            return false;
        }
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack a = previous.stacks.get(i);
            ItemStack b = stacks.get(i);
            if (a.isEmpty() != b.isEmpty()) {
                return false;
            }
            if (!a.isEmpty() && (a.getItem() != b.getItem() || a.getCount() != b.getCount())) {
                return false;
            }
        }
        return true;
    }
}
