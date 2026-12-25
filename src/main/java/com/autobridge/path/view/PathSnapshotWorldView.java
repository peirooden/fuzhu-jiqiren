package com.autobridge.path.view;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.model.SurfaceNavigation;
/**
 * 基于“拍扁的分类快照”的 {@link PathWorldView} 实现：在主线程一次性把一片有限区域的方块信息
 * 压缩成原始类型数组，之后所有查询都只读这些数组，<b>完全不触碰 {@link ClientWorld}</b>，
 * 因此可以被寻路工作线程（{@link com.autobridge.path.search.AsyncPathSearch} 的后台线程）安全调用。
 *
 * <h2>为什么需要这份快照（对照 Baritone 的异步寻路）</h2>
 * <p>Baritone 把 A* 放在独立线程里跑（{@code AbstractNodeCostSearch.calculate} 在
 * {@code PathingBehavior} 派生的工作线程上执行），工作线程访问世界的方式是
 * {@code BlockStateInterface}：它持有一份 {@code ClientChunkCache.createThreadSafeCopy()}
 * （Baritone 通过 mixin/accessor 实现），并在 {@code get0} 里带一个 16 位槽位的逐坐标缓存，
 * 同时在 {@code CalculationContext} 里用 {@code PrecomputedData} 把“方块状态 →
 * canWalkThrough/canWalkOn/fullyPassable/canPlaceAgainst/neverBreak”的判定结果
 * 按 BlockState 注册表下标预先算成 bit 掩码表，避免每次移动都重新走一遍 {@code instanceof} 链。
 *
 * <p>本模组没有（也不打算引入）对 {@code ClientChunkCache} 的访问器 mixin，而
 * {@link ClientPathWorldView} 直接读 {@link ClientWorld}（客户端世界只能在主线程访问）。
 * 因此这里采用另一种等效方案：<b>在主线程“捕获”快照</b>——
 * <ol>
 *   <li>按区块遍历目标区域（默认以玩家所在区块为中心，半径 {@link Options#radiusChunks()} 个区块）；</li>
 *   <li>逐格取 {@link BlockState}（走 {@link ChunkSection#getBlockState}，不分配 BlockPos，
 *       空区块段直接整段跳过，对应 Baritone 的 {@code getFromChunk}/{@code hasOnlyAir()} 快路径）；</li>
 *   <li>把 {@link PathWorldView} 的全部谓词（可通过/可站立/完全可通过/可替换/可破坏/水/可攀爬）
 *       用 {@link PathBlockRules} <b>当场判定成一组标志位</b>，写入 {@code byte[] flags}；
 *       其中“与位置无关”的部分按 {@link BlockState} 缓存（相当于 PrecomputedData 的掩码表思路）；</li>
 *   <li>“与位置相关”的部分（{@link PathBlockRules#canBreak} 的“正上方坠落方块”“相邻格含流体”两条安全规则）
 *       用一份临时的邻格辅助位数组在捕获期内完成判定，然后把结果固化进 {@code flags}；</li>
 *   <li>把每格的挖掘代价（{@link PathBlockRules#breakCostTicks}）按状态求值后写入 {@code float[] breakCosts}。</li>
 * </ol>
 *
 * <h2>线程契约（非常重要）</h2>
 * <ul>
 *   <li>{@link #capture} 及其所有重载<b>只能在主线程（客户端线程）调用</b>，因为它读
 *       {@link ClientWorld}、{@code ChunkSection} 与玩家背包；</li>
 *   <li>构造完成后对象<b>不可变</b>（所有字段 final，数组在构造函数返回前写满并施加掩码清理），
 *       因此只要有正规的安全发布（把引用交给 {@link com.autobridge.path.search.AsyncPathSearch}，它内部用 volatile/锁发布），
 *       任意线程调用任何 {@link PathWorldView} 查询方法都不会有数据竞争，也不需要加锁；</li>
 *   <li>不要在捕获完成后继续持有并改写内部数组（类里也没有暴露任何写接口）；</li>
 *   <li>快照是“搜索开始时世界的一份只读切片”：捕获之后世界里发生的方块变化不会反映到快照里，
 *       反之快照里的判定也不会影响世界。这与 Baritone 的“寻路基于一份世界快照离线搜索”是同一取舍；</li>
 *   <li>快照之外（坐标越界）或捕获时未加载的区块，一律按“不可通行/不可站立/不可破坏”处理，
 *       即所有谓词返回 {@code false}，{@link #getBreakCost} 返回 {@code -1}。
 *       这一点会被 {@link com.autobridge.path.search.PathSearch} 的 {@code isColumnLoaded} 检查用到：搜索自然被限制在已捕获的区域内。</li>
 * </ul>
 *
 * <h2>语义与 {@link ClientPathWorldView} 的对应关系</h2>
 * <p>捕获时逐格调用的规则与 {@link ClientPathWorldView} 完全一致（同一个 {@link PathBlockRules}），
 * 唯一的系统性差异是：位置相关的方块碰撞盒（栅栏/墙/玻璃板的连接形状、脚手架等）在捕获时按
 * “该状态第一次出现的位置”求值，然后复用到同状态的所有格子。对 {@link PathBlockRules} 的判定而言
 * 这不会改变结论（这些方块无论连接方向都既不可通过也不可站立、且不完全可穿过），属于可接受的近似。
 *
 * <h2>内存</h2>
 * <p>内存与“区域体积”成正比且<b>有硬上限</b>：
 * {@code 2 bytes/格}（标志位 + 门轴/表面偏移/灵魂沙/岩浆块位）+ 可选 {@code 0.5 bytes/格}（可直走楼梯朝向，仅当区域内存在楼梯时分配）
 * + 可选 {@code 4 bytes/格}（挖掘代价）+ {@code 1 byte/区块列}（加载位）。
 * 默认参数（半径 3 区块、上下各 24 格再加 1 层）在 1.21.1 主世界上约占用 0.6 MB（不含代价数组 2.4 MB）。
 * 区域总格数超过 {@link #MAX_CELLS} 时直接抛 {@link IllegalArgumentException}，避免误传大半径把内存撑爆。
 */
