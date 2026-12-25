package com.autobridge.path.movement;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathBlockRules;
import com.autobridge.path.model.PathNode;
import com.autobridge.path.model.PathWorldView;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * Static ports of all PurePathSearch search-time helpers, taking explicit
 * {@link PathWorldView}, {@link MoveOptions} and {@link CalculationContext} instead of
 * search instance fields.
 *
 * <p>Pure mechanical extraction: formulas, preconditions, ordering and null-context
 * fallbacks are preserved exactly.
 */
public final class MovementHelper {

    /** 对角步的距离系数。 */
    public static final double SQRT_2 = Math.sqrt(2.0D);

    /** 三维对角（水平斜向 + 上下 1 格）水中移动的距离系数。 */
    public static final double SQRT_3 = Math.sqrt(3.0D);

    /** 疑似流水在水速基础上的额外惩罚，让路径尽量绕开瀑布边缘。 */
    public static final double FLOWING_WATER_PENALTY = ActionCosts.WATER_ONE_BLOCK_COST;

    /** 跑酷向上跳的最大水平距离（Baritone：最多 3 格且必须疾跑）。 */
    public static final int MAX_PARKOUR_ASCEND_DISTANCE = 3;

    /** 走跳能跨过的最大空隙格数。 */
    public static final int WALK_JUMP_MAX_GAP = 1;

    /** 疾跑跳能跨过的最大间隙格数。 */
    public static final int SPRINT_JUMP_MAX_GAP = 3;

    /** 极限跳（4 格间隙）的最大间隙格数。 */
    public static final int EXTREME_JUMP_MAX_GAP = 4;

    public static final int NO_LANDING = Integer.MIN_VALUE;

    private static final int[] CARDINAL_DX = {1, -1, 0, 0};
    private static final int[] CARDINAL_DZ = {0, 0, 1, -1};

    /** 放方块时可贴靠的方向：水平四方 + 下方（不含上方）。 */
    private static final int[] ANCHOR_DX = {0, 0, 1, -1, 0};
    private static final int[] ANCHOR_DY = {0, 0, 0, 0, -1};
    private static final int[] ANCHOR_DZ = {-1, 1, 0, 0, 0};

    private MovementHelper() {
    }

    // ================================================================
    // 世界范围 / 区块
    // ================================================================

    public static boolean inWorldY(PathWorldView world, int y) {
        int bottomY = world.getBottomY();
        return y >= bottomY && y < bottomY + world.getHeight();
    }

    public static boolean isColumnLoaded(PathWorldView world, int x, int z) {
        return world.isChunkLoaded(x >> 4, z >> 4);
    }

    public static boolean touchesUnloadedBorder(PathWorldView world, int x, int z) {
        for (int i = 0; i < 4; i++) {
            if (!world.isChunkLoaded((x + CARDINAL_DX[i]) >> 4, (z + CARDINAL_DZ[i]) >> 4)) {
                return true;
            }
        }
        return false;
    }

    // ================================================================
    // 水体判定
    // ================================================================

    /**
     * 寻路允许使用的游泳节点：只允许水面层（脚在水里、头在水面以上且可穿过）。
     */
    public static boolean isSwimNode(PathWorldView world, MoveOptions opts, int x, int y, int z) {
        if (!opts.allowSwimming() || !inWorldY(world, y) || !inWorldY(world, y + 1)) {
            return false;
        }
        return world.isWaterSurface(x, y, z)
                && world.isPassable(x, y, z)
                && world.isPassable(x, y + 1, z);
    }

    /** 任意水深的水体节点：仅用于水陆切换判定与“从水下上浮到水面”。 */
    public static boolean isWaterBodyNode(PathWorldView world, MoveOptions opts, int x, int y, int z) {
        if (!opts.allowSwimming() || !inWorldY(world, y) || !inWorldY(world, y + 1)) {
            return false;
        }
        return world.isWater(x, y, z)
                && world.isPassable(x, y, z)
                && world.isPassable(x, y + 1, z);
    }

