package com.autobridge.path.world;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * 有界内存的区块寻路数据缓存（参考 Baritone {@code CachedWorld}/{@code CachedRegion} 的分层存储，
 * 但简化为“区块 → {@link PathChunkData}”的 LRU 表，不做 512x512 区域文件分片）。
 *
 * <p>容量同时受两个上限约束：区块数（{@link #getMaxChunks()}）与总内存估算字节数
 * （{@link #getMaxBytes()}）；超出时按访问顺序淘汰最久未访问的区块（{@link LinkedHashMap} accessOrder）。
 *
 * <p>线程安全：所有方法 {@code synchronized}。{@link #snapshot()} 返回一份不可变语义的引用拷贝，
 * 供 {@link CachedPathWorldView} 在后台搜索线程只读使用（副本本身不再被本缓存修改）。
 * 每个 {@link PathChunkData} 自身不可变，即使被淘汰也不影响已交给后台的视图。
 */
public final class PathChunkCache {

    /** 默认最多缓存 256 个区块（约几十 MB 量级，视区块非空段数量而定）。 */
    public static final int DEFAULT_MAX_CHUNKS = 256;

    /** 默认内存估算上限 48 MB。 */
    public static final long DEFAULT_MAX_BYTES = 48L * 1024L * 1024L;

    private final LinkedHashMap<Long, PathChunkData> chunks = new LinkedHashMap<>(64, 0.75F, true);

    private int maxChunks;
    private long maxBytes;

    private long memoryBytes;
    private long putCount;
    private long evictionCount;
    private long removedCount;

    public PathChunkCache() {
        this(DEFAULT_MAX_CHUNKS, DEFAULT_MAX_BYTES);
    }

    public PathChunkCache(int maxChunks, long maxBytes) {
        this.maxChunks = Math.max(1, maxChunks);
        this.maxBytes = Math.max(4096L, maxBytes);
    }

    /** 放入/更新一个区块数据；可能触发淘汰。返回被替换的旧数据（没有时为 null）。 */
    public synchronized PathChunkData put(PathChunkData data) {
        if (data == null) {
            return null;
        }
        PathChunkData previous = this.chunks.put(data.key(), data);
        if (previous != null) {
            this.memoryBytes -= previous.memoryBytes();
        }
        this.memoryBytes += data.memoryBytes();
        this.putCount++;
        evictToBudget();
        return previous;
    }

    /** 取得区块数据（命中会刷新 LRU 顺序）。 */
    public synchronized PathChunkData get(int chunkX, int chunkZ) {
        return this.chunks.get(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    /** 按原始缓存键取得区块数据（命中会刷新 LRU 顺序）。 */
    public synchronized PathChunkData getByKey(long key) {
        return this.chunks.get(key);
    }

    public synchronized boolean contains(int chunkX, int chunkZ) {
        return this.chunks.containsKey(PathChunkData.chunkKey(chunkX, chunkZ));
    }

    public synchronized PathChunkData remove(int chunkX, int chunkZ) {
        PathChunkData removed = this.chunks.remove(PathChunkData.chunkKey(chunkX, chunkZ));
        if (removed != null) {
            this.memoryBytes -= removed.memoryBytes();
            this.removedCount++;
        }
        return removed;
    }

    /** 清空全部缓存数据（会话切换/重置）。 */
    public synchronized void clear() {
        this.chunks.clear();
        this.memoryBytes = 0L;
    }

    public synchronized int size() {
        return this.chunks.size();
    }

    public synchronized boolean isEmpty() {
        return this.chunks.isEmpty();
    }

    public synchronized long memoryBytes() {
        return this.memoryBytes;
    }

    public synchronized int getMaxChunks() {
        return this.maxChunks;
    }

    public synchronized long getMaxBytes() {
        return this.maxBytes;
    }

    /** 调整预算；如果当前已超出新预算立即淘汰。 */
    public synchronized void setBudget(int maxChunks, long maxBytes) {
        this.maxChunks = Math.max(1, maxChunks);
        this.maxBytes = Math.max(4096L, maxBytes);
        evictToBudget();
    }

    public synchronized long getPutCount() {
        return this.putCount;
    }

    public synchronized long getEvictionCount() {
        return this.evictionCount;
    }

    public synchronized long getRemovedCount() {
        return this.removedCount;
    }

    /**
     * 返回一份当前缓存内容的拷贝（键 → 不可变区块数据）。调用方获得独立 map，可安全跨线程只读。
     */
    public synchronized Long2ObjectOpenHashMap<PathChunkData> snapshot() {
        Long2ObjectOpenHashMap<PathChunkData> copy = new Long2ObjectOpenHashMap<>(Math.max(16, this.chunks.size()));
        for (Map.Entry<Long, PathChunkData> entry : this.chunks.entrySet()) {
            copy.put(entry.getKey().longValue(), entry.getValue());
        }
        return copy;
    }

    /** 返回当前全部区块数据的列表拷贝（用于持久化/调试）。 */
    public synchronized List<PathChunkData> valuesSnapshot() {
        return new ArrayList<>(this.chunks.values());
    }

    private void evictToBudget() {
        if (this.chunks.size() <= this.maxChunks && this.memoryBytes <= this.maxBytes) {
            return;
        }
        Iterator<Map.Entry<Long, PathChunkData>> iterator = this.chunks.entrySet().iterator();
        while (iterator.hasNext() && (this.chunks.size() > this.maxChunks || this.memoryBytes > this.maxBytes)) {
            Map.Entry<Long, PathChunkData> oldest = iterator.next();
            iterator.remove();
            this.memoryBytes -= oldest.getValue().memoryBytes();
            this.evictionCount++;
        }
        if (this.memoryBytes < 0L) {
            this.memoryBytes = 0L;
        }
    }

    @Override
    public synchronized String toString() {
        return "PathChunkCache{chunks=" + this.chunks.size() + "/" + this.maxChunks
                + ", mb=" + String.format("%.2f", this.memoryBytes / (1024.0D * 1024.0D))
                + "/" + String.format("%.2f", this.maxBytes / (1024.0D * 1024.0D))
                + ", puts=" + this.putCount + ", evictions=" + this.evictionCount + "}";
    }
}