public final class PathSnapshotWorldView implements PathWorldView {

    // ------------------------------------------------------------------
    // 每格标志位（byte 的 8 位刚好够用）
    // ------------------------------------------------------------------

    /** 脚/身体可占据该格（{@link PathBlockRules#canWalkThrough}）。 */
    private static final int FLAG_PASSABLE = 1;
    /** 可站在该格上方（{@link PathBlockRules#canWalkOn}）。 */
    private static final int FLAG_WALKABLE_ON = 1 << 1;
    /** 完全可穿过（{@link PathBlockRules#canFullyPassThrough}）。 */
    private static final int FLAG_FULLY_PASSABLE = 1 << 2;
    /** 可被放置的方块替换（空气/原版 replaceable）。 */
    private static final int FLAG_REPLACEABLE = 1 << 3;
    /** 可被挖掉（含相邻流体/上方坠落方块等位置相关安全检查）。 */
    private static final int FLAG_BREAKABLE = 1 << 4;
    /** 含水（流体属于 {@code FluidTags.WATER}，含含水方块）。 */
    private static final int FLAG_WATER = 1 << 5;
    /** 可攀爬（梯子/藤蔓/脚手架等）。 */
    private static final int FLAG_CLIMBABLE = 1 << 6;
    /**
     * 捕获期内部位：仅表示“该方块状态本身满足可破坏的无位置前提”，
     * 捕获结束时会被统一清除，不属于对外语义。
     */
    private static final int FLAG_BREAK_CANDIDATE = 1 << 7;

    /** 捕获期临时辅助位：该格含非空流体状态（水/岩浆/流水/含水方块）。 */
    private static final byte AUX_FLUID = 1;
    /** 捕获期临时辅助位：该格是坠落方块（{@link FallingBlock}）。 */
    private static final byte AUX_FALLING = 1 << 1;

    /** {@link #doorAxes} 字节的 bit 2（原本空闲）：该格是灵魂沙。 */
    private static final int DOOR_AXIS_SOUL_SAND = 1 << 2;

    /** {@link #doorAxes} 字节的 bit 7（原本空闲）：该格是岩浆块（供 isMagmaBlock 查询）。 */
    private static final int DOOR_AXIS_MAGMA_BLOCK = 1 << 7;

    /** 可选挖掘代价：无法计算/不可破坏时的哨兵（{@code float} 数组默认值 0 表示“没有值”）。 */
    private static final float NO_BREAK_COST = 0.0F;

    /** 无工具信息时 {@link #getBreakCost} 的兜底值（与 {@link PathWorldView} 的默认实现一致）。 */
    private static final double DEFAULT_BREAK_COST = ActionCosts.BREAK_BLOCK_COST;

    /** 允许的最大水平半径（区块数）：再大就会显著拖慢主线程捕获。 */
    public static final int MAX_RADIUS_CHUNKS = 8;

    /** 区域格数硬上限（约 4.2M 格 → 标志位 4 MB）。 */
    public static final int MAX_CELLS = 4 << 20;

    /** 默认向下捕获的层数。 */
    public static final int DEFAULT_Y_BELOW = 24;

    /** 默认向上捕获的层数。 */
    public static final int DEFAULT_Y_ABOVE = 24;

    /**
     * 额外向上捕获的层数：{@link #isWaterSurface(int, int, int)} 需要查询 {@code y + 1}，
     * 多抓一层就能让请求范围内所有格子的“水面判定”都是精确的。
     */
    private static final int EXTRA_WATER_LEVEL = 1;

    /**
     * 捕获参数。
     *
     * @param radiusChunks        水平半径（区块数，0 表示只捕获所在的那 1 个区块；会被夹到 [0, {@link #MAX_RADIUS_CHUNKS}]）
     * @param yBelow              中心 Y 向下捕获的层数
     * @param yAbove              中心 Y 向上捕获的层数（实现会额外再抓 1 层用于水面判定）
     * @param allowOpenDoors      是否把木门/栅栏门视为可通过（必须与 {@link com.autobridge.path.search.PathSearch} 用的语义一致）
     * @param captureBreakability 是否捕获“可破坏”判定；若搜索 {@code allowBreak == false} 可以关掉，
     *                            这样每条路径上的方块都不用做邻格安全检查，捕获明显更快
     * @param captureBreakCosts   是否捕获逐格挖掘代价（关闭时 {@link #getBreakCost} 对可破坏格返回接口默认值）
     */
    public record Options(int radiusChunks,
                          int yBelow,
                          int yAbove,
                          boolean allowOpenDoors,
                          boolean captureBreakability,
                          boolean captureBreakCosts) {

        public Options {
            radiusChunks = Math.max(0, Math.min(MAX_RADIUS_CHUNKS, radiusChunks));
            yBelow = Math.max(0, Math.min(256, yBelow));
            yAbove = Math.max(0, Math.min(256, yAbove));
            // 挖掘代价依赖可破坏判定，打开代价就必须打开可破坏捕获。
            captureBreakability = captureBreakability || captureBreakCosts;
        }

        /**
         * 默认参数：上下各 {@value #DEFAULT_Y_BELOW}/{@value #DEFAULT_Y_ABOVE} 层，
         * 完整捕获可破坏性与挖掘代价。
         */
        public static Options defaults(int radiusChunks, boolean allowOpenDoors) {
            return new Options(radiusChunks, DEFAULT_Y_BELOW, DEFAULT_Y_ABOVE, allowOpenDoors, true, true);
        }

        /**
         * “只走不挖”参数：不捕获可破坏性（{@link #isBreakable} 恒为 {@code false}，
         * {@link #getBreakCost} 恒为 {@code -1}），捕获最快。
         * 只能配合 {@code allowBreak == false} 的 {@link com.autobridge.path.search.PathSearch} 使用。
         */
        public static Options walkingOnly(int radiusChunks, boolean allowOpenDoors) {
            return new Options(radiusChunks, DEFAULT_Y_BELOW, DEFAULT_Y_ABOVE, allowOpenDoors, false, false);
        }

        public Options withVerticalRange(int yBelow, int yAbove) {
            return new Options(this.radiusChunks, yBelow, yAbove, this.allowOpenDoors,
                    this.captureBreakability, this.captureBreakCosts);
        }

        public Options withAllowOpenDoors(boolean allowOpenDoors) {
            return new Options(this.radiusChunks, this.yBelow, this.yAbove, allowOpenDoors,
                    this.captureBreakability, this.captureBreakCosts);
        }
    }