    /** 全淹没水格（脚和头都在水里）：不允许作为普通寻路节点。 */
    public static boolean isSubmergedNode(PathWorldView world, MoveOptions opts, int x, int y, int z) {
        if (!opts.allowSwimming() || !inWorldY(world, y) || !inWorldY(world, y + 1)) {
            return false;
        }
        return world.isWater(x, y, z) && world.isWater(x, y + 1, z);
    }

    /**
     * 搜索期“可站在其顶面”判定：视图的结构判定（不含岩浆块）+ 冻结选项允许时的岩浆块。
     * 与执行期 {@code PathBlockRules.canWalkOn(world, pos, opts.allowWalkOnMagmaBlocks())} 对齐。
     */
    public static boolean isWalkableOn(PathWorldView world, MoveOptions opts, int x, int y, int z) {
        return world.isWalkableOn(x, y, z)
                || (opts != null && opts.allowWalkOnMagmaBlocks() && world.isMagmaBlock(x, y, z));
    }

    /** 水中急转（>60°）的额外偏好惩罚；直行与 45° 斜向过渡不计。 */
    public static double waterTurnPenalty(PathNode current, int nx, int ny, int nz) {
        if (current.previous == null || current.previous.y != current.y || ny != current.y) {
            return 0.0D;
        }
        int ax = current.x - current.previous.x;
        int az = current.z - current.previous.z;
        int bx = nx - current.x;
        int bz = nz - current.z;
        if ((ax == 0 && az == 0) || (bx == 0 && bz == 0)) {
            return 0.0D; // 竖直段不参与水平转向判断
        }
        double la = Math.sqrt((double) ax * ax + (double) az * az);
        double lb = Math.sqrt((double) bx * bx + (double) bz * bz);
        if (la < 1.0E-6D || lb < 1.0E-6D) {
            return 0.0D;
        }
        double dot = (ax * bx + az * bz) / (la * lb);
        return dot < 0.5D ? ActionCosts.WATER_TURN_PENALTY : 0.0D;
    }

    public static boolean doorStepAllowed(PathWorldView world, PathNode current, int nx, int ny, int nz) {
        int dx = nx - current.x;
        int dz = nz - current.z;
        if (dx == 0 && dz == 0) {
            return true;
        }
        int fromAxis = world.doorAxis(current.x, current.y, current.z);
        int toAxis = world.doorAxis(nx, ny, nz);
        if (fromAxis == 0 && toAxis == 0) {
            return true;
        }
        if (dx != 0 && dz != 0) {
            return false;
        }
        int moveAxis = dx != 0 ? 1 : 2;
        return (fromAxis == 0 || fromAxis == moveAxis) && (toAxis == 0 || toAxis == moveAxis);
    }

    // ================================================================
    // 代价
    // ================================================================

    /** 该格作为脚/头空间能否通过的代价：可通 0；可挖则挖掘代价；否则 -1。 */
    public static double passableCost(PathWorldView world, MoveOptions opts, CalculationContext context,
                                      int x, int y, int z) {
        if (!inWorldY(world, y)) {
            return -1.0D;
        }
        if (world.isPassable(x, y, z)) {
            return 0.0D;
        }
        if (opts.allowBreak() && world.isBreakable(x, y, z)) {
            double cost = context != null
                    ? context.breakCostAt(world, x, y, z)
                    : world.getBreakCost(x, y, z);
            if (cost > 0.0D && cost < ActionCosts.COST_INF) {
                return cost;
            }
        }
        return -1.0D;
    }

    /** 脚 + 头两格的净空代价；任一不可通过返回 -1。 */
    public static double clearanceCost(PathWorldView world, MoveOptions opts, CalculationContext context,
                                       int x, int y, int z) {
        double feet = passableCost(world, opts, context, x, y, z);
        if (feet < 0.0D) {
            return -1.0D;
        }
        double head = passableCost(world, opts, context, x, y + 1, z);
        if (head < 0.0D) {
            return -1.0D;
        }
        return feet + head;
    }

