package com.autobridge.path.movement;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 上浮换气判定（移植自 Soprano/Baritone {@code Surfacing}）。
 *
 * <p>低氧、眼睛在水下且头顶一列直到水面都是水（没有方块顶盖）时才强制上浮。
 * 头顶有顶盖时按住跳跃只会把玩家顶在天花板上，并不能换气。
 */
public final class Surfacing {

    /** 向上最多检查多少格（不是深度上限，只是防止扫整个世界）。 */
    static final int REACH = 64;

    enum Cell {
        AIR, WATER, BLOCKED
    }

    interface Column {
        /** {@code up = 0} 表示眼睛所在格。 */
        Cell at(int up);
    }

    private Surfacing() {
    }

    /** 玩家是否急需上浮换气：低氧且眼睛在水下，同时头顶到空气是直通的。 */
    public static boolean wantsAir(ClientPlayerEntity player, World world) {
        if (player == null || world == null) {
            return false;
        }
        boolean underWater = player.isSubmergedInWater() || MoveGeometry.isEyeUnderwater(world, player);
        return needsAir(player.getAir(), underWater)
                && openToAir(world, BlockPos.ofFloored(player.getX(), player.getEyeY(), player.getZ()));
    }

    /** 只判断氧气/水下条件（不检查头顶是否直通）。 */
    static boolean needsAir(int air, boolean underWater) {
        return underWater && air < MovementSwim.SURFACE_AT_AIR;
    }

    /** 从眼睛所在格向上看，是否只有水直到遇到空气。 */
    public static boolean openToAir(World world, BlockPos eye) {
        if (world == null || eye == null) {
            return false;
        }
        return openToAir(up -> cell(world, eye.getX(), eye.getY() + up, eye.getZ()));
    }

    static boolean openToAir(Column column) {
        for (int up = 0; up <= REACH; up++) {
            switch (column.at(up)) {
                case AIR:
                    return true;
                case BLOCKED:
                    return false;
                default:
                    break;
            }
        }
        // 海洋超过 64 格深或区块未加载：都不在能直接上浮换气的范围内
        return false;
    }

    static Cell cell(World world, int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return Cell.BLOCKED;
        }
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = world.getBlockState(pos);
        if (!state.getCollisionShape(world, pos).isEmpty()) {
            return Cell.BLOCKED;
        }
        FluidState fluid = state.getFluidState();
        if (fluid.isEmpty()) {
            return Cell.AIR;
        }
        // 头顶是岩浆不是换气路线
        return fluid.isIn(FluidTags.WATER) ? Cell.WATER : Cell.BLOCKED;
    }
}
