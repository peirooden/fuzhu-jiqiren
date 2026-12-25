package com.autobridge.path.movement;

import java.util.HashMap;
import java.util.Map;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 下界悬崖/岩浆边缘规避（移植自 Soprano {@code CliffAvoidance}）。
 *
 * <p>下界最常见的死法不是掉进岩浆，而是沿悬崖行走时被击退两格掉下去。
 * {@link #penalty(World, Memo, int, int, int)} 与 {@link #pillarIntoLava(World, Memo, int, int, int)}
 * 供搜索侧按节点加价/跳过立柱；执行侧（{@link SprintPlanner}）用 {@link #traverseByLava}、
 * {@link #diagonalByLava}、{@link #nearADrop} 在岩浆/悬崖边关闭疾跑，避免冲过头。
 */
public final class CliffAvoidance {

    /** 每个靠近悬崖节点的基础加价（约一格多走路）。 */
    public static final double NODE_COST = ActionCosts.WALK_ONE_BLOCK_COST * 1.25D;
    /** 下界要塞砖桥面全是可走区域，加价降低。 */
    public static final double FORTRESS_NODE_COST = NODE_COST / 3.0D;
    /** 击退横向距离关注范围。 */
    public static final int REACH = 2;
    /** 塔顶被击退时会继续飘一格。 */
    public static final int KNOCK_REACH = REACH + 1;
    /** 多少格内没有落点算悬崖/海。 */
    public static final int DEPTH = 8;
    /** 岩浆落点扫描深度。 */
    public static final int DROP_DEPTH = 48;

    private CliffAvoidance() {
    }

    /** 每次搜索/执行任务复用的列扫描缓存。 */
    public static final class Memo {
        final Map<Long, Byte> columns = new HashMap<>();
        final Map<Long, Byte> nodes = new HashMap<>();
        final Map<Long, Byte> knocks = new HashMap<>();
        final Map<Long, Byte> landings = new HashMap<>();

        public void clear() {
            this.columns.clear();
            this.nodes.clear();
            this.knocks.clear();
            this.landings.clear();
        }
    }

    /** 下界才启用悬崖规避（对应 Soprano 的 {@code CalculationContext.cliffEdges}）。 */
    public static boolean cliffEdges(World world) {
        return world != null && world.getRegistryKey() == World.NETHER;
    }

    /** 站在 (x, y, z) 的节点是否紧邻岩浆或深坑（下界外恒为 false）。 */
    public static boolean nearADrop(World world, Memo memo, int x, int y, int z) {
        if (!cliffEdges(world) || memo == null) {
            return false;
        }
        long key = BlockPos.asLong(x, y, z);
        Byte known = memo.nodes.get(key);
        if (known != null) {
            return known == 1;
        }
        boolean found = false;
        search:
        for (int dx = -REACH; dx <= REACH; dx++) {
            for (int dz = -REACH; dz <= REACH; dz++) {
                if ((dx != 0 || dz != 0) && dropColumn(world, memo, x + dx, y, z + dz)) {
                    found = true;
                    break search;
                }
            }
        }
        memo.nodes.put(key, (byte) (found ? 1 : 0));
        return found;
    }

    private static boolean dropColumn(World world, Memo memo, int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        Byte known = memo.columns.get(key);
        if (known != null) {
            return known == 1;
        }
        boolean drop = scanColumn(world, x, y, z);
        memo.columns.put(key, (byte) (drop ? 1 : 0));
        return drop;
    }

    private static boolean scanColumn(World world, int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return false;
        }
        BlockPos feet = new BlockPos(x, y, z);
        if (!PathBlockRules.canWalkThrough(world, feet, false)) {
            return false;
        }
        for (int d = 1; d <= DEPTH; d++) {
            BlockPos belowPos = new BlockPos(x, y - d, z);
            BlockState below = world.getBlockState(belowPos);
            if (PathBlockRules.isLava(below)) {
                return true;
            }
            if (PathBlockRules.isWater(below) || !PathBlockRules.canWalkThrough(world, belowPos, false)) {
                return false;
            }
        }
        return true;
    }

    /** 走到 (x, y, z) 结束一个移动时的额外代价。 */
    public static double penalty(World world, Memo memo, int x, int y, int z) {
        if (!nearADrop(world, memo, x, y, z)) {
            return 0.0D;
        }
        return onFortressBricks(world.getBlockState(new BlockPos(x, y - 1, z)))
                ? FORTRESS_NODE_COST : NODE_COST;
    }

    /** 立柱顶可能被击退进岩浆时返回 true，搜索侧可跳过该立柱边。 */
    public static boolean pillarIntoLava(World world, Memo memo, int x, int y, int z) {
        if (!nearADrop(world, memo, x, y, z)) {
            return false;
        }
        long key = BlockPos.asLong(x, y, z);
        Byte known = memo.knocks.get(key);
        if (known != null) {
            return known == 1;
        }
        Cells cells = of(world);
        boolean lava = false;
        search:
        for (int dx = -KNOCK_REACH; dx <= KNOCK_REACH; dx++) {
            for (int dz = -KNOCK_REACH; dz <= KNOCK_REACH; dz++) {
                if ((dx != 0 || dz != 0) && landsInLava(cells, x + dx, y, z + dz, DROP_DEPTH)) {
                    lava = true;
                    break search;
                }
            }
        }
        memo.knocks.put(key, (byte) (lava ? 1 : 0));
        return lava;
    }

    public static boolean onFortressBricks(BlockState floor) {
        return floor.isOf(Blocks.NETHER_BRICKS)
                || floor.isOf(Blocks.NETHER_BRICK_SLAB)
                || floor.isOf(Blocks.NETHER_BRICK_STAIRS);
    }

    /** 无世界依赖的方块格视图（用于岩浆敲落/测试）。 */
    public enum Cell {
        LAVA, WATER, OPEN, SOLID
    }

    public interface Cells {
        Cell at(int x, int y, int z);
    }

    public static Cells of(World world) {
        return (x, y, z) -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                return Cell.SOLID;
            }
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = world.getBlockState(pos);
            if (PathBlockRules.isLava(state)) {
                return Cell.LAVA;
            }
            if (PathBlockRules.isWater(state)) {
                return Cell.WATER;
            }
            return PathBlockRules.canWalkThrough(world, pos, false) ? Cell.OPEN : Cell.SOLID;
        };
    }

    /** 行进方向两侧一格（脚/脚下）是否有岩浆。 */
    public static boolean lavaBeside(Cells cells, int x, int y, int z, int dirX, int dirZ) {
        int sx = dirZ;
        int sz = dirX;
        for (int dy = 0; dy >= -1; dy--) {
            if (cells.at(x + sx, y + dy, z + sz) == Cell.LAVA
                    || cells.at(x - sx, y + dy, z - sz) == Cell.LAVA) {
                return true;
            }
        }
        return false;
    }

    /** 水平直走两端是否有岩浆紧邻（疾跑决策用）。 */
    public static boolean traverseByLava(Cells cells, int x, int y, int z, int destX, int destZ) {
        int dirX = Integer.signum(destX - x);
        int dirZ = Integer.signum(destZ - z);
        return lavaBeside(cells, x, y, z, dirX, dirZ)
                || lavaBeside(cells, destX, y, destZ, dirX, dirZ);
    }

    /** 对角两端 3x3（脚/脚下）是否有岩浆。 */
    public static boolean diagonalByLava(Cells cells, int x, int y, int z, int destX, int destY, int destZ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy >= -1; dy--) {
                    if (cells.at(x + dx, y + dy, z + dz) == Cell.LAVA
                            || cells.at(destX + dx, destY + dy, destZ + dz) == Cell.LAVA) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 从 (x, y, z) 向下落到岩浆的深度扫描。 */
    public static boolean landsInLava(Cells cells, int x, int y, int z, int depth) {
        for (int d = 0; d <= depth; d++) {
            Cell c = cells.at(x, y - d, z);
            if (c == Cell.LAVA) {
                return true;
            }
            if (c != Cell.OPEN) {
                return false;
            }
        }
        return false;
    }

    /** 站得进去但下方有毒/岩浆或深不见底。 */
    public static boolean columnUnsafe(Cells cells, int x, int y, int z) {
        Cell here = cells.at(x, y, z);
        if (here != Cell.OPEN && here != Cell.WATER) {
            return false;
        }
        for (int d = 1; d <= DEPTH; d++) {
            Cell below = cells.at(x, y - d, z);
            if (below == Cell.LAVA) {
                return true;
            }
            if (below != Cell.OPEN) {
                return false;
            }
        }
        return true;
    }
}
