package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.cost.MovementWeights;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathBlockRules;
/**
 * 成本前瞻 / 步骤可行性校验（对齐 Baritone {@code PathExecutor} 的
 * {@code costVerificationLookahead} + {@code maxCostIncrease} 检查）。
 *
 * <h2>检查什么</h2>
 * <ol>
 *   <li><b>可行性</b>：从当前下标往前看 {@value #LOOKAHEAD_MOVES} 步，每一步都按当前世界状态重新跑一遍
 *       “这一步还能不能走”（{@link #isStepFeasible}）——脚/头可穿过（或可挖）、跑酷中间列净空、
 *       下落列可穿过、对角至少一条直角边可通、落点有支撑（或可放/可立柱）。发现失效就通知宿主局部重算；</li>
 *   <li><b>代价显著升高</b>：若搜索时记录的这一步估算代价（{@code PathSearch.Result} 的累计代价差值）
 *       明显低于“现在真要做的事”的代价（需要多挖一格 / 多放一块），说明世界变了、原路径已不划算，同样重算。
 *       估算代价未知（例如路径是拼接/旧数据）时跳过这一条，只看可行性。</li>
 * </ol>
 *
 * <h2>限流与安全</h2>
 * <ul>
 *   <li>只在“可安全取消”时动作：挖掘/放置/立柱/开门进行中一律不打断
 *       （{@link ExecutionState#isSafeToCancel()}）；</li>
 *   <li>两次“前瞻触发重算”之间至少间隔 {@value #REPLAN_COOLDOWN_TICKS} tick，避免把重算计数刷爆；</li>
 *   <li>日志由调用方按“失效键（下标+原因+目标）”去重，不会每 tick 重复刷屏。</li>
 * </ul>
 */
public final class MovementLookahead {

    /** 往前看几步（Baritone {@code costVerificationLookahead} 默认 10，这里按寻路器的粒度取 3）。 */
    public static final int LOOKAHEAD_MOVES = 3;

    /** 是否启用成本前瞻（想关掉时改这里即可，不需要改配置/UI）。 */
    public static final boolean ENABLED = true;

    /** 两次“前瞻触发重算”的最小间隔（tick）。 */
    public static final int REPLAN_COOLDOWN_TICKS = 20;

    /**
     * 一次任务里最多因“前瞻”触发几次局部重算（这是优化手段，不该把重算计数刷爆或把任务停掉；
     * 达到上限后前瞻只记录日志/留诊断，不再重算）。
     */
    public static final int MAX_LOOKAHEAD_REPLANS = 4;

    /** 代价升高的判定余量：现在要额外挖/放的代价超过原估算 + 该值才算“显著升高”。 */
    public static final double COST_INCREASE_MARGIN = 8.0D;

    /** 前瞻检查结果。 */
    public static final class Verdict {

        public static final Verdict OK = new Verdict(null, -1, null);

        /** 失效原因（{@code null} 表示没失效）。 */
        public final String reason;

        /** 失效的路径下标（-1 表示没有）。 */
        public final int index;

        /** 失效的路径节点（可能为 {@code null}）。 */
        public final BlockPos pos;

        private Verdict(String reason, int index, BlockPos pos) {
            this.reason = reason;
            this.index = index;
            this.pos = pos;
        }

        public boolean isOk() {
            return this.reason == null;
        }

        /** 用于日志去重的键。 */
        public String key() {
            return this.index + "|" + this.reason + "|" + MoveGeometry.shortPos(this.pos);
        }

        @Override
        public String toString() {
            return this.isOk() ? "Verdict{ok}" : "Verdict{" + this.reason + " @" + this.index
                    + " " + MoveGeometry.shortPos(this.pos) + "}";
        }
    }