    // ------------------------------------------------------------------
    // 元数据（全部 final，构造后不可变）
    // ------------------------------------------------------------------

    private final int bottomY;
    private final int height;

    private final int centerX;
    private final int centerY;
    private final int centerZ;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;

    private final int chunkMinX;
    private final int chunkMinZ;
    private final int chunkSizeX;
    private final int chunkSizeZ;

    /** 每列地表脚位数组（索引 {@code (z - minZ) * sizeX + (x - minX)}，未知为 SURFACE_UNKNOWN）。 */
    private final int[] surfaceFeetY;

    private final boolean allowOpenDoors;
    private final boolean breakabilityCaptured;
    private final boolean breakCostsCaptured;

    /** 逐格标志位，索引见 {@link #indexOf(int, int, int)}；越界/未加载格保持 0（全部谓词为 false）。 */
    private final byte[] flags;
    private final byte[] doorAxes;
    /**
     * 逐格“可直走楼梯”朝向编码（{@link PathBlockRules#stairWalkUpCode}，每格 4 bit，两格打包进一个字节）；
     * 区域内没有任何可直走楼梯时为 {@code null}，查询返回 {@code false}。
     */
    private final byte[] stairCodes;
    /** 逐格挖掘代价（仅当 {@code captureBreakCosts} 且可破坏时非 0）；可为 {@code null}。 */
    private final float[] breakCosts;
    /** 每个区块列是否在捕获时已加载（索引 = (cz - chunkMinZ) * chunkSizeX + (cx - chunkMinX)）。 */
    private final boolean[] loadedChunks;

    private final int loadedChunkCount;
    private final boolean successful;
    private final String failureReason;
    private final long captureNanos;

    // ------------------------------------------------------------------
    // 工厂方法（主线程调用）
    // ------------------------------------------------------------------

    /**
     * 按默认垂直范围捕获快照。
     *
     * <p>典型用法（主线程，例如 {@code PathController} 提交异步搜索前）：
     * <pre>{@code
     * // 1) 主线程：捕获玩家周围 3 个区块的快照（默认上下各 24 层 + 1 层水面判定余量）
     * PathSnapshotWorldView snapshot = PathSnapshotWorldView.capture(
     *         client.world, client.player,
     *         player.getBlockX(), player.getBlockY(), player.getBlockZ(),
     *         3, true);
     * if (!snapshot.isSuccessful()) {
     *     // 区域内没有任何已加载区块：直接放弃本次寻路
     *     return;
     * }
     * // 2) 主线程：用快照视图构造搜索（PathSearch 只用 PathWorldView 接口，不碰世界）
     * PathSearch search = new PathSearch(snapshot, startPos, new GoalXZ(tx, tz),
     *         PurePathSearch.Options.defaults(), null, (BlockPos) null, 500L, 2000L);
     * // 3) 交给后台线程推进，主线程只轮询结果
     * asyncSearch.submit(search, 2_000_000L);
     * }</pre>
     *
     * @param world          客户端世界（仅主线程）
     * @param player         玩家（用于按工具估算挖掘耗时；可为 {@code null}，此时按硬度近似）
     * @param centerX        捕获中心 x（一般取玩家脚所在方块坐标）
     * @param centerY        捕获中心 y
     * @param centerZ        捕获中心 z
     * @param radiusChunks   水平半径（区块数），会被夹到 [0, {@link #MAX_RADIUS_CHUNKS}]
     * @param allowOpenDoors 是否把木门/栅栏门视为可通过
     * @return 捕获好的不可变快照（可能 {@link #isSuccessful()} 为 {@code false}）
     */
    public static PathSnapshotWorldView capture(ClientWorld world, ClientPlayerEntity player,
                                                int centerX, int centerY, int centerZ,
                                                int radiusChunks, boolean allowOpenDoors) {
        return capture(world, player, centerX, centerY, centerZ,
                Options.defaults(radiusChunks, allowOpenDoors));
    }

    /**
     * {@link #capture(ClientWorld, ClientPlayerEntity, int, int, int, int, boolean)} 的
     * 方便重载：允许开门（与 {@link ClientPathWorldView} 的默认行为一致）。
     */
    public static PathSnapshotWorldView capture(ClientWorld world, ClientPlayerEntity player,
                                                int centerX, int centerY, int centerZ,
                                                int radiusChunks) {
        return capture(world, player, centerX, centerY, centerZ,
                Options.defaults(radiusChunks, true));
    }

