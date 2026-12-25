package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;

import com.autobridge.path.model.PathBlockRules;
/**
 * 移动几何与方块判定的静态工具（集合了 Baritone 各 {@code Movement} 的 {@code calculateValidPositions}
 * 近似、站位/偏离距离计算，以及攀爬/跑酷/下落/水格的判定）。
 *
 * <p>纯函数：只读世界与配置，不持有状态。执行器（{@code PathExecutor}）、分类器
 * （{@link PathMoveClassifier}）、成本前瞻（{@code MovementLookahead}）与疾跑规划（{@code SprintPlanner}）
 * 共用这一套几何，避免多处复制判定导致行为分叉。
 */
public final class MoveGeometry {

    private MoveGeometry() {
    }

    // ---------------------------------------------------------------- 位置/日志

    public static String shortPos(BlockPos pos) {
        return pos == null ? "-" : "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }

    /**
     * 寻路节点空间中的玩家位置。
     *
     * <p>寻路节点表示“脚上方的空气格”：支撑方块在 {@code node.down()}，所以站在满方块上时
     * 节点 y = 方块 y + 1。但耕地、土径、灵魂沙、箱子、地毯、底部台阶等低矮可站立方块的顶面不足 1 格，
     * 玩家脚底仍落在支撑方块自身坐标内，直接取 {@code player.getBlockPos()} 会比路径节点少 1 格，
     * 导致执行层误以为每一步都是上台阶并反复起跳。这里在落地且脚下是低矮可站立方块时把 y 修正回路径空间。
     */
    public static BlockPos pathPos(World world, ClientPlayerEntity player) {
        return pathPos(world, player, null);
    }

    public static BlockPos pathPos(World world, ClientPlayerEntity player, CalculationContext context) {
        if (player == null) {
            return null;
        }
        BlockPos raw = player.getBlockPos();
        if (world == null || !player.isOnGround()) {
            return raw;
        }
        boolean allowMagma = context != null
                ? context.allowWalkOnMagmaBlocks() : PathingConfig.allowWalkOnMagmaBlocks;
        boolean allowDoors = context != null
                ? context.allowOpenDoors() : PathingConfig.allowOpenDoors;
        BlockState rawState = world.getBlockState(raw);
        // 地毯 / 底部半砖 / 薄雪层本身属于 canWalkThrough（可穿过低方块），但玩家正踩在它的
        // 碰撞面上时，脚部仍位于该方块坐标内；路径节点表示的是脚上方的空气格，必须修正到 raw.up()。
        // 旧逻辑若同时要求 !canWalkThrough，会让这些低方块上的 playerPos 比路径节点低 1 格，
        // 执行器每一步都误判为约 0.9 格上台阶并持续按跳跃键。
        boolean walkable = PathBlockRules.canWalkOn(world, raw, allowMagma);
        boolean lowWalkableSupport = PathBlockRules.isLowPassableBlock(rawState) && walkable;
        if (lowWalkableSupport
                || (walkable && !PathBlockRules.canWalkThrough(world, raw, allowDoors))) {
            VoxelShape shape = rawState.getCollisionShape(world, raw);
            if (!shape.isEmpty() && shape.getMax(Direction.Axis.Y) < 0.999D) {
                return raw.up();
            }
        }
        return raw;
    }

    public static String blockId(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return "-";
        }
        try {
            BlockState state = world.getBlockState(pos);
            return net.minecraft.registry.Registries.BLOCK.getId(state.getBlock()).toString();
        } catch (Exception e) {
            return "ERR";
        }
    }

    public static boolean isSolid(World world, BlockPos pos) {
        return world != null && pos != null && !world.getBlockState(pos).getCollisionShape(world, pos).isEmpty();
    }

    /** 支撑方块四周可站立方块摘要（仅用于诊断日志）。 */
    public static String supportAnchorSummary(World world, BlockPos support) {
        return supportAnchorSummary(world, support, PathingConfig.allowWalkOnMagmaBlocks);
    }

