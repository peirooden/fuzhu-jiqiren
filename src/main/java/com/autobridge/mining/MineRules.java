package com.autobridge.mining;

import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 挖掘目标的合理性判断（对齐 Baritone {@code MineProcess.plausibleToBreak / isNextToAir}）。
 *
 * <p>目标筛选与寻路/执行器的“可破坏”判定共用 {@link PathBlockRules#canBreak(World, BlockPos)}，
 * 这样不会出现“被选成目标却挖不了”的方块。</p>
 */
public final class MineRules {

    private static final int[][] NEXT_TO_AIR_OFFSETS = {
            {0, 0, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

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
        for (int[] offset : NEXT_TO_AIR_OFFSETS) {
            BlockPos neighbor = pos.add(offset[0], offset[1], offset[2]);
            if (!world.isInBuildLimit(neighbor)) {
                continue;
            }
            BlockState state = world.getBlockState(neighbor);
            if (state.isAir() || state.isTransparent(world, neighbor)
                    || state.getCollisionShape(world, neighbor).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** 方块是否为坠落方块（沙/砂砾等）。 */
    public static boolean isFalling(BlockState state) {
        return state != null && state.getBlock() instanceof net.minecraft.block.FallingBlock;
    }

    /** 方块是否属于不可破坏的基础方块（基岩/屏障等）。 */
    public static boolean isUnbreakable(BlockState state) {
        return state != null && (state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)
                || state.isOf(Blocks.END_PORTAL_FRAME));
    }
}