    /**
     * 完整捕获入口（主线程）。
     *
     * @param world   客户端世界（非空，仅主线程）
     * @param player  玩家（可为 {@code null}）
     * @param centerX 捕获中心 x
     * @param centerY 捕获中心 y（超出世界高度的部分会被夹进世界范围）
     * @param centerZ 捕获中心 z
     * @param options 捕获参数（非空）
     * @return 不可变快照
     * @throws IllegalArgumentException 区域格数超过 {@link #MAX_CELLS}
     */
    public static PathSnapshotWorldView capture(ClientWorld world, ClientPlayerEntity player,
                                                int centerX, int centerY, int centerZ,
                                                Options options) {
        if (world == null) {
            throw new NullPointerException("world");
        }
        if (options == null) {
            throw new NullPointerException("options");
        }
        return new PathSnapshotWorldView(world, player, centerX, centerY, centerZ, options);
    }

    // ------------------------------------------------------------------
    // 构造（= 捕获）
    // ------------------------------------------------------------------

    private PathSnapshotWorldView(ClientWorld world, ClientPlayerEntity player,
                                  int centerX, int centerY, int centerZ, Options options) {
        this.bottomY = world.getBottomY();
        this.height = world.getHeight();
        final int worldTopExclusive = this.bottomY + this.height;

        this.centerX = centerX;
        this.centerY = centerY;
        this.centerZ = centerZ;
        this.allowOpenDoors = options.allowOpenDoors();
        this.breakabilityCaptured = options.captureBreakability();
        this.breakCostsCaptured = options.captureBreakCosts();

        final int radius = options.radiusChunks();
        this.chunkMinX = (centerX >> 4) - radius;
        this.chunkMinZ = (centerZ >> 4) - radius;
        this.chunkSizeX = radius * 2 + 1;
        this.chunkSizeZ = radius * 2 + 1;

        this.minX = this.chunkMinX << 4;
        this.maxX = ((this.chunkMinX + this.chunkSizeX - 1) << 4) + 15;
        this.minZ = this.chunkMinZ << 4;
        this.maxZ = ((this.chunkMinZ + this.chunkSizeZ - 1) << 4) + 15;

        // 垂直范围：以夹进世界范围内的中心 Y 为基准，上下扩展后夹进世界高度。
        final int clampedCenterY = Math.max(this.bottomY, Math.min(centerY, worldTopExclusive - 1));
        int lo = Math.max(this.bottomY, clampedCenterY - options.yBelow());
        int hi = Math.min(worldTopExclusive - 1, clampedCenterY + options.yAbove() + EXTRA_WATER_LEVEL);
        if (hi < lo) {
            hi = lo;
        }
        this.minY = lo;
        this.maxY = hi;

        this.sizeX = this.maxX - this.minX + 1;
        this.sizeY = this.maxY - this.minY + 1;
        this.sizeZ = this.maxZ - this.minZ + 1;

        final long totalCells = (long) this.sizeX * (long) this.sizeY * (long) this.sizeZ;
        if (totalCells > MAX_CELLS) {
            throw new IllegalArgumentException("寻路快照区域过大："
                    + this.sizeX + "x" + this.sizeY + "x" + this.sizeZ + " = " + totalCells
                    + " 格，上限 " + MAX_CELLS + "。请减小 radiusChunks（当前半径 "
                    + radius + " 区块）或 yBelow/yAbove。");
        }

        this.flags = new byte[(int) totalCells];
        this.doorAxes = new byte[(int) totalCells];
        this.breakCosts = this.breakCostsCaptured ? new float[(int) totalCells] : null;
        this.loadedChunks = new boolean[this.chunkSizeX * this.chunkSizeZ];
        this.surfaceFeetY = new int[this.sizeX * this.sizeZ];
        Arrays.fill(this.surfaceFeetY, PathWorldView.SURFACE_UNKNOWN);

        final long startNanos = System.nanoTime();
        final CaptureResult captureResult = captureInto(world, player);
        this.captureNanos = System.nanoTime() - startNanos;
        this.stairCodes = captureResult.stairCodes();
        final int captured = captureResult.capturedChunks();

        this.loadedChunkCount = captured;
        if (captured == 0) {
            this.successful = false;
            this.failureReason = "捕获区域内没有任何已加载的区块（中心区块 "
                    + (centerX >> 4) + "," + (centerZ >> 4) + "，半径 " + radius + "）";
        } else {
            this.successful = true;
            this.failureReason = "";
        }
    }

    /** 主线程捕获结果：已加载区块列数量 + 按需分配的楼梯朝向数组。 */
    private record CaptureResult(int capturedChunks, byte[] stairCodes) {
    }

