package com.autobridge.path.model;

import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

/**
 * 地表列解析规则（供地表目标解析、世界视图地表高度缓存共用）。
 *
 * <p>列地表的定义：
 * <ul>
 *   <li>从该列顶部向下扫描，跳过植被（树叶/原木/竹/仙人掌等），取最高的可站立支撑面
 *       {@link PathBlockRules#canWalkOn(World, BlockPos, boolean)}；脚位为支撑面 Y + 1；</li>
 *   <li>若支撑面上方有水体，取最高的水面方块 Y（与游泳节点 {@code isWaterSurface} 对齐），
 *       这样深水列的地表节点是水面而不是水底；</li>
 *   <li>找不到任何支撑面/水面的空列返回 {@link PathWorldView#SURFACE_UNKNOWN}；</li>
 *   <li>该定义不含“露天顶棚”判断：地下洞穴列的最高支撑面是上方山体/屋顶表面，
 *       洞穴内部节点因 {@code y < surfaceFeetY} 会被地表约束拒绝。</li>
 * </ul>
 */
public final class SurfaceNavigation {

    /** 目标列表面的最近可站立列搜索半径（格）。 */
    public static final int TARGET_SEARCH_RADIUS = 8;

    private SurfaceNavigation() {
    }

    /**
     * 计算一列的地表脚位 Y。未加载区块/越界/空列返回 {@link PathWorldView#SURFACE_UNKNOWN}。
     */
    public static int computeSurfaceFeetY(World world, int x, int z) {
        if (world == null) {
            return PathWorldView.SURFACE_UNKNOWN;
        }
        WorldChunk chunk = loadedChunk(world, x >> 4, z >> 4);
        if (chunk == null) {
            return PathWorldView.SURFACE_UNKNOWN;
        }
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        return computeColumnSurface(world, chunk, x, z, cursor);
    }

    /**
     * 在已知已加载区块上计算一列的地表脚位 Y。
     */
    public static int computeColumnSurface(World world, WorldChunk chunk, int x, int z, BlockPos.Mutable cursor) {
        if (world == null || chunk == null || cursor == null) {
            return PathWorldView.SURFACE_UNKNOWN;
        }
        final int bottomY = world.getBottomY();
        final int topExclusive = world.getTopY();
        int startY = topExclusive - 1;
        try {
            // 用 WORLD_SURFACE（最高非空气方块）而不是 MOTION_BLOCKING：地毯/薄雪等
            // 低矮可站面可能被 MOTION_BLOCKING 忽略，从真实最高非空气格开始向下扫更稳妥。
            Heightmap heightmap = chunk.getHeightmap(Heightmap.Type.WORLD_SURFACE);
            if (heightmap != null) {
                int hmTop = heightmap.get(x & 15, z & 15) - 1;
                if (hmTop < startY) {
                    startY = hmTop;
                }
            }
        } catch (RuntimeException ignored) {
            // 没有高度图时退回完整列扫描
        }
        if (startY >= topExclusive) {
            startY = topExclusive - 1;
        }
        int waterTop = PathWorldView.SURFACE_UNKNOWN;
        for (int y = startY; y >= bottomY; y--) {
            cursor.set(x, y, z);
            BlockState state = world.getBlockState(cursor);
            if (state.isAir()) {
                continue;
            }
            if (PathBlockRules.isSurfaceVegetation(state)) {
                continue;
            }
            if (PathBlockRules.canWalkOn(world, cursor, state, false)) {
                int feet = y + 1;
                if (waterTop != PathWorldView.SURFACE_UNKNOWN && waterTop >= feet) {
                    return waterTop;
                }
                return feet;
            }
            if (PathBlockRules.isWater(state) && waterTop == PathWorldView.SURFACE_UNKNOWN) {
                waterTop = y;
            }
        }
        return waterTop;
    }

    /**
     * 解析一个可实际到达的地表落点：优先目标列本身；若目标列脚位被树/方块挡住或不是
     * 可站立表面，则在 {@link #TARGET_SEARCH_RADIUS} 格内按由近到远搜索最近的可站立地表列。
     */
    public static BlockPos resolveTarget(ClientWorld world, int x, int z,
                                         boolean allowOpenDoors, boolean allowSwimming) {
        if (world == null) {
            return null;
        }
        if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
            return null;
        }
        BlockPos exact = standableSurfaceAt(world, x, z, allowOpenDoors, allowSwimming);
        if (exact != null) {
            return exact;
        }
        for (int radius = 1; radius <= TARGET_SEARCH_RADIUS; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    int cx = x + dx;
                    int cz = z + dz;
                    if (!world.getChunkManager().isChunkLoaded(cx >> 4, cz >> 4)) {
                        continue;
                    }
                    BlockPos found = standableSurfaceAt(world, cx, cz, allowOpenDoors, allowSwimming);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 检查指定列地表脚位是否真实可站（或可停在水面）。
     */
    public static BlockPos standableSurfaceAt(World world, int x, int z,
                                              boolean allowOpenDoors, boolean allowSwimming) {
        int surface = computeSurfaceFeetY(world, x, z);
        if (surface == PathWorldView.SURFACE_UNKNOWN) {
            return null;
        }
        BlockPos feet = new BlockPos(x, surface, z);
        if (!world.isInBuildLimit(feet) || !world.isInBuildLimit(feet.up(1))) {
            return null;
        }
        BlockState feetState = world.getBlockState(feet);
        boolean passable = PathBlockRules.canWalkThrough(world, feet, allowOpenDoors)
                && PathBlockRules.canWalkThrough(world, feet.up(1), allowOpenDoors);
        if (!passable) {
            return null;
        }
        // 1) 实心支撑面：脚位正下方是可站立方块
        if (PathBlockRules.canWalkOn(world, feet.down(1), false)) {
            return feet;
        }
        // 2) 水面落点：脚位是含水/水方块且上方不是水（允许游泳时）
        if (allowSwimming
                && PathBlockRules.isWater(feetState)
                && !PathBlockRules.isWater(world.getBlockState(feet.up(1)))) {
            return feet;
        }
        return null;
    }

    private static WorldChunk loadedChunk(World world, int chunkX, int chunkZ) {
        if (world == null || !world.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {
            return null;
        }
        if (world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) instanceof WorldChunk chunk) {
            return chunk;
        }
        return null;
    }
}
