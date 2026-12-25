package com.autobridge.path.world;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.autobridge.config.PathingConfig;
import com.autobridge.build.BuildPathingConfig;
import com.autobridge.path.cost.CalculationContext;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;
import com.autobridge.path.process.ChunkExplorationView;

/**
 * 世界缓存服务：管理“当前世界会话”的区块寻路缓存、预算内捕获、探索标记、磁盘持久化与搜索视图工厂。
 *
 * <p>参考 Baritone 的 {@code WorldProvider}/{@code CachedWorld}/{@code WorldScanner} 分层，但本类是
 * 简化的每客户端单例：
 * <ul>
 *   <li><b>会话隔离</b>：记录当前 {@link ClientWorld} 实例与维度键；世界实例/维度变化或显式调用
 *       {@link #beginSession(ClientWorld, String)} / {@link #resetSession()} 时清空内存缓存并（可选）从磁盘加载
 *       同一会话键上次保存的区块数据；</li>
 *   <li><b>预算捕获</b>：{@link #tickCapture(ClientWorld, ClientPlayerEntity)} 在主线程按时间预算（默认 1.5 ms /
 *       每次最多 2 个区块）打包玩家周围已加载区块，绝不一次处理大量区块；</li>
 *   <li><b>探索视图</b>：实现 {@link ChunkExplorationView}，捕获过的区块（在缓存中）或显式
 *       {@link #markExplored(int, int)} 的区块视为已探索；</li>
 *   <li><b>搜索视图</b>：{@link #viewForSearch(ClientPlayerEntity, ClientWorld, boolean)} 先按预算补齐玩家附近的
 *       区块捕获，再把缓存内容拷贝成不可变的 {@link CachedPathWorldView}，可交给后台搜索线程；</li>
 *   <li><b>持久化</b>：{@link #saveAsync()} / {@link #saveNow()} 用 gzip 写入
 *       {@code config/autobridge_path_cache/<session>.pcz}，{@link #loadSessionFromDisk()} 重新进入世界时读取。</li>
 * </ul>
 *
 * <p><b>接入方式（不在本类里注册事件）</b>：见类末尾与主代理汇报的步骤——
 * 在 {@code AutoBridgeClient} 的 {@code ClientTickEvents.END_CLIENT_TICK} 中调用
 * {@link #tickCapture(ClientWorld, ClientPlayerEntity)}，在 {@code ClientLifecycleEvents.CLIENT_STOPPING} /
 * 断开连接时调用 {@link #shutdown()} 即可；不注册也不会出错，只是缓存/持久化不会自动推进。
 *
 * <p><b>线程契约</b>：所有捕获/会话/持久化方法都应在主线程调用（持久化写文件在后台线程执行）；
 * {@link CachedPathWorldView} 与 {@link PathChunkData} 不可变，可跨线程只读。
 *
 * <h2>当前实现范围</h2>
 * <ul>
 *   <li>已实现：区块级分类缓存、LRU 内存预算、探索视图、预算捕获、会话切换/重置、gzip 持久化与重载、
 *       不可变后台视图；</li>
 *   <li>有限：缓存只保存“已加载并捕获过的区块”，未加载区块仍不可寻路（没有区块加载器/长距离预取）；
 *       没有 Baritone 的 512x512 区域文件、区块位图压缩、WorldScanner 方块搜索；</li>
 *   <li>不做：方块变化自动失效（需要调用方在放置/挖掘后调用 {@link #invalidateChunk} 或
 *       {@link #markBlockChanged}，或由主线程每 tick 捕获时依赖外部失效）；</li>
 *   <li>持久化缓存不包含逐格挖掘代价；灵魂沙、岩浆块位与楼梯朝向随区块数据保存（见 {@link PathChunkData} 文档）。</li>
 * </ul>
 */
public final class WorldCacheService implements ChunkExplorationView {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge PathCache");

    private static final WorldCacheService INSTANCE = new WorldCacheService();

    /** 每次 tick 默认最多捕获的区块数。 */
    public static final int DEFAULT_MAX_CHUNKS_PER_TICK = 2;

    /** 每次 tick 默认捕获预算（纳秒）：1.5 ms。 */
    public static final long DEFAULT_CAPTURE_BUDGET_NANOS = 1_500_000L;