    /**
     * 把区域内的方块信息写进 {@link #flags} / {@link #breakCosts}（主线程）。
     *
     * @return 实际已加载并写入数据的区块列数量与楼梯朝向数组
     */
    private CaptureResult captureInto(ClientWorld world, ClientPlayerEntity player) {
        final byte[] flags = this.flags;
        final byte[] doorAxes = this.doorAxes;
        final float[] breakCosts = this.breakCosts;
        final boolean captureBreak = this.breakabilityCaptured;
        byte[] stairCodes = null;
        // 邻格安全规则（上方坠落方块 / 相邻格流体）用的临时位数组：捕获完就丢，不进入发布对象。
        final byte[] aux = captureBreak ? new byte[flags.length] : null;

        final BlockPos.Mutable cursor = new BlockPos.Mutable();
        final Map<BlockState, Integer> stateMasks = new HashMap<>(128);
        final Map<BlockState, Double> stateCosts = (captureBreak && breakCosts != null)
                ? new HashMap<>(128) : null;

        // 空气掩码：空区块段（isEmpty()）整段都等价于空气，直接整行填这个掩码，不用逐格查状态。
        // 不能拿某个坐标去调 PathBlockRules（它按该坐标的真实方块判定，容易把非空气状态的掩码缓存给空气）。
        final int airMask = FLAG_PASSABLE | FLAG_FULLY_PASSABLE | FLAG_REPLACEABLE;

        int capturedChunks = 0;

        for (int cz = this.chunkMinZ; cz < this.chunkMinZ + this.chunkSizeZ; cz++) {
            for (int cx = this.chunkMinX; cx < this.chunkMinX + this.chunkSizeX; cx++) {
                if (!world.getChunkManager().isChunkLoaded(cx, cz)) {
                    // 未加载区块：flags 保持 0，所有谓词返回 false（与 ClientPathWorldView 一致）。
                    continue;
                }
                // 与 Baritone 的 BlockStateInterface.getUncached 相同的做法：
                // getChunk(x, z, FULL, false) 只查客户端已加载的区块，不会触发加载。
                final WorldChunk chunk = world.getChunkManager().getChunk(cx, cz, ChunkStatus.FULL, false);
                if (chunk == null) {
                    continue; // 加载状态与数据不一致：按“未捕获”处理
                }
                this.loadedChunks[(cz - this.chunkMinZ) * this.chunkSizeX + (cx - this.chunkMinX)] = true;
                capturedChunks++;

                // 每列地表脚位：与区块加载循环同步计算（仅主线程读世界，存入不可变数组供后台线程查询）。
                final BlockPos.Mutable surfaceCursor = new BlockPos.Mutable();
                final int surfaceX0 = Math.max(this.minX, cx << 4);
                final int surfaceX1 = Math.min(this.maxX, (cx << 4) + 15);
                final int surfaceZ0 = Math.max(this.minZ, cz << 4);
                final int surfaceZ1 = Math.min(this.maxZ, (cz << 4) + 15);
                for (int sz = surfaceZ0; sz <= surfaceZ1; sz++) {
                    for (int sx = surfaceX0; sx <= surfaceX1; sx++) {
                        this.surfaceFeetY[(sz - this.minZ) * this.sizeX + (sx - this.minX)] =
                                SurfaceNavigation.computeColumnSurface(world, chunk, sx, sz, surfaceCursor);
                    }
                }

                final ChunkSection[] sections = chunk.getSectionArray();
                final int x0 = Math.max(this.minX, cx << 4);
                final int x1 = Math.min(this.maxX, (cx << 4) + 15);
                final int z0 = Math.max(this.minZ, cz << 4);
                final int z1 = Math.min(this.maxZ, (cz << 4) + 15);
                final int runLength = x1 - x0 + 1;

                // 同一状态常常横跨很多相邻格：缓存“上一个状态”的掩码，热循环里只比引用。
                BlockState lastState = null;
                byte lastMask = 0;
                byte lastAux = 0;
                byte lastDoorAxis = 0;
                int lastStairCode = 0;

                for (int y = this.minY; y <= this.maxY; y++) {
                    final int sectionIndex = (y >> 4) - (this.bottomY >> 4);
                    final ChunkSection section = (sectionIndex >= 0 && sectionIndex < sections.length)
                            ? sections[sectionIndex] : null;
                    final int sliceBase = (y - this.minY) * this.sizeZ;

                    if (section == null || section.isEmpty()) {
                        // 整段空气：直接整行填空气掩码（aux 位对空气本来就是 0，无需填）。
                        final byte airByte = (byte) airMask;
                        for (int z = z0; z <= z1; z++) {
                            int base = (sliceBase + (z - this.minZ)) * this.sizeX + (x0 - this.minX);
                            Arrays.fill(flags, base, base + runLength, airByte);
                        }
                        continue;
                    }

                    final int localY = y & 15;
                    for (int z = z0; z <= z1; z++) {
                        int base = (sliceBase + (z - this.minZ)) * this.sizeX + (x0 - this.minX);
                        final int localZ = z & 15;
                        for (int x = x0; x <= x1; x++) {
                            final BlockState state = section.getBlockState(x & 15, localY, localZ);
                            if (state != lastState) {
                                lastState = state;
                                cursor.set(x, y, z);
                                lastMask = (byte) stateMask(world, state, cursor, stateMasks);
                                lastDoorAxis = (byte) ((PathBlockRules.doorAxis(state) & 3)
                                        | (PathBlockRules.isSoulSand(state) ? DOOR_AXIS_SOUL_SAND : 0)
                                        | (PathBlockRules.isMagmaBlock(state) ? DOOR_AXIS_MAGMA_BLOCK : 0)
                                        | ((PathBlockRules.surfaceOffset16(world, cursor, state) & 0xF) << 3));
                                lastStairCode = PathBlockRules.stairWalkUpCode(state);
                                if (aux != null) {
                                    lastAux = auxBits(state);
                                }
                            }
                            flags[base] = lastMask;
                            doorAxes[base] = lastDoorAxis;
                            if (lastStairCode != 0) {
                                if (stairCodes == null) {
                                    stairCodes = new byte[(flags.length + 1) >>> 1];
                                }
                                setPackedStairCode(stairCodes, base, lastStairCode);
                            }
                            if (aux != null) {
                                aux[base] = lastAux;
                            }
                            base++;
                        }
                    }
                }
            }
        }

        // ---- 第二阶段：位置相关的“可破坏”安全检查（上方坠落方块 / 相邻格流体） ----
        if (aux != null) {
            this.resolveBreakability(world, player, cursor, aux, breakCosts, stateCosts);
        }

        // ---- 第三阶段：清掉内部候选位，只留下对外语义 ----
        final int candidateMask = ~FLAG_BREAK_CANDIDATE;
        for (int i = 0; i < flags.length; i++) {
            flags[i] = (byte) (flags[i] & candidateMask);
        }

        return new CaptureResult(capturedChunks, stairCodes);
    }