    /**
     * 在 (x, y, z) 放一个方块的代价；返回 {@code -1} 表示当前不允许在该处放置。
     */
    public static double placeCostAt(PathWorldView world, MoveOptions opts, CalculationContext context,
                                     int x, int y, int z) {
        if (!opts.allowPlace()) {
            return -1.0D;
        }
        double cost;
        if (context != null) {
            // 流体判断补齐：水/熔岩都参与 fluidSource / fluidFlowing 放置开关。
            boolean water = world != null && world.isWater(x, y, z);
            boolean lava = world != null && world.isLava(x, y, z);
            boolean source = world != null && world.isFluidSource(x, y, z);
            boolean fluid = water || lava;
            cost = context.costOfPlacingAt(x, y, z, fluid && source, fluid && !source);
        } else {
            cost = ActionCosts.PLACE_BLOCK_COST + opts.weights().placeExtraCost();
        }
        if (!Double.isFinite(cost) || cost < 0.0D || cost >= ActionCosts.COST_INF) {
            return -1.0D;
        }
        return cost;
    }

    /**
     * 支撑方块顶面相对所在格底部的真实高度比例（1.0 = 满格，0.5 = 底部半砖）。
     * {@code supportY} 传入支撑方块自身坐标（节点脚格下方一格）。
     */
    public static double supportTop(PathWorldView world, int x, int supportY, int z) {
        int offset16 = world.surfaceOffset16(x, supportY, z);
        return offset16 > 0 ? offset16 / 16.0D : 1.0D;
    }

    /** 节点 (x,y,z) 脚下支撑面的顶面高度比例。 */
    public static double nodeSupportTop(PathWorldView world, int x, int y, int z) {
        return supportTop(world, x, y - 1, z);
    }

    public static boolean jumpRiseAllowed(PathWorldView world, int x, int y, int z,
                                          int nx, int ny, int nz) {
        // surfaceOffset16 存的是“支撑方块自身”（节点下方一格）的顶面小数偏移，不是节点空气格。
        double fromTop = nodeSupportTop(world, x, y, z);
        double toTop = nodeSupportTop(world, nx, ny, nz);
        double rise = (ny - y) + toTop - fromTop;
        // Minecraft 跳跃最大约 1.25 格；完整方块 + 底部半砖 = 1.5 格不可跳上。
        return rise <= 1.251D;
    }

    /**
     * 上台阶是否为“可直接走上去”的楼梯（无需跳跃）。
     *
     * <p>与 Soprano {@code StairSteps.walkUp} 一致：楼梯必须是目标脚下格
     * {@code (nx, ny - 1, nz)}，且是朝水平步进方向 {@code (nx - x, nz - z)} 的底部直楼梯；
     * 同时起点脚下 {@code (x, y - 1, z)} 必须是满高度支撑（{@code surfaceOffset16 == 0}），
     * 否则从底部半砖/地毯等低面进入楼梯第一级会超过原版可自动迈上的 0.6 格。
     */
    public static boolean isStairWalkUp(PathWorldView world, int x, int y, int z,
                                        int nx, int ny, int nz) {
        if (ny != y + 1) {
            return false;
        }
        int dx = nx - x;
        int dz = nz - z;
        if ((dx == 0 && dz == 0) || (dx != 0 && dz != 0)) {
            return false; // 楼梯只沿水平轴向前进；对角/竖直不算
        }
        if (!inWorldY(world, y - 1) || !inWorldY(world, ny - 1)) {
            return false;
        }
        return world.surfaceOffset16(x, y - 1, z) == 0
                && world.isStairWalkUp(nx, ny - 1, nz, dx, dz);
    }

    /** 执行层的同一直走楼梯判定（与搜索层 {@link #isStairWalkUp(PathWorldView, int, int, int, int, int, int)} 一致）。 */
    public static boolean isStairWalkUp(World world, BlockPos src, BlockPos dest) {
        if (world == null || src == null || dest == null || dest.getY() != src.getY() + 1) {
            return false;
        }
        int dx = dest.getX() - src.getX();
        int dz = dest.getZ() - src.getZ();
        if ((dx == 0 && dz == 0) || (dx != 0 && dz != 0)) {
            return false;
        }
        BlockPos floorPos = src.down();
        BlockPos stairPos = dest.down();
        if (!world.isInBuildLimit(floorPos) || !world.isInBuildLimit(stairPos)) {
            return false;
        }
        return PathBlockRules.surfaceOffset16(world, floorPos, world.getBlockState(floorPos)) == 0
                && PathBlockRules.isStairWalkUp(world.getBlockState(stairPos), dx, dz);
    }

