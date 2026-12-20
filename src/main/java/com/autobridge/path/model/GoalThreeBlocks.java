package com.autobridge.path.model;

import java.util.Objects;

/**
 * “目标方块所在柱的上下三格任一即可站定”目标（对应 Baritone 的 {@code GoalThreeBlocks}）。
 *
 * <p>用于挖掘：站在目标矿点所在列、位于矿点下方最多两格处，随后可以从底部向上挖穿矿脉。
 * 判定为 {@code x == this.x && (y == this.y || y == this.y - 1 || y == this.y - 2) && z == this.z}。
 */
public final class GoalThreeBlocks implements Goal {

    private final int x;
    private final int y;
    private final int z;

    public GoalThreeBlocks(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public GoalThreeBlocks(net.minecraft.util.math.BlockPos pos) {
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

    @Override
    public boolean isInGoal(int x, int y, int z) {
        return x == this.x && (y == this.y || y == this.y - 1 || y == this.y - 2) && z == this.z;
    }

    @Override
    public double heuristic(int x, int y, int z) {
        int xDiff = x - this.x;
        int yDiff = y - this.y;
        int zDiff = z - this.z;
        return GoalBlock.calculate(xDiff, yDiff < -1 ? yDiff + 2 : (yDiff == -1 ? 0 : yDiff), zDiff);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GoalThreeBlocks other)) {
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
        return "GoalThreeBlocks{x=" + this.x + ", y=" + this.y + ", z=" + this.z + "}";
    }
}
