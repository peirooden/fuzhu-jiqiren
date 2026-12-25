package com.autobridge.path.world;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.SurfaceNavigation;
/**
 * 把一个已加载的 {@link WorldChunk} 打包成 {@link PathChunkData}（参考 Baritone {@code cache.ChunkPacker}，
 * 但直接按本模组 {@link com.autobridge.path.model.PathWorldView} 的 7 个谓词 + 可破坏安全规则存储，而不是 Baritone 的
 * 2-bit PathingBlockType）。
 *
 * <p><b>只能在主线程调用</b>：需要读 {@link ClientWorld} / {@link ChunkSection}。
 * 逐格判定与 {@code PathSnapshotWorldView} 完全一致：与位置无关的部分按 {@link BlockState} 缓存掩码，
 * “可破坏”的两条位置相关安全规则（正上方坠落方块 / 六邻格含流体）在第二阶段用段内辅助位数组完成，
 * 跨区块边界的邻格才回退查询世界（且仅当该区块已加载）。
 *
 * <p>不保存逐格挖掘代价：缓存视图的 {@code getBreakCost} 对可破坏格返回接口默认基础代价
 * （{@code BREAK_BLOCK_COST}），精确的工具/硬度代价由
 * {@code CalculationContext.miningDurationTicks(BlockState)} 或实时快照视图提供。
 */
public final class PathChunkPacker {

    private static final int SECTION_CELLS = 4096;

    private PathChunkPacker() {
    }