    // ================================================================
    // 破坏等待重叠（Soprano breakWaitCredit）
    // ================================================================

    /** 视图基础破坏代价是否表示多 tick 破坏（判定与 {@link CalculationContext#breakCostAt(PathWorldView, int, int, int)} 一致）。 */
    public static boolean isMultiTickBreak(double rawBreakCost) {
        return Double.isFinite(rawBreakCost)
                && rawBreakCost > ActionCosts.BREAK_DROP_COST + 1.0D + 1.0E-6D;
    }

    /** 某格是否为多 tick 破坏；可穿过/未加载格返回 {@code false}。 */
    public static boolean isMultiTickBreak(PathWorldView world, int x, int y, int z) {
        if (world.isPassable(x, y, z) || !world.isBreakable(x, y, z)) {
            return false;
        }
        return isMultiTickBreak(world.getBreakCost(x, y, z));
    }

    /**
     * Soprano {@code breakWaitCredit}：多 tick 破坏后的等待时间（{@code breakIdleTicks}）若与本次移动的
     * 行走/跳跃/下落并行，则重叠部分不重复计费。
     */
    public static double breakWaitCredit(CalculationContext context, double rawBreakCost, double overlapTicks) {
        if (!(rawBreakCost > 0.0D) || !isMultiTickBreak(rawBreakCost)) {
            return 0.0D;
        }
        double idle = context != null ? context.breakIdleTicks() : ActionCosts.BREAK_IDLE_TICKS;
        return Math.max(0.0D, Math.min(idle, overlapTicks));
    }

    /**
     * 一次移动的破坏等待重叠抵扣：{@code cells} 为交错的三元组 {@code x,y,z}，覆盖该移动需要挖掉的
     * 所有格。只有每个被挖格都是多 tick 破坏（或本来就可穿过）且至少挖了一格时，最后一格的破坏等待
     * 才与移动重叠；任一格是瞬破/不可挖则返回 0。
     */
    public static double breakWaitCredit(CalculationContext context, PathWorldView world, MoveOptions opts,
                                         double overlapTicks, int... cells) {
        if (!opts.allowBreak() || !Double.isFinite(overlapTicks) || overlapTicks <= 0.0D
                || cells == null || cells.length < 3 || cells.length % 3 != 0) {
            return 0.0D;
        }
        double maxRaw = 0.0D;
        for (int i = 0; i < cells.length; i += 3) {
            int x = cells[i];
            int y = cells[i + 1];
            int z = cells[i + 2];
            if (!inWorldY(world, y)) {
                return 0.0D;
            }
            if (world.isPassable(x, y, z)) {
                continue; // 这格不用挖
            }
            if (!world.isBreakable(x, y, z)) {
                return 0.0D;
            }
            double raw = world.getBreakCost(x, y, z);
            if (!(raw > 0.0D)) {
                return 0.0D;
            }
            if (!isMultiTickBreak(raw)) {
                return 0.0D; // 瞬破没有破坏后等待可重叠
            }
            maxRaw = Math.max(maxRaw, raw);
        }
        if (maxRaw <= 0.0D) {
            return 0.0D;
        }
        return breakWaitCredit(context, maxRaw, overlapTicks);
    }

    /**
     * 本次搜索允许的最大下落格数：基础值；若带上下文且可落地水桶，则放宽到水桶上限（取大）。
     */
    public static int maxFallLimit(MoveOptions opts, CalculationContext context) {
        int limit = opts.maxFallHeight();
        if (context != null && context.canWaterBucketFall()) {
            limit = Math.max(limit, context.maxFallHeightBucket());
        }
        return limit;
    }

