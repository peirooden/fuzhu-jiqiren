package com.autobridge.path.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.process.ChunkExplorationView;
/**
 * 基于“缓存区块数据快照”的 {@link PathWorldView}：优先返回 {@link PathChunkData} 中已捕获的区块分类数据，
 * 未缓存/未加载的区块一律按不可通行、不可站立、不可破坏处理（所有谓词 {@code false} / {@code -1}）。
 *
 * <p><b>线程契约</b>：构造时接收一份独立的区块数据 map（{@link PathChunkCache#snapshot()} 的拷贝），
 * 之后本对象不再被修改，也不持有 {@code ClientWorld}/{@code ClientPlayerEntity} 引用；所有查询都是纯数组读，
 * 可安全交给后台搜索线程（{@link com.autobridge.path.AsyncPathSearch}）。
 *
 * <p>语义与 {@code PathSnapshotWorldView}/{@code ClientPathWorldView} 一致（同一套 {@link PathChunkData} 标志位），
 * 区别：
 * <ul>
 *   <li>覆盖范围不再局限于一次主线程捕获的矩形区域，而是缓存里所有已探索区块（长距离视图，区块间自然连通，
 *       未缓存的区块形成“墙”）；</li>
 *   <li>不保存逐格挖掘代价：{@link #getBreakCost} 对可破坏格返回接口默认基础值
 *       {@link ActionCosts#BREAK_BLOCK_COST}；精确耗时应通过 {@code CalculationContext} 或实时快照视图获取；
 *       灵魂沙、岩浆块位与可直走楼梯信息随区块数据一起持久化；</li>
 *   <li>缓存数据是捕获时刻的切片：之后的方块变化需由 {@code WorldCacheService.invalidateChunk} 失效并重捕。</li>
 * </ul>
 */
public final class CachedPathWorldView implements PathWorldView, ChunkExplorationView {

    /** 无逐格代价时 {@link #getBreakCost} 的兜底值（与 PathWorldView 默认实现一致）。 */
    private static final double DEFAULT_BREAK_COST = ActionCosts.BREAK_BLOCK_COST;

    private final Long2ObjectOpenHashMap<PathChunkData> chunks;
    private final int bottomY;
    private final int height;
    private final boolean allowOpenDoors;
    private final long approximateMemoryBytes;

    private CachedPathWorldView(Long2ObjectOpenHashMap<PathChunkData> chunks,
                                int bottomY, int height, boolean allowOpenDoors) {
        this.chunks = chunks;
        this.bottomY = bottomY;
        this.height = height;
        this.allowOpenDoors = allowOpenDoors;
        long bytes = 128L;
        for (PathChunkData chunk : chunks.values()) {
            if (chunk != null) {
                bytes += chunk.memoryBytes();
            }
        }
        this.approximateMemoryBytes = bytes;
    }

    /**
     * 由缓存当前内容构造不可变视图（内部取 {@link PathChunkCache#snapshot()} 拷贝，之后缓存变化不影响本视图）。
     */
    public static CachedPathWorldView fromCache(PathChunkCache cache, int bottomY, int height,
                                                boolean allowOpenDoors) {
        if (cache == null) {
            throw new NullPointerException("cache");
        }
        return new CachedPathWorldView(cache.snapshot(), bottomY, height, allowOpenDoors);
    }

    /**
     * 由给定区块数据 map 构造视图（构造时复制 map，调用方之后修改原 map 不影响本视图）。
     */
    public static CachedPathWorldView ofChunks(Long2ObjectOpenHashMap<PathChunkData> chunks,
                                               int bottomY, int height, boolean allowOpenDoors) {
        if (chunks == null) {
            throw new NullPointerException("chunks");
        }
        return new CachedPathWorldView(new Long2ObjectOpenHashMap<>(chunks), bottomY, height, allowOpenDoors);
    }

