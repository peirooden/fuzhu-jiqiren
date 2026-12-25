package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 顶头跳（HeadHit，移植自 Soprano {@code PathExecutor.headHitJump}）。
 *
 * <p>在 1x2 走廊等低天花板下，平层行走时起跳会立刻顶头，但起跳初速度带来的疾跑加速仍然有效。
 * 只在平层 traverse/diagonal、着地、不在液体/水中、不潜行、前方路径不拐弯也不缺少支撑时触发。
 */
public final class HeadHit {

    /** 是否启用顶头跳（Soprano 默认关闭；接入配置后由配置写入）。 */
    public static boolean enabled = false;

    /** 是否允许对角移动触发顶头跳。 */
    public static boolean diagonals = true;

    private HeadHit() {
    }

    /** 当前移动类型是否允许顶头跳。 */
    public static boolean canStart(Movement current, ClientPlayerEntity player, World world, BlockPos playerPos,
                                   boolean sneaking, boolean busyAction, CalculationContext context) {
        if (!enabled || current == null || player == null || world == null || playerPos == null) {
            return false;
        }
        boolean flatTraverse = current instanceof MovementTraverse;
        boolean flatDiagonal = current instanceof MovementDiagonal;
        if ((!flatTraverse && !flatDiagonal) || current.dy() != 0) {
            return false;
        }
        if (flatDiagonal && !diagonals) {
            return false;
        }
        if (!player.isOnGround() || player.isTouchingWater() || player.isSwimming()
                || player.isClimbing() || sneaking || busyAction) {
            return false;
        }
        if (PathBlockRules.isLiquid(world.getBlockState(playerPos))) {
            return false;
        }
        // 正在挖掘时不跳：跳着挖速度慢 5 倍
        return current.getState().getInputStates().getOrDefault(MovementState.Input.BREAK, false) == false;
    }

    /** 玩家是否已在能稳定顶头的天花板下（且不是刚进入走廊的入口边缘）。 */
    public static boolean underHeadBonkCeiling(World world, ClientPlayerEntity player, BlockPos dir, BlockPos feet) {
        if (world == null || player == null || feet == null || dir == null) {
            return false;
        }
        BlockPos ceiling = feet.up(2);
        if (PathBlockRules.canFullyPassThrough(world, ceiling)
                || !PathBlockRules.isBlockNormalCube(world, ceiling)) {
            return false;
        }
        return clearOfCeilingEntrance(world, player, feet, dir.getX(), 0)
                && clearOfCeilingEntrance(world, player, feet, 0, dir.getZ());
    }

    private static boolean clearOfCeilingEntrance(World world, ClientPlayerEntity player, BlockPos feet, int dx, int dz) {
        if (dx == 0 && dz == 0) {
            return true;
        }
        BlockPos behind = feet.add(-dx, 2, -dz);
        if (PathBlockRules.canFullyPassThrough(world, behind)) {
            double flatDist = Math.abs(dx * (behind.getX() + 0.5D - player.getX()))
                    + Math.abs(dz * (behind.getZ() + 0.5D - player.getZ()));
            return flatDist >= 0.8D;
        }
        return true;
    }

    /**
     * 顶头跳的动量能多带出一两格：要求当前方向后两格仍是同方向路径，且落点地面可站、不是液体。
     *
     * @param path      节点列表（path[i] 是第 i 个目标节点）
     * @param pathIndex 当前目标节点下标
     * @param dir       当前移动的方向（{@code to - from}）
     */
    public static boolean clearOfLedgesAhead(World world, List<BlockPos> path, int pathIndex, BlockPos dir,
                                             CalculationContext context) {
        if (world == null || path == null || dir == null) {
            return false;
        }
        for (int i = 1; i <= 2; i++) {
            int nextIndex = pathIndex + i;
            if (nextIndex >= path.size()) {
                return false;
            }
            BlockPos prev = path.get(nextIndex - 1);
            BlockPos next = path.get(nextIndex);
            if (next.getX() - prev.getX() != dir.getX()
                    || next.getY() - prev.getY() != dir.getY()
                    || next.getZ() - prev.getZ() != dir.getZ()) {
                return false;
            }
            BlockPos floor = next.down();
            if (PathBlockRules.isLiquid(world.getBlockState(floor))
                    || !Movement.canWalkOn(world, floor, context)) {
                return false;
            }
        }
        return true;
    }
}