    /** 当前上下文下的灵魂沙每格步行耗时；无上下文时按无反灵魂疾行兜底。 */
    public static double soulSandWalkCost(CalculationContext context) {
        return context != null ? context.soulSandWalkCost() : ActionCosts.WALK_ONE_OVER_SOUL_SAND_COST;
    }

    /**
     * 一步的水平移动代价（不含净空/放置/支撑）。
     *
     * <p>对齐 Soprano {@code MovementTraverse}/{@code MovementDiagonal}：
     * <ul>
     *   <li>水格：涉水 {@link ActionCosts#WALK_ONE_IN_WATER_COST} 或速泳
     *       {@link ActionCosts#SWIM_ONE_BLOCK_COST}，再加流水惩罚；</li>
     *   <li>灵魂沙：起点/落点支撑各承担一半额外耗时（{@code (soulSandWalkCost - WALK)/2}），
     *       灵魂疾行靴子在上下文中夹到普通步行；</li>
     *   <li>疾跑只在 {@code allowSprint}（未边走边挖/放）且方向大致向前时按
     *       {@link ActionCosts#SPRINT_MULTIPLIER} 缩放整段（步行 + 灵魂沙额外项）。</li>
     * </ul>
     */
    public static double traverseCost(PathWorldView world, MoveOptions opts, CalculationContext context,
                                      PathNode current, int nx, int y, int nz,
                                      double factor, boolean forceWater, boolean allowSprint) {
        boolean water = forceWater || world.isWater(nx, y, nz) || world.isWater(nx, y + 1, nz);
        if (water) {
            double speed = context != null
                    ? context.waterWalkSpeed(context.canSwimSprint())
                    : ((opts.allowSwimming() && opts.canSprint())
                            ? ActionCosts.SWIM_ONE_BLOCK_COST
                            : ActionCosts.WATER_ONE_BLOCK_COST);
            if (isLikelyFlowingWater(world, nx, y, nz) || isLikelyFlowingWater(world, nx, y + 1, nz)) {
                speed += FLOWING_WATER_PENALTY;
            }
            return speed * factor;
        }
        double walkCost = ActionCosts.WALK_ONE_BLOCK_COST;
        double soulCost = soulSandWalkCost(context);
        if (soulCost > ActionCosts.WALK_ONE_BLOCK_COST) {
            double halfExtra = (soulCost - ActionCosts.WALK_ONE_BLOCK_COST) / 2.0D;
            if (world.isSoulSand(nx, y - 1, nz)) {
                walkCost += halfExtra;
            }
            if (world.isSoulSand(current.x, current.y - 1, current.z)) {
                walkCost += halfExtra;
            }
        }
        if (allowSprint && opts.canSprint() && current.previous != null
                && current.previous.y == current.y && y == current.y) {
            int ax = current.x - current.previous.x;
            int az = current.z - current.previous.z;
            int bx = nx - current.x;
            int bz = nz - current.z;
            double la = Math.sqrt((double) ax * ax + (double) az * az);
            double lb = Math.sqrt((double) bx * bx + (double) bz * bz);
            if (la > 1.0E-6D && lb > 1.0E-6D) {
                double dot = (ax * bx + az * bz) / (la * lb);
                if (dot > 0.7D) {
                    return walkCost * ActionCosts.SPRINT_MULTIPLIER * factor;
                }
            }
        }
        return walkCost * factor;
    }

    public static double traverseCost(PathWorldView world, MoveOptions opts, CalculationContext context,
                                      PathNode current, int nx, int y, int nz, double factor, boolean forceWater) {
        return traverseCost(world, opts, context, current, nx, y, nz, factor, forceWater, true);
    }

    public static double traverseCost(PathWorldView world, MoveOptions opts, CalculationContext context,
                                      PathNode current, int nx, int y, int nz, double factor) {
        return traverseCost(world, opts, context, current, nx, y, nz, factor, false, true);
    }

