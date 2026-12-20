package com.autobridge.mining;

import net.minecraft.util.math.BlockPos;

/**
 * 区域挖掘的三维矩形范围（闭区间）。
 *
 * <p>纯数据对象，不依赖世界；越界裁剪由调用方（{@link #around}）按世界高度完成。
 */
public record MineArea(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    public MineArea {
        if (minX > maxX) {
            int t = minX;
            minX = maxX;
            maxX = t;
        }
        if (minY > maxY) {
            int t = minY;
            minY = maxY;
            maxY = t;
        }
        if (minZ > maxZ) {
            int t = minZ;
            minZ = maxZ;
            maxZ = t;
        }
    }

    /**
     * 以 {@code center} 为中心、水平半径 {@code radiusXZ}、整列高度的范围（对齐 Baritone：
     * 矿石探测扫描已加载区块的完整竖向范围，不按玩家所在高度限制深度）。
     */
    public static MineArea fullHeight(BlockPos center, int radiusXZ, int worldMinY, int worldMaxYExclusive) {
        int r = Math.max(1, radiusXZ);
        int maxY = Math.max(worldMinY, worldMaxYExclusive - 1);
        return new MineArea(center.getX() - r, worldMinY, center.getZ() - r,
                center.getX() + r, maxY, center.getZ() + r);
    }

    public boolean contains(int x, int y, int z) {
        return x >= this.minX && x <= this.maxX
                && y >= this.minY && y <= this.maxY
                && z >= this.minZ && z <= this.maxZ;
    }

    public boolean contains(BlockPos pos) {
        return pos != null && contains(pos.getX(), pos.getY(), pos.getZ());
    }

    public long volume() {
        long sx = (long) this.maxX - this.minX + 1L;
        long sy = (long) this.maxY - this.minY + 1L;
        long sz = (long) this.maxZ - this.minZ + 1L;
        if (sx <= 0 || sy <= 0 || sz <= 0) {
            return 0L;
        }
        return sx * sy * sz;
    }

    public BlockPos center() {
        return new BlockPos((this.minX + this.maxX) >> 1, (this.minY + this.maxY) >> 1,
                (this.minZ + this.maxZ) >> 1);
    }

    public String shortName() {
        return "(" + this.minX + "," + this.minY + "," + this.minZ + ")"
                + "~(" + this.maxX + "," + this.maxY + "," + this.maxZ + ")";
    }
}