    /** 搜索视图构造时默认捕获预算：6 ms（只在搜索开始/重算时调用，相当于旧快照捕获的轻量替代）。 */
    public static final long DEFAULT_VIEW_CAPTURE_BUDGET_NANOS = 6_000_000L;

    /** 搜索视图构造时默认最多捕获区块数。 */
    public static final int DEFAULT_VIEW_MAX_CHUNKS = 8;

    /** 默认自动保存间隔：3 分钟。 */
    public static final long DEFAULT_AUTO_SAVE_INTERVAL_MILLIS = 180_000L;

    /** 持久化文件大小上限：超过则拒绝读取，避免坏文件撑爆内存。 */
    public static final long MAX_PERSISTENCE_FILE_BYTES = 64L * 1024L * 1024L;

    /** 显式探索标记集合的软上限（防止极长探索无限增长；超过后清空仅保留缓存区块）。 */
    private static final int MAX_EXPLORED_EXTRA = 1 << 20;

    private final PathChunkCache cache = new PathChunkCache();

    private final LongOpenHashSet exploredExtra = new LongOpenHashSet();

    private WeakReference<ClientWorld> currentWorldRef;
    private String sessionKey;
    private String explicitSessionId;
    private int sessionBottomY;
    private int sessionHeight;

    /** 当前缓存数据对应的打包选项（变化时需要清空缓存）。 */
    private boolean packedOptionsInitialized;
    private boolean packedAllowOpenDoors;
    private boolean packedBreakability;

    // ---- 捕获设置 ----
    private boolean captureEnabled = true;
    private int captureRadiusChunks = 2;
    private long captureBudgetNanos = DEFAULT_CAPTURE_BUDGET_NANOS;
    private int maxChunksPerTick = DEFAULT_MAX_CHUNKS_PER_TICK;

    private int viewRadiusChunks = 3;
    private long viewCaptureBudgetNanos = DEFAULT_VIEW_CAPTURE_BUDGET_NANOS;
    private int viewMaxChunks = DEFAULT_VIEW_MAX_CHUNKS;

    // ---- 持久化设置 ----
    private boolean persistenceEnabled = true;
    private Path persistenceDirectoryOverride;
    private ExecutorService saveExecutor;
    private long autoSaveIntervalMillis = DEFAULT_AUTO_SAVE_INTERVAL_MILLIS;
    private long lastSaveMillis;
    private long lastLoadMillis;
    private int lastLoadedChunks;
    private int lastSavedChunks;
    private String lastPersistenceError = "";

    // ---- 统计 ----
    private long totalChunksPacked;
    private long totalChunksSkipped;
    private long totalCaptureNanos;
    private long lastCaptureNanos;
    private int lastPackedCount;
    private long failedPacks;
    private int sessionSwitchCount;

    private WorldCacheService() {
    }

    public static WorldCacheService getInstance() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------
    // 会话管理
    // ------------------------------------------------------------------

    /**
     * 取得/切换当前世界会话（主线程）。世界实例或维度变化时清空内存缓存并尝试从磁盘恢复同会话缓存。
     */
    public synchronized void beginSession(ClientWorld world) {
        beginSessionInternal(world, null, false);
    }

    /**
     * 显式指定会话 id（例如服务器地址 + 世界名 + 维度），不同服务器/存档之间互不共享缓存。
     * 之后 {@link #tickCapture}、{@link #viewForSearch} 会自动使用该 id 作为持久化文件名前缀。
     */
    public synchronized void beginSession(ClientWorld world, String sessionId) {
        beginSessionInternal(world, sessionId, true);
    }

    /** 设置显式会话 id（{@code null} 表示恢复默认“维度 id”会话键）。不会立即切换，直到下次 beginSession。 */
    public synchronized void setExplicitSessionId(String sessionId) {
        this.explicitSessionId = sessionId;
    }

    /** 重置当前会话：清空内存缓存/探索标记/会话键（不删除磁盘文件）。 */
    public synchronized void resetSession() {
        this.cache.clear();
        this.exploredExtra.clear();
        this.currentWorldRef = null;
        this.sessionKey = null;
        this.sessionBottomY = 0;
        this.sessionHeight = 0;
        this.packedOptionsInitialized = false;
    }