    /** Soprano {@code MovementParkour.costFromJumpDistance}：走跳 2/3 格按步行，4 格按疾跑。 */
    public static double parkourJumpBaseCost(int dist) {
        return switch (dist) {
            case 2 -> ActionCosts.WALK_ONE_BLOCK_COST * 2.0D;
            case 3 -> ActionCosts.WALK_ONE_BLOCK_COST * 3.0D;
            case 4 -> ActionCosts.SPRINT_ONE_BLOCK_COST * 4.0D;
            default -> ActionCosts.SPRINT_ONE_BLOCK_COST * Math.max(1, dist);
        };
    }

    // ================================================================
    // 放置 / 搭桥
    // ================================================================

    public static boolean canBridgeTo(PathWorldView world, MoveOptions opts, PathNode current,
                                      int nx, int nY, int nz) {
        if (!opts.allowPlace()) {
            return false;
        }
        int bottomY = world.getBottomY();
        int floorY = nY - 1;
        if (floorY < bottomY) {
            return false;
        }
        if (!world.isReplaceable(nx, floorY, nz)) {
            return false;
        }
        // 已经贴着真实地形：直接成立
        if (hasPlacementAnchor(world, opts, nx, floorY, nz)) {
            return true;
        }
        // 连续搭桥：自己脚下那块是实心，或它本身也是（即将被放下的）空气。
        int ownFloorY = current.y - 1;
        if (ownFloorY < bottomY) {
            return false;
        }
        // 连续搭桥：只允许从“脚下已由上一段同层相邻桥步计划放了方块”的节点继续，
        // 避免无支撑悬空节点凭空续桥，导致执行器判定支柱/搭桥缺少支撑而无限重算。
        if (isWalkableOn(world, opts, current.x, ownFloorY, current.z)) {
            return true;
        }
        PathNode prev = current.previous;
        return world.isReplaceable(current.x, ownFloorY, current.z)
                && prev != null
                && prev.y == current.y
                && Math.abs(prev.x - current.x) + Math.abs(prev.z - current.z) == 1;
    }

    public static boolean hasPlacementAnchor(PathWorldView world, int x, int y, int z) {
        return hasPlacementAnchor(world, null, x, y, z);
    }

