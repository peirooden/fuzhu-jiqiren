package com.autobridge.path.view;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.model.SurfaceNavigation;
/**
 * {@link PathWorldView} 的客户端实现，包装一个 {@link ClientWorld}，只允许在主线程使用。
 *
 * <p>内部复用一个 {@link BlockPos.Mutable} 查询方块状态以避免逐格分配对象。
 * 查询时会先判断区块是否加载以及 y 是否在世界高度内，未加载区块一律视为不可通行/不可站立，
 * 避免把客户端未加载区块的“空气”误当成可走区域。
 *
 * <p>具体的方块分类（可通过/可站立的细节、门与活板门、台阶/地毯/雪层、挖掘耗时等）
 * 全部委托给 {@link PathBlockRules}（近似 Baritone 的障碍处理）：
 * <ul>
 *   <li>{@link #isPassable} → {@link PathBlockRules#canWalkThrough}（受 {@code allowOpenDoors} 影响）；</li>
 *   <li>{@link #isWalkableOn} → {@link PathBlockRules#canWalkOn}；</li>
 *   <li>{@link #isFullyPassable} → {@link PathBlockRules#canFullyPassThrough}；</li>
 *   <li>{@link #isReplaceable} → 原版 {@link BlockState#isReplaceable()}；</li>
 *   <li>{@link #isBreakable} → {@link PathBlockRules#canBreak}；</li>
 *   <li>{@link #getBreakCost} → {@link PathBlockRules#breakCostTicks}（挖掘耗时 + 切换工具 + 耐久 + 掉落物；玩家为 {@code null} 时用硬度近似）；</li>
 *   <li>{@link #isWater} → {@link PathBlockRules#isWater(BlockState)}。</li>
 * </ul>
 *
 * <p><b>逐坐标缓存（性能）</b>：A* 在同一次搜索中会对同一坐标反复调用上述判定方法，
 * 因此本类用 fastutil 的原始类型 map（{@code long → byte/double}）为每个方法各维护一份
 * <b>实例级缓存</b>：键是把 (x, y, z) 打包成的 {@code long}，值是上次算出的布尔/代价结果。
 * 缓存的生命周期与视图实例相同——{@code PathController} 会为每次 {@link com.autobridge.path.search.PathSearch} 新建一个
 * {@code ClientPathWorldView}，所以整份缓存相当于“搜索开始时的一份世界快照”：
 * <ul>
 *   <li>{@code allowOpenDoors} 在构造后固定不变，因此 {@link #isPassable} 的结果可安全缓存；</li>
 *   <li>{@link #getBreakCost} 依赖当前玩家及其工具/背包（{@code player} 在构造时固定），
 *       结果只在本次搜索内有效；</li>
 *   <li>同一次搜索期间若世界被真正修改（例如执行层放置/挖掉了方块），已缓存的格子仍返回旧值。
 *       这是有意的取舍：寻路本身就是基于一份世界快照做离线搜索；</li>
 *   <li>缓存<b>没有同步</b>、<b>不是线程安全</b>的，只能在主线程读写，且不应跨视图/跨搜索复用；</li>
 *   <li>越界（y 不在 [bottomY, bottomY+height) 内）的坐标直接返回 false / -1，不写入缓存；
 *       未加载区块的坐标同样不写入缓存（区块可能在搜索期间才加载，缓存 false 会让视图“看不见”
 *       新加载的区块）；</li>
 *   <li>{@link #isChunkLoaded} 每次实时查询区块管理器，不走缓存。</li>
 * </ul>
 * 这里不额外缓存 {@link BlockState}：{@link PathBlockRules} 的坐标重载内部都会重新
 * {@code world.getBlockState(pos)}，缓存状态对象并不能减少规则内部的状态读取。
 */
public final class ClientPathWorldView implements PathWorldView {

    /** 布尔缓存的三态值：未命中（同时也是 fastutil 的默认返回值）。 */
    private static final byte CACHE_MISS = 0;
    /** 布尔缓存的三态值：已计算，结果为 {@code false}。 */
    private static final byte CACHE_FALSE = 1;
    /** 布尔缓存的三态值：已计算，结果为 {@code true}。 */
    private static final byte CACHE_TRUE = 2;
    /** {@link #getBreakCost} 缓存未命中的哨兵值（合法结果只可能是 -1 或有限正数，永不为 NaN）。 */
    private static final double BREAK_COST_MISS = Double.NaN;

