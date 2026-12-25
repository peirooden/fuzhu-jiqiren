package com.autobridge.path.movement;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathNode;
import com.autobridge.path.model.PathWorldView;
import net.minecraft.util.math.BlockPos;

/**
 * Search-time move generator: one constant per candidate direction/variant.
 *
 * <p>Mirrors Baritone/Soprano's separation between {@code Moves} (search-time pricing per
 * neighbor, no Movement objects allocated) and path-time Movement objects. Each constant
 * carries its own guard checks so it can be applied standalone.
 *
 * <p>Constant order matches the old {@code PurePathSearch.expand()} call order so
 * equal-cost tie-breaking is preserved.
 */
public enum Moves {

    // 1) expandCardinal: CARDINAL_DX={1,-1,0,0}, CARDINAL_DZ={0,0,1,-1}
    TRAVERSE_EAST(1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyTraverse(this, world, opts, context, current, res, sink);
        }
    },
    TRAVERSE_WEST(-1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyTraverse(this, world, opts, context, current, res, sink);
        }
    },
    TRAVERSE_SOUTH(0, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyTraverse(this, world, opts, context, current, res, sink);
        }
    },
    TRAVERSE_NORTH(0, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyTraverse(this, world, opts, context, current, res, sink);
        }
    },

    // 2) expandStepUp: same 4 directions
    ASCEND_EAST(1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyAscend(this, world, opts, context, current, res, sink);
        }
    },
    ASCEND_WEST(-1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyAscend(this, world, opts, context, current, res, sink);
        }
    },
    ASCEND_SOUTH(0, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyAscend(this, world, opts, context, current, res, sink);
        }
    },
    ASCEND_NORTH(0, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyAscend(this, world, opts, context, current, res, sink);
        }
    },

    // 3) expandDrop: same 4 directions
    DROP_EAST(1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDrop(this, world, opts, context, current, res, sink);
        }
    },
    DROP_WEST(-1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDrop(this, world, opts, context, current, res, sink);
        }
    },
    DROP_SOUTH(0, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDrop(this, world, opts, context, current, res, sink);
        }
    },
    DROP_NORTH(0, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDrop(this, world, opts, context, current, res, sink);
        }
    },

    // 4) expandDiagonal: DIAGONAL_DX={1,1,-1,-1}, DIAGONAL_DZ={1,-1,1,-1} = SE, NE, SW, NW
    DIAGONAL_SE(1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonal(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_NE(1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonal(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_SW(-1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonal(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_NW(-1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonal(this, world, opts, context, current, res, sink);
        }
    },

    // 5) expandDiagonalVertical: per direction ascend block then descend block
    DIAGONAL_ASCEND_SE(1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalAscend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_DESCEND_SE(1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalDescend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_ASCEND_NE(1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalAscend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_DESCEND_NE(1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalDescend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_ASCEND_SW(-1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalAscend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_DESCEND_SW(-1, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalDescend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_ASCEND_NW(-1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalAscend(this, world, opts, context, current, res, sink);
        }
    },
    DIAGONAL_DESCEND_NW(-1, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDiagonalDescend(this, world, opts, context, current, res, sink);
        }
    },

    // 6) expandPillar
    PILLAR(0, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyPillar(this, world, opts, context, current, res, sink);
        }
    },

    // 7) expandDown
    DOWNWARD(0, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyDownward(this, world, opts, context, current, res, sink);
        }
    },

    // 8) expandSwimVertical
    SWIM_UP(0, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applySwimUp(this, world, opts, context, current, res, sink);
        }
    },

    // 9) expandParkour: old CARDINAL order east, west, south, north
    PARKOUR_EAST(1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyParkour(this, world, opts, context, current, res, sink);
        }
    },
    PARKOUR_WEST(-1, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyParkour(this, world, opts, context, current, res, sink);
        }
    },
    PARKOUR_SOUTH(0, 1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyParkour(this, world, opts, context, current, res, sink);
        }
    },
    PARKOUR_NORTH(0, -1) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyParkour(this, world, opts, context, current, res, sink);
        }
    },

    // 10) expandClimb: old does up then down
    CLIMB_UP(0, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyClimbUp(this, world, opts, context, current, res, sink);
        }
    },
    CLIMB_DOWN(0, 0) {
        @Override
        public void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                          PathNode current, MutableMoveResult res, MoveSink sink) {
            Moves.applyClimbDown(this, world, opts, context, current, res, sink);
        }
    };

    public final int dx;
    public final int dz;

    Moves(int dx, int dz) {
        this.dx = dx;
        this.dz = dz;
    }

    public abstract void apply(PathWorldView world, MoveOptions opts, CalculationContext context,
                               PathNode current, MutableMoveResult res, MoveSink sink);

    /**
     * 路径合成阶段：为最终路径的一条边实例化对应的 Movement 对象。
     * 搜索期绝不调用本方法。
     */
    public Movement createMovement(BlockPos from, BlockPos to) {
        switch (this) {
            case TRAVERSE_EAST, TRAVERSE_WEST, TRAVERSE_SOUTH, TRAVERSE_NORTH:
                return new MovementTraverse(from, to, PathMoveType.TRAVERSE);
            case ASCEND_EAST, ASCEND_WEST, ASCEND_SOUTH, ASCEND_NORTH:
                return new MovementAscend(from, to, PathMoveType.ASCEND);
            case DROP_EAST, DROP_WEST, DROP_SOUTH, DROP_NORTH:
                if (to.getY() == from.getY() - 1) {
                    return new MovementDescend(from, to, PathMoveType.DESCEND);
                }
                return new MovementFall(from, to, PathMoveType.FALL);
            case DIAGONAL_SE, DIAGONAL_NE, DIAGONAL_SW, DIAGONAL_NW:
                return new MovementDiagonal(from, to, PathMoveType.DIAGONAL);
            case DIAGONAL_ASCEND_SE, DIAGONAL_ASCEND_NE, DIAGONAL_ASCEND_SW, DIAGONAL_ASCEND_NW:
                return new MovementDiagonal(from, to, PathMoveType.DIAGONAL_ASCEND);
            case DIAGONAL_DESCEND_SE, DIAGONAL_DESCEND_NE, DIAGONAL_DESCEND_SW, DIAGONAL_DESCEND_NW:
                return new MovementDiagonal(from, to, PathMoveType.DIAGONAL_DESCEND);
            case PILLAR:
                return new MovementPillar(from, to, PathMoveType.PILLAR);
            case DOWNWARD:
                return new MovementDownward(from, to, PathMoveType.DOWNWARD);
            case SWIM_UP:
                return new MovementSwim(from, to, PathMoveType.SWIM);
            case PARKOUR_EAST, PARKOUR_WEST, PARKOUR_SOUTH, PARKOUR_NORTH:
                return new MovementParkour(from, to,
                        to.getY() > from.getY() ? PathMoveType.PARKOUR_ASCEND : PathMoveType.PARKOUR);
            case CLIMB_UP:
                return new MovementClimb(from, to, PathMoveType.CLIMB_UP);
            case CLIMB_DOWN:
                return new MovementClimb(from, to, PathMoveType.CLIMB_DOWN);
            default:
                return new MovementTraverse(from, to, PathMoveType.UNKNOWN);
        }
    }

    private static void emit(Moves kind, MutableMoveResult res, MoveSink sink,
                             int x, int y, int z, double cost) {
        res.x = x;
        res.y = y;
        res.z = z;
        res.cost = cost;
        sink.accept(kind, res);
    }

    // ================================================================
    // 1) 同层直走
    // ================================================================

    private static void applyTraverse(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                               PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        int nx = x + kind.dx;
        int nz = z + kind.dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)) {
            return;
        }
        double clear = MovementHelper.clearanceCost(world, opts, context, nx, y, nz);
        if (clear < 0.0D) {
            return;
        }
        if (MovementHelper.isSubmergedNode(world, opts, nx, y, nz)) {
            return; // 不规划水下格（即使贴着水底），避免消耗氧气
        }
        double support;
        if (MovementHelper.isWalkableOn(world, opts, nx, y - 1, nz)) {
            support = 0.0D;
        } else if (MovementHelper.isSwimNode(world, opts, nx, y, nz)) {
            support = 0.0D;
        } else if (MovementHelper.canBridgeTo(world, opts, current, nx, y, nz)) {
            double placeCost = MovementHelper.placeCostAt(world, opts, context, nx, y - 1, nz);
            if (placeCost <= 0.0D) {
                return;
            }
            support = placeCost;
        } else {
            return;
        }
        // Soprano：只有不需要边挖/边放时才能疾跑（挖方块或潜行放方块时按步行计价）
        boolean sprintOk = clear <= 0.0D && support <= 0.0D;
        double travel = MovementHelper.traverseCost(world, opts, context, current, nx, y, nz,
                1.0D, false, sprintOk);
        // 最后一格多 tick 破坏后的等待可与本步行走重叠；搭桥放置分支不抵扣（对齐 Soprano）。
        double waitCredit = support <= 0.0D
                ? MovementHelper.breakWaitCredit(context, world, opts, travel,
                        nx, y, nz, nx, y + 1, nz)
                : 0.0D;
        double cost = travel + clear + support - waitCredit;
        emit(kind, res, sink, nx, y, nz, cost);
    }

    // ================================================================
    // 2) 上台阶 +1
    // ================================================================

    private static void applyAscend(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                             PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        int ny = y + 1;
        if (!MovementHelper.inWorldY(world, ny)
                || !MovementHelper.inWorldY(world, y + 2)
                || !MovementHelper.inWorldY(world, y + 3)) {
            return;
        }
        int nx = x + kind.dx;
        int nz = z + kind.dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)) {
            return;
        }
        if (MovementHelper.isSubmergedNode(world, opts, nx, ny, nz)) {
            return;
        }
        double headroom1 = MovementHelper.passableCost(world, opts, context, x, y + 1, z);
        double headroom2 = MovementHelper.passableCost(world, opts, context, x, y + 2, z);
        double headroom3 = MovementHelper.passableCost(world, opts, context, x, y + 3, z);
        if (headroom1 < 0.0D || headroom2 < 0.0D || headroom3 < 0.0D) {
            return;
        }
        double clear = MovementHelper.clearanceCost(world, opts, context, nx, ny, nz);
        if (clear < 0.0D) {
            return;
        }
        // 对角/直跳时最高点头部也可能进入目标列上方第 3 格（如楼梯上方雨棚）。
        boolean targetApexPass = world.isPassable(nx, y + 3, nz)
                && world.isPassable(nx, y + 2, nz);
        if (!targetApexPass) {
            return;
        }
        if (!MovementHelper.jumpRiseAllowed(world, x, y, z, nx, ny, nz)) {
            return;
        }
        double support;
        if (MovementHelper.isWalkableOn(world, opts, nx, y, nz)) {
            support = 0.0D;
        } else if (MovementHelper.isSwimNode(world, opts, nx, ny, nz)) {
            support = 0.0D;
        } else if (opts.allowPlace() && world.isReplaceable(nx, y, nz)
                && MovementHelper.isWalkableOn(world, opts, nx, y - 1, nz)) {
            double placeCost = MovementHelper.placeCostAt(world, opts, context, nx, y, nz);
            if (placeCost <= 0.0D) {
                return;
            }
            support = placeCost;
        } else {
            return;
        }
        boolean stairWalkUp = MovementHelper.isStairWalkUp(world, x, y, z, nx, ny, nz);
        boolean startSwim = MovementHelper.isSwimNode(world, opts, x, y, z);
        boolean targetSwim = MovementHelper.isSwimNode(world, opts, nx, ny, nz);
        double cost;
        if (startSwim && targetSwim) {
            double travel = MovementHelper.traverseCost(world, opts, context, current, nx, ny, nz,
                    MovementHelper.SQRT_2);
            double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                    x, y + 1, z, x, y + 2, z, x, y + 3, z, nx, ny, nz, nx, ny + 1, nz);
            cost = travel + clear + support + headroom1 + headroom2 + headroom3 - waitCredit;
        } else {
            // Soprano MovementAscend：整格上台阶时行走与起跳时间并行，只取
            // max(JUMP_ONE_BLOCK_COST, WALK_ONE_BLOCK_COST) 再加 jumpPenalty；
            // 底部直楼梯（满支撑进入）由原版自动迈上，按普通步行计价、不跳也不加 jumpPenalty；
            // 落差 <= 0.6（底部半砖/地毯/薄雪）同样由原版自动迈上。
            double fromTop = MovementHelper.nodeSupportTop(world, x, y, z);
            double toTop = MovementHelper.nodeSupportTop(world, nx, ny, nz);
            double rise = (ny - y) + toTop - fromTop;
            double travel;
            if (stairWalkUp) {
                travel = ActionCosts.WALK_ONE_BLOCK_COST;
            } else if (rise <= 0.6D + 1.0E-9D) {
                travel = ActionCosts.WALK_ONE_BLOCK_COST;
            } else if (world.isSoulSand(nx, y, nz)) {
                travel = Math.max(ActionCosts.JUMP_ONE_BLOCK_COST,
                        MovementHelper.soulSandWalkCost(context)) + opts.jumpPenalty();
            } else {
                travel = Math.max(ActionCosts.JUMP_ONE_BLOCK_COST,
                        ActionCosts.WALK_ONE_BLOCK_COST) + opts.jumpPenalty();
            }
            // Soprano：起跳/行走时间与最后一格多 tick 破坏后的等待并行。
            double overlap = Math.max(ActionCosts.JUMP_ONE_BLOCK_COST, ActionCosts.WALK_ONE_BLOCK_COST);
            double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, overlap,
                    x, y + 1, z, x, y + 2, z, x, y + 3, z, nx, ny, nz, nx, ny + 1, nz);
            cost = travel + clear + support + headroom1 + headroom2 + headroom3 - waitCredit;
        }
        emit(kind, res, sink, nx, ny, nz, cost);
    }

    // ================================================================
    // 3) 下落 / 下台阶
    // ================================================================

    private static void applyDrop(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                           PathNode current, MutableMoveResult res, MoveSink sink) {
        int fallLimit = MovementHelper.maxFallLimit(opts, context);
        if (fallLimit <= 0) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        int nx = x + kind.dx;
        int nz = z + kind.dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)) {
            return;
        }
        if (!world.isPassable(nx, y, nz) || !world.isPassable(nx, y + 1, nz)) {
            return;
        }
        int landingY = MovementHelper.findLandingY(world, opts, nx, y, nz, fallLimit);
        if (landingY == MovementHelper.NO_LANDING
                || MovementHelper.isSubmergedNode(world, opts, nx, landingY, nz)) {
            return;
        }
        int drop = y - landingY;
        boolean landedInWater = opts.allowSwimming() && world.isWaterSurface(nx, landingY, nz);
        // Soprano：先走下边缘 WALK_OFF，再按真实下落格数计 FALL_N_BLOCKS_COST；
        // 只有 1 格下台阶额外取 max(FALL[1], CENTER_AFTER_FALL_COST)。
        double walkOff = ActionCosts.WALK_OFF_BLOCK_COST;
        if (world.isSoulSand(x, y - 1, z)) {
            double soul = MovementHelper.soulSandWalkCost(context);
            if (soul > 0.0D && Double.isFinite(soul)) {
                walkOff *= soul / ActionCosts.WALK_ONE_BLOCK_COST;
            }
        }
        double cost = walkOff + ActionCosts.fallCost(drop);
        if (drop == 1) {
            cost = walkOff + Math.max(ActionCosts.fallCost(1), ActionCosts.CENTER_AFTER_FALL_COST);
        }
        boolean bucketFall = !landedInWater && drop > opts.maxFallHeight();
        if (bucketFall) {
            if (context == null) {
                return;
            }
            // 超出无伤下落上限，必须靠落地水桶：额外计一次水桶放置
            double bucket = context.placeBucketCost();
            if (!Double.isFinite(bucket) || bucket <= 0.0D || bucket >= ActionCosts.COST_INF) {
                return;
            }
            // 水桶可能失误（Soprano canAffordBucketMiss）：失误即整段摔落伤害，活不下来就不规划
            if (!context.canAffordFall(drop)) {
                return;
            }
            cost += bucket;
        } else if (!landedInWater && drop > ActionCosts.SAFE_FALL_DISTANCE) {
            // 用户调高了 maxFallHeight 的带伤坠落：按半颗心折算 fallDamageCost，且至少留 1 点生命
            if (context == null || !context.canAffordFall(drop)) {
                return;
            }
            cost += CalculationContext.fallDamage(drop) * ActionCosts.FALL_DAMAGE_COST;
        }
        emit(kind, res, sink, nx, landingY, nz, cost);
    }

    // ================================================================
    // 4) 同层对角
    // ================================================================

    private static void applyDiagonal(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                               PathNode current, MutableMoveResult res, MoveSink sink) {
        if (!opts.allowDiagonal()) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        int bottomY = world.getBottomY();
        boolean startOnClimbable = y - 1 >= bottomY && world.isClimbable(x, y - 1, z);
        if (startOnClimbable) {
            return;
        }
        boolean startSwim = MovementHelper.isSwimNode(world, opts, x, y, z);
        int dx = kind.dx;
        int dz = kind.dz;
        int nx = x + dx;
        int nz = z + dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)
                || !MovementHelper.isColumnLoaded(world, x + dx, z)
                || !MovementHelper.isColumnLoaded(world, x, z + dz)) {
            return;
        }
        if (MovementHelper.isSubmergedNode(world, opts, nx, y, nz)) {
            return; // 只允许水面斜游，不规划水下斜向格
        }
        // 两条直角边都要能通过：原版对角移动贴着格角，两侧都被堵时会卡住
        if (!world.isPassable(x + dx, y, z) || !world.isPassable(x + dx, y + 1, z)) {
            return;
        }
        if (!world.isPassable(x, y, z + dz) || !world.isPassable(x, y + 1, z + dz)) {
            return;
        }
        double clear = MovementHelper.clearanceCost(world, opts, context, nx, y, nz);
        if (clear < 0.0D) {
            return;
        }
        boolean targetSwim = MovementHelper.isSwimNode(world, opts, nx, y, nz);
        if (!MovementHelper.isWalkableOn(world, opts, nx, y - 1, nz) && !targetSwim) {
            return;
        }
        if (y - 1 >= bottomY && world.isClimbable(nx, y - 1, nz)) {
            return;
        }
        double travel = MovementHelper.traverseCost(world, opts, context, current, nx, y, nz,
                MovementHelper.SQRT_2, startSwim, clear <= 0.0D);
        double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                nx, y, nz, nx, y + 1, nz);
        double cost = travel + clear - waitCredit;
        emit(kind, res, sink, nx, y, nz, cost);
    }

    // ================================================================
    // 5) 对角升降 ±1
    // ================================================================

    private static void applyDiagonalAscend(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                                     PathNode current, MutableMoveResult res, MoveSink sink) {
        if (!opts.allowDiagonal() || !opts.allowDiagonalVertical()) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        boolean startSwim = MovementHelper.isSwimNode(world, opts, x, y, z);
        boolean startWater = MovementHelper.isWaterBodyNode(world, opts, x, y, z);
        int dx = kind.dx;
        int dz = kind.dz;
        int nx = x + dx;
        int nz = z + dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)
                || !MovementHelper.isColumnLoaded(world, x + dx, z)
                || !MovementHelper.isColumnLoaded(world, x, z + dz)) {
            return;
        }
        boolean ascendSupport = MovementHelper.isWalkableOn(world, opts, nx, y, nz)
                && !world.isPassable(nx, y, nz);
        boolean ascendWater = opts.allowSwimming()
                && MovementHelper.isSwimNode(world, opts, nx, y + 1, nz);
        if (MovementHelper.inWorldY(world, y + 2) && (ascendSupport || ascendWater)
                && MovementHelper.jumpRiseAllowed(world, x, y, z, nx, y + 1, nz)
                && world.isPassable(x, y + 1, z) && world.isPassable(x, y + 2, z)
                && world.isPassable(x, y + 3, z)
                && world.isPassable(x + dx, y + 1, z) && world.isPassable(x + dx, y + 2, z)
                && world.isPassable(x + dx, y + 3, z)
                && world.isPassable(x, y + 1, z + dz) && world.isPassable(x, y + 2, z + dz)
                && world.isPassable(x, y + 3, z + dz)
                && world.isPassable(nx, y + 1, nz) && world.isPassable(nx, y + 2, nz)
                && world.isPassable(nx, y + 3, nz)) {
            double clear = MovementHelper.clearanceCost(world, opts, context, nx, y + 1, nz);
            if (clear >= 0.0D) {
                double cost;
                if (startWater && ascendWater) {
                    double travel = MovementHelper.traverseCost(world, opts, context, current,
                            nx, y + 1, nz, MovementHelper.SQRT_3, true);
                    double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                            nx, y + 1, nz, nx, y + 2, nz);
                    cost = travel + clear - waitCredit;
                } else {
                    // Soprano MovementDiagonal：先按步行（含灵魂沙两端各一半）走对角线，
                    // 目标底部半砖且起点不是底部半砖时原版自动迈上，否则再加 JUMP + jumpPenalty。
                    boolean fromLow = world.surfaceOffset16(x, y - 1, z) > 0;
                    boolean toLow = world.surfaceOffset16(nx, y, nz) > 0;
                    double travel = MovementHelper.traverseCost(world, opts, context, current,
                            nx, y + 1, nz, MovementHelper.SQRT_2, false, false);
                    double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                            nx, y + 1, nz, nx, y + 2, nz);
                    cost = travel;
                    if (!toLow || fromLow) {
                        cost += ActionCosts.JUMP_ONE_BLOCK_COST + opts.jumpPenalty();
                    }
                    cost += clear - waitCredit;
                }
                emit(kind, res, sink, nx, y + 1, nz, cost);
            }
        }
    }

    private static void applyDiagonalDescend(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                                      PathNode current, MutableMoveResult res, MoveSink sink) {
        if (!opts.allowDiagonal() || !opts.allowDiagonalVertical()) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        boolean startSwim = MovementHelper.isSwimNode(world, opts, x, y, z);
        int dx = kind.dx;
        int dz = kind.dz;
        int nx = x + dx;
        int nz = z + dz;
        if (!MovementHelper.isColumnLoaded(world, nx, nz)
                || !MovementHelper.isColumnLoaded(world, x + dx, z)
                || !MovementHelper.isColumnLoaded(world, x, z + dz)) {
            return;
        }
        boolean descendWater = opts.allowSwimming()
                && MovementHelper.isSwimNode(world, opts, nx, y - 1, nz);
        boolean descendSupport = y - 2 >= world.getBottomY()
                && MovementHelper.isWalkableOn(world, opts, nx, y - 2, nz);
        if (MovementHelper.inWorldY(world, y - 1)
                && !MovementHelper.isSubmergedNode(world, opts, nx, y - 1, nz)
                && world.isPassable(x + dx, y, z) && world.isPassable(x + dx, y + 1, z)
                && world.isPassable(x, y, z + dz) && world.isPassable(x, y + 1, z + dz)
                && (descendWater || descendSupport)) {
            double clear = MovementHelper.clearanceCost(world, opts, context, nx, y - 1, nz);
            if (clear >= 0.0D) {
                double cost;
                if (startSwim && descendWater) {
                    double travel = MovementHelper.traverseCost(world, opts, context, current,
                            nx, y - 1, nz, MovementHelper.SQRT_3, true);
                    double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                            nx, y - 1, nz, nx, y, nz);
                    cost = travel + clear - waitCredit;
                } else {
                    boolean startInWater = world.isWater(x, y, z);
                    double travel = MovementHelper.traverseCost(world, opts, context, current,
                            nx, y - 1, nz, MovementHelper.SQRT_2, startInWater, clear <= 0.0D);
                    double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, travel,
                            nx, y - 1, nz, nx, y, nz);
                    cost = travel
                            + Math.max(ActionCosts.fallCost(1), ActionCosts.CENTER_AFTER_FALL_COST)
                            + clear - waitCredit;
                }
                emit(kind, res, sink, nx, y - 1, nz, cost);
            }
        }
    }

    // ================================================================
    // 6) 立柱上搭
    // ================================================================

    private static void applyPillar(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                             PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        int bottomY = world.getBottomY();
        if (!opts.allowPlace() || !MovementHelper.inWorldY(world, y + 1) || y - 1 < bottomY) {
            return;
        }
        double clear = MovementHelper.clearanceCost(world, opts, context, x, y + 1, z);
        if (clear < 0.0D) {
            return;
        }
        if (!world.isReplaceable(x, y, z)) {
            return;
        }
        double placeCost = MovementHelper.placeCostAt(world, opts, context, x, y, z);
        if (placeCost <= 0.0D) {
            return;
        }
        boolean realSupport = MovementHelper.isWalkableOn(world, opts, x, y - 1, z);
        // 连续立柱上搭只允许从“上一步刚计划在当前脚下放方块”的节点继续：
        // 否则会把任意悬空/无支撑节点当作可立柱起点，规划出执行器必拒绝的路径并反复重算。
        boolean chainedPillarSupport = !realSupport
                && current.previous != null
                && current.previous.x == x
                && current.previous.z == z
                && current.previous.y == y - 1
                && world.isReplaceable(x, y - 1, z)
                && !world.isWater(x, y - 1, z);
        if (!realSupport && !chainedPillarSupport) {
            return;
        }
        // 立柱上搭需要从当前支撑面跳到“新放方块顶面”：底部半砖/地毯等低支撑面到完整方块为 1.5 格以上，
        // 超过原版跳跃上限，不能规划（与 MovementLookahead / 执行器一致，否则会反复节点失效重算）。
        int fromOffset16 = world.surfaceOffset16(x, y - 1, z);
        double fromTop = fromOffset16 > 0 ? fromOffset16 / 16.0D : 1.0D;
        if (1.0D + 1.0D - fromTop > 1.251D) {
            return;
        }
        // Soprano MovementPillar：JUMP_ONE_BLOCK_COST + 放置代价 + jumpPenalty + 净空/破块代价；
        // 起跳可与头顶多 tick 破坏后的等待重叠。
        double waitCredit = MovementHelper.breakWaitCredit(context, world, opts,
                ActionCosts.JUMP_ONE_BLOCK_COST, x, y + 1, z, x, y + 2, z);
        double cost = clear + placeCost
                + ActionCosts.JUMP_ONE_BLOCK_COST
                + opts.jumpPenalty() - waitCredit;
        emit(kind, res, sink, x, y + 1, z, cost);
    }

    // ================================================================
    // 7) 向下挖
    // ================================================================

    private static void applyDownward(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                               PathNode current, MutableMoveResult res, MoveSink sink) {
        if (!opts.allowDownward() || !opts.allowBreak()) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        boolean wetHere = world.isWater(x, y, z) || world.isWater(x, y + 1, z);
        boolean wetBelow = world.isWater(x, y - 1, z) || world.isWater(x, y - 2, z);
        if (wetHere || wetBelow) {
            return; // 水下挖掉脚下方块会重新浮起，导致节点来回抖动
        }
        if (y - 2 < world.getBottomY() || !MovementHelper.inWorldY(world, y - 1)) {
            return;
        }
        double clear = MovementHelper.passableCost(world, opts, context, x, y - 1, z);
        if (clear < 0.0D || !MovementHelper.isWalkableOn(world, opts, x, y - 2, z)) {
            return;
        }
        // Soprano MovementDownward：向下破坏后竖直下落一格（不计水平 WALK_OFF），
        // 破坏后的等待与下落重叠。
        double fall = ActionCosts.fallCost(1);
        double waitCredit = MovementHelper.breakWaitCredit(context, world, opts, fall, x, y - 1, z);
        emit(kind, res, sink, x, y - 1, z, clear + fall - waitCredit);
    }

    // ================================================================
    // 7b) 水中竖直上浮
    // ================================================================

    private static void applySwimUp(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                             PathNode current, MutableMoveResult res, MoveSink sink) {
        if (!opts.allowSwimming() || !MovementHelper.isWaterBodyNode(world, opts, current.x, current.y, current.z)) {
            return;
        }
        int x = current.x;
        int y = current.y;
        int z = current.z;
        if (MovementHelper.inWorldY(world, y + 1)
                && MovementHelper.isWaterBodyNode(world, opts, x, y + 1, z)) {
            double cost = MovementHelper.traverseCost(world, opts, context, current,
                    x, y + 1, z, 1.0D, true);
            emit(kind, res, sink, x, y + 1, z, cost);
        }
    }

    // ================================================================
    // 8) 跑酷跳跃（含落点放置）
    // ================================================================

    private static void applyParkour(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                              PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        if (!opts.allowParkour()
                || !MovementHelper.inWorldY(world, y)
                || !MovementHelper.inWorldY(world, y + 2)) {
            return;
        }
        if (!MovementHelper.isParkourStartSuitable(world, opts, x, y, z)
                || !world.isFullyPassable(x, y + 2, z)) {
            return;
        }

        // 能疾跑才允许 3 格间隙；否则只允许走跳的 1 格。
        int maxGap = opts.canSprint()
                ? MovementHelper.SPRINT_JUMP_MAX_GAP
                : MovementHelper.WALK_JUMP_MAX_GAP;
        // 4 格间隙是极限跳：需要额外开启（权重门槛由 Options 派生时已吸收）
        if (opts.allowExtremeParkour()) {
            maxGap = MovementHelper.EXTREME_JUMP_MAX_GAP;
        }
        // Soprano：灵魂沙上起跳距离受限，最多跨 1 格间隙（即使可疾跑）。
        if (world.isSoulSand(x, y - 1, z)) {
            maxGap = Math.min(maxGap, MovementHelper.WALK_JUMP_MAX_GAP);
        }
        int maxDist = maxGap + 1;

        int dx = kind.dx;
        int dz = kind.dz;

        boolean straightRunUp = current.previous != null
                && current.previous.y == y
                && current.x - current.previous.x == dx
                && current.z - current.previous.z == dz;

        int verifiedMaxJump = 1;
        for (int dist = 2; dist <= maxDist; dist++) {
            int gap = dist - 1;

            // 极限跳（4 格间隙）必须有同方向平层助跑，否则达不到那个距离。
            if (gap > MovementHelper.SPRINT_JUMP_MAX_GAP && !straightRunUp) {
                break;
            }

            int nx = x + dx * dist;
            int nz = z + dz * dist;
            if (!MovementHelper.isColumnLoaded(world, nx, nz)) {
                break;
            }
            if (!world.isFullyPassable(nx, y + 1, nz) || !world.isFullyPassable(nx, y + 2, nz)) {
                break;
            }
            if (!MovementHelper.isParkourGapRouteClear(world, opts, x, y, z, dx, dz, dist)) {
                break;
            }

            // 落点格脚下没有支撑 → 向上跳（落点高一格）
            if (!world.isFullyPassable(nx, y, nz)) {
                if (gap <= MovementHelper.WALK_JUMP_MAX_GAP) {
                    break; // 走跳跨不过带台阶的落点
                }
                if (dist <= MovementHelper.MAX_PARKOUR_ASCEND_DISTANCE
                        && opts.allowParkourAscend()
                        && opts.canSprint()
                        && MovementHelper.isWalkableOn(world, opts, nx, y, nz)
                        && !world.isPassable(nx, y, nz)
                        && MovementHelper.isParkourOvershootSafe(world, opts, nx + dx, y + 1, nz + dz)) {
                    double cost = ActionCosts.SPRINT_ONE_BLOCK_COST * dist
                            + opts.jumpPenalty()
                            + opts.weights().parkourExtraCost(dist);
                    emit(kind, res, sink, nx, y + 1, nz, cost);
                }
                break;
            }

            // 平跳落点：支撑已存在
            if (MovementHelper.isWalkableOn(world, opts, nx, y - 1, nz)) {
                double clear = MovementHelper.clearanceCost(world, opts, context, nx, y, nz);
                if (clear == 0.0D
                        && MovementHelper.isParkourOvershootSafe(world, opts, nx + dx, y, nz + dz)) {
                    double cost = MovementHelper.parkourJumpBaseCost(dist) + opts.jumpPenalty()
                            + opts.weights().parkourExtraCost(dist);
                    emit(kind, res, sink, nx, y, nz, cost);
                }
                break;
            }

            // 该列仍是净空的坑：记录已验证的最远跳跃距离
            verifiedMaxJump = dist;
        }

        // 落点放置：往近处找能贴靠放下支撑的落点。
        // 与上面的平跳走同一套间隙规则，避免放置分支绕过距离上限。
        int placeDistMax = Math.min(verifiedMaxJump, maxDist);
        if (opts.allowParkourPlace() && placeDistMax >= 2) {
            for (int dist = placeDistMax; dist >= 2; dist--) {
                int gap = dist - 1;
                if (gap > MovementHelper.SPRINT_JUMP_MAX_GAP && !straightRunUp) {
                    continue; // 极限跳需要助跑
                }
                int nx = x + dx * dist;
                int nz = z + dz * dist;
                if (y - 1 < world.getBottomY()) {
                    continue;
                }
                if (!MovementHelper.isParkourOvershootSafe(world, opts, nx + dx, y, nz + dz)) {
                    continue;
                }
                if (!world.isReplaceable(nx, y - 1, nz)) {
                    continue;
                }
                if (!MovementHelper.hasParkourPlaceAnchor(world, opts, nx, y - 1, nz, dx, dz)) {
                    continue;
                }
                double placeCost = MovementHelper.placeCostAt(world, opts, context, nx, y - 1, nz);
                if (placeCost <= 0.0D) {
                    continue;
                }
                double cost = MovementHelper.parkourJumpBaseCost(dist) + placeCost + opts.jumpPenalty()
                        + opts.weights().parkourExtraCost(dist)
                        + opts.weights().parkourPlaceExtraCost();
                emit(kind, res, sink, nx, y, nz, cost);
                break;
            }
        }
    }

    // ================================================================
    // 9) 攀爬
    // ================================================================

    private static void applyClimbUp(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                              PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        if (!opts.allowClimb()
                || !MovementHelper.inWorldY(world, y)
                || !world.isClimbable(x, y, z)) {
            return;
        }
        if (MovementHelper.inWorldY(world, y + 1) && world.isClimbable(x, y + 1, z)) {
            double clear = MovementHelper.clearanceCost(world, opts, context, x, y + 1, z);
            if (clear >= 0.0D) {
                emit(kind, res, sink, x, y + 1, z, clear + ActionCosts.CLIMB_ONE_BLOCK_COST);
            }
        }
    }

    private static void applyClimbDown(Moves kind, PathWorldView world, MoveOptions opts, CalculationContext context,
                                PathNode current, MutableMoveResult res, MoveSink sink) {
        int x = current.x;
        int y = current.y;
        int z = current.z;
        if (!opts.allowClimb()
                || !MovementHelper.inWorldY(world, y)
                || !world.isClimbable(x, y, z)) {
            return;
        }
        if (y - 1 >= world.getBottomY() && MovementHelper.inWorldY(world, y - 1)
                && world.isClimbable(x, y - 1, z)) {
            double clear = MovementHelper.clearanceCost(world, opts, context, x, y - 1, z);
            if (clear >= 0.0D) {
                emit(kind, res, sink, x, y - 1, z, clear + ActionCosts.LADDER_DOWN_ONE_COST);
            }
        }
    }
}