    // ------------------------------------------------------------------
    // PathWorldView
    // ------------------------------------------------------------------

    @Override
    public boolean isPassable(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isPassableLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isWalkableOn(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isWalkableOnLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isFullyPassable(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isFullyPassableLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isReplaceable(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isReplaceableLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isBreakable(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isBreakableLocal(x & 15, y, z & 15);
    }

    @Override
    public double getBreakCost(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        if (chunk == null || !chunk.isBreakableLocal(x & 15, y, z & 15)) {
            return -1.0D;
        }
        return DEFAULT_BREAK_COST;
    }

    @Override
    public boolean isWater(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isWaterLocal(x & 15, y, z & 15);
    }

    @Override
    public int doorAxis(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk == null ? 0 : chunk.doorAxisLocal(x & 15, y, z & 15);
    }

    @Override
    public int surfaceOffset16(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk == null ? 0 : chunk.surfaceOffset16Local(x & 15, y, z & 15);
    }

    @Override
    public boolean isClimbable(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isClimbableLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isSoulSand(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isSoulSandLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isMagmaBlock(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isMagmaBlockLocal(x & 15, y, z & 15);
    }

    @Override
    public boolean isStairWalkUp(int x, int y, int z, int stepX, int stepZ) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isStairWalkUpLocal(x & 15, y, z & 15, stepX, stepZ);
    }

    @Override
    public boolean isWaterSurface(int x, int y, int z) {
        PathChunkData chunk = chunkAt(x, y, z);
        return chunk != null && chunk.isWaterSurfaceLocal(x & 15, y, z & 15);
    }

    @Override
    public int surfaceFeetY(int x, int z) {
        PathChunkData chunk = this.chunks.get(PathChunkData.chunkKey(x >> 4, z >> 4));
        return chunk == null ? SURFACE_UNKNOWN : chunk.surfaceFeetYLocal(x & 15, z & 15);
    }

    @Override
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        return this.chunks.containsKey(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    @Override
    public int getBottomY() {
        return this.bottomY;
    }

    @Override
    public int getHeight() {
        return this.height;
    }

    // ------------------------------------------------------------------
    // 统计 / 调试
    // ------------------------------------------------------------------

    /** 视图可寻路的区块即已捕获/已探索区块。 */
    @Override
    public boolean isChunkExplored(int chunkX, int chunkZ) {
        return isChunkLoaded(chunkX, chunkZ);
    }

    /** 缓存中的已加载区块数量（视图可寻路的区块数）。 */
    public int getLoadedChunkCount() {
        return this.chunks.size();
    }

    /** 是否包含指定区块。 */
    public boolean containsChunk(int chunkX, int chunkZ) {
        return this.chunks.containsKey(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    /** 取得区块数据（调试/扫描用；返回不可变对象，不存在时为 {@code null}）。 */
    public PathChunkData getChunk(int chunkX, int chunkZ) {
        return this.chunks.get(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    /** 视图自身是否配置为允许开门（数据里实际标记以各 {@link PathChunkData#allowOpenDoors()} 为准）。 */
    public boolean isAllowOpenDoors() {
        return this.allowOpenDoors;
    }

    /** 视图占用的内存估算（字节，含共享的区块数据本体）。 */
    public long getApproximateMemoryBytes() {
        return this.approximateMemoryBytes;
    }

    private PathChunkData chunkAt(int x, int y, int z) {
        if (y < this.bottomY || y >= this.bottomY + this.height) {
            return null;
        }
        return this.chunks.get(PathChunkData.chunkKey(x >> 4, z >> 4));
    }

    @Override
    public String toString() {
        return "CachedPathWorldView{chunks=" + this.chunks.size()
                + ", y=[" + this.bottomY + "," + (this.bottomY + this.height) + ")"
                + ", allowOpenDoors=" + this.allowOpenDoors
                + ", bytes=" + this.approximateMemoryBytes + "}";
    }
}