    /** 清空当前内存缓存但保留会话（下次 tick 会重新捕获）。 */
    public synchronized void clearCache() {
        this.cache.clear();
        this.exploredExtra.clear();
    }

    /**
     * 关闭服务：尝试保存当前会话的缓存、停止后台保存线程、清空内存。可由模组停止/断开连接事件调用。
     */
    public synchronized void shutdown() {
        if (this.persistenceEnabled && this.sessionKey != null && !this.cache.isEmpty()) {
            try {
                saveNowLocked();
            } catch (RuntimeException e) {
                LOGGER.warn("[PathCache] save on shutdown failed: {}", e.toString());
            }
        }
        if (this.saveExecutor != null) {
            this.saveExecutor.shutdown();
            try {
                this.saveExecutor.awaitTermination(2L, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            this.saveExecutor.shutdownNow();
            this.saveExecutor = null;
        }
        this.cache.clear();
        this.exploredExtra.clear();
        this.currentWorldRef = null;
        this.sessionKey = null;
    }

    private void beginSessionInternal(ClientWorld world, String sessionId, boolean useExplicitId) {
        if (world == null) {
            return;
        }
        if (useExplicitId) {
            this.explicitSessionId = sessionId;
        }
        String key = sessionKeyFor(world);
        ClientWorld tracked = this.currentWorldRef == null ? null : this.currentWorldRef.get();
        if (tracked == world && key.equals(this.sessionKey)) {
            return; // 同一会话
        }
        // 旧的会话若还有未保存数据，尝试异步落盘（用旧会话键）
        if (this.sessionKey != null && !this.cache.isEmpty() && this.persistenceEnabled) {
            saveAsyncWithKey(this.sessionKey, this.cache.valuesSnapshot());
        }
        this.cache.clear();
        this.exploredExtra.clear();
        this.currentWorldRef = new WeakReference<>(world);
        this.sessionKey = key;
        this.sessionBottomY = world.getBottomY();
        this.sessionHeight = world.getHeight();
        // 先锁定当前配置对应的打包语义，再从磁盘加载；不匹配的持久化区块会在 loadSessionFromDiskLocked 里被丢弃。
        this.packedOptionsInitialized = true;
        this.packedAllowOpenDoors = PathingConfig.allowOpenDoors;
        this.packedBreakability = PathingConfig.allowBreak || BuildPathingConfig.allowBreak;
        this.sessionSwitchCount++;
        if (this.persistenceEnabled) {
            loadSessionFromDiskLocked();
        }
    }

    private void ensureSessionLocked(ClientWorld world) {
        if (world == null) {
            return;
        }
        ClientWorld tracked = this.currentWorldRef == null ? null : this.currentWorldRef.get();
        String key = sessionKeyFor(world);
        if (tracked != world || !key.equals(this.sessionKey)) {
            beginSessionInternal(world, null, false);
        }
    }

    private String sessionKeyFor(ClientWorld world) {
        String dimension = "dimension";
        if (world.getRegistryKey() != null && world.getRegistryKey().getValue() != null) {
            dimension = world.getRegistryKey().getValue().toString();
        }
        String id = this.explicitSessionId;
        if (id == null || id.isBlank()) {
            return dimension;
        }
        return id + "|" + dimension;
    }

    private void ensurePackedOptionsLocked(boolean allowOpenDoors, boolean captureBreakability) {
        if (this.packedOptionsInitialized
                && this.packedAllowOpenDoors == allowOpenDoors
                && this.packedBreakability == captureBreakability) {
            return;
        }
        if (this.packedOptionsInitialized && !this.cache.isEmpty()) {
            // 打包语义变化（开门/可破坏捕获开关切换）：旧数据不可复用，直接清空重捕。
            this.cache.clear();
            this.exploredExtra.clear();
        }
        this.packedOptionsInitialized = true;
        this.packedAllowOpenDoors = allowOpenDoors;
        this.packedBreakability = captureBreakability;
    }

    // ------------------------------------------------------------------
    // 预算捕获
    // ------------------------------------------------------------------

    /**
     * 每 tick 轻量捕获入口（主线程，建议由 {@code ClientTickEvents.END_CLIENT_TICK} 调用）：
     * 切换/初始化会话，按时间预算与区块上限打包玩家附近已加载区块，并按间隔异步保存。
     */
    public synchronized void tickCapture(ClientWorld world, ClientPlayerEntity player) {
        if (world == null || player == null) {
            return;
        }
        ensureSessionLocked(world);
        if (!this.captureEnabled) {
            return;
        }
        boolean allowOpenDoors = PathingConfig.allowOpenDoors;
        boolean captureBreakability = PathingConfig.allowBreak || BuildPathingConfig.allowBreak;
        ensurePackedOptionsLocked(allowOpenDoors, captureBreakability);
        captureAroundLocked(world, player, this.captureRadiusChunks, this.captureBudgetNanos,
                this.maxChunksPerTick, allowOpenDoors, captureBreakability);
        maybeAutoSaveLocked();
    }

    /**
     * 带自定义参数的手动捕获（主线程）。
     *
     * @return 本次实际打包的区块数量
     */
    public synchronized int captureAround(ClientWorld world, ClientPlayerEntity player,
                                          int radiusChunks, long budgetNanos, int maxChunks,
                                          boolean allowOpenDoors, boolean captureBreakability) {
        if (world == null || player == null) {
            return 0;
        }
        ensureSessionLocked(world);
        ensurePackedOptionsLocked(allowOpenDoors, captureBreakability);
        return captureAroundLocked(world, player, radiusChunks, budgetNanos, maxChunks,
                allowOpenDoors, captureBreakability);
    }

    private int captureAroundLocked(ClientWorld world, ClientPlayerEntity player,
                                    int radiusChunks, long budgetNanos, int maxChunks,
                                    boolean allowOpenDoors, boolean captureBreakability) {
        final int radius = Math.max(0, Math.min(16, radiusChunks));
        final int limitChunks = Math.max(1, maxChunks);
        final long deadline = System.nanoTime() + Math.max(0L, budgetNanos);
        final BlockPos pos = player.getBlockPos();
        final int centerChunkX = pos.getX() >> 4;
        final int centerChunkZ = pos.getZ() >> 4;
        final long startNanos = System.nanoTime();
        int packed = 0;

        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (r > 0 && Math.abs(dx) != r && Math.abs(dz) != r) {
                        continue; // 只遍历当前环
                    }
                    if (packed >= limitChunks || System.nanoTime() >= deadline) {
                        this.lastCaptureNanos = System.nanoTime() - startNanos;
                        this.lastPackedCount = packed;
                        return packed;
                    }
                    int cx = centerChunkX + dx;
                    int cz = centerChunkZ + dz;
                    long key = PathChunkData.chunkKey(cx, cz);
                    if (this.cache.contains(cx, cz)) {
                        this.totalChunksSkipped++;
                        this.exploredExtra.add(key);
                        continue;
                    }
                    if (!world.getChunkManager().isChunkLoaded(cx, cz)) {
                        continue;
                    }
                    WorldChunk chunk = world.getChunkManager().getChunk(cx, cz, ChunkStatus.FULL, false);
                    if (chunk == null) {
                        continue;
                    }
                    try {
                        long packStart = System.nanoTime();
                        PathChunkData data = PathChunkPacker.pack(world, cx, cz, chunk,
                                allowOpenDoors, captureBreakability);
                        long packNanos = System.nanoTime() - packStart;
                        this.cache.put(data);
                        this.exploredExtra.add(key);
                        this.totalChunksPacked++;
                        this.totalCaptureNanos += packNanos;
                        packed++;
                    } catch (RuntimeException e) {
                        this.failedPacks++;
                        LOGGER.warn("[PathCache] pack chunk ({},{}) failed: {}", cx, cz, e.toString());
                    }
                }
            }
        }
        this.lastCaptureNanos = System.nanoTime() - startNanos;
        this.lastPackedCount = packed;
        return packed;
    }

    // ------------------------------------------------------------------
    // 探索视图（ChunkExplorationView）
    // ------------------------------------------------------------------

    @Override
    public synchronized boolean isChunkExplored(int chunkX, int chunkZ) {
        long key = PathChunkData.chunkKey(chunkX, chunkZ);
        if (this.exploredExtra.contains(key)) {
            return true;
        }
        return this.cache.contains(chunkX, chunkZ);
    }

    /** 显式标记区块为已探索（例如探索流程访问后）。 */
    public synchronized void markExplored(int chunkX, int chunkZ) {
        if (this.exploredExtra.size() >= MAX_EXPLORED_EXTRA) {
            this.exploredExtra.clear(); // 软上限：清空显式标记，缓存中的区块仍会被视为已探索
        }
        this.exploredExtra.add(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    /** 标记以某方块列为中心、半径 {@code radiusChunks} 的区块为已探索。 */
    public synchronized void markExploredAround(int blockX, int blockZ, int radiusChunks) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        int r = Math.max(0, Math.min(32, radiusChunks));
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                markExplored(cx + dx, cz + dz);
            }
        }
    }

    /**
     * 使指定区块失效（方块被修改后调用）：移除缓存数据与探索标记（探索标记是否保留由调用方决定，这里一并清除）。
     */
    public synchronized void invalidateChunk(int chunkX, int chunkZ) {
        this.cache.remove(chunkX, chunkZ);
        this.exploredExtra.remove(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    /** 使指定方块所在区块失效。 */
    public synchronized void markBlockChanged(int blockX, int blockY, int blockZ) {
        invalidateChunk(blockX >> 4, blockZ >> 4);
    }

    /** 使以某方块列为中心、半径 {@code radiusChunks} 的区块失效。 */
    public synchronized void invalidateAround(int blockX, int blockZ, int radiusChunks) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        int r = Math.max(0, Math.min(32, radiusChunks));
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                invalidateChunk(cx + dx, cz + dz);
            }
        }
    }

    // ------------------------------------------------------------------
    // 搜索视图工厂
    // ------------------------------------------------------------------

    /**
     * 为一次寻路构造不可变世界视图（主线程调用）：先确保会话，再按“视图捕获预算”补齐玩家附近区块，
     * 最后把当前缓存内容拷贝成 {@link CachedPathWorldView}。返回的视图可安全交给后台搜索线程。
     *
     * @param player         玩家（非空时按其所在区块为中心捕获；{@code null} 只使用已有缓存）
     * @param world          客户端世界（仅主线程）
     * @param allowOpenDoors 是否把木门/栅栏门视为可通过（必须与 PathSearch 语义一致）
     */
    public synchronized CachedPathWorldView viewForSearch(ClientPlayerEntity player, ClientWorld world,
                                                          boolean allowOpenDoors) {
        if (world == null) {
            throw new NullPointerException("world");
        }
        ensureSessionLocked(world);
        boolean captureBreakability = PathingConfig.allowBreak || BuildPathingConfig.allowBreak;
        ensurePackedOptionsLocked(allowOpenDoors, captureBreakability);
        if (this.captureEnabled && player != null) {
            captureAroundLocked(world, player, this.viewRadiusChunks, this.viewCaptureBudgetNanos,
                    this.viewMaxChunks, allowOpenDoors, captureBreakability);
        }
        return CachedPathWorldView.fromCache(this.cache, world.getBottomY(), world.getHeight(), allowOpenDoors);
    }

    /**
     * {@link #viewForSearch(ClientPlayerEntity, ClientWorld, boolean)} 的自定义捕获范围重载。
     */
    public synchronized CachedPathWorldView viewForSearch(ClientPlayerEntity player, ClientWorld world,
                                                          boolean allowOpenDoors,
                                                          int radiusChunks, long captureBudgetNanos,
                                                          int maxChunks) {
        if (world == null) {
            throw new NullPointerException("world");
        }
        ensureSessionLocked(world);
        boolean captureBreakability = PathingConfig.allowBreak || BuildPathingConfig.allowBreak;
        ensurePackedOptionsLocked(allowOpenDoors, captureBreakability);
        if (this.captureEnabled && player != null && maxChunks > 0) {
            captureAroundLocked(world, player, radiusChunks, captureBudgetNanos, maxChunks,
                    allowOpenDoors, captureBreakability);
        }
        return CachedPathWorldView.fromCache(this.cache, world.getBottomY(), world.getHeight(), allowOpenDoors);
    }

    /**
     * 一次拿到搜索所需的“世界视图 + 冻结代价上下文”（主线程调用；供 PathController 后续集成）。
     * 上下文按当前 {@link PathingConfig} 与玩家状态捕获；两个对象都可交给后台线程。
     */
    public synchronized SearchInputs captureForSearch(ClientPlayerEntity player, ClientWorld world,
                                                      boolean allowOpenDoors) {
        return captureForSearch(player, world, allowOpenDoors, stack -> true);
    }

    /**
     * {@link #captureForSearch(ClientPlayerEntity, ClientWorld, boolean)} 的重载：
     * 用自定义过滤统计可放置方块（挖矿时排除当前目标资源掉落物）。
     */
    public synchronized SearchInputs captureForSearch(ClientPlayerEntity player, ClientWorld world,
                                                      boolean allowOpenDoors,
                                                      java.util.function.Predicate<net.minecraft.item.ItemStack> throwawayAllowed) {
        CachedPathWorldView view = viewForSearch(player, world, allowOpenDoors);
        CalculationContext context = CalculationContext.capture(world, player, throwawayAllowed);
        return new SearchInputs(view, context);
    }

    /** {@link #captureForSearch} 的返回值：不可变视图 + 冻结上下文。 */
    public record SearchInputs(CachedPathWorldView view, CalculationContext context) {
    }

    // ------------------------------------------------------------------
    // 持久化
    // ------------------------------------------------------------------

    /** 是否启用磁盘持久化（默认开启）。 */
    public synchronized void setPersistenceEnabled(boolean enabled) {
        this.persistenceEnabled = enabled;
    }

    public synchronized boolean isPersistenceEnabled() {
        return this.persistenceEnabled;
    }

    /** 覆盖持久化目录（测试/自定义路径用）；{@code null} 表示使用 config/autobridge_path_cache。 */
    public synchronized void setPersistenceDirectory(Path directory) {
        this.persistenceDirectoryOverride = directory;
    }

    public synchronized Path getPersistenceDirectory() {
        if (this.persistenceDirectoryOverride != null) {
            return this.persistenceDirectoryOverride;
        }
        try {
            return FabricLoader.getInstance().getConfigDir().resolve("autobridge_path_cache");
        } catch (Throwable t) {
            // FabricLoader 不可用（离线工具/测试）时回退到当前目录
            return Paths.get("config", "autobridge_path_cache");
        }
    }

    private Path sessionFile(String key) {
        String sanitized = key == null ? "session" : key.replaceAll("[^A-Za-z0-9._-]", "_");
        if (sanitized.isEmpty() || sanitized.length() > 96) {
            sanitized = "session";
        }
        String hash = Integer.toHexString(key == null ? 0 : key.hashCode());
        return getPersistenceDirectory().resolve(sanitized + "-" + hash + ".pcz");
    }

    /** 阻塞保存当前会话缓存（主线程/关闭时调用；写文件可能耗时几十 ms）。 */
    public synchronized boolean saveNow() {
        if (!this.persistenceEnabled || this.sessionKey == null) {
            return false;
        }
        try {
            saveNowLocked();
            return true;
        } catch (RuntimeException e) {
            this.lastPersistenceError = e.toString();
            LOGGER.warn("[PathCache] save failed: {}", e.toString());
            return false;
        }
    }

    private void saveNowLocked() {
        if (this.sessionKey == null) {
            return;
        }
        Path file = sessionFile(this.sessionKey);
        List<PathChunkData> values = this.cache.valuesSnapshot();
        long start = System.nanoTime();
        try {
            ChunkCacheStorage.write(file, values);
            this.lastSavedChunks = values.size();
            this.lastSaveMillis = System.currentTimeMillis();
            this.lastPersistenceError = "";
            LOGGER.info("[PathCache] saved {} chunks to {} in {} ms",
                    values.size(), file.getFileName(), (System.nanoTime() - start) / 1_000_000.0D);
        } catch (IOException e) {
            this.lastPersistenceError = e.toString();
            LOGGER.warn("[PathCache] save failed: {}", e.toString());
            throw new RuntimeException(e);
        }
    }

    /** 异步保存当前会话缓存（在后台守护线程写文件；快照在调用线程完成，开销很小）。 */
    public synchronized void saveAsync() {
        if (!this.persistenceEnabled || this.sessionKey == null || this.cache.isEmpty()) {
            return;
        }
        saveAsyncWithKey(this.sessionKey, this.cache.valuesSnapshot());
    }

    private void saveAsyncWithKey(String key, List<PathChunkData> values) {
        if (key == null || values == null || values.isEmpty()) {
            return;
        }
        if (this.saveExecutor == null) {
            AtomicInteger seq = new AtomicInteger();
            ThreadFactory factory = runnable -> {
                Thread thread = new Thread(runnable, "AutoBridge-PathCacheSave-" + seq.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            };
            this.saveExecutor = Executors.newSingleThreadExecutor(factory);
        }
        Path file = sessionFile(key);
        final String savedKey = key;
        try {
            this.saveExecutor.submit(() -> {
                long start = System.nanoTime();
                try {
                    ChunkCacheStorage.write(file, values);
                    synchronized (WorldCacheService.this) {
                        if (savedKey.equals(WorldCacheService.this.sessionKey)) {
                            WorldCacheService.this.lastSavedChunks = values.size();
                            WorldCacheService.this.lastSaveMillis = System.currentTimeMillis();
                            WorldCacheService.this.lastPersistenceError = "";
                        }
                    }
                    LOGGER.info("[PathCache] async saved {} chunks to {} in {} ms",
                            values.size(), file.getFileName(), (System.nanoTime() - start) / 1_000_000.0D);
                } catch (IOException e) {
                    synchronized (WorldCacheService.this) {
                        WorldCacheService.this.lastPersistenceError = e.toString();
                    }
                    LOGGER.warn("[PathCache] async save failed: {}", e.toString());
                }
            });
        } catch (RuntimeException e) {
            this.lastPersistenceError = e.toString();
            LOGGER.warn("[PathCache] failed to schedule save: {}", e.toString());
        }
    }

    private void maybeAutoSaveLocked() {
        if (!this.persistenceEnabled || this.sessionKey == null || this.cache.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (this.autoSaveIntervalMillis > 0L && now - this.lastSaveMillis >= this.autoSaveIntervalMillis) {
            saveAsync();
        }
    }

    /** 阻塞从磁盘加载当前会话的缓存（会话切换时自动调用；也可手动调用）。 */
    public synchronized boolean loadSessionFromDisk() {
        return loadSessionFromDiskLocked();
    }

    private boolean loadSessionFromDiskLocked() {
        if (!this.persistenceEnabled || this.sessionKey == null) {
            return false;
        }
        Path file = sessionFile(this.sessionKey);
        try {
            if (!Files.exists(file)) {
                return false;
            }
            long size = Files.size(file);
            if (size > MAX_PERSISTENCE_FILE_BYTES) {
                this.lastPersistenceError = "file too large: " + size;
                LOGGER.warn("[PathCache] skip loading {} ({} bytes > limit)", file.getFileName(), size);
                return false;
            }
            long start = System.nanoTime();
            List<PathChunkData> loaded = ChunkCacheStorage.read(file);
            int accepted = 0;
            for (PathChunkData chunk : loaded) {
                if (this.sessionHeight > 0 && (chunk.minY() != this.sessionBottomY
                        || chunk.height() != this.sessionHeight)) {
                    continue; // 维度高度变化：丢弃不兼容数据
                }
                if (this.packedOptionsInitialized
                        && (chunk.allowOpenDoors() != this.packedAllowOpenDoors
                        || chunk.breakabilityCaptured() != this.packedBreakability)) {
                    continue;
                }
                this.cache.put(chunk);
                accepted++;
            }
            this.lastLoadMillis = System.currentTimeMillis();
            this.lastLoadedChunks = accepted;
            this.lastPersistenceError = "";
            if (accepted > 0) {
                LOGGER.info("[PathCache] loaded {} chunks (of {}) from {} in {} ms",
                        accepted, loaded.size(), file.getFileName(),
                        (System.nanoTime() - start) / 1_000_000.0D);
            }
            return accepted > 0;
        } catch (IOException | RuntimeException e) {
            this.lastPersistenceError = e.toString();
            LOGGER.warn("[PathCache] load failed ({}): {}", file.getFileName(), e.toString());
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 配置/统计/调试
    // ------------------------------------------------------------------

    public synchronized void setCaptureEnabled(boolean enabled) {
        this.captureEnabled = enabled;
    }

    public synchronized boolean isCaptureEnabled() {
        return this.captureEnabled;
    }

    public synchronized void setCaptureRadiusChunks(int radiusChunks) {
        this.captureRadiusChunks = Math.max(0, Math.min(16, radiusChunks));
    }

    public synchronized int getCaptureRadiusChunks() {
        return this.captureRadiusChunks;
    }

    public synchronized void setCaptureBudgetNanos(long budgetNanos) {
        this.captureBudgetNanos = Math.max(0L, budgetNanos);
    }

    public synchronized long getCaptureBudgetNanos() {
        return this.captureBudgetNanos;
    }

    public synchronized void setMaxChunksPerTick(int maxChunksPerTick) {
        this.maxChunksPerTick = Math.max(1, maxChunksPerTick);
    }

    public synchronized int getMaxChunksPerTick() {
        return this.maxChunksPerTick;
    }

    public synchronized void setViewCapture(int radiusChunks, long budgetNanos, int maxChunks) {
        this.viewRadiusChunks = Math.max(0, Math.min(16, radiusChunks));
        this.viewCaptureBudgetNanos = Math.max(0L, budgetNanos);
        this.viewMaxChunks = Math.max(0, maxChunks);
    }

    public synchronized void setCacheBudget(int maxChunks, long maxBytes) {
        this.cache.setBudget(maxChunks, maxBytes);
    }

    public synchronized void setAutoSaveIntervalMillis(long millis) {
        this.autoSaveIntervalMillis = Math.max(0L, millis);
    }

    /** 底层缓存（供统计/直接失效；不建议外部直接写入）。 */
    public synchronized PathChunkCache getCache() {
        return this.cache;
    }

    public synchronized String getCurrentSessionKey() {
        return this.sessionKey;
    }

    public synchronized int getCachedChunkCount() {
        return this.cache.size();
    }

    public synchronized long getCachedMemoryBytes() {
        return this.cache.memoryBytes();
    }

    public synchronized long getTotalChunksPacked() {
        return this.totalChunksPacked;
    }

    public synchronized long getTotalChunksSkipped() {
        return this.totalChunksSkipped;
    }

    public synchronized long getLastCaptureNanos() {
        return this.lastCaptureNanos;
    }

    public synchronized int getLastPackedCount() {
        return this.lastPackedCount;
    }

    public synchronized long getFailedPacks() {
        return this.failedPacks;
    }

    public synchronized long getLastSaveMillis() {
        return this.lastSaveMillis;
    }

    public synchronized long getLastLoadMillis() {
        return this.lastLoadMillis;
    }

    public synchronized int getLastLoadedChunks() {
        return this.lastLoadedChunks;
    }

    public synchronized int getLastSavedChunks() {
        return this.lastSavedChunks;
    }

    public synchronized String getLastPersistenceError() {
        return this.lastPersistenceError;
    }

    public synchronized int getSessionSwitchCount() {
        return this.sessionSwitchCount;
    }

    @Override
    public synchronized String toString() {
        return "WorldCacheService{session='" + this.sessionKey + "'"
                + ", chunks=" + this.cache.size()
                + ", exploredExtra=" + this.exploredExtra.size()
                + ", cache=" + this.cache
                + ", packed=" + this.totalChunksPacked
                + ", skipped=" + this.totalChunksSkipped
                + ", lastPacked=" + this.lastPackedCount
                + ", lastCaptureMs=" + (this.lastCaptureNanos / 1_000_000.0D)
                + ", failed=" + this.failedPacks
                + ", persistence=" + this.persistenceEnabled
                + ", lastSaved=" + this.lastSavedChunks
                + ", lastLoaded=" + this.lastLoadedChunks
                + ", sessions=" + this.sessionSwitchCount
                + (this.lastPersistenceError.isEmpty() ? "" : ", persistenceError='" + this.lastPersistenceError + "'")
                + "}";
    }
}
