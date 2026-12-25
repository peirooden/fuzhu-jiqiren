package com.autobridge.mining;

import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.ScaffoldingBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 挖掘目标的合理性判断（对齐 Baritone/Soprano {@code MineProcess.plausibleToBreak / isNextToAir}
 * 以及 {@code FallingColumn}）。
 *
 * <p>目标筛选与寻路/执行器的“可破坏”判定共用 {@link PathBlockRules#canBreak(World, BlockPos)}，
 * 这样不会出现“被选成目标却挖不了”的方块。</p>
 */
public final class MineRules {

    /** 竖挖时最多向上追踪的坠落方块堆高度（Soprano {@code FallingColumn.MAX_HEIGHT}）。 */
    private static final int FALLING_MAX_HEIGHT = 16;
    /** 坠落柱最多向下追踪的格数（Soprano {@code FallingColumn.MAX_DROP}）。 */
    private static final int FALLING_MAX_DROP = 64;

    private MineRules() {
    }

    /** 该方块是否值得且能够被破坏。 */
    public static boolean plausibleToBreak(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return false;
        }
        if (!PathBlockRules.canBreak(world, pos)) {
            return false;
        }
        BlockState above = world.isInBuildLimit(pos.up()) ? world.getBlockState(pos.up()) : Blocks.AIR.getDefaultState();
        BlockState below = world.isInBuildLimit(pos.down()) ? world.getBlockState(pos.down()) : Blocks.AIR.getDefaultState();
        return !(above.isOf(Blocks.BEDROCK) && below.isOf(Blocks.BEDROCK));
    }

    /** 是否紧邻空气/透明方块（Baritone {@code isNextToAir}，默认曼哈顿半径 1）。 */
    public static boolean isNextToAir(World world, BlockPos pos) {
        return isNextToAir(world, pos, 1);
    }

    /**
     * {@link #isNextToAir(World, BlockPos)} 的半径重载（Baritone {@code allowOnlyExposedOresDistance}）：
     * 搜索曼哈顿距离 {@code <= radius} 的邻格，任一格为空气/透明方块（含无碰撞）即视为暴露。
     */
    public static boolean isNextToAir(World world, BlockPos pos, int radius) {
        if (world == null || pos == null) {
            return false;
        }
        int r = Math.max(0, Math.min(8, radius));
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > r) {
                        continue;
                    }
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos neighbor = pos.add(dx, dy, dz);
                    if (!world.isInBuildLimit(neighbor)) {
                        continue;
                    }
                    BlockState state = world.getBlockState(neighbor);
                    if (state.isAir() || state.isOf(Blocks.LAVA) || state.isOf(Blocks.WATER)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 方块是否为坠落方块（沙/砂砾等；保留旧 API）。 */
    public static boolean isFalling(BlockState state) {
        return state != null && state.getBlock() instanceof FallingBlock;
    }

    /**
     * 是否属于“会受重力坠落”的方块状态（Soprano {@code FallingColumn.isFalling}）：
     * 坠落方块以及距离 >= 7 的松散脚手架。
     */
    public static boolean isFallingState(BlockState state) {
        if (state == null) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof FallingBlock) {
            return true;
        }
        return block instanceof ScaffoldingBlock
                && state.contains(ScaffoldingBlock.DISTANCE)
                && state.get(ScaffoldingBlock.DISTANCE) >= 7;
    }

    /** 坠落方块在 {@code landing - 1} 处是否会停下（Soprano {@code FallingColumn.stops} 近似）。 */
    private static boolean stopsFall(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty() && !state.isReplaceable();
    }

    /**
     * 破坏 {@code pos} 时，上方坠落方块列重新落地后是否覆盖 {@code [lowY, highY]}
     * （对应 Soprano {@code FallingColumn.landsOn}）。
     */
    public static boolean fallingColumnLandsOn(World world, BlockPos pos, int lowY, int highY) {
        if (world == null || pos == null) {
            return false;
        }
        int height = 0;
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        while (height < FALLING_MAX_HEIGHT) {
            cursor.set(pos.getX(), pos.getY() + 1 + height, pos.getZ());
            if (!world.isInBuildLimit(cursor) || !isFallingState(world.getBlockState(cursor))) {
                break;
            }
            height++;
        }
        if (height == 0) {
            return false;
        }
        int landing = pos.getY();
        for (int steps = 0; steps < FALLING_MAX_DROP; steps++) {
            cursor.set(pos.getX(), landing - 1, pos.getZ());
            if (!world.isInBuildLimit(cursor) || stopsFall(world.getBlockState(cursor))) {
                break;
            }
            landing--;
        }
        return landing <= highY && landing + height - 1 >= lowY;
    }

    /**
     * 能否安全地从下方/同列挖掉 {@code pos}：若上方坠落柱会落到玩家脚/头两格则拒绝
     * （对齐 Baritone {@code MineProcess.safeToMineFromBelow}）。
     */
    public static boolean safeToMineFromBelow(World world, BlockPos pos, BlockPos playerFeet) {
        if (playerFeet == null) {
            return true;
        }
        return !fallingColumnLandsOn(world, pos, playerFeet.getY(), playerFeet.getY() + 1);
    }

    /** 方块是否属于不可破坏的基础方块（基岩/屏障等）。 */
    public static boolean isUnbreakable(BlockState state) {
        return state != null && (state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)
                || state.isOf(Blocks.END_PORTAL_FRAME));
    }

    /**
     * 资源类目标（圆石/原木/甘蔗/竹子/沙子）的宽松可挖判定：
     * 允许重力方块、无碰撞植物和邻水方块（这些都会被路径清理用的
     * {@link PathBlockRules#canBreak} 拒绝），但仍拒绝液体、危险方块、不可破坏方块。
     */
    public static boolean canMineReachTarget(World world, BlockPos pos, BlockState state) {
        if (world == null || pos == null || state == null || state.isAir()) {
            return false;
        }
        if (!world.isInBuildLimit(pos)) {
            return false;
        }
        if (!state.getFluidState().isEmpty() || PathBlockRules.isHazardous(state)) {
            return false;
        }
        if (state.isOf(Blocks.MOVING_PISTON) || state.isOf(Blocks.ICE)
                || state.getBlock() instanceof net.minecraft.block.InfestedBlock) {
            return false;
        }
        return state.getHardness(world, pos) >= 0.0F;
    }
}
