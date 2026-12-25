package com.autobridge.supply;

import com.autobridge.core.WorldScope;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 自动补给模块的配置。
 *
 * <p>补给清单与“是否在地图显示标记”属于全局设置，保存在
 * {@code config/autobridge_supply.properties}；已标记补给箱属于具体存档/服务器，
 * 按 {@link WorldScope} 保存到 {@code config/autobridge_supply/<serverId>/<worldId>/supply.properties}，
 * 切换世界时自动卸载旧存档的箱子列表并加载新存档的箱子列表，避免跨存档串标记。</p>
 */
public final class SupplyConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Supply");
    private static final String LEGACY_FILE_NAME = "autobridge_supply.properties";
    private static final String WORLD_DIR_NAME = "autobridge_supply";
    private static final String WORLD_CHESTS_FILE = "supply.properties";

    public static final int MIN_COUNT = 1;
    public static final int MAX_COUNT = 9999;

    public record SupplyChest(String dimension, BlockPos pos, String label, String baseName) {

        /** 兼容旧调用：无自定义名称、默认基础名按“箱子”处理。 */
        public SupplyChest(String dimension, BlockPos pos) {
            this(dimension, pos, "", "");
        }

        /** 地图/页面显示名称：自定义名称优先，否则“箱子原本名称 + 排序数字”。 */
        public String displayName(int index) {
            if (label != null && !label.isBlank()) {
                return label.trim();
            }
            String base = (baseName == null || baseName.isBlank()) ? "箱子" : baseName.trim();
            return base + (index + 1);
        }
    }

    public record SupplyItem(Item item, int count) {
    }

    /** 当前世界作用域内已标记的补给箱。 */
    public static final List<SupplyChest> CHESTS = new ArrayList<>();
    /** 全局补给清单。 */
    public static final List<SupplyItem> ITEMS = new ArrayList<>();

    /** 地图上是否显示已标记补给箱及名称标签。 */
    public static boolean showMapMarkers = true;

    private static String activeWorldKey = "";

    private SupplyConfig() {
    }

    private static Path legacyPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(LEGACY_FILE_NAME);
    }

    private static Path worldRoot() {
        return FabricLoader.getInstance().getConfigDir().resolve(WORLD_DIR_NAME);
    }

    private static Path worldChestsPath(String worldKey) {
        return WorldScope.resolveWorldFile(worldRoot(), worldKey, WORLD_CHESTS_FILE);
    }

    public static String activeWorldKey() {
        return activeWorldKey;
    }

    /** 重新读取全局设置并同步到当前世界对应的箱子列表。 */
    public static void load() {
        loadGlobal();
        syncWorld(MinecraftClient.getInstance());
    }

    private static void loadGlobal() {
        Path path = legacyPath();
        if (!Files.exists(path)) {
            saveGlobal();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Supply] failed to read supply config: {}", e.toString());
            return;
        }
        ITEMS.clear();
        parseItems(props.getProperty("items", ""));
        showMapMarkers = readBool(props, "showMapMarkers", showMapMarkers);
        LOGGER.info("[AutoBridge Supply] global config loaded: items={} mapMarkers={}",
                ITEMS.size(), showMapMarkers);
    }

    /** 客户端 tick 调用：检测存档/服务器切换并按世界重新加载标记箱。 */
    public static void tick(MinecraftClient client) {
        syncWorld(client);
    }

    /** 世界作用域变化时：先切换库存缓存，再加载新世界的标记箱子。 */
    public static void syncWorld(MinecraftClient client) {
        String key = WorldScope.currentKey(client);
        if (key.equals(activeWorldKey)) {
            return;
        }
        SupplyChestCache.switchWorld(key);
        activeWorldKey = key;
        CHESTS.clear();
        if (!key.isEmpty()) {
            CHESTS.addAll(readChests(worldChestsPath(key)));
        }
        LOGGER.info("[AutoBridge Supply] world scope switched: key={} chests={}", key, CHESTS.size());
    }

    private static List<SupplyChest> readChests(Path path) {
        List<SupplyChest> result = new ArrayList<>();
        if (path == null || !Files.exists(path)) {
            return result;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Supply] failed to read world supply config {}: {}",
                    path, e.toString());
            return result;
        }
        parseChests(props.getProperty("chests", ""), result);
        return result;
    }

    public static void save() {
        saveGlobal();
        saveChests();
    }

    private static void saveGlobal() {
        Properties props = new Properties();
        StringBuilder items = new StringBuilder();
        for (SupplyItem item : ITEMS) {
            if (items.length() > 0) {
                items.append(';');
            }
            items.append(Registries.ITEM.getId(item.item())).append('=').append(item.count());
        }
        props.setProperty("items", items.toString());
        props.setProperty("showMapMarkers", String.valueOf(showMapMarkers));
        writeProps(legacyPath(), props, "AutoBridge Special - auto supply wishlist");
    }

    private static void saveChests() {
        if (activeWorldKey.isEmpty()) {
            return;
        }
        Path path = worldChestsPath(activeWorldKey);
        if (path == null) {
            return;
        }
        Properties props = new Properties();
        StringBuilder chests = new StringBuilder();
        for (SupplyChest chest : CHESTS) {
            if (chests.length() > 0) {
                chests.append(';');
            }
            chests.append(chest.dimension()).append('|')
                    .append(chest.pos().getX()).append(',').append(chest.pos().getY())
                    .append(',').append(chest.pos().getZ())
                    .append('|').append(chest.label() == null ? "" : chest.label())
                    .append('|').append(chest.baseName() == null ? "" : chest.baseName());
        }
        props.setProperty("chests", chests.toString());
        props.setProperty("world", activeWorldKey);
        writeProps(path, props, "AutoBridge Special - supply chests for this world");
    }

    private static void writeProps(Path path, Properties props, String comment) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            try (OutputStream out = Files.newOutputStream(path)) {
                props.store(out, comment);
            }
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Supply] failed to write {}: {}", path, e.toString());
        }
    }

    private static void parseChests(String raw, List<SupplyChest> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (String part : raw.split(";")) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            String[] fields = token.split("\\|", -1);
            if (fields.length < 2 || fields[0].trim().isEmpty()) {
                continue;
            }
            String dim = fields[0].trim();
            String[] xyz = fields[1].split(",");
            if (xyz.length != 3) {
                continue;
            }
            String label = fields.length > 2 ? sanitizeText(fields[2], 24) : "";
            String baseName = fields.length > 3 ? sanitizeText(fields[3], 24) : "";
            try {
                int x = Integer.parseInt(xyz[0].trim());
                int y = Integer.parseInt(xyz[1].trim());
                int z = Integer.parseInt(xyz[2].trim());
                String key = dim + "|" + x + "," + y + "," + z;
                if (seen.add(key)) {
                    out.add(new SupplyChest(dim, new BlockPos(x, y, z), label, baseName));
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static void parseItems(String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String part : raw.split(";")) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            int eq = token.indexOf('=');
            if (eq <= 0 || eq >= token.length() - 1) {
                continue;
            }
            Identifier id = Identifier.tryParse(token.substring(0, eq).trim());
            if (id == null || !Registries.ITEM.containsId(id)) {
                continue;
            }
            Item item = Registries.ITEM.get(id);
            int count;
            try {
                count = clampCount(Integer.parseInt(token.substring(eq + 1).trim()));
            } catch (NumberFormatException e) {
                continue;
            }
            addOrUpdateItemInternal(item, count);
        }
    }

    public static boolean addChest(String dimension, BlockPos pos) {
        return addChest(dimension, pos, "", "");
    }

    public static boolean addChest(String dimension, BlockPos pos, String label, String baseName) {
        if (dimension == null || pos == null) {
            return false;
        }
        syncWorld(MinecraftClient.getInstance());
        BlockPos immutable = pos.toImmutable();
        for (SupplyChest chest : CHESTS) {
            if (chest.dimension().equals(dimension) && chest.pos().equals(immutable)) {
                return false;
            }
        }
        CHESTS.add(new SupplyChest(dimension, immutable, sanitizeText(label, 24), sanitizeText(baseName, 24)));
        save();
        return true;
    }

    public static String displayNameOf(SupplyChest chest) {
        if (chest == null) {
            return "";
        }
        int index = CHESTS.indexOf(chest);
        return chest.displayName(Math.max(0, index));
    }

    private static String sanitizeText(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.replace('|', ' ').replace(';', ' ').trim();
        if (cleaned.length() > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim();
        }
        return cleaned;
    }

    public static void removeChest(int index) {
        if (index >= 0 && index < CHESTS.size()) {
            SupplyChest removed = CHESTS.remove(index);
            SupplyChestCache.remove(removed.dimension(), removed.pos());
            save();
        }
    }

    public static List<SupplyChest> chestsInDimension(String dimId) {
        List<SupplyChest> result = new ArrayList<>();
        if (dimId == null) {
            return result;
        }
        for (SupplyChest chest : CHESTS) {
            if (chest.dimension().equals(dimId)) {
                result.add(chest);
            }
        }
        return result;
    }

    /** 返回箱子在全局标记列表中的序号（用于默认“箱子N”命名）。 */
    public static int indexOfChest(SupplyChest chest) {
        return chest == null ? -1 : CHESTS.indexOf(chest);
    }

    public static List<SupplyChest> chestsInDimension(Identifier dimension) {
        List<SupplyChest> result = new ArrayList<>();
        if (dimension == null) {
            return result;
        }
        String dimId = dimension.toString();
        for (SupplyChest chest : CHESTS) {
            if (chest.dimension().equals(dimId)) {
                result.add(chest);
            }
        }
        return result;
    }

    public static boolean addItem(Item item, int count) {
        if (item == null) {
            return false;
        }
        int clamped = clampCount(count);
        for (int i = 0; i < ITEMS.size(); i++) {
            SupplyItem existing = ITEMS.get(i);
            if (existing.item() == item) {
                return false;
            }
        }
        ITEMS.add(new SupplyItem(item, clamped));
        save();
        return true;
    }

    private static void addOrUpdateItemInternal(Item item, int count) {
        for (int i = 0; i < ITEMS.size(); i++) {
            SupplyItem existing = ITEMS.get(i);
            if (existing.item() == item) {
                ITEMS.set(i, new SupplyItem(item, clampCount(count)));
                return;
            }
        }
        ITEMS.add(new SupplyItem(item, clampCount(count)));
    }

    public static void setItemCount(int index, int count) {
        if (index >= 0 && index < ITEMS.size()) {
            SupplyItem existing = ITEMS.get(index);
            ITEMS.set(index, new SupplyItem(existing.item(), clampCount(count)));
            save();
        }
    }

    public static void removeItem(int index) {
        if (index >= 0 && index < ITEMS.size()) {
            ITEMS.remove(index);
            save();
        }
    }

    public static void clearItems() {
        if (!ITEMS.isEmpty()) {
            ITEMS.clear();
            save();
        }
    }

    public static int findItemIndex(Item item) {
        if (item == null) {
            return -1;
        }
        for (int i = 0; i < ITEMS.size(); i++) {
            if (ITEMS.get(i).item() == item) {
                return i;
            }
        }
        return -1;
    }

    public static int defaultCount(Item item) {
        int max = item == null ? 64 : Math.max(1, item.getMaxCount());
        return Math.min(64, max);
    }

    public static int clampCount(int count) {
        return Math.max(MIN_COUNT, Math.min(MAX_COUNT, count));
    }

    private static boolean readBool(Properties props, String key, boolean fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        return "true".equalsIgnoreCase(raw.trim());
    }
}