    /**
     * 从当前下标往前检查 {@value #LOOKAHEAD_MOVES} 步。
     *
     * @param state  执行器状态（用于安全取消判断与冷却计时）；可为 {@code null}
     * @param costs  路径的累计估算代价（可空）
     */
    public Verdict verify(World world, List<BlockPos> path, int pathIndex,
                          CalculationContext context, ExecutionState state, double[] costs) {
        if (!ENABLED) {
            return Verdict.OK;
        }
        if (world == null || path == null || pathIndex < 0 || pathIndex + 1 >= path.size()) {
            return Verdict.OK;
        }
        if (state != null && !state.isSafeToCancel()) {
            return Verdict.OK; // 正在挖/放/开门，不能打断
        }
        int last = Math.min(path.size() - 1, pathIndex + LOOKAHEAD_MOVES);
        for (int i = pathIndex + 1; i <= last; i++) {
            BlockPos prev = path.get(i - 1);
            BlockPos target = path.get(i);
            // 未来步的“玩家位置”用它的起点近似（下落列检查会用到）；
            // 连续搭桥链在实时世界里后续格的支撑尚未放下，改由 plannedBridgeFeasible 判定。
            if (!isStepFeasible(world, prev, target, prev)
                    && !isPlannedBridgeFeasible(world, path, i)) {
                return new Verdict("前瞻路径节点失效", i, target);
            }
            double estimated = PathMoveClassifier.estimatedCost(costs, i);
            if (!Double.isNaN(estimated)) {
                double extra = extraActionCost(world, prev, target, context);
                if (extra > estimated + COST_INCREASE_MARGIN) {
                    return new Verdict("前瞻代价升高（估算 " + String.format("%.0f", estimated)
                            + " → 现在需 " + String.format("%.0f", extra) + "）", i, target);
                }
            }
        }
        return Verdict.OK;
    }

    /**
     * 现在这一步“额外”要做的事的代价总和（挖掘 + 放置），用于和搜索时的估算代价比较。
     * 攀爬段、水格目标不额外计算（与 {@link #isStepFeasible} 的判定保持一致）。
     *
     * <p>口径对齐 {@code PathSearch.expand}：上台阶的代价包含出发列头顶两格、目标列脚/头两格的净空代价，
     * 落点没支撑时包含放置代价；因此这里只把“现在才需要做”的那部分加起来与原估算比较。
     */
    public static double extraActionCost(World world, BlockPos prev, BlockPos target, CalculationContext context) {
        if (MoveGeometry.isClimbStep(world, prev, target)) {
            return 0.0D;
        }
        boolean allowDoors = PathingConfig.allowOpenDoors;
        double extra = 0.0D;
        if (PathingConfig.allowBreak) {
            extra += breakCost(world, target, allowDoors, context);
            extra += breakCost(world, target.up(), allowDoors, context);
            if (target.getY() > prev.getY()) {
                // 上台阶要起跳：出发列头顶两格也可能需要挖开（执行器的 findJumpHeadroomBlocked）
                extra += breakCost(world, prev.up(), allowDoors, context);
                extra += breakCost(world, prev.up(2), allowDoors, context);
            }
        }
        boolean needsSupport = !MoveGeometry.isSwimTarget(world, target)
                && !PathBlockRules.canWalkOn(world, target.down());
        if (needsSupport && PathingConfig.allowPlace && PathingConfig.placeWeight > 0) {
            if (context != null) {
                extra += context.placeBlockCost() + context.placeBlockPenalty();
            } else {
                extra += ActionCosts.PLACE_BLOCK_COST + MovementWeights.defaults().placeExtraCost();
            }
        }
        return extra;
    }

    private static double breakCost(World world, BlockPos cell, boolean allowDoors, CalculationContext context) {
        if (PathBlockRules.canWalkThrough(world, cell, allowDoors)) {
            return 0.0D;
        }
        if (!PathBlockRules.canBreak(world, cell)) {
            return 0.0D; // 不可破坏：由可行性检查负责
        }
        if (context != null) {
            // 上下文版本的 breakCostAt 已经含 breakBlockAdditionalPenalty，不要重复加
            double cost = context.breakCostAt(world.getBlockState(cell));
            if (!Double.isFinite(cost) || cost < 0.0D || cost >= ActionCosts.COST_INF) {
                return ActionCosts.BREAK_BLOCK_COST;
            }
            return cost;
        }
        return ActionCosts.BREAK_BLOCK_COST + ActionCosts.BREAK_ADDITIONAL_PENALTY;
    }

    // ---------------------------------------------------------------- 步骤可行性（原 PathController 实现）