    public static boolean hasPlacementAnchor(PathWorldView world, MoveOptions opts, int x, int y, int z) {
        if (!inWorldY(world, y)) {
            return false;
        }
        for (int i = 0; i < ANCHOR_DX.length; i++) {
            int ax = x + ANCHOR_DX[i];
            int ay = y + ANCHOR_DY[i];
            int az = z + ANCHOR_DZ[i];
            if (!inWorldY(world, ay) || !isColumnLoaded(world, ax, az)) {
                continue;
            }
            if (isWalkableOn(world, opts, ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasParkourPlaceAnchor(PathWorldView world, int x, int y, int z,
                                                int dx, int dz) {
        return hasParkourPlaceAnchor(world, null, x, y, z, dx, dz);
    }

    public static boolean hasParkourPlaceAnchor(PathWorldView world, MoveOptions opts,
                                                int x, int y, int z, int dx, int dz) {
        for (int i = 0; i < ANCHOR_DX.length; i++) {
            int ox = ANCHOR_DX[i];
            int oz = ANCHOR_DZ[i];
            if (ox == -dx && oz == -dz) {
                continue; // 来向反方向来不及转身
            }
            int ax = x + ox;
            int ay = y + ANCHOR_DY[i];
            int az = z + oz;
            if (!inWorldY(world, ay) || !isColumnLoaded(world, ax, az)) {
                continue;
            }
            if (isWalkableOn(world, opts, ax, ay, az)) {
                return true;
            }
        }
        return false;
    }

    // ================================================================
    // 下落 / 跑酷
    // ================================================================

    public static int findLandingY(PathWorldView world, MoveOptions opts,
                                   int nx, int y, int nz, int maxFall) {
        int bottomY = world.getBottomY();
        int minScanY = Math.max(y - maxFall - 1, bottomY);
        for (int ky = y - 1; ky >= minScanY; ky--) {
            if (opts.allowSwimming() && world.isWaterSurface(nx, ky, nz)) {
                int fall = y - ky;
                if (fall < 1 || fall > maxFall) {
                    return NO_LANDING;
                }
                for (int cy = ky; cy <= y + 1; cy++) {
                    if (!world.isPassable(nx, cy, nz)) {
                        return NO_LANDING;
                    }
                }
                return ky;
            }
            if (!isWalkableOn(world, opts, nx, ky, nz)) {
                continue;
            }
            int landingY = ky + 1;
            int fall = y - landingY;
            if (fall < 1 || fall > maxFall) {
                return NO_LANDING;
            }
            for (int cy = landingY; cy <= y + 1; cy++) {
                if (!world.isPassable(nx, cy, nz)) {
                    return NO_LANDING;
                }
            }
            return landingY;
        }
        return NO_LANDING;
    }

    public static boolean isParkourStartSuitable(PathWorldView world, int x, int y, int z) {
        return isParkourStartSuitable(world, null, x, y, z);
    }

    public static boolean isParkourStartSuitable(PathWorldView world, MoveOptions opts,
                                                 int x, int y, int z) {
        if (world.isWater(x, y, z) || world.isWater(x, y + 1, z)) {
            return false;
        }
        if (world.isClimbable(x, y, z)) {
            return false;
        }
        if (y - 1 >= world.getBottomY()) {
            if (world.isClimbable(x, y - 1, z)) {
                return false;
            }
            // 底部半砖/地毯/薄雪：起跳高度不足一格
            if (isWalkableOn(world, opts, x, y - 1, z) && world.isPassable(x, y - 1, z)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isParkourOvershootSafe(PathWorldView world, int px, int py, int pz) {
        return isParkourOvershootSafe(world, null, px, py, pz);
    }

    public static boolean isParkourOvershootSafe(PathWorldView world, MoveOptions opts,
                                                 int px, int py, int pz) {
        return !isAvoidWalkingInto(world, opts, px, py, pz)
                && !isAvoidWalkingInto(world, opts, px, py + 1, pz);
    }

    public static boolean isAvoidWalkingInto(PathWorldView world, int x, int y, int z) {
        return isAvoidWalkingInto(world, null, x, y, z);
    }

    public static boolean isAvoidWalkingInto(PathWorldView world, MoveOptions opts,
                                             int x, int y, int z) {
        if (!inWorldY(world, y) || !isColumnLoaded(world, x, z)) {
            return false;
        }
        if (world.isWater(x, y, z)) {
            return true;
        }
        return !world.isPassable(x, y, z) && !isWalkableOn(world, opts, x, y, z);
    }

    public static boolean isParkourGapRouteClear(PathWorldView world, int x, int y, int z,
                                                 int dx, int dz, int dist) {
        return isParkourGapRouteClear(world, null, x, y, z, dx, dz, dist);
    }

    public static boolean isParkourGapRouteClear(PathWorldView world, MoveOptions opts,
                                                 int x, int y, int z, int dx, int dz, int dist) {
        for (int s = 1; s < dist; s++) {
            int ix = x + dx * s;
            int iz = z + dz * s;
            if (!isColumnLoaded(world, ix, iz)
                    || isWalkableOn(world, opts, ix, y - 1, iz)
                    || !world.isFullyPassable(ix, y, iz)
                    || !world.isFullyPassable(ix, y + 1, iz)
                    || !world.isFullyPassable(ix, y + 2, iz)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isLikelyFlowingWater(PathWorldView world, int x, int y, int z) {
        if (!world.isWater(x, y, z)) {
            return false;
        }
        // 上方仍是水属于正常水下/淹没格，不按“疑似流动水”加惩罚；否则任意深度游泳会被重复计费。
        if (world.isWater(x, y + 1, z)) {
            return false;
        }
        if (inWorldY(world, y - 1) && world.isPassable(x, y - 1, z) && !world.isWater(x, y - 1, z)) {
            return true;
        }
        if (!inWorldY(world, y + 1)) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            int ax = x + CARDINAL_DX[i];
            int az = z + CARDINAL_DZ[i];
            if (isColumnLoaded(world, ax, az) && world.isWater(ax, y + 1, az)) {
                return true;
            }
        }
        return false;
    }
}