    public static String supportAnchorSummary(World world, BlockPos support, boolean allowMagma) {
        StringBuilder sb = new StringBuilder();
        for (Direction side : Direction.values()) {
            if (side == Direction.UP) {
                continue;
            }
            BlockPos p = support.offset(side);
            if (PathBlockRules.canWalkOn(world, p, allowMagma)) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(side).append('=').append(world.getBlockState(p).getBlock().getName().getString());
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    // ---------------------------------------------------------------- 水/攀爬/跑酷/下落

    public static boolean isWaterCell(World world, BlockPos pos) {
        return PathBlockRules.isWater(world.getBlockState(pos));
    }

    /** 水里的目标格（水面格或水下格）：允许游泳时不需要给这类节点垫支撑。 */
    public static boolean isSwimTarget(World world, BlockPos pos) {
        return PathingConfig.allowSwimming
                && (PathBlockRules.isWater(world.getBlockState(pos)) || isWaterCell(world, pos.up()));
    }

    public static boolean isEyeUnderwater(World world, ClientPlayerEntity player) {
        BlockPos eye = BlockPos.ofFloored(player.getX(), player.getEyeY(), player.getZ());
        return PathBlockRules.isWater(world.getBlockState(eye));
    }

    /** 玩家当前是否在水里（正在触碰水，或脚/头所在格是水）。 */
    public static boolean isPlayerInWater(World world, ClientPlayerEntity player, BlockPos playerPos) {
        return player.isTouchingWater()
                || PathBlockRules.isWater(world.getBlockState(playerPos))
                || PathBlockRules.isWater(world.getBlockState(playerPos.up()));
    }

    /** 攀爬步：同列上下 1 格，且起终点都是可攀爬方块。 */
    public static boolean isClimbStep(World world, BlockPos from, BlockPos to) {
        if (from.getX() != to.getX() || from.getZ() != to.getZ()) {
            return false;
        }
        if (Math.abs(to.getY() - from.getY()) != 1) {
            return false;
        }
        return PathBlockRules.isClimbable(world.getBlockState(from))
                && PathBlockRules.isClimbable(world.getBlockState(to));
    }

    /** 立柱步：同列竖直上升 1 格（在脚下垫一块再跳上去）。 */
    public static boolean isPillarStep(BlockPos from, BlockPos to) {
        return from != null && to != null
                && from.getX() == to.getX() && from.getZ() == to.getZ()
                && to.getY() == from.getY() + 1;
    }

    /** 跑酷步：水平直线跨 2 格以上（同层或上跳一格）。 */
    public static boolean isParkourStep(BlockPos from, BlockPos target) {
        int dx = Math.abs(target.getX() - from.getX());
        int dz = Math.abs(target.getZ() - from.getZ());
        boolean straight = (dx >= 2 && dz == 0) || (dz >= 2 && dx == 0);
        return straight && (target.getY() == from.getY() || target.getY() == from.getY() + 1);
    }

    /** 下落步：水平相邻、下落 2 格以上（Baritone MovementFall，1 格下降按普通下台阶走）。 */
    public static boolean isFallStep(BlockPos from, BlockPos target) {
        int dx = Math.abs(target.getX() - from.getX());
        int dz = Math.abs(target.getZ() - from.getZ());
        return dx + dz <= 1 && target.getY() <= from.getY() - 2;
    }

    // ---------------------------------------------------------------- 偏离/对准几何

    /** 玩家水平位置到路径段（prev -> target 中心连线）的距离，投影夹在线段内。 */
    public static double distanceToSegmentLine(ClientPlayerEntity player, BlockPos prev, BlockPos target) {
        double ax = prev.getX() + 0.5D;
        double az = prev.getZ() + 0.5D;
        double bx = target.getX() + 0.5D;
        double bz = target.getZ() + 0.5D;
        double abx = bx - ax;
        double abz = bz - az;
        double len2 = abx * abx + abz * abz;
        double t = len2 > 1.0E-6D
                ? ((player.getX() - ax) * abx + (player.getZ() - az) * abz) / len2
                : 0.0D;
        t = Math.max(0.0D, Math.min(1.0D, t));
        double cx = ax + abx * t;
        double cz = az + abz * t;
        return Math.hypot(player.getX() - cx, player.getZ() - cz);
    }

    /** 玩家相对路径段（from -> to 水平连线）的垂直偏移距离，用于上台阶/跑酷时对准直线轴。 */
    public static double perpendicularOffset(BlockPos from, BlockPos to, ClientPlayerEntity player) {
        double ax = to.getX() - from.getX();
        double az = to.getZ() - from.getZ();
        double len = Math.hypot(ax, az);
        if (len < 1.0E-6D) {
            return 0.0D;
        }
        double ux = ax / len;
        double uz = az / len;
        double rx = player.getX() - (from.getX() + 0.5D);
        double rz = player.getZ() - (from.getZ() + 0.5D);
        return Math.abs(rx * uz - rz * ux);
    }

    // ---------------------------------------------------------------- 合法站位（对齐 Baritone calculateValidPositions）

    /**
     * 一格位移的“合法站位”几何近似：
     * <ul>
     *   <li>直走/上台阶/下台阶：起点、终点（上台阶含起点上方、退一步的列；下台阶含终点上方与冲过一格）；</li>
     *   <li>下落：起点 + 落点整列（落点 y 到起点 y+1）；</li>
     *   <li>跑酷：起点到落点路径上每一列的脚/头两层；</li>
     *   <li>对角：两个直角边角格（上升/下降多含一层）；</li>
     *   <li>同列竖直（攀爬/柱式上搭/向下挖）：起点到终点整列。</li>
     * </ul>
     */
    public static boolean isPositionOnSegment(BlockPos src, BlockPos dest, BlockPos pos) {
        if (pos.equals(src) || pos.equals(dest)) {
            return true;
        }
        int dx = dest.getX() - src.getX();
        int dz = dest.getZ() - src.getZ();
        int dy = dest.getY() - src.getY();
        int adx = Math.abs(dx);
        int adz = Math.abs(dz);
        if (adx == 0 && adz == 0) {
            if (pos.getX() != src.getX() || pos.getZ() != src.getZ()) {
                return false;
            }
            int lo = Math.min(src.getY(), dest.getY());
            int hi = Math.max(src.getY(), dest.getY());
            return pos.getY() >= lo && pos.getY() <= hi;
        }
        if (adx == 1 && adz == 1) {
            int dirX = Integer.signum(dx);
            int dirZ = Integer.signum(dz);
            int ax = src.getX() + dirX;
            int az = src.getZ();
            int bx = src.getX();
            int bz = src.getZ() + dirZ;
            if (pos.getX() == ax && pos.getZ() == az) {
                return nearSegmentY(pos.getY(), src.getY(), dest.getY());
            }
            if (pos.getX() == bx && pos.getZ() == bz) {
                return nearSegmentY(pos.getY(), src.getY(), dest.getY());
            }
            return false;
        }
        if (adx == 0 || adz == 0) {
            int dirX = Integer.signum(dx);
            int dirZ = Integer.signum(dz);
            if (adx == 0 && pos.getX() != src.getX()) {
                return false;
            }
            if (adz == 0 && pos.getZ() != src.getZ()) {
                return false;
            }
            int stepX = dx != 0 ? (pos.getX() - src.getX()) * dirX : 0;
            int stepZ = dz != 0 ? (pos.getZ() - src.getZ()) * dirZ : 0;
            int steps = Math.max(adx, adz);
            // 下台阶时 Baritone 允许冲过落点一格（fakeDest），必须先于“步数在 [0, steps] 内”的检查
            if (dy == -1 && steps == 1 && pos.getY() == dest.getY()
                    && stepX + stepZ == 2 && (stepX == 2 || stepZ == 2)) {
                return true;
            }
            if (stepX < 0 || stepZ < 0 || stepX > steps || stepZ > steps) {
                return false;
            }
            if (stepX != 0 && stepZ != 0) {
                return false;
            }
            int loY = Math.min(src.getY(), dest.getY());
            int hiY = Math.max(src.getY(), dest.getY());
            return pos.getY() >= loY && pos.getY() <= hiY;
        }
        return false;
    }

    private static boolean nearSegmentY(int y, int a, int b) {
        int lo = Math.min(a, b);
        int hi = Math.max(a, b);
        return y >= lo && y <= hi;
    }

    /**
     * 一个移动的“合法站位集合”的近似枚举（{@link #isPositionOnSegment} 的显式展开版）。
     *
     * <p>与 {@code isPositionOnSegment} 必须保持等价——单元测试/调试可以拿它来对照；
     * 执行器本身用 {@code isPositionOnSegment} 逐个判定，避免每次构造集合。
     */
    public static List<BlockPos> validPositions(BlockPos src, BlockPos dest) {
        List<BlockPos> out = new ArrayList<>();
        int dx = dest.getX() - src.getX();
        int dz = dest.getZ() - src.getZ();
        int dy = dest.getY() - src.getY();
        int adx = Math.abs(dx);
        int adz = Math.abs(dz);
        int loY = Math.min(src.getY(), dest.getY());
        int hiY = Math.max(src.getY(), dest.getY());
        if (adx == 0 && adz == 0) {
            for (int y = loY; y <= hiY; y++) {
                out.add(new BlockPos(src.getX(), y, src.getZ()));
            }
            return out;
        }
        if (adx == 1 && adz == 1) {
            int dirX = Integer.signum(dx);
            int dirZ = Integer.signum(dz);
            for (int y = loY; y <= hiY; y++) {
                out.add(new BlockPos(src.getX() + dirX, y, src.getZ()));
                out.add(new BlockPos(src.getX(), y, src.getZ() + dirZ));
            }
            return out;
        }
        if (adx == 0 || adz == 0) {
            int steps = Math.max(adx, adz);
            int dirX = Integer.signum(dx);
            int dirZ = Integer.signum(dz);
            for (int s = 0; s <= steps; s++) {
                for (int y = loY; y <= hiY; y++) {
                    out.add(new BlockPos(src.getX() + dirX * s, y, src.getZ() + dirZ * s));
                }
            }
            if (dy == -1 && steps == 1) {
                // 与 isPositionOnSegment 的 fakeDest 分支保持一致：冲过落点一格只允许在落点层（dest.y），
                // 不是 src 层；旧实现把 loY..hiY 全加上，和逐点判定不等价。
                out.add(new BlockPos(src.getX() + dirX * 2, dest.getY(), src.getZ() + dirZ * 2));
            }
            return out;
        }
        return out;
    }
}