    private final ClientWorld world;
    /** 用于估算挖掘耗时的玩家；可为 {@code null}（无工具信息，用硬度近似）。 */
    private final ClientPlayerEntity player;
    /** 是否把木门/栅栏门视为可通过（执行层负责开门）。 */
    private final boolean allowOpenDoors;
    private final BlockPos.Mutable cursor = new BlockPos.Mutable();
    private final int bottomY;
    private final int height;

    // ---- 逐坐标结果缓存（实例级、仅主线程、生命周期 = 一次搜索） ----
    private final Long2ByteOpenHashMap passableCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap walkableOnCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap fullyPassableCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap replaceableCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap breakableCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap waterCache = new Long2ByteOpenHashMap();
    private final Long2ByteOpenHashMap climbableCache = new Long2ByteOpenHashMap();
    private final Long2DoubleOpenHashMap breakCostCache = new Long2DoubleOpenHashMap();
    /** 每列地表脚位缓存（键 = (x,z) 打包）；哨兵用 {@link #SURFACE_CACHE_MISS} 区分未命中。 */
    private final Long2IntOpenHashMap surfaceCache = new Long2IntOpenHashMap();
    private final BlockPos.Mutable surfaceCursor = new BlockPos.Mutable();
    private static final int SURFACE_CACHE_MISS = Integer.MIN_VALUE + 1;

    /**
     * 旧构造：无玩家信息、允许开门（与 {@code new ClientPathWorldView(world, null, true)} 等价）。
     */
    public ClientPathWorldView(ClientWorld world) {
        this(world, null, true);
    }

    /**
     * 带玩家信息的构造：允许开门；{@code player} 用于按工具估算挖掘耗时，可为 {@code null}。
     */
    public ClientPathWorldView(ClientWorld world, ClientPlayerEntity player) {
        this(world, player, true);
    }

    /**
     * 完整构造。
     *
     * @param world           被包装的客户端世界（非空）
     * @param player          用于估算挖掘耗时的玩家，可为 {@code null}
     * @param allowOpenDoors  是否把木门/栅栏门视为可通过
     */
    public ClientPathWorldView(ClientWorld world, ClientPlayerEntity player, boolean allowOpenDoors) {
        if (world == null) {
            throw new NullPointerException("world");
        }
        this.world = world;
        this.player = player;
        this.allowOpenDoors = allowOpenDoors;
        this.bottomY = world.getBottomY();
        this.height = world.getHeight();
        // 挖掘代价缓存的“未命中”用 NaN 表示（fastutil 默认返回 0.0，而 0.0 不是合法的挖掘代价）。
        this.breakCostCache.defaultReturnValue(BREAK_COST_MISS);
        this.surfaceCache.defaultReturnValue(SURFACE_CACHE_MISS);
    }

