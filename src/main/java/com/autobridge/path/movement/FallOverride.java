package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import com.autobridge.path.model.PathBlockRules;
/**
 * 落地下滑衔接（Baritone {@code PathExecutor.overrideFall} 的<b>保守子集</b>）。
 *
 * <h2>Baritone 原版做了什么</h2>
 * <p>当当前移动是 {@code MovementFall} 且后面紧跟同方向的 {@code MovementTraverse}（最多连续 3 步）时，
 * Baritone 会把下落目标“延伸”到最后一个 traverse 的落点：下落过程中直接瞄更远的点，落地后不必停顿，
 * 由 {@code overshootTraverse} 近似把路径位置跳过去（它甚至会把 {@code pathPosition} 直接改成落点下标）。
 *
 * <h2>这里的简化（为什么）</h2>
 * <ul>
 *   <li><b>只接管瞄准点</b>：仍然朝更远的落点中心走（减少落地后的减速停顿），但<b>不改</b>
 *       {@code pathIndex}、不跳步——跳步交给 {@code advanceAlongPath} 既有的 +2 预读，风险低得多；</li>
 *   <li><b>不改疾跑</b>：Baritone 在这条分支里会开疾跑，这里保持下落分支原本的
 *       {@code setSprinting(false)}，避免在窄地形上冲过落点；</li>
 *   <li><b>严格的前置条件</b>：落差不超过 3 格、落点不是水、玩家已经离地在空中且基本对准下落列；
 *       连锁 traverse 的落点列必须从落点层到出发层+1 全部可穿过、且落点有可站立支撑，
 *       否则不接管（返回 {@code null}，走原来的下落瞄准）。</li>
 * </ul>
 *
 * <p>想完全关掉时把 {@link #ENABLED} 改成 {@code false} 即可，其余代码不变。
 */
public final class FallOverride {

    /** 是否启用本模块（保守实现，默认开启）。 */
    public static final boolean ENABLED = true;

    /** 最多往下连锁几步平层直走（Baritone：{@code i < pathPosition + 3}）。 */
    public static final int MAX_CHAIN_TRAVERSE = 3;

    /** 离下落列的横向偏差上限：超过就不接管（避免在边缘把玩家拽偏）。 */
    public static final double MAX_LATERAL_OFFSET = 0.4D;

    /** 最大允许落差（Baritone：{@code dir.getY() < -3} 时放弃）。 */
    public static final int MAX_FALL_DROP = 3;

    private FallOverride() {
    }

    /** 衔接建议：瞄哪里、真正会落在哪个节点、连锁了几步。 */
    public static final class Suggestion {

        /** 连锁后的最终落点（路径上的节点）。 */
        public final BlockPos landing;

        /** 下落过程中该瞄准的水平坐标（已比落点中心往回缩 0.4 格，防止冲过）。 */
        public final double aimX;
        public final double aimZ;

        /** 连锁了几步平层直走。 */
        public final int chainedTraverse;

        Suggestion(BlockPos landing, double aimX, double aimZ, int chainedTraverse) {
            this.landing = landing;
            this.aimX = aimX;
            this.aimZ = aimZ;
            this.chainedTraverse = chainedTraverse;
        }

        @Override
        public String toString() {
            return "FallChain{landing=" + MoveGeometry.shortPos(this.landing)
                    + ", chain=" + this.chainedTraverse + "}";
        }
    }

    /**
     * 分析“下落 + 同向平层直走”链。
     *
     * @param world     世界
     * @param path      当前路径（可为 {@code null}）
     * @param pathIndex 当前下落段终点的下标（{@code path[pathIndex] == dest}）
     * @param src       下落段的起点（{@code path[pathIndex-1]}）
     * @param dest      下落段的落点（{@code path[pathIndex]}）
     * @param player    玩家
     * @return 衔接建议；不满足条件返回 {@code null}
     */
    public static Suggestion analyze(World world, List<BlockPos> path, int pathIndex,
                                      BlockPos src, BlockPos dest, ClientPlayerEntity player) {
        return analyze(world, path, pathIndex, src, dest, player, MAX_FALL_DROP);
    }

