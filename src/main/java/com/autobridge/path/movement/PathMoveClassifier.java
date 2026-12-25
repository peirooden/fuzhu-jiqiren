package com.autobridge.path.movement;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.PathBlockRules;

/**
 * 移动类型分类器：从相邻路径点 + 当前世界状态推导 {@link PathMoveType}。
 *
 * <p>判定顺序与执行器的分派顺序保持一致（攀爬 → 同列竖直 → 跑酷 → 下落 → 对角 → 4 向直走），
 * 最后再用水格判定把“目标在水里”的普通位移改判成 {@link PathMoveType#SWIM}。
 * 分类是<b>建议性</b>的：执行器仍然按运行期状态（玩家是否在水里、是否站在地上等）决定走哪个分支，
 * 因此分类结果不会改变既有行为，只供前瞻/疾跑/调试使用。
 */
public final class PathMoveClassifier {

    private PathMoveClassifier() {
    }

    /**
     * 由世界状态分类；结果永不返回 {@code null}（无法归类时返回 {@link PathMoveType#UNKNOWN}）。
     */
    public static PathMoveType classify(World world, BlockPos from, BlockPos to) {
        return classify(world, from, to, null);
    }

    /**
     * 由世界状态分类，使用冻结任务上下文里的岩浆块行走选项；没有上下文时退回全局配置。
     */
    public static PathMoveType classify(World world, BlockPos from, BlockPos to, CalculationContext context) {
        if (world == null || from == null || to == null || from.equals(to)) {
            return PathMoveType.UNKNOWN;
        }
        if (MoveGeometry.isClimbStep(world, from, to)) {
            return to.getY() > from.getY() ? PathMoveType.CLIMB_UP : PathMoveType.CLIMB_DOWN;
        }
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();
        int adx = Math.abs(dx);
        int adz = Math.abs(dz);

        // 同列竖直（水中上浮/下潜 / 柱式上搭 / 向下挖）
        if (adx == 0 && adz == 0) {
            if (MoveGeometry.isSwimTarget(world, to)) {
                return PathMoveType.SWIM;
            }
            if (dy > 0) {
                return PathMoveType.PILLAR;
            }
            if (dy < 0) {
                return PathMoveType.DOWNWARD;
            }
            return PathMoveType.UNKNOWN;
        }

        PathMoveType geometric;
        if (MoveGeometry.isParkourStep(from, to)) {
            BlockPos support = to.down();
            if (!MoveGeometry.isSwimTarget(world, to)
                    && !PathBlockRules.canWalkOn(world, support, Movement.allowWalkOnMagmaBlocks(context))) {
                geometric = PathMoveType.PARKOUR_PLACE;
            } else if (dy > 0) {
                geometric = PathMoveType.PARKOUR_ASCEND;
            } else {
                geometric = PathMoveType.PARKOUR;
            }
        } else if (MoveGeometry.isFallStep(from, to)) {
            geometric = PathMoveType.FALL;
        } else if (adx == 1 && adz == 1) {
            if (dy > 0) {
                geometric = PathMoveType.DIAGONAL_ASCEND;
            } else if (dy < 0) {
                geometric = PathMoveType.DIAGONAL_DESCEND;
            } else {
                geometric = PathMoveType.DIAGONAL;
            }
        } else if (adx == 0 || adz == 0) {
            if (dy > 0) {
                geometric = PathMoveType.ASCEND;
            } else if (dy < 0) {
                geometric = PathMoveType.DESCEND;
            } else {
                geometric = PathMoveType.TRAVERSE;
            }
        } else {
            geometric = PathMoveType.UNKNOWN;
        }

        // 目标格在水里（水面/水下）且不是跑酷/下落段：归到 SWIM，方便前瞻按水速估算
        if (geometric != PathMoveType.UNKNOWN
                && !geometric.isParkour()
                && !geometric.isFall()
                && MoveGeometry.isSwimTarget(world, to)) {
            return PathMoveType.SWIM;
        }
        return geometric;
    }

    /** 由累计代价数组取第 {@code index} 步的估算代价；取不到返回 {@link Double#NaN}。 */
    public static double estimatedCost(double[] costs, int index) {
        if (costs == null || index < 1 || index >= costs.length) {
            return Double.NaN;
        }
        double now = costs[index];
        double prev = costs[index - 1];
        if (!Double.isFinite(now) || !Double.isFinite(prev)) {
            return Double.NaN;
        }
        double diff = now - prev;
        return diff >= 0.0D ? diff : Double.NaN;
    }
}