    @Override
    public int surfaceFeetY(int x, int z) {
        if (!isColumnLoaded(x, z)) {
            return SURFACE_UNKNOWN;
        }
        long key = (((long) (x & 0x3FFFFFF)) << 26) | (z & 0x3FFFFFF);
        int cached = this.surfaceCache.get(key);
        if (cached != SURFACE_CACHE_MISS) {
            return cached;
        }
        int result = SURFACE_UNKNOWN;
        if (this.world.getChunkManager().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) instanceof WorldChunk chunk) {
            result = SurfaceNavigation.computeColumnSurface(this.world, chunk, x, z, this.surfaceCursor);
        }
        this.surfaceCache.put(key, result);
        return result;
    }

    /**
     * 取得被包装的世界（仅主线程使用）。
     */
    public ClientWorld getWorld() {
        return this.world;
    }

    @Override
    public boolean isPassable(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.passableCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.canWalkThrough(this.world, this.cursor, this.allowOpenDoors);
        this.passableCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isWalkableOn(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.walkableOnCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.canWalkOn(this.world, this.cursor);
        this.walkableOnCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isFullyPassable(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.fullyPassableCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.canFullyPassThrough(this.world, this.cursor);
        this.fullyPassableCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isReplaceable(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.replaceableCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        BlockState state = this.world.getBlockState(this.cursor);
        // 空气（原版 replaceable 通常为真，这里显式兜底）与水/草/花等 replaceable 方块为真，其余为假。
        boolean result = state.isAir() || state.isReplaceable();
        this.replaceableCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isBreakable(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.breakableCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.canBreak(this.world, this.cursor);
        this.breakableCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public double getBreakCost(int x, int y, int z) {
        if (!inHeight(y)) {
            return -1.0D;
        }
        long key = packPosition(x, y, z);
        double cached = this.breakCostCache.get(key);
        if (!Double.isNaN(cached)) {
            return cached;
        }
        if (!isColumnLoaded(x, z)) {
            return -1.0D;
        }
        this.cursor.set(x, y, z);
        double result = PathBlockRules.breakCostTicks(this.player, this.world, this.cursor);
        this.breakCostCache.put(key, result);
        return result;
    }

    @Override
    public boolean isWater(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.waterCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.isWater(this.world.getBlockState(this.cursor));
        this.waterCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isLava(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        return PathBlockRules.isLava(this.world.getBlockState(this.cursor));
    }

    @Override
    public boolean isFluidSource(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        var fluid = this.world.getBlockState(this.cursor).getFluidState();
        return !fluid.isEmpty() && fluid.isStill();
    }

    @Override
    public int doorAxis(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return 0;
        }
        this.cursor.set(x, y, z);
        return PathBlockRules.doorAxis(this.world.getBlockState(this.cursor));
    }

    @Override
    public int surfaceOffset16(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return 0;
        }
        this.cursor.set(x, y, z);
        BlockState state = this.world.getBlockState(this.cursor);
        return PathBlockRules.surfaceOffset16(this.world, this.cursor, state);
    }

    @Override
    public boolean isClimbable(int x, int y, int z) {
        if (!inHeight(y)) {
            return false;
        }
        long key = packPosition(x, y, z);
        byte cached = this.climbableCache.get(key);
        if (cached != CACHE_MISS) {
            return cached == CACHE_TRUE;
        }
        if (!isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        boolean result = PathBlockRules.isClimbable(this.world.getBlockState(this.cursor));
        this.climbableCache.put(key, result ? CACHE_TRUE : CACHE_FALSE);
        return result;
    }

    @Override
    public boolean isSoulSand(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        return PathBlockRules.isSoulSand(this.world.getBlockState(this.cursor));
    }

    @Override
    public boolean isStairWalkUp(int x, int y, int z, int stepX, int stepZ) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        return PathBlockRules.isStairWalkUp(this.world.getBlockState(this.cursor), stepX, stepZ);
    }

    @Override
    public boolean isMagmaBlock(int x, int y, int z) {
        if (!inHeight(y) || !isColumnLoaded(x, z)) {
            return false;
        }
        this.cursor.set(x, y, z);
        return PathBlockRules.isMagmaBlock(this.world.getBlockState(this.cursor));
    }

    @Override
    public boolean isWaterSurface(int x, int y, int z) {
        return isWater(x, y, z) && !isWater(x, y + 1, z);
    }

    @Override
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        // ClientChunkManager（继承 ChunkManager）的 isChunkLoaded 等价于 getChunk(x, z, FULL, false) != null
        // 区块加载状态可能在搜索期间变化，且该查询本身开销较低，因此这里不做缓存（保持原来的逐次实时查询）。
        return this.world.getChunkManager().isChunkLoaded(chunkX, chunkZ);
    }

    @Override
    public int getBottomY() {
        return this.bottomY;
    }

    @Override
    public int getHeight() {
        return this.height;
    }

    private boolean inHeight(int y) {
        return y >= this.bottomY && y < this.bottomY + this.height;
    }

    private boolean isColumnLoaded(int x, int z) {
        return this.world.getChunkManager().isChunkLoaded(x >> 4, z >> 4);
    }

    /**
     * 把整数方块坐标打包成 {@code long}，作为各缓存 map 的键。
     *
     * <p>位布局与原版 {@code BlockPos.asLong} 一致：x 占 26 位（低 38..63）、y 占 12 位（26..37）、
     * z 占 26 位（0..25）。26 位有符号范围覆盖 ±33,554,431（远超原版世界边界 ±30,000,000），
     * 12 位覆盖 y∈[-2048, 2047]（远超 1.21.1 的主世界高度 [-64, 319]）。
     * 这里手写位运算而不调用 {@code BlockPos.asLong}，以避免依赖不同 Yarn 版本的可见性差异。
     */
    private static long packPosition(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (long) (z & 0x3FFFFFF);
    }
}
