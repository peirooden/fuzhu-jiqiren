package com.autobridge.path.model;

import java.util.Objects;

import net.minecraft.util.math.BlockPos;

/**
 * “目标方块所在柱的上下两格任一即可站立”目标（设计参考 Baritone 的 {@code GoalTwoBlocks}）。
 *
 * <p>典型用途：挖掉目标方块本身后想站在它所在位置（{@code y}）或踩在它上面一层的下方
 * （即脚下的支撑方块是目标方块，脚在 {@code y + 1}）。判定为：
 * {@code x == this.x && (y == this.y || y == this.y - 1) && z == this.z}。
 *
 * <p>启发式 {@code GoalBlock.calculate(dx, dy < 0 ? dy + 1 : dy, dz)}：如果已经在 {@code y == this.y}
 * 以下，就把竖直差视为“向上 1 格”的距离（与判定保持一致，避免为到达 y-1 而额外算一次下降代价）。
 */
public final class GoalTwoBlocks implements Goal {

    private final int x;
    private final int y;
    private final int z;

    public GoalTwoBlocks(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public GoalTwoBlocks(BlockPos pos) {
        this(Objects.requireNonNull(pos, "pos").getX(), pos.getY(), pos.getZ());
    }

    public int getX() {
        return this.x;
    }

    public int getY() {
        return this.y;
    }

    public int getZ() {
        return this.z;
    }

    /**
     * 站在目标方块所在格（{@code y}）或其正下方格（{@code y - 1}）时返回 {@code true}。
     */
    @Override
    public boolean isInGoal(int x, int y, int z) {
        return x == this.x && (y == this.y || y == this.y - 1) && z == this.z;
    }

    /**
     * 到“目标柱上下两格”的代价估计；到达任一格时为 0。
     */
    @Override
    public double heuristic(int x, int y, int z) {
        int xDiff = x - this.x;
        int yDiff = y - this.y;
        int zDiff = z - this.z;
        return GoalBlock.calculate(xDiff, yDiff < 0 ? yDiff + 1 : yDiff, zDiff);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalTwoBlocks other)) {
            return false;
        }
        return this.x == other.x && this.y == other.y && this.z == other.z;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.x, this.y, this.z);
    }

    @Override
    public String toString() {
        return "GoalTwoBlocks{x=" + this.x + ", y=" + this.y + ", z=" + this.z + "}";
    }
}
