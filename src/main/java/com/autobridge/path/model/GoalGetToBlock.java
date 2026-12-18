package com.autobridge.path.model;

import java.util.Objects;

import net.minecraft.util.math.BlockPos;

/**
 * “走到目标方块旁边”目标：不要进入目标方块本身，而是停在它六个面直接相邻的任意一格（等价于
 * 站在目标方块上/下/四周紧贴的一格）。适合“走到箱子/工作台/熔炉前操作”这类场景（参考 Baritone
 * {@code GoalGetToBlock}）。
 *
 * <p>判定细节：设 {@code dx = x - this.x}、{@code dy = y - this.y}、{@code dz = z - this.z}，
 * 竖直方向用 {@code dy < 0 ? dy + 1 : dy} 修正，使“目标下方一格（y = this.y - 1）”与“目标上方一格
 * （y = this.y + 1）”都被视为距离 1，于是：
 * {@code |dx| + |修正后的 dy| + |dz| <= 1}（注：目标方块本身距离 0，同样算已到达，与 Baritone 一致）。
 *
 * <p>启发式 = {@link GoalBlock#calculate(double, int, double)}（水平 octile + 竖直修正差值），
 * 与判定保持同一坐标系：到达相邻格时启发式为 1 格步行代价（约 4.6 tick，而非 0——判定优先于启发式，
 * {@code PathSearch} 先看 {@code isInGoal}，故不影响正确性），非负且有限。
 */
public final class GoalGetToBlock implements Goal {

    private final int x;
    private final int y;
    private final int z;

    public GoalGetToBlock(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public GoalGetToBlock(BlockPos pos) {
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
     * 与目标方块面相邻（曼哈顿修正距离 <= 1）即算到达；目标方块本身（距离 0）也算到达。
     */
    @Override
    public boolean isInGoal(int x, int y, int z) {
        int xDiff = x - this.x;
        int yDiff = y - this.y;
        int zDiff = z - this.z;
        return Math.abs(xDiff) + Math.abs(yDiff < 0 ? yDiff + 1 : yDiff) + Math.abs(zDiff) <= 1;
    }

    /**
     * 到“目标相邻格”的代价估计（按 1 格修正曼哈顿差计）；目标相邻格约为 1 格步行代价。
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
        if (!(o instanceof GoalGetToBlock other)) {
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
        return "GoalGetToBlock{x=" + this.x + ", y=" + this.y + ", z=" + this.z + "}";
    }
}