    /** 把 4 bit 楼梯朝向编码写入打包数组（下标偶数在低 4 位，奇数在高 4 位）。 */
    private static void setPackedStairCode(byte[] packed, int index, int code) {
        int byteIndex = index >>> 1;
        int shift = (index & 1) << 2;
        int value = packed[byteIndex] & 0xFF;
        value = (value & ~(0xF << shift)) | ((code & 0xF) << shift);
        packed[byteIndex] = (byte) value;
    }

    /**
     * 第二阶段：把“状态本身可破坏”的格子再按 {@link PathBlockRules#canBreak} 的两条位置相关安全规则过滤，
     * 通过的写入 {@link #FLAG_BREAKABLE}，并按需写入挖掘代价。
     *
     * <p>两条规则与 {@link PathBlockRules#canBreak} 完全对应：
     * <ul>
     *   <li>正上方是坠落方块 → 不挖（挖了会塌落砸到玩家）；</li>
     *   <li>六个相邻格中任意一格含非空流体状态 → 不挖（开墙会灌水/流岩浆）。</li>
     * </ul>
     * 判定优先读捕获期的 {@code aux} 位数组（纯数组访问，不碰世界）；只有落在区域外的邻格
     * （区域上下左右边缘）才回退到真实世界，与 {@code PathBlockRules} 里“越界邻格跳过”的写法一致。
     */
    private void resolveBreakability(ClientWorld world, ClientPlayerEntity player, BlockPos.Mutable cursor, byte[] aux,
                                     float[] breakCosts, Map<BlockState, Double> stateCosts) {
        final byte[] flags = this.flags;
        for (int y = this.minY; y <= this.maxY; y++) {
            final int sliceBase = (y - this.minY) * this.sizeZ;
            for (int z = this.minZ; z <= this.maxZ; z++) {
                int base = (sliceBase + (z - this.minZ)) * this.sizeX;
                for (int x = this.minX; x <= this.maxX; x++, base++) {
                    if ((flags[base] & FLAG_BREAK_CANDIDATE) == 0) {
                        continue;
                    }
                    // 规则 1：正上方是坠落方块 → 不挖。
                    if (isFallingAt(world, aux, x, y + 1, z, cursor)) {
                        continue;
                    }
                    // 规则 2：六个相邻格里只要有一个含非空流体 → 不挖。
                    if (hasFluidAt(world, aux, x + 1, y, z, cursor)
                            || hasFluidAt(world, aux, x - 1, y, z, cursor)
                            || hasFluidAt(world, aux, x, y + 1, z, cursor)
                            || hasFluidAt(world, aux, x, y - 1, z, cursor)
                            || hasFluidAt(world, aux, x, y, z + 1, cursor)
                            || hasFluidAt(world, aux, x, y, z - 1, cursor)) {
                        continue;
                    }

                    if (breakCosts == null) {
                        // 只要“能不能挖”，不需要具体耗时。
                        flags[base] = (byte) (flags[base] | FLAG_BREAKABLE);
                        continue;
                    }

                    // 挖掘耗时按方块状态缓存：原版 calcBlockBreakingDelta 主要取决于状态与玩家工具
                    // （原版只在“水下无水下呼吸附魔”时有位置相关惩罚，这里取首次出现位置的结论）。
                    final BlockState state = world.getBlockState(cursor.set(x, y, z));
                    Double cached = stateCosts.get(state);
                    if (cached == null) {
                        double ticks = PathBlockRules.breakCostTicks(player, world, cursor);
                        cached = ticks;
                        stateCosts.put(state, cached);
                    }
                    final double cost = cached;
                    if (!(cost > 0.0D) || !Double.isFinite(cost) || cost >= ActionCosts.COST_INF) {
                        continue; // 玩家挖不动（delta <= 0 等）：不标记可破坏
                    }
                    flags[base] = (byte) (flags[base] | FLAG_BREAKABLE);
                    breakCosts[base] = (float) cost;
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 捕获期谓词（仅主线程，等价于 ClientPathWorldView 的逐格判定）
    // ------------------------------------------------------------------

    /**
     * 计算某方块状态对应的标志位掩码（按状态缓存；等价于 Baritone 的 PrecomputedData 掩码表）。
     *
     * <p>位置相关的碰撞盒按“该状态第一次出现的位置”求值，见类文档的说明。
     */
    private int stateMask(World world, BlockState state, BlockPos.Mutable pos, Map<BlockState, Integer> cache) {
        Integer cached = cache.get(state);
        if (cached != null) {
            return cached;
        }
        int mask = 0;
        if (PathBlockRules.canWalkThrough(world, pos, this.allowOpenDoors)) {
            mask |= FLAG_PASSABLE;
        }
        // 结构判定：岩浆块不可站立，是否可踩由搜索/执行层结合冻结选项与 isMagmaBlock 决定。
        if (PathBlockRules.canWalkOn(world, pos, false)) {
            mask |= FLAG_WALKABLE_ON;
        }
        if (PathBlockRules.canFullyPassThrough(world, pos)) {
            mask |= FLAG_FULLY_PASSABLE;
        }
        if (state.isAir() || state.isReplaceable()) {
            mask |= FLAG_REPLACEABLE;
        }
        if (PathBlockRules.isWater(state)) {
            mask |= FLAG_WATER;
        }
        if (PathBlockRules.isClimbable(state)) {
            mask |= FLAG_CLIMBABLE;
        }
        if (this.breakabilityCaptured && isStateOnlyBreakable(world, state, pos)) {
            mask |= FLAG_BREAK_CANDIDATE;
        }
        cache.put(state, mask);
        return mask;
    }

    /**
     * {@link PathBlockRules#canBreak} 中与位置无关的前半段（状态本身能不能挖）。
     * 位置相关的两条安全规则在 {@link #resolveBreakability} 里再判。
     */
    private static boolean isStateOnlyBreakable(World world, BlockState state, BlockPos.Mutable pos) {
        if (state.isAir()) {
            return false;
        }
        if (PathBlockRules.isHazardous(state)) {
            return false;
        }
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.isOf(Blocks.MOVING_PISTON)) {
            return false;
        }
        if (state.getBlock() instanceof FallingBlock) {
            return false;
        }
        if (state.getCollisionShape(world, pos).isEmpty()) {
            return false;
        }
        return state.getHardness(world, pos) >= 0.0F;
    }

    /** 捕获期辅助位：该状态是否含非空流体 / 是否坠落方块。 */
    private static byte auxBits(BlockState state) {
        byte bits = 0;
        if (!state.getFluidState().isEmpty()) {
            bits |= AUX_FLUID;
        }
        if (state.getBlock() instanceof FallingBlock) {
            bits |= AUX_FALLING;
        }
        return bits;
    }

    /** 捕获期查询：该格是否为坠落方块。区域内读 {@code aux}，区域外回退到真实世界（越界按 false）。 */
    private boolean isFallingAt(World world, byte[] aux, int x, int y, int z, BlockPos.Mutable cursor) {
        int index = indexOf(x, y, z);
        if (index >= 0) {
            return (aux[index] & AUX_FALLING) != 0;
        }
        cursor.set(x, y, z);
        if (!world.isInBuildLimit(cursor)) {
            return false;
        }
        return world.getBlockState(cursor).getBlock() instanceof FallingBlock;
    }

    /** 捕获期查询：该格是否含非空流体状态。区域内读 {@code aux}，区域外回退到真实世界。 */
    private boolean hasFluidAt(World world, byte[] aux, int x, int y, int z, BlockPos.Mutable cursor) {
        int index = indexOf(x, y, z);
        if (index >= 0) {
            return (aux[index] & AUX_FLUID) != 0;
        }
        cursor.set(x, y, z);
        if (!world.isInBuildLimit(cursor)) {
            return false;
        }
        return !world.getBlockState(cursor).getFluidState().isEmpty();
    }

    // ------------------------------------------------------------------
    // PathWorldView 实现（任意线程只读，无锁、无分配）
    // ------------------------------------------------------------------

    @Override
    public boolean isPassable(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_PASSABLE) != 0;
    }

    @Override
    public boolean isWalkableOn(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_WALKABLE_ON) != 0;
    }

    @Override
    public boolean isFullyPassable(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_FULLY_PASSABLE) != 0;
    }