    /**
     * 打包一个区块。
     *
     * @param world               客户端世界（仅主线程）
     * @param chunkX              区块 x 坐标
     * @param chunkZ              区块 z 坐标
     * @param chunk               已加载的区块对象（非空；{@code world.getChunkManager().getChunk(cx, cz, FULL, false)}）
     * @param allowOpenDoors      是否把木门/栅栏门视为可通过（必须与搜索视图语义一致）
     * @param captureBreakability 是否计算可破坏标志（关闭时 {@code isBreakable} 恒为 false，打包更快）
     */
    public static PathChunkData pack(ClientWorld world, int chunkX, int chunkZ, WorldChunk chunk,
                                     boolean allowOpenDoors, boolean captureBreakability) {
        final int bottomY = world.getBottomY();
        final int height = world.getHeight();
        final int sectionCount = height >> 4;
        final byte[][] sections = new byte[sectionCount][];
        final byte[][] doorSections = new byte[sectionCount][];
        final byte[][] stairSections = new byte[sectionCount][];
        final byte[][] auxSections = captureBreakability ? new byte[sectionCount][] : null;

        final ChunkSection[] chunkSections = chunk.getSectionArray();
        final Map<BlockState, Integer> stateMasks = new HashMap<>(128);
        final Map<BlockState, Byte> auxBitsCache = captureBreakability ? new HashMap<>(64) : null;
        final BlockPos.Mutable cursor = new BlockPos.Mutable();
        final int originX = chunkX << 4;
        final int originZ = chunkZ << 4;

        for (int sy = 0; sy < sectionCount; sy++) {
            int chunkSectionIndex = sy;
            ChunkSection section = (chunkSectionIndex >= 0 && chunkSectionIndex < chunkSections.length)
                    ? chunkSections[chunkSectionIndex] : null;
            if (section == null || section.isEmpty()) {
                continue; // 整段空气：保持 null，查询时返回 AIR_MASK
            }
            final byte[] flags = new byte[SECTION_CELLS];
            final byte[] doors = new byte[SECTION_CELLS];
            byte[] stairs = null;
            final byte[] aux = auxSections != null ? new byte[SECTION_CELLS] : null;
            final int baseY = bottomY + (sy << 4);

            for (int ly = 0; ly < 16; ly++) {
                final int y = baseY + ly;
                for (int lz = 0; lz < 16; lz++) {
                    final int worldZ = originZ + lz;
                    for (int lx = 0; lx < 16; lx++) {
                        final BlockState state = section.getBlockState(lx, ly, lz);
                        final int worldX = originX + lx;
                        final int index = (ly << 8) | (lz << 4) | lx;
                        int mask = stateMask(world, state, cursor.set(worldX, y, worldZ),
                                allowOpenDoors, captureBreakability, stateMasks);
                        flags[index] = (byte) mask;
                        doors[index] = (byte) ((PathBlockRules.doorAxis(state) & 3)
                                | (PathBlockRules.isSoulSand(state) ? PathChunkData.DOOR_FLAG_SOUL_SAND : 0)
                                | (PathBlockRules.isMagmaBlock(state) ? PathChunkData.DOOR_FLAG_MAGMA_BLOCK : 0)
                                | ((PathBlockRules.surfaceOffset16(world, cursor, state) & 0xF) << 3));
                        int stairCode = PathBlockRules.stairWalkUpCode(state);
                        if (stairCode != 0) {
                            if (stairs == null) {
                                stairs = new byte[PathChunkData.STAIR_SECTION_BYTES];
                            }
                            int shift = (index & 1) << 2;
                            int byteIndex = index >>> 1;
                            stairs[byteIndex] = (byte) ((stairs[byteIndex] & ~(0xF << shift))
                                    | ((stairCode & 0xF) << shift));
                        }
                        if (aux != null) {
                            Byte bits = auxBitsCache.get(state);
                            if (bits == null) {
                                bits = auxBits(state);
                                auxBitsCache.put(state, bits);
                            }
                            aux[index] = bits;
                        }
                    }
                }
            }
            sections[sy] = flags;
            doorSections[sy] = doors;
            if (stairs != null) {
                stairSections[sy] = stairs;
            }
            if (auxSections != null) {
                auxSections[sy] = aux;
            }
        }

        if (captureBreakability) {
            resolveBreakability(world, chunkX, chunkZ, bottomY, height, sections, auxSections, cursor);
        }

        // 清掉内部候选位，只留下对外语义
        final int keepMask = ~PathChunkData.FLAG_BREAK_CANDIDATE & 0xFF;
        for (byte[] section : sections) {
            if (section == null) {
                continue;
            }
            for (int i = 0; i < section.length; i++) {
                section[i] = (byte) (section[i] & keepMask);
            }
        }

        final int[] surfaceFeetY = new int[256];
        final BlockPos.Mutable surfaceCursor = new BlockPos.Mutable();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                surfaceFeetY[(lz << 4) | lx] = SurfaceNavigation.computeColumnSurface(
                        world, chunk, originX + lx, originZ + lz, surfaceCursor);
            }
        }
        return new PathChunkData(chunkX, chunkZ, bottomY, height, sections, doorSections, stairSections,
                surfaceFeetY, allowOpenDoors, captureBreakability, System.currentTimeMillis());
    }

    private static int stateMask(ClientWorld world, BlockState state, BlockPos.Mutable pos,
                                 boolean allowOpenDoors, boolean captureBreakability,
                                 Map<BlockState, Integer> cache) {
        Integer cached = cache.get(state);
        if (cached != null) {
            return cached;
        }
        int mask = 0;
        if (PathBlockRules.canWalkThrough(world, pos, allowOpenDoors)) {
            mask |= PathChunkData.FLAG_PASSABLE;
        }
        // 结构判定：岩浆块不可站立，是否可踩由搜索/执行层结合冻结选项与岩浆块位决定。
        if (PathBlockRules.canWalkOn(world, pos, false)) {
            mask |= PathChunkData.FLAG_WALKABLE_ON;
        }
        if (PathBlockRules.canFullyPassThrough(world, pos)) {
            mask |= PathChunkData.FLAG_FULLY_PASSABLE;
        }
        if (state.isAir() || state.isReplaceable()) {
            mask |= PathChunkData.FLAG_REPLACEABLE;
        }
        if (PathBlockRules.isWater(state)) {
            mask |= PathChunkData.FLAG_WATER;
        }
        if (PathBlockRules.isClimbable(state)) {
            mask |= PathChunkData.FLAG_CLIMBABLE;
        }
        if (captureBreakability && isStateOnlyBreakable(world, state, pos)) {
            mask |= PathChunkData.FLAG_BREAK_CANDIDATE;
        }
        cache.put(state, mask);
        return mask;
    }

    /** 与 PathSnapshotWorldView#isStateOnlyBreakable 相同：状态本身满足可破坏的无位置前提。 */
    private static boolean isStateOnlyBreakable(ClientWorld world, BlockState state, BlockPos.Mutable pos) {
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

    private static byte auxBits(BlockState state) {
        byte bits = 0;
        if (!state.getFluidState().isEmpty()) {
            bits |= PathChunkData.AUX_FLUID;
        }
        if (state.getBlock() instanceof FallingBlock) {
            bits |= PathChunkData.AUX_FALLING;
        }
        return bits;
    }

    /**
     * 第二阶段：按 PathBlockRules.canBreak 的两条位置相关安全规则过滤候选格
     * （正上方坠落方块 / 六邻格含流体），通过的写入 {@code FLAG_BREAKABLE}。
     */
    private static void resolveBreakability(ClientWorld world, int chunkX, int chunkZ,
                                            int bottomY, int height, byte[][] sections, byte[][] auxSections,
                                            BlockPos.Mutable cursor) {
        final int originX = chunkX << 4;
        final int originZ = chunkZ << 4;
        final int sectionCount = sections.length;
        for (int sy = 0; sy < sectionCount; sy++) {
            byte[] flags = sections[sy];
            if (flags == null) {
                continue;
            }
            final int baseY = bottomY + (sy << 4);
            for (int ly = 0; ly < 16; ly++) {
                final int y = baseY + ly;
                for (int lz = 0; lz < 16; lz++) {
                    final int worldZ = originZ + lz;
                    for (int lx = 0; lx < 16; lx++) {
                        final int index = (ly << 8) | (lz << 4) | lx;
                        if ((flags[index] & PathChunkData.FLAG_BREAK_CANDIDATE) == 0) {
                            continue;
                        }
                        final int worldX = originX + lx;
                        // 规则 1：正上方是坠落方块 → 不挖（同列，必在本区块内）。
                        int aboveAux = auxAt(auxSections, bottomY, height, lx, y + 1, lz);
                        if ((aboveAux & PathChunkData.AUX_FALLING) != 0) {
                            continue;
                        }
                        // 规则 2：六个相邻格任一含非空流体 → 不挖。
                        if (hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                worldX + 1, y, worldZ, cursor)
                                || hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                        worldX - 1, y, worldZ, cursor)
                                || hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                        worldX, y + 1, worldZ, cursor)
                                || hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                        worldX, y - 1, worldZ, cursor)
                                || hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                        worldX, y, worldZ + 1, cursor)
                                || hasFluidAt(world, chunkX, chunkZ, auxSections, bottomY, height,
                                        worldX, y, worldZ - 1, cursor)) {
                            continue;
                        }
                        flags[index] = (byte) (flags[index] | PathChunkData.FLAG_BREAKABLE);
                    }
                }
            }
        }
    }

    private static int auxAt(byte[][] auxSections, int bottomY, int height,
                             int localX, int y, int localZ) {
        if (auxSections == null || y < bottomY || y >= bottomY + height) {
            return 0;
        }
        int sy = (y - bottomY) >> 4;
        byte[] section = auxSections[sy];
        if (section == null) {
            return 0;
        }
        return section[((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15)] & 0xFF;
    }

    private static boolean hasFluidAt(ClientWorld world, int chunkX, int chunkZ, byte[][] auxSections,
                                      int bottomY, int height, int worldX, int y, int worldZ,
                                      BlockPos.Mutable cursor) {
        if ((worldX >> 4) == chunkX && (worldZ >> 4) == chunkZ) {
            return (auxAt(auxSections, bottomY, height, worldX & 15, y, worldZ & 15)
                    & PathChunkData.AUX_FLUID) != 0;
        }
        // 跨区块边界的邻格：只在该区块已加载时回退查询世界（不触发加载）。
        cursor.set(worldX, y, worldZ);
        if (!world.isInBuildLimit(cursor)) {
            return false;
        }
        int neighborChunkX = worldX >> 4;
        int neighborChunkZ = worldZ >> 4;
        if (!world.getChunkManager().isChunkLoaded(neighborChunkX, neighborChunkZ)) {
            return false;
        }
        return !world.getBlockState(cursor).getFluidState().isEmpty();
    }
}