    /**
     * 当前目标节点在现有配置/世界状态下是否仍可执行；失效就局部重算。
     *
     * <p>（原 {@code PathController.isStepFeasible} 原样迁移：跑酷中间列、下落列、对角侧边、
     * 支撑/放置/立柱判定都保持不变。）
     */
    public static boolean isStepFeasible(World world, BlockPos prev, BlockPos target, BlockPos playerPos) {
        boolean allowDoors = PathingConfig.allowOpenDoors;
        if (MoveGeometry.isClimbStep(world, prev, target)) {
            return canStepPassOrBreak(world, target, allowDoors)
                    && canStepPassOrBreak(world, target.up(), allowDoors);
        }
        if (!canStepPassOrBreak(world, target, allowDoors)
                || !canStepPassOrBreak(world, target.up(), allowDoors)) {
            return false;
        }
        int dx = target.getX() - prev.getX();
        int dz = target.getZ() - prev.getZ();
        int dy = target.getY() - prev.getY();
        int adx = Math.abs(dx);
        int adz = Math.abs(dz);
        boolean cardinal = (adx == 0) != (adz == 0);
        // 跑酷：中间列必须净空，冲过落点一格不能是危险方块（Baritone checkOvershootSafety）
        if (cardinal && adx + adz >= 2 && dy >= 0) {
            if (!isParkourStepFeasible(world, prev, target)) {
                return false;
            }
        }
        // 下落：落点上方到出发层的整列必须仍可穿过（Baritone MovementFall 的 positionsToBreak）
        if (cardinal && dy <= -2) {
            int top = Math.max(prev.getY(), playerPos.getY());
            for (int y = target.getY() + 2; y <= top; y++) {
                BlockPos cell = new BlockPos(target.getX(), y, target.getZ());
                if (!PathBlockRules.canWalkThrough(world, cell, allowDoors)) {
                    return false;
                }
            }
        }
        // 同层对角：至少一条直角边真正可穿过（执行层不会为了斜走先去挖侧边方块），避免“穿角”卡墙
        if (adx == 1 && adz == 1 && dy == 0) {
            BlockPos cornerA = new BlockPos(target.getX(), prev.getY(), prev.getZ());
            BlockPos cornerB = new BlockPos(prev.getX(), prev.getY(), target.getZ());
            boolean sideA = PathBlockRules.canWalkThrough(world, cornerA, allowDoors)
                    && PathBlockRules.canWalkThrough(world, cornerA.up(), allowDoors);
            boolean sideB = PathBlockRules.canWalkThrough(world, cornerB, allowDoors)
                    && PathBlockRules.canWalkThrough(world, cornerB.up(), allowDoors);
            if (!sideA && !sideB) {
                return false;
            }
        }
        if (MoveGeometry.isSwimTarget(world, target)) {
            return true;
        }
        BlockPos support = target.down();
        if (PathBlockRules.canWalkOn(world, support)) {
            return true;
        }
        if (cardinal && adx + adz >= 2 && dy >= 0) {
            // 跑酷落点缺支撑（parkourPlace）：默认关闭，只有权重和开关都启用时才允许
            if (!PathingConfig.allowParkour || PathingConfig.parkourWeight <= 0
                    || !PathingConfig.allowParkourPlace || PathingConfig.parkourPlaceWeight <= 0) {
                return false;
            }
            if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
                return false;
            }
            BlockState landState = world.getBlockState(support);
            if (!(landState.isAir() || landState.isReplaceable())) {
                return false;
            }
            return hasPlacementAnchor(world, support);
        }
        if (cardinal && dy <= -2) {
            // 下落落点没有支撑：不做空中放置（会边掉边搭），交给局部重算
            return false;
        }
        if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
            return false;
        }
        BlockState supportState = world.getBlockState(support);
        if (!(supportState.isAir() || supportState.isReplaceable())) {
            return false;
        }
        boolean pillar = target.getX() == prev.getX()
                && target.getZ() == prev.getZ()
                && target.getY() == prev.getY() + 1;
        if (pillar) {
            if (!supportState.isReplaceable()) {
                return false;
            }
            if (PathBlockRules.canWalkOn(world, support.down())) {
                return true;
            }
            // 连续垫脚上搭：上一层立柱方块在实时世界尚未放置时，脚下仍读作空气
            BlockState belowState = world.getBlockState(support.down());
            return belowState.isAir() || belowState.isReplaceable();
        }
        return hasPlacementAnchor(world, support);
    }

    /**
     * 连续搭桥链的前瞻可行性：目标支撑格此刻还是空气，它的贴靠锚点是上一步“计划要放”的
     * 支撑块（实时世界里还不存在）。沿路径向前回溯同层水平相邻的搭桥步，直到某个支撑格
     * 在实时世界里已经可站立/已有可贴靠锚点为止。
     *
     * <p>与搜索层 {@code PurePathSearch.canBridgeTo} 的连续搭桥规则一致，避免把正常的
     * 搭桥链误判成“路径节点失效”而触发无意义的重算。
     */
    private static boolean isPlannedBridgeFeasible(World world, List<BlockPos> path, int index) {
        if (!PathingConfig.allowPlace || PathingConfig.placeWeight <= 0) {
            return false;
        }
        boolean allowDoors = PathingConfig.allowOpenDoors;
        BlockPos target = path.get(index);
        if (!canStepPassOrBreak(world, target, allowDoors)
                || !canStepPassOrBreak(world, target.up(), allowDoors)) {
            return false;
        }
        for (int j = index; j >= 1; j--) {
            BlockPos to = path.get(j);
            BlockPos from = path.get(j - 1);
            int adx = Math.abs(to.getX() - from.getX());
            int adz = Math.abs(to.getZ() - from.getZ());
            if (!((adx == 1 && adz == 0) || (adx == 0 && adz == 1)) || to.getY() != from.getY()) {
                return false; // 只沿着同层水平相邻的搭桥链回溯
            }
            BlockPos support = to.down();
            if (!PathBlockRules.isReplaceable(world.getBlockState(support))) {
                return false;
            }
            if (PathBlockRules.canWalkOn(world, support)
                    || hasPlacementAnchor(world, support)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 跑酷段是否仍可执行：中间列的脚/头/上方一格必须完全可穿过（跑酷途中无法挖/放），
     * 冲过落点一格不能是危险方块（岩浆/仙人掌/火等）。
     */
    public static boolean isParkourStepFeasible(World world, BlockPos prev, BlockPos target) {
        int dirX = Integer.signum(target.getX() - prev.getX());
        int dirZ = Integer.signum(target.getZ() - prev.getZ());
        int dist = Math.abs(target.getX() - prev.getX()) + Math.abs(target.getZ() - prev.getZ());
        for (int s = 1; s < dist; s++) {
            BlockPos feet = new BlockPos(prev.getX() + dirX * s, prev.getY(), prev.getZ() + dirZ * s);
            if (!PathBlockRules.canFullyPassThrough(world, feet)
                    || !PathBlockRules.canFullyPassThrough(world, feet.up())
                    || !PathBlockRules.canFullyPassThrough(world, feet.up(2))) {
                return false;
            }
        }
        BlockPos over = new BlockPos(target.getX() + dirX, target.getY(), target.getZ() + dirZ);
        if (PathBlockRules.isHazardous(world.getBlockState(over))
                || PathBlockRules.isHazardous(world.getBlockState(over.up()))) {
            return false;
        }
        return true;
    }

    /** 该格现在能“穿过去”或者能挖掉（挖是允许的）。 */
    public static boolean canStepPassOrBreak(World world, BlockPos pos, boolean allowDoors) {
        return PathBlockRules.canWalkThrough(world, pos, allowDoors)
                || (PathingConfig.allowBreak && PathBlockRules.canBreak(world, pos));
    }

    /** 支撑方块四周是否有可站立的贴靠锚点（放置支撑/跑酷落点放置用）。 */
    public static boolean hasPlacementAnchor(World world, BlockPos support) {
        for (Direction side : Direction.values()) {
            if (side == Direction.UP) {
                continue;
            }
            if (PathBlockRules.canWalkOn(world, support.offset(side))) {
                return true;
            }
        }
        return false;
    }
}
