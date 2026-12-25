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

    /** 普通疾跑跳允许的最大空隙格数（与搜索层 MovementHelper.SPRINT_JUMP_MAX_GAP 对齐）。 */
    private static final int PARKOUR_MAX_GAP = 3;

    /** 允许极限跳（跑酷权重 >= MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT）时的最大空隙格数。 */
    private static final int PARKOUR_EXTREME_MAX_GAP = 4;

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
            if (!isStepFeasible(world, prev, target, prev, context)
                    && !isPlannedBridgeFeasible(world, path, i, context)) {
                return new Verdict("前瞻路径节点失效", i, target);
            }
            double estimated = PathMoveClassifier.estimatedCost(costs, i);
            // 只比较已知且有限的原始估算；NaN / 负数差值 / >=COST_INF 都视为“未知”，不触发基于代价的重算
            if (Double.isFinite(estimated) && estimated >= 0.0D && estimated < ActionCosts.COST_INF) {
                double extra = extraActionCost(world, prev, target, context);
                if (extra >= ActionCosts.COST_INF || extra > estimated + COST_INCREASE_MARGIN) {
                    String nowNeed = extra >= ActionCosts.COST_INF
                            ? "现在无法完成" : "现在需 " + String.format("%.0f", extra);
                    return new Verdict("前瞻代价升高（估算 " + String.format("%.0f", estimated)
                            + " → " + nowNeed + "）", i, target);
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
        if (MoveGeometry.isSwimTarget(world, target)) {
            return 0.0D; // 水格目标不额外挖/放（与 isStepFeasible 的判定保持一致）
        }
        boolean allowBreak = context != null ? context.allowBreak() : PathingConfig.allowBreak;
        boolean allowPlace = context != null
                ? context.allowPlace() && context.weights().placeEnabled()
                : PathingConfig.allowPlace && PathingConfig.placeWeight > 0;
        boolean allowMagma = allowWalkOnMagmaBlocks(context);
        double extra = 0.0D;
        if (allowBreak) {
            extra += breakCost(world, target, context);
            extra += breakCost(world, target.up(), context);
            // 上台阶时出发列头顶两格也可能需要挖开；立柱步 target == prev.up()，上面已经算过，
            // 只有水平位移的上台阶需要补出发列（否则会把同一格重复计两次）。
            boolean movesHorizontally = target.getX() != prev.getX() || target.getZ() != prev.getZ();
            if (target.getY() > prev.getY() && movesHorizontally) {
                extra += breakCost(world, prev.up(), context);
                extra += breakCost(world, prev.up(2), context);
            }
        }
        boolean needsSupport = !MoveGeometry.isSwimTarget(world, target)
                && !PathBlockRules.canWalkOn(world, target.down(), allowMagma);
        if (needsSupport && allowPlace) {
            BlockPos support = target.down();
            if (isPlacementBlocked(support, context)) {
                return ActionCosts.COST_INF;
            }
            if (context != null) {
                double placeCost = context.costOfPlacingAt(support.getX(), support.getY(), support.getZ());
                if (!Double.isFinite(placeCost) || placeCost >= ActionCosts.COST_INF) {
                    return ActionCosts.COST_INF;
                }
                extra += placeCost;
                if (MoveGeometry.isParkourStep(prev, target)) {
                    extra += context.weights().parkourPlaceExtraCost();
                }
            } else {
                extra += ActionCosts.PLACE_BLOCK_COST + MovementWeights.defaults().placeExtraCost();
            }
        }
        return Double.isFinite(extra) && extra < ActionCosts.COST_INF ? extra : ActionCosts.COST_INF;
    }

    private static boolean allowOpenDoors(CalculationContext context) {
        return context != null ? context.allowOpenDoors() : PathingConfig.allowOpenDoors;
    }

    private static boolean allowWalkOnMagmaBlocks(CalculationContext context) {
        return context != null ? context.allowWalkOnMagmaBlocks() : PathingConfig.allowWalkOnMagmaBlocks;
    }

    private static boolean isPlacementBlocked(BlockPos pos, CalculationContext context) {
        return pos != null && context != null
                && context.isPlaceBlocked(pos.getX(), pos.getY(), pos.getZ());
    }

    private static double breakCost(World world, BlockPos cell, CalculationContext context) {
        if (PathBlockRules.canWalkThrough(world, cell, allowOpenDoors(context))) {
            return 0.0D;
        }
        if (!PathBlockRules.canBreak(world, cell)) {
            return 0.0D; // 不可破坏：由可行性检查负责
        }
        if (context != null) {
            if (context.isProtectedBlock(cell.getX(), cell.getY(), cell.getZ())) {
                return ActionCosts.COST_INF;
            }
            // 上下文版本的 breakCostAt 已经含 breakBlockAdditionalPenalty 与建筑逐格倍率，不要重复加
            double cost = context.breakCostAt(world.getBlockState(cell),
                    cell.getX(), cell.getY(), cell.getZ());
            if (!Double.isFinite(cost) || cost <= 0.0D || cost >= ActionCosts.COST_INF) {
                return ActionCosts.COST_INF;
            }
            return cost;
        }
        return ActionCosts.BREAK_BLOCK_COST
                + Math.max(0.0D, PathingConfig.breakBlockAdditionalPenalty);
    }

    // ---------------------------------------------------------------- 步骤可行性（原 PathController 实现）

    /**
     * 当前目标节点在现有配置/世界状态下是否仍可执行；失效就局部重算。
     *
     * <p>（原 {@code PathController.isStepFeasible} 原样迁移：跑酷中间列、下落列、对角侧边、
     * 支撑/放置/立柱判定都保持不变。）
     */
    public static boolean isStepFeasible(World world, BlockPos prev, BlockPos target, BlockPos playerPos) {
        return isStepFeasible(world, prev, target, playerPos, null);
    }

    public static boolean isStepFeasible(World world, BlockPos prev, BlockPos target, BlockPos playerPos,
                                         CalculationContext context) {
        boolean allowDoors = allowOpenDoors(context);
        boolean allowMagma = allowWalkOnMagmaBlocks(context);
        boolean allowBreak = context != null ? context.allowBreak() : PathingConfig.allowBreak;
        boolean allowPlace = context != null
                ? context.allowPlace() && context.weights().placeEnabled()
                : PathingConfig.allowPlace && PathingConfig.placeWeight > 0;
        boolean allowParkour = context != null
                ? context.options().allowParkour() && context.weights().parkourEnabled()
                : PathingConfig.allowParkour && PathingConfig.parkourWeight > 0;
        boolean allowParkourAscend = context != null
                ? context.options().allowParkourAscend()
                : PathingConfig.allowParkourAscend;
        boolean allowParkourPlace = context != null
                ? context.allowParkourPlace()
                : (PathingConfig.allowParkour && PathingConfig.parkourWeight > 0
                        && PathingConfig.allowParkourPlace && PathingConfig.parkourPlaceWeight > 0);
        // 标准节点不能落在可踩的低矮方块（地毯/底部台阶/薄雪等）自身坐标里；若行进途中该格被放了
        // 低方块，旧路径节点已不再是 pathPos 会返回的标准格，直接判定失效交给重算。
        // 只拒绝“既是可站支撑、自身又可通过”的低矮方块；普通实心方块需要走到那里挖开（矿石/石头），
        // 不能在这里直接判失效，否则下挖/挖穿路径永远无法执行。
        if (PathBlockRules.canWalkOn(world, target, allowMagma)
                && PathBlockRules.canWalkThrough(world, target, allowDoors)) {
            return false;
        }
        if (MoveGeometry.isClimbStep(world, prev, target)) {
            return canStepPassOrBreak(world, target, allowDoors, allowBreak, context)
                    && canStepPassOrBreak(world, target.up(), allowDoors, allowBreak, context);
        }
        int dx = target.getX() - prev.getX();
        int dz = target.getZ() - prev.getZ();
        int dy = target.getY() - prev.getY();
        int adx = Math.abs(dx);
        int adz = Math.abs(dz);
        boolean cardinal = (adx == 0) != (adz == 0);
        boolean parkourStep = cardinal && adx + adz >= 2 && dy >= 0;
        if (parkourStep) {
            // 跑酷途中不能停下来挖/放（除 parkourPlace 落点外）：搜索层要求目标脚/头完全可穿过。
            if (!allowParkour || (dy > 0 && !allowParkourAscend)) {
                return false; // 禁用跑酷/上跳跑酷的任务不能保留需要跑酷的路径步
            }
            int gap = adx + adz - 1;
            int parkourWeight = context != null ? context.weights().parkour() : PathingConfig.parkourWeight;
            int maxGap = parkourWeight >= MovementWeights.MIN_EXTREME_PARKOUR_WEIGHT
                    ? PARKOUR_EXTREME_MAX_GAP : PARKOUR_MAX_GAP;
            if (gap > maxGap) {
                return false;
            }
            if (!PathBlockRules.canFullyPassThrough(world, target)
                    || !PathBlockRules.canFullyPassThrough(world, target.up())
                    || (dy == 0 && !PathBlockRules.canFullyPassThrough(world, target.up(2)))) {
                return false; // 平层跑酷搜索层还会检查落点上方第二格（y+2）净空
            }
            if (!isParkourStepFeasible(world, prev, target, allowDoors, allowMagma)) {
                return false;
            }
        } else if (!canStepPassOrBreak(world, target, allowDoors, allowBreak, context)
                || !canStepPassOrBreak(world, target.up(), allowDoors, allowBreak, context)) {
            return false;
        }
        double fromTop = PathBlockRules.supportTopFraction(world, prev);
        double toTop = PathBlockRules.supportTopFraction(world, target);
        if ((target.getY() - prev.getY()) + toTop - fromTop > 1.251D) {
            return false; // 真实高度差超过跳跃上限（如底部半砖 -> 高 1 格完整方块实为 1.5 格）
        }
        // 上台阶（含对角上跳，跑酷除外）：起跳列的头顶格与落点脚上方第二格也必须可通行
        // （搜索层 applyAscend 的 headroom2 / targetApexPass，与执行器 findJumpHeadroomBlocked 一致）。
        if (dy > 0 && (dx != 0 || dz != 0) && !parkourStep) {
            if (!canStepPassOrBreak(world, prev.up(2), allowDoors, allowBreak, context)) {
                return false;
            }
            if (!PathBlockRules.canWalkThrough(world, target.up(2), allowDoors)) {
                return false;
            }
        }
        // 下落：落点列从落点层到出发层+1 整列必须仍可穿过
        // （Baritone/Soprano MovementFall.positionsToBreak 是 dest.y .. src.y+1，旧实现漏了顶格 src.y+1）
        if (cardinal && dy <= -2) {
            int top = Math.max(prev.getY() + 1,
                    playerPos != null ? playerPos.getY() : Integer.MIN_VALUE);
            for (int y = target.getY() + 2; y <= top; y++) {
                BlockPos cell = new BlockPos(target.getX(), y, target.getZ());
                if (!PathBlockRules.canWalkThrough(world, cell, allowDoors)) {
                    return false;
                }
            }
        }
        // 对角（平层/升降）：至少一条直角边在整段高度上都真正可穿过
        // （执行层不会为了斜走先去挖侧边方块；高度范围与搜索层 diagonal/ascend/descend 检查一致）
        if (adx == 1 && adz == 1) {
            int cornerLo = dy > 0 ? target.getY() : prev.getY();
            int cornerHi = dy > 0 ? target.getY() + 2 : prev.getY() + 1;
            boolean sideA = true;
            boolean sideB = true;
            for (int y = cornerLo; y <= cornerHi; y++) {
                if (!PathBlockRules.canWalkThrough(world,
                        new BlockPos(target.getX(), y, prev.getZ()), allowDoors)) {
                    sideA = false;
                }
                if (!PathBlockRules.canWalkThrough(world,
                        new BlockPos(prev.getX(), y, target.getZ()), allowDoors)) {
                    sideB = false;
                }
            }
            if (!sideA && !sideB) {
                return false;
            }
        }
        if (MoveGeometry.isSwimTarget(world, target)) {
            return true;
        }
        BlockPos support = target.down();
        if (PathBlockRules.canWalkOn(world, support, allowMagma)) {
            return true;
        }
        if (parkourStep) {
            // 跑酷落点缺支撑（parkourPlace）：默认关闭，只有权重和开关都启用时才允许
            if (!allowParkour || !allowParkourPlace || !allowPlace) {
                return false;
            }
            if (isPlacementBlocked(support, context)) {
                return false;
            }
            BlockState landState = world.getBlockState(support);
            if (!(landState.isAir() || landState.isReplaceable())) {
                return false;
            }
            return hasPlacementAnchor(world, support, allowMagma);
        }
        if (cardinal && dy <= -2) {
            // 下落落点没有支撑：不做空中放置（会边掉边搭），交给局部重算
            return false;
        }
        if (!allowPlace) {
            return false;
        }
        if (isPlacementBlocked(support, context)) {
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
            if (PathBlockRules.canWalkOn(world, support.down(), allowMagma)) {
                return true;
            }
            // 连续垫脚上搭：上一层立柱方块在实时世界尚未放置时，脚下仍读作空气
            BlockState belowState = world.getBlockState(support.down());
            return belowState.isAir() || belowState.isReplaceable();
        }
        return hasPlacementAnchor(world, support, allowMagma);
    }

    /**
     * 连续搭桥链的前瞻可行性：目标支撑格此刻还是空气，它的贴靠锚点是上一步“计划要放”的
     * 支撑块（实时世界里还不存在）。沿路径向前回溯同层水平相邻的搭桥步，直到某个支撑格
     * 在实时世界里已经可站立/已有可贴靠锚点为止。
     *
     * <p>与搜索层 {@code PurePathSearch.canBridgeTo} 的连续搭桥规则一致，避免把正常的
     * 搭桥链误判成“路径节点失效”而触发无意义的重算。
     */
    private static boolean isPlannedBridgeFeasible(World world, List<BlockPos> path, int index,
                                                    CalculationContext context) {
        boolean allowPlace = context != null
                ? context.allowPlace() && context.weights().placeEnabled()
                : PathingConfig.allowPlace && PathingConfig.placeWeight > 0;
        if (!allowPlace) {
            return false;
        }
        boolean allowBreak = context != null ? context.allowBreak() : PathingConfig.allowBreak;
        boolean allowDoors = allowOpenDoors(context);
        boolean allowMagma = allowWalkOnMagmaBlocks(context);
        BlockPos target = path.get(index);
        if (PathBlockRules.canWalkOn(world, target, allowMagma)
                && PathBlockRules.canWalkThrough(world, target, allowDoors)) {
            return false; // 节点格本身被放了低矮可踩方块：不是合法标准节点，应重算而不是当搭桥链放行
        }
        if (!canStepPassOrBreak(world, target, allowDoors, allowBreak, context)
                || !canStepPassOrBreak(world, target.up(), allowDoors, allowBreak, context)) {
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
            if (PathBlockRules.canWalkOn(world, support, allowMagma)
                    || hasPlacementAnchor(world, support, allowMagma)) {
                return !isPlacementBlocked(support, context);
            }
        }
        return false;
    }

    /**
     * 跑酷段是否仍可执行：中间列的脚/头/上方一格必须完全可穿过（跑酷途中无法挖/放），
     * 冲过落点一格不能是危险方块（岩浆/仙人掌/火等）。
     */
    public static boolean isParkourStepFeasible(World world, BlockPos prev, BlockPos target) {
        return isParkourStepFeasible(world, prev, target,
                PathingConfig.allowOpenDoors, PathingConfig.allowWalkOnMagmaBlocks);
    }

    private static boolean isParkourStepFeasible(World world, BlockPos prev, BlockPos target,
                                                 boolean allowDoors, boolean allowMagma) {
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
            // 搜索层 isParkourGapRouteClear 还要求中间列脚下没有可站立面（会绊住/需要绕开）
            if (PathBlockRules.canWalkOn(world, feet.down(), allowMagma)) {
                return false;
            }
        }
        BlockPos over = new BlockPos(target.getX() + dirX, target.getY(), target.getZ() + dirZ);
        // 冲过落点一格不能是水/危险方块/实心障碍（对齐搜索层 isParkourOvershootSafe 的 avoidWalkingInto）
        return isOvershootSafe(world, over, allowDoors, allowMagma)
                && isOvershootSafe(world, over.up(), allowDoors, allowMagma);
    }

    /** 跑酷冲过落点格是否安全：水、危险方块与既不可穿也不可站的实心障碍都算不安全。 */
    private static boolean isOvershootSafe(World world, BlockPos pos, boolean allowDoors, boolean allowMagma) {
        BlockState state = world.getBlockState(pos);
        if (PathBlockRules.avoidWalkingInto(state, allowMagma)) {
            return false;
        }
        return PathBlockRules.canWalkThrough(world, pos, allowDoors)
                || PathBlockRules.canWalkOn(world, pos, allowMagma);
    }

    /** 该格现在能“穿过去”或者能挖掉（挖是允许的）。 */
    public static boolean canStepPassOrBreak(World world, BlockPos pos, boolean allowDoors) {
        return canStepPassOrBreak(world, pos, allowDoors, PathingConfig.allowBreak);
    }

    public static boolean canStepPassOrBreak(World world, BlockPos pos, boolean allowDoors, boolean allowBreak) {
        return canStepPassOrBreak(world, pos, allowDoors, allowBreak, null);
    }

    public static boolean canStepPassOrBreak(World world, BlockPos pos, boolean allowDoors,
                                             boolean allowBreak, CalculationContext context) {
        if (PathBlockRules.canWalkThrough(world, pos, allowDoors)) {
            return true;
        }
        if (!allowBreak || !PathBlockRules.canBreak(world, pos)) {
            return false;
        }
        if (context != null && context.isProtectedBlock(pos.getX(), pos.getY(), pos.getZ())) {
            return false;
        }
        return true;
    }

    /** 支撑方块四周是否有可站立的贴靠锚点（放置支撑/跑酷落点放置用）。 */
    public static boolean hasPlacementAnchor(World world, BlockPos support) {
        return hasPlacementAnchor(world, support, PathingConfig.allowWalkOnMagmaBlocks);
    }

    public static boolean hasPlacementAnchor(World world, BlockPos support, boolean allowMagma) {
        for (Direction side : Direction.values()) {
            if (side == Direction.UP) {
                continue;
            }
            if (PathBlockRules.canWalkOn(world, support.offset(side), allowMagma)) {
                return true;
            }
        }
        return false;
    }
}