    /** 使用任务冻结的 {@code maxFallHeight} 限制下落衔接高度（Builder 可独立配置）。 */
    public static Suggestion analyze(World world, List<BlockPos> path, int pathIndex,
                                      BlockPos src, BlockPos dest, ClientPlayerEntity player,
                                      int maxFallHeight) {
        return analyze(world, path, pathIndex, src, dest, player, maxFallHeight, null);
    }

    /** 同上，并优先使用任务冻结的岩浆块行走选项。 */
    public static Suggestion analyze(World world, List<BlockPos> path, int pathIndex,
                                      BlockPos src, BlockPos dest, ClientPlayerEntity player,
                                      int maxFallHeight, CalculationContext context) {
        if (!ENABLED || world == null || player == null || path == null || src == null || dest == null) {
            return null;
        }
        boolean allowMagma = context != null
                ? context.allowWalkOnMagmaBlocks() : PathingConfig.allowWalkOnMagmaBlocks;
        if (pathIndex < 1 || pathIndex >= path.size()) {
            return null;
        }
        if (!path.get(pathIndex).equals(dest)) {
            return null; // pathIndex 必须正好指向下落落点，否则链起点不可信
        }
        if (!MoveGeometry.isFallStep(src, dest)) {
            return null;
        }
        int maxDrop = maxFallHeight > 0 ? maxFallHeight : MAX_FALL_DROP;
        int drop = src.getY() - dest.getY();
        if (drop > maxDrop) {
            return null;
        }
        if (MoveGeometry.isSwimTarget(world, dest)) {
            return null; // 落水交给游泳/落水分支，不做延伸
        }
        if (player.isOnGround()) {
            return null; // 还没离地（或已落地）：不接管
        }
        int dirX = Integer.signum(dest.getX() - src.getX());
        int dirZ = Integer.signum(dest.getZ() - src.getZ());
        if (dirX == 0 && dirZ == 0) {
            return null;
        }
        double lateral = Math.abs((dest.getX() + 0.5D) - player.getX())
                + Math.abs((dest.getZ() + 0.5D) - player.getZ());
        if (lateral > MAX_LATERAL_OFFSET) {
            return null;
        }

        // 落点下标为 pathIndex，后续连锁的 traverse 节点是 path[pathIndex+1 .. pathIndex+MAX_CHAIN_TRAVERSE]。
        // 旧实现从 pathIndex+1 开始且拿 path.get(i+1) 当目标，第一步就要求 path[pathIndex+1].equals(dest)，
        // 恒不成立导致链永远检测不到；这里按“每一步 from=path[i-1]、to=path[i]”正确遍历。
        int last = Math.min(path.size() - 1, pathIndex + MAX_CHAIN_TRAVERSE);
        BlockPos landing = dest;
        int chained = 0;
        for (int i = pathIndex + 1; i <= last; i++) {
            BlockPos from = landing;
            if (!path.get(i - 1).equals(landing)) {
                break; // 链必须连续
            }
            BlockPos to = path.get(i);
            if (to.getY() != from.getY()) {
                break; // 只吃平层直走（Baritone 只吃 MovementTraverse）
            }
            if (to.getX() - from.getX() != dirX || to.getZ() - from.getZ() != dirZ) {
                break; // 必须同方向
            }
            boolean passable = true;
            for (int y = to.getY(); y <= src.getY() + 1; y++) {
                if (!PathBlockRules.canFullyPassThrough(world, new BlockPos(to.getX(), y, to.getZ()))) {
                    passable = false;
                    break;
                }
            }
            if (!passable) {
                break;
            }
            if (!PathBlockRules.canWalkOn(world, to.down(), allowMagma)) {
                break;
            }
            landing = to;
            chained++;
        }
        if (chained == 0) {
            return null;
        }
        // 瞄准点 = 落点中心 + 方向 × (连锁步数 − 0.4)：比最终落点往回缩 0.4 格（Baritone 同式）
        double len = chained - 0.4D;
        double aimX = (dest.getX() + 0.5D) + dirX * len;
        double aimZ = (dest.getZ() + 0.5D) + dirZ * len;
        return new Suggestion(landing, aimX, aimZ, chained);
    }
}