    @Override
    public boolean isReplaceable(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_REPLACEABLE) != 0;
    }

    @Override
    public boolean isBreakable(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_BREAKABLE) != 0;
    }

    /**
     * 逐格挖掘代价（tick，含额外惩罚）；不可破坏/未捕获/越界返回 {@code -1}。
     *
     * <p>若捕获时关闭了 {@code captureBreakCosts}，对“可破坏”的格子返回
     * {@link ActionCosts#BREAK_BLOCK_COST} + {@link ActionCosts#BREAK_ADDITIONAL_PENALTY}
     * （与 {@link PathWorldView} 的默认实现一致）。
     * 代价以 {@code float} 存储，精度约 7 位有效数字；对 A* 的排序毫无影响。
     */
    @Override
    public double getBreakCost(int x, int y, int z) {
        int index = indexOf(x, y, z);
        if (index < 0) {
            return -1.0D;
        }
        if ((this.flags[index] & FLAG_BREAKABLE) == 0) {
            return -1.0D;
        }
        if (this.breakCosts != null) {
            float cost = this.breakCosts[index];
            if (cost > NO_BREAK_COST) {
                return cost;
            }
        }
        return DEFAULT_BREAK_COST;
    }

    @Override
    public boolean isWater(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_WATER) != 0;
    }

    @Override
    public int doorAxis(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 ? this.doorAxes[index] & 3 : 0;
    }

    @Override
    public int surfaceOffset16(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 ? (this.doorAxes[index] >>> 3) & 0xF : 0;
    }

    @Override
    public boolean isClimbable(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.flags[index] & FLAG_CLIMBABLE) != 0;
    }

    @Override
    public boolean isSoulSand(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.doorAxes[index] & DOOR_AXIS_SOUL_SAND) != 0;
    }

    @Override
    public boolean isMagmaBlock(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index >= 0 && (this.doorAxes[index] & DOOR_AXIS_MAGMA_BLOCK) != 0;
    }

    @Override
    public boolean isStairWalkUp(int x, int y, int z, int stepX, int stepZ) {
        int index = indexOf(x, y, z);
        if (index < 0) {
            return false;
        }
        return PathBlockRules.stairWalkUpCodeMatches(stairCodeAt(index), stepX, stepZ);
    }

    private int stairCodeAt(int index) {
        byte[] packed = this.stairCodes;
        if (packed == null) {
            return 0;
        }
        int value = packed[index >>> 1] & 0xFF;
        return (index & 1) == 0 ? (value & 0xF) : ((value >>> 4) & 0xF);
    }

    /**
     * 水面格：本身是水且上方不是水。
     *
     * <p>捕获时在请求的垂直范围之上多抓了 1 层，因此只要 {@code y < maxY} 这个判定就是精确的；
     * {@code y == maxY} 时上方格落在快照之外（按“不是水”处理），会被当成水面——这也是
     * 竖直方向上“搜索范围到此为止”的合理语义。
     */
    @Override
    public boolean isWaterSurface(int x, int y, int z) {
        return isWater(x, y, z) && !isWater(x, y + 1, z);
    }

    /**
     * 该区块列是否在捕获时已加载（即快照里有它的数据）。
     * 区域外的区块返回 {@code false}，因此 {@link com.autobridge.path.search.PathSearch} 的 {@code isColumnLoaded}
     * 检查会自动把搜索限制在捕获区域内。
     */
    @Override
    public int surfaceFeetY(int x, int z) {
        final int dx = x - this.minX;
        final int dz = z - this.minZ;
        if (dx < 0 || dx >= this.sizeX || dz < 0 || dz >= this.sizeZ) {
            return SURFACE_UNKNOWN;
        }
        if (!isChunkLoaded(x >> 4, z >> 4)) {
            return SURFACE_UNKNOWN;
        }
        return this.surfaceFeetY[dz * this.sizeX + dx];
    }

    @Override
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        int dx = chunkX - this.chunkMinX;
        int dz = chunkZ - this.chunkMinZ;
        if (dx < 0 || dx >= this.chunkSizeX || dz < 0 || dz >= this.chunkSizeZ) {
            return false;
        }
        return this.loadedChunks[dz * this.chunkSizeX + dx];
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
    // 元数据与调试
    // ------------------------------------------------------------------

    /** 快照捕获是否可用（区域内至少有一个已加载区块）。 */
    public boolean isSuccessful() {
        return this.successful;
    }

    /** 捕获失败原因；成功时为空字符串。 */
    public String getFailureReason() {
        return this.failureReason;
    }

    /** 捕获中心坐标（构造时传入的原始值）。 */
    public int getCenterX() {
        return this.centerX;
    }

    public int getCenterY() {
        return this.centerY;
    }

    public int getCenterZ() {
        return this.centerZ;
    }

    public int getMinX() {
        return this.minX;
    }

    public int getMinY() {
        return this.minY;
    }

    public int getMinZ() {
        return this.minZ;
    }

    public int getMaxX() {
        return this.maxX;
    }

    public int getMaxY() {
        return this.maxY;
    }

    public int getMaxZ() {
        return this.maxZ;
    }

    public int getSizeX() {
        return this.sizeX;
    }

    public int getSizeY() {
        return this.sizeY;
    }

    public int getSizeZ() {
        return this.sizeZ;
    }

    public int getChunkMinX() {
        return this.chunkMinX;
    }

    public int getChunkMinZ() {
        return this.chunkMinZ;
    }

    public int getChunkSizeX() {
        return this.chunkSizeX;
    }

    public int getChunkSizeZ() {
        return this.chunkSizeZ;
    }

    /** 捕获时已加载并写入数据的区块列数量。 */
    public int getLoadedChunkCount() {
        return this.loadedChunkCount;
    }

    /** 总格数（= sizeX * sizeY * sizeZ），也是标志位数组的长度。 */
    public int getCellCount() {
        return this.flags.length;
    }

    /** 捕获耗时（纳秒），用于评估主线程开销。 */
    public long getCaptureNanos() {
        return this.captureNanos;
    }

    /** 是否把木门/栅栏门当作可通过。 */
    public boolean isAllowOpenDoors() {
        return this.allowOpenDoors;
    }

    /** 是否捕获了“可破坏”判定（关闭时 {@link #isBreakable} 恒为 {@code false}）。 */
    public boolean isBreakabilityCaptured() {
        return this.breakabilityCaptured;
    }

    /** 是否捕获了逐格挖掘代价。 */
    public boolean isBreakCostsCaptured() {
        return this.breakCostsCaptured && this.breakCosts != null;
    }

    /** 快照占用的内存估算（字节）。 */
    public long getApproximateMemoryBytes() {
        long bytes = this.flags.length + this.doorAxes.length + this.loadedChunks.length
                + (long) this.surfaceFeetY.length * 4L;
        if (this.breakCosts != null) {
            bytes += this.breakCosts.length * 4L;
        }
        if (this.stairCodes != null) {
            bytes += this.stairCodes.length;
        }
        return bytes;
    }

    /** 坐标是否落在已捕获的区域内（区域外所有谓词都为 {@code false}）。 */
    public boolean contains(int x, int y, int z) {
        return indexOf(x, y, z) >= 0;
    }

    @Override
    public String toString() {
        return "PathSnapshotWorldView{success=" + this.successful
                + ", center=(" + this.centerX + "," + this.centerY + "," + this.centerZ + ")"
                + ", region=x[" + this.minX + "," + this.maxX + "] y[" + this.minY + "," + this.maxY
                + "] z[" + this.minZ + "," + this.maxZ + "]"
                + ", cells=" + this.flags.length
                + ", chunks=" + this.loadedChunkCount + "/" + (this.chunkSizeX * this.chunkSizeZ)
                + ", breakability=" + this.breakabilityCaptured
                + ", breakCosts=" + isBreakCostsCaptured()
                + ", allowOpenDoors=" + this.allowOpenDoors
                + ", captureMs=" + (this.captureNanos / 1_000_000.0D)
                + ", bytes=" + getApproximateMemoryBytes()
                + (this.successful ? "" : ", failure='" + this.failureReason + "'")
                + "}";
    }

    // ------------------------------------------------------------------
    // 内部：线性索引
    // ------------------------------------------------------------------

    /**
     * 把方块坐标映射到数组下标；越界（不在捕获区域内）返回 {@code -1}。
     *
     * <p>布局为 {@code ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX)}，
     * 即同一 Y 层内按 Z 再按 X 连续 —— A* 的邻居访问绝大多数落在同一 Y 层，
     * 这种布局与 Baritone 把节点按 16x8x16 cell 分块的局部性思路一致。
     */
    private int indexOf(int x, int y, int z) {
        final int dx = x - this.minX;
        if (dx < 0 || dx >= this.sizeX) {
            return -1;
        }
        final int dy = y - this.minY;
        if (dy < 0 || dy >= this.sizeY) {
            return -1;
        }
        final int dz = z - this.minZ;
        if (dz < 0 || dz >= this.sizeZ) {
            return -1;
        }
        return (dy * this.sizeZ + dz) * this.sizeX + dx;
    }
}
