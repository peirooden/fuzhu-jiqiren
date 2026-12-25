package com.autobridge.path.cost;

import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathWorldView;
import com.autobridge.path.movement.FailedMoves;
import com.autobridge.path.movement.SwimStalls;
/**
 * 冻结的寻路计算上下文（参考 Baritone {@code pathing.movement.CalculationContext}）。
 *
 * <p>把“搜索开始时的玩家/库存/附魔/配置”一次性在主线程捕获为不可变值对象，之后 {@link com.autobridge.path.search.PathSearch}
 * 或后台搜索线程只读本类，<b>不会</b>访问 {@link ClientPlayerEntity} 或 {@link ClientWorld}。
 * 与 {@link PathWorldView}（世界数据视图）解耦：本类不持有世界，只在少数重载中接收调用方传入的只读视图
 * （例如 {@link #costOfPlacingAt(PathWorldView, int, int, int)}、{@link #breakCostAt(PathWorldView, int, int, int)}）。
 *
 * <h2>已覆盖的能力</h2>
 * <ul>
 *   <li>放置：{@link #costOfPlacingAt(int, int, int)} /
 *       {@link #costOfPlacingAt(PathWorldView, int, int, int)}，与执行器 {@code ensureBlockInHand}
 *       一致地检查快捷栏 + 副手的可放置方块；支持流体源/流动流体禁放设置；</li>
 *   <li>挖掘：{@link #miningDurationTicks(BlockState, boolean)}
 *       按最佳工具、效率/急迫/挖掘疲劳、水下速掘（Aqua Affinity）与硬度估算耗时；
 *       {@link #breakCostAt(BlockState)}、{@link #breakCostAt(PathWorldView, int, int, int)}
 *       叠加允许挖掘开关与额外惩罚；</li>
 *   <li>移动：{@link #canSprint()}（允许疾跑且饥饿 &gt; 6）、{@link #waterWalkSpeed(boolean)}
 *       （游泳/涉水，对应 Baritone 的 waterWalkSpeed）、{@link #soulSandWalkCost()}（灵魂沙 58% 速度，
 *       灵魂疾行靴子按普通步行）、{@link #allowWalkOnMagmaBlocks()}；</li>
 *   <li>坠落：{@link #fallDamage(int)} / {@link #canAffordFall(int)} 基于冻结的生命值 + 伤害吸收；</li>
 *   <li>水桶：{@link #hasWaterBucketInHotbar()}、{@link #canWaterBucketFall()}
 *       （允许落地水桶 && 非下界 && 快捷栏/副手有水桶）；{@link #placeBucketCost()}；</li>
 *   <li>附魔：{@link #aquaAffinityLevel()}。</li>
 * </ul>
 *
 * <h2>明确未实现 / 范围限制</h2>
 * <ul>
 *   <li>没有实现 Baritone 的 {@code allowBreakAnyway} 黑名单/白名单、领地保护（{@code isPossiblyProtected}）、
 *       {@code worldBorder.canPlaceAt} 的放置边界检查；</li>
 *   <li>霜行者未把水面当冰面纳入 A* 移动生成（玩家状态快照仍保留附魔等级）；</li>
 *   <li>岩浆块可站立由冻结选项 {@link #allowWalkOnMagmaBlocks()} 控制：结构视图/规则始终把岩浆块当作危险方块，
 *       搜索/执行层需要结合该选项与 {@code PathWorldView.isMagmaBlock} 或
 *       {@code PathBlockRules.canWalkOn(world, pos, allowWalkOnMagmaBlocks)} 才能踩岩浆块；</li>
 *   <li>水下挖掘惩罚依赖调用方传入 {@code underwater} 标志（{@link #miningDurationTicks(BlockState, boolean)}），
 *       缓存/快照视图不保存方块状态，故 {@code PathSearch} 仍优先使用视图自带的逐格挖掘代价；</li>
 *   <li>没有捕获潮涌能量/水下移动效率等 1.21.1 之外的属性加成。</li>
 * </ul>
 */
public final class CalculationContext {

    private final PathingOptions options;
    private final PlayerStateSnapshot playerState;
    /**
     * 仅由通用 API {@link #withProtectedBlocks(LongOpenHashSet)} 显式设置的硬保护坐标集合。
     * 建筑施工上下文 {@link #withBuilderRules} 有意不填充此集合：建筑寻路对正确蓝图/保留脚手架
     * 使用 BuilderRules 高倍率（10x/1000x）而非硬禁止，确保被困时仍可应急挖开。
     */
    private final LongOpenHashSet protectedBlocks;

    /** 搜索开始时冻结的执行失败边记忆（只进 A* 代价，不进 executor 实时重算）。 */
    private final FailedMoves.Snapshot failedMoves;

    /** 搜索开始时冻结的游泳卡住边记忆。 */
    private final SwimStalls.Snapshot swimStalls;

    /** 禁止寻路层自动放置方块的坐标集（建筑施工中所有蓝图目标格：由 Builder 自己按朝向放置）。 */
    private final LongOpenHashSet placeBlocked;

    /** 建筑施工专用的逐格规则快照（蓝图、账本、保留脚手架等）；普通任务为 null。 */
    private final BuilderRules builderRules;

    public CalculationContext(PathingOptions options, PlayerStateSnapshot playerState) {
        this(options, playerState, new LongOpenHashSet(),
                FailedMoves.Snapshot.NONE, SwimStalls.Snapshot.NONE, new LongOpenHashSet(), null);
    }

    private CalculationContext(PathingOptions options, PlayerStateSnapshot playerState,
                               LongOpenHashSet protectedBlocks,
                               FailedMoves.Snapshot failedMoves,
                               SwimStalls.Snapshot swimStalls,
                               LongOpenHashSet placeBlocked,
                               BuilderRules builderRules) {
        if (options == null) {
            throw new NullPointerException("options");
        }
        if (playerState == null) {
            throw new NullPointerException("playerState");
        }
        this.options = options;
        this.playerState = playerState;
        this.protectedBlocks = protectedBlocks == null ? new LongOpenHashSet() : protectedBlocks;
        this.failedMoves = failedMoves == null ? FailedMoves.Snapshot.NONE : failedMoves;
        this.swimStalls = swimStalls == null ? SwimStalls.Snapshot.NONE : swimStalls;
        this.placeBlocked = placeBlocked == null ? new LongOpenHashSet() : placeBlocked;
        this.builderRules = builderRules;
    }

    /**
     * 建筑任务的逐格规则冻结快照：由主线程的 {@code BuilderCalculationContext} 拷贝而来，
     * 之后搜索/执行线程只读。保留脚手架与蓝图块采用高倍率而不是 INF（被困时可应急拆开）。
     */
    public static final class BuilderRules {
        final LongOpenHashSet blueprintCorrect;
        final LongOpenHashSet keptScaffold;
        final LongOpenHashSet ledgerScaffold;
        final LongOpenHashSet ledgerSolid;
        final LongOpenHashSet ledgerDetour;
        final LongOpenHashSet allowedThrowaway;
        final LongOpenHashSet keepProhibited;
        final LongOpenHashSet aimed;
        final LongOpenHashSet blueprintAir;
        final LongOpenHashSet blueprintPlaceable;
        final LongOpenHashSet placeBlocked;
        final boolean creativeAvailable;

        BuilderRules(com.autobridge.build.BuilderCalculationContext b) {
            this.blueprintCorrect = b.protectedBlueprintPositions();
            this.keptScaffold = b.keptScaffoldPositions();
            this.ledgerScaffold = b.ledgerScaffoldPositions();
            this.ledgerSolid = b.ledgerSolidPositions();
            this.ledgerDetour = b.ledgerDetourPositions();
            this.allowedThrowaway = b.allowedThrowawayPositions();
            this.keepProhibited = b.keepProhibitedPositions();
            this.aimed = b.aimedPositions();
            this.blueprintAir = b.blueprintAir();
            this.blueprintPlaceable = b.blueprintPlaceable();
            this.placeBlocked = b.placeBlockedPositions();
            this.creativeAvailable = b.creativeAvailable();
        }

        boolean isThrowawayAllowedAt(long cell) {
            if (allowedThrowaway.contains(cell)) {
                return true;
            }
            if (blueprintCorrect.contains(cell) || keptScaffold.contains(cell) || ledgerScaffold.contains(cell)
                    || ledgerSolid.contains(cell) || ledgerDetour.contains(cell) || keepProhibited.contains(cell)
                    || aimed.contains(cell) || blueprintPlaceable.contains(cell)) {
                return false;
            }
            if (blueprintAir.contains(cell)) {
                return true;
            }
            return !placeBlocked.contains(cell);
        }

        boolean isPlaceForbidden(long cell) {
            if (allowedThrowaway.contains(cell)) {
                return false;
            }
            if (ledgerDetour.contains(cell) || ledgerSolid.contains(cell)) {
                return true;
            }
            if (blueprintPlaceable.contains(cell)) {
                return false;
            }
            if (blueprintAir.contains(cell)) {
                return false;
            }
            if (keptScaffold.contains(cell) || blueprintCorrect.contains(cell)) {
                return true;
            }
            return placeBlocked.contains(cell) || keepProhibited.contains(cell) || aimed.contains(cell);
        }

        boolean isBlueprintAir(long cell) {
            return blueprintAir.contains(cell);
        }

        boolean isBlueprintPlaceable(long cell) {
            return blueprintPlaceable.contains(cell);
        }

        boolean isBlueprintCorrect(long cell) {
            return blueprintCorrect.contains(cell);
        }

        boolean isKeptScaffold(long cell) {
            return keptScaffold.contains(cell) || ledgerScaffold.contains(cell);
        }

        boolean isLedgerSolid(long cell) {
            return ledgerSolid.contains(cell);
        }

        boolean isLedgerDetour(long cell) {
            return ledgerDetour.contains(cell);
        }

        boolean isAllowedThrowaway(long cell) {
            return allowedThrowaway.contains(cell);
        }

        boolean isKeepProhibited(long cell) {
            return keepProhibited.contains(cell);
        }

        boolean isAimed(long cell) {
            return aimed.contains(cell);
        }
    }

    /**
     * 复制上下文并接入建筑施工逐格规则（Set 全部防御性拷贝，线程只读）。
     * 有意保持 protectedBlocks 为空：建筑不设硬禁止挖块集合，正确蓝图/脚手架由 breakCostMultiplierAt 高倍率保护。
     */
    public CalculationContext withBuilderRules(com.autobridge.build.BuilderCalculationContext builderContext) {
        if (builderContext == null) {
            return this;
        }
        BuilderRules rules = new BuilderRules(builderContext);
        return new CalculationContext(this.options, this.playerState, new LongOpenHashSet(),
                this.failedMoves, this.swimStalls, rules.placeBlocked, rules);
    }

    public boolean hasBuilderRules() {
        return this.builderRules != null;
    }

    public boolean isLedgerDetour(int x, int y, int z) {
        return this.builderRules != null && this.builderRules.isLedgerDetour(BlockPos.asLong(x, y, z));
    }

    public boolean isKeptScaffold(int x, int y, int z) {
        return this.builderRules != null && this.builderRules.isKeptScaffold(BlockPos.asLong(x, y, z));
    }

    public boolean isBlueprintCorrect(int x, int y, int z) {
        return this.builderRules != null && this.builderRules.isBlueprintCorrect(BlockPos.asLong(x, y, z));
    }

    public boolean isThrowawayAllowedAt(int x, int y, int z) {
        return isThrowawayAllowedAt(BlockPos.asLong(x, y, z));
    }

    public boolean isThrowawayAllowedAt(BlockPos cell) {
        return cell != null && isThrowawayAllowedAt(cell.asLong());
    }

    public boolean isThrowawayAllowedAt(long cell) {
        if (this.builderRules != null) {
            return this.builderRules.isThrowawayAllowedAt(cell);
        }
        return !this.placeBlocked.contains(cell);
    }

    public boolean isAimedCell(int x, int y, int z) {
        return this.builderRules != null && this.builderRules.isAimed(BlockPos.asLong(x, y, z));
    }

    public boolean creativeSupplyAvailable() {
        return this.builderRules != null && this.builderRules.creativeAvailable;
    }

    public boolean blueprintPlacementAllowed(int x, int y, int z) {
        return this.builderRules != null && this.builderRules.isBlueprintPlaceable(BlockPos.asLong(x, y, z));
    }

    /**
     * 主线程工厂：读取当前 {@link com.autobridge.config.PathingConfig} 与玩家/背包/附魔，冻结为上下文。
     * 搜索期间世界/背包变化不会反映到已捕获的上下文（与 Baritone CalculationContext 同一取舍）。
     *
     * @param world  客户端世界（仅主线程；可为 {@code null}，此时按非下界处理）
     * @param player 玩家（可为 {@code null}，此时按空手/无物品/满饥饿估算）
     */
    public static CalculationContext capture(ClientWorld world, ClientPlayerEntity player) {
        return capture(world, player, stack -> true);
    }

    /** 同上，但只统计满足 {@code throwawayAllowed} 的可放置方块（挖矿时排除原木等目标资源）。 */
    public static CalculationContext capture(ClientWorld world, ClientPlayerEntity player,
                                             Predicate<ItemStack> throwawayAllowed) {
        PathingOptions options = PathingOptions.fromConfig();
        if (player != null && !player.canModifyBlocks()) {
            // 冒险/旁观模式无法破坏方块：搜索阶段直接禁掉破块，避免规划出靠挖方块才能走的路径
            options = options.withAllowBreak(false);
        }
        return new CalculationContext(options, PlayerStateSnapshot.capture(world, player, throwawayAllowed));
    }

    /**
     * 同上，但使用显式给定的选项快照（便于测试/配置覆盖）。
     */
    public static CalculationContext capture(ClientWorld world, ClientPlayerEntity player, PathingOptions options) {
        if (options == null) {
            throw new NullPointerException("options");
        }
        return new CalculationContext(options, PlayerStateSnapshot.capture(world, player));
    }

    /** 复制一份上下文，仅覆盖保护方块集合（建筑施工中已正确完成的蓝图目标）。 */
    public CalculationContext withProtectedBlocks(LongOpenHashSet blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return this.protectedBlocks.isEmpty() ? this
                    : new CalculationContext(this.options, this.playerState, new LongOpenHashSet(),
                            this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
        }
        LongOpenHashSet copy = new LongOpenHashSet(blocks);
        return new CalculationContext(this.options, this.playerState, copy,
                this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
    }

    /** 复制上下文并设置“禁止寻路自动放置”的坐标集（建筑蓝图格子，由 Builder 自行精确放置）。 */
    public CalculationContext withPlaceBlocked(LongOpenHashSet blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return this.placeBlocked.isEmpty() ? this
                    : new CalculationContext(this.options, this.playerState, this.protectedBlocks,
                            this.failedMoves, this.swimStalls, new LongOpenHashSet(), this.builderRules);
        }
        LongOpenHashSet copy = new LongOpenHashSet(blocks);
        return new CalculationContext(this.options, this.playerState, this.protectedBlocks,
                this.failedMoves, this.swimStalls, copy, this.builderRules);
    }

    public boolean isPlaceBlocked(int x, int y, int z) {
        long cell = BlockPos.asLong(x, y, z);
        if (this.builderRules != null) {
            return this.builderRules.isPlaceForbidden(cell);
        }
        return !this.placeBlocked.isEmpty() && this.placeBlocked.contains(cell);
    }

    /** 复制上下文并替换寻路选项，同时保留已经冻结的玩家状态、蓝图保护集合与反馈快照。 */
    public CalculationContext withOptions(PathingOptions newOptions) {
        if (newOptions == null || newOptions == this.options) {
            return this;
        }
        return new CalculationContext(newOptions, this.playerState, this.protectedBlocks,
                this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
    }

    /** 复制上下文并替换执行失败/游泳卡住记忆快照（只在搜索开始前调用）。 */
    public CalculationContext withMoveFeedback(FailedMoves.Snapshot failedMoves,
                                               SwimStalls.Snapshot swimStalls) {
        FailedMoves.Snapshot fm = failedMoves == null ? FailedMoves.Snapshot.NONE : failedMoves;
        SwimStalls.Snapshot ss = swimStalls == null ? SwimStalls.Snapshot.NONE : swimStalls;
        if (fm == this.failedMoves && ss == this.swimStalls) {
            return this;
        }
        return new CalculationContext(this.options, this.playerState, this.protectedBlocks, fm, ss,
                this.placeBlocked, this.builderRules);
    }

    /** A* 专用偏好惩罚：失败边 + 游泳卡住边。只加进搜索边代价，不参与执行器实时重算。 */
    public double moveFailurePenalty(int x, int y, int z, int destX, int destY, int destZ) {
        double failed = this.failedMoves.penalty(x, y, z, destX, destY, destZ);
        double stall = this.swimStalls.penalty(x, y, z, destX, destY, destZ);
        if (!Double.isFinite(failed) || failed < 0.0D) {
            failed = 0.0D;
        }
        if (!Double.isFinite(stall) || stall < 0.0D) {
            stall = 0.0D;
        }
        double sum = failed + stall;
        return Double.isFinite(sum) && sum < ActionCosts.COST_INF ? sum : ActionCosts.COST_INF;
    }

    public boolean isProtectedBlock(int x, int y, int z) {
        return !this.protectedBlocks.isEmpty()
                && this.protectedBlocks.contains(BlockPos.asLong(x, y, z));
    }

    /** 复制一份上下文，仅把破块额外惩罚替换为指定值（玩家工具/状态快照保持不变）。 */
    public CalculationContext withBreakBlockAdditionalPenalty(double penalty) {
        PathingOptions changed = this.options.withBreakBlockAdditionalPenalty(penalty);
        return changed == this.options ? this
                : new CalculationContext(changed, this.playerState, this.protectedBlocks,
                        this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
    }

    /** 复制一份上下文，仅覆盖是否允许陆地/跑酷疾跑。 */
    public CalculationContext withAllowSprint(boolean allowSprint) {
        PathingOptions changed = this.options.withAllowSprint(allowSprint);
        return changed == this.options ? this
                : new CalculationContext(changed, this.playerState, this.protectedBlocks,
                        this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
    }

    /** 复制一份上下文，仅覆盖是否允许水中游泳疾跑。 */
    public CalculationContext withAllowSwimSprint(boolean allowSwimSprint) {
        PathingOptions changed = this.options.withAllowSwimSprint(allowSwimSprint);
        return changed == this.options ? this
                : new CalculationContext(changed, this.playerState, this.protectedBlocks,
                        this.failedMoves, this.swimStalls, this.placeBlocked, this.builderRules);
    }

    /** 冻结的配置快照。 */
    public PathingOptions options() {
        return this.options;
    }

    /** 冻结的移动偏好权重（0 禁用、10 最高）。 */
    public MovementWeights weights() {
        return this.options.weights();
    }

    // ------------------------------------------------------------------
    // 配置委托（只读）
    // ------------------------------------------------------------------

    public boolean allowDiagonal() {
        return this.options.allowDiagonal();
    }

    public boolean allowDiagonalVertical() {
        return this.options.allowDiagonalVertical();
    }

    public boolean allowPlace() {
        return this.options.allowPlace();
    }

    public boolean allowBreak() {
        return this.options.allowBreak();
    }

    public boolean allowDownward() {
        return this.options.allowDownward();
    }

    public boolean allowOpenDoors() {
        return this.options.allowOpenDoors();
    }

    public boolean allowParkour() {
        return this.options.allowParkour();
    }

    public boolean allowParkourPlace() {
        return this.options.allowParkourPlace() && this.options.weights().parkourPlaceEnabled();
    }

    public boolean allowParkourAscend() {
        return this.options.allowParkourAscend();
    }

    public boolean allowSprint() {
        return this.options.allowSprint();
    }

    public boolean allowClimb() {
        return this.options.allowClimb();
    }

    public boolean allowSwimming() {
        return this.options.allowSwimming();
    }

    public boolean allowSwimSprint() {
        return this.options.allowSwimSprint();
    }

    public boolean allowWaterBucketFall() {
        return this.options.allowWaterBucketFall();
    }

    public boolean allowPlaceInFluidsSource() {
        return this.options.allowPlaceInFluidsSource();
    }

    public boolean allowPlaceInFluidsFlow() {
        return this.options.allowPlaceInFluidsFlow();
    }

    public boolean allowWalkOnMagmaBlocks() {
        return this.options.allowWalkOnMagmaBlocks();
    }

    public int maxFallHeight() {
        return this.options.maxFallHeight();
    }

    public int maxFallHeightBucket() {
        return this.options.maxFallHeightBucket();
    }

    public double placeBlockCost() {
        return this.options.placeBlockCost();
    }

    /** 搭方块权重带来的额外代价（tick）；权重禁用时返回 {@link ActionCosts#COST_INF}。 */
    public double placeBlockPenalty() {
        return this.options.weights().placeExtraCost();
    }

    public double placeBucketCost() {
        return this.options.placeBlockCost();
    }

    public double breakBlockAdditionalPenalty() {
        return this.options.breakBlockAdditionalPenalty();
    }

    public double jumpPenalty() {
        return this.options.jumpPenalty();
    }

    // ------------------------------------------------------------------
    // 玩家/库存能力
    // ------------------------------------------------------------------

    /** 允许疾跑且饥饿值 &gt; 6（原版疾跑门槛）。 */
    public boolean canSprint() {
        return this.options.allowSprint() && this.playerState.foodLevel() > 6;
    }

    /** 是否允许游泳/涉水（只看 allowSwimming 与饥饿值，不再依赖陆地疾跑开关）。 */
    public boolean canSwim() {
        return this.options.allowSwimming() && this.playerState.foodLevel() > 6;
    }

    /** 是否允许水中游泳疾跑（快速游泳/水中冲刺）。 */
    public boolean canSwimSprint() {
        return this.canSwim() && this.options.allowSwimSprint();
    }

    /** 是否允许放置（配置允许放置 && 快捷栏/副手有可放置方块）。 */
    public boolean hasThrowaway() {
        return this.options.allowPlace() && this.playerState.hasThrowaway();
    }

    /** 快捷栏/副手是否有水桶（可立即选中）。 */
    public boolean hasWaterBucketInHotbar() {
        return this.playerState.hasWaterBucketInHotbar();
    }

    /** 是否允许/能够用落地水桶抵消下落伤害（配置开启 && 非下界 && 快捷栏/副手有水桶）。 */
    public boolean canWaterBucketFall() {
        return this.options.allowWaterBucketFall()
                && !this.playerState.inNether()
                && this.playerState.hasWaterBucketInHotbar();
    }

    // ------------------------------------------------------------------
    // 附魔
    // ------------------------------------------------------------------

    public int aquaAffinityLevel() {
        return this.playerState.aquaAffinityLevel();
    }

    // ------------------------------------------------------------------
    // 放置代价
    // ------------------------------------------------------------------

    /**
     * 在 (x, y, z) 放置一个方块的基础代价（tick）；不可放置时返回 {@link ActionCosts#COST_INF}。
     *
     * <p>只看上下文（是否允许放置 + 是否有可放置方块）。需要流体/世界检查时用
     * {@link #costOfPlacingAt(int, int, int, boolean, boolean)} 或
     * {@link #costOfPlacingAt(PathWorldView, int, int, int)}。
     */
    public double costOfPlacingAt(int x, int y, int z) {
        if (!this.options.allowPlace() || !this.playerState.hasThrowaway()
                || !this.options.weights().placeEnabled()) {
            return ActionCosts.COST_INF;
        }
        return placingCostForCell(x, y, z);
    }

    private double placingCostForCell(int x, int y, int z) {
        double base = this.options.placeBlockCost() + this.options.weights().placeExtraCost();
        if (!Double.isFinite(base) || base <= 0.0D || base >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        long cell = BlockPos.asLong(x, y, z);
        if (this.builderRules != null) {
            BuilderRules r = this.builderRules;
            if (r.isAllowedThrowaway(cell)) {
                return base;
            }
            if (r.isLedgerDetour(cell) || r.isLedgerSolid(cell)) {
                return ActionCosts.COST_INF;
            }
            if (r.isBlueprintPlaceable(cell) && !r.isAimed(cell)) {
                // 符合蓝图且 aimProof 的目标格：搜索层视为近免费（保留极小正数，避免被 <=0 当作不可放置哨兵），
                // 执行器会挑选目标物品。
                return 0.01D;
            }
            if (r.isBlueprintAir(cell)) {
                // 蓝图要求空气：允许临时垫脚，但要付出以后拆掉的更高成本（参考 ×2）。
                double cost = base * 2.0D;
                return Double.isFinite(cost) && cost < ActionCosts.COST_INF ? cost : ActionCosts.COST_INF;
            }
            return r.isPlaceForbidden(cell) ? ActionCosts.COST_INF : base;
        }
        if (!this.placeBlocked.isEmpty() && this.placeBlocked.contains(cell)) {
            return ActionCosts.COST_INF;
        }
        return base;
    }

    /**
     * 带流体状态判断的放置代价（对应 Baritone {@code allowPlaceInFluidsSource} / {@code allowPlaceInFluidsFlow}）。
     *
     * @param fluidSource  目标格是否是流体源（例如静止水/岩浆源）
     * @param fluidFlowing 目标格是否是流动流体（非源）
     */
    public double costOfPlacingAt(int x, int y, int z, boolean fluidSource, boolean fluidFlowing) {
        if (!this.options.allowPlace() || !this.playerState.hasThrowaway()
                || !this.options.weights().placeEnabled()) {
            return ActionCosts.COST_INF;
        }
        if (fluidSource && !this.options.allowPlaceInFluidsSource()) {
            return ActionCosts.COST_INF;
        }
        if (!fluidSource && fluidFlowing && !this.options.allowPlaceInFluidsFlow()) {
            return ActionCosts.COST_INF;
        }
        return placingCostForCell(x, y, z);
    }

    /**
     * 用只读世界视图判断放置代价：补齐水/熔岩流体与源/流动流体判断。
     * 视图若不支持熔岩/源信息则默认按水=流动流体、熔岩=false 的保守旧行为处理。
     */
    public double costOfPlacingAt(PathWorldView world, int x, int y, int z) {
        boolean water = world != null && world.isWater(x, y, z);
        boolean lava = world != null && world.isLava(x, y, z);
        boolean source = world != null && world.isFluidSource(x, y, z);
        boolean fluid = water || lava;
        return costOfPlacingAt(x, y, z, fluid && source, fluid && !source);
    }

    // ------------------------------------------------------------------
    // 挖掘代价
    // ------------------------------------------------------------------

    /**
     * 把 {@link FrozenToolSet#miningTicks} 的 {@code ceil(1/delta)} 对齐 Soprano 的整 tick 计时：
     * 进度不足一 tick 就破完的瞬时破坏仍是 1 tick；其余 {@code ceil(T) + 1}（起手点击占用一 tick，
     * 这一 tick 不产生破坏进度，见 Soprano {@code MovementHelper.getMiningDurationTicks0}）。
     */
    private static double alignWholeBreakTicks(double ticks) {
        if (!Double.isFinite(ticks) || ticks <= 0.0D) {
            return ticks < 0.0D ? -1.0D : ticks;
        }
        if (ticks <= 1.0D) {
            return 1.0D;
        }
        return ticks + 1.0D;
    }

    /**
     * 多 tick 破坏后等待开始下一格的闲置 tick 数（Soprano {@code breakIdleTicks = blockBreakSpeed - 1}，
     * 原版默认 blockBreakSpeed=6 → 5 tick）。
     */
    public double breakIdleTicks() {
        return ActionCosts.BREAK_IDLE_TICKS;
    }

    /** 多 tick 破坏（非瞬破）才会产生破坏后等待。 */
    private static boolean isMultiTickBreak(double wholeTicks) {
        return wholeTicks > 1.5D;
    }

    /**
     * 挖掉给定方块状态的物理耗时（tick，含工具/附魔/硬度），不检查 {@code allowBreak}；
     * 不可破坏（硬度 &lt; 0）返回 {@code -1}；{@code underwater} 为真且无水下速掘（Aqua Affinity）
     * 时按原版增加 5 倍耗时。只依赖冻结的工具集与方块状态，不访问世界/玩家。
     */
    public double miningDurationTicks(BlockState state, boolean underwater) {
        if (state == null) {
            return -1.0D;
        }
        double ticks = this.playerState.toolSet().miningTicks(state, underwater,
                this.playerState.aquaAffinityLevel() > 0);
        return alignWholeBreakTicks(ticks);
    }

    /**
     * 挖掉给定方块状态的总 A* 代价（{@link #miningDurationTicks(BlockState, boolean)} + 额外惩罚）；
     * 不允许挖掘或不可破坏时返回 {@link ActionCosts#COST_INF}。
     */
    public double breakCostAt(BlockState state) {
        return breakCostAt(state, false);
    }

    /** 同上，可指定是否处于水下（影响 Aqua Affinity 的水下 5 倍惩罚）。 */
    public double breakCostAt(BlockState state, boolean underwater) {
        return breakCostAt(state, 0, 0, 0, underwater, false);
    }

    /** 带坐标的破块代价：叠加建筑施工逐格倍率（脚手架 ×1000、正确蓝图块 ×10，而非 INF）。 */
    public double breakCostAt(BlockState state, int x, int y, int z) {
        return breakCostAt(state, x, y, z, false, true);
    }

    private double breakCostAt(BlockState state, int x, int y, int z, boolean underwater, boolean applyCellRules) {
        if (!this.options.allowBreak()) {
            return ActionCosts.COST_INF;
        }
        if (applyCellRules && this.isProtectedBlock(x, y, z)) {
            return ActionCosts.COST_INF;
        }
        double ticks = miningDurationTicks(state, underwater);
        if (!Double.isFinite(ticks) || ticks < 0.0D || ticks >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        double penalty = this.options.breakBlockAdditionalPenalty();
        if (!Double.isFinite(penalty) || penalty < 0.0D) {
            penalty = 0.0D;
        }
        // Soprano：整 tick 破坏耗时 + 额外惩罚（tiebreaker），多 tick 破坏再加破坏后等待。
        double total = ticks + penalty;
        if (isMultiTickBreak(ticks)) {
            total += ActionCosts.BREAK_IDLE_TICKS;
        }
        if (applyCellRules) {
            total *= breakCostMultiplierAt(x, y, z);
        }
        if (!Double.isFinite(total) || total <= 0.0D || total >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return total;
    }

    /**
     * 建筑逐格破块倍率：保留脚手架/Keep（账本 kept）与正确蓝图目标不再直接 INF，
     * 而是高倍率（1000 / 10），允许被困时应急拆开，同时搜索会强烈绕行。
     */
    public double breakCostMultiplierAt(int x, int y, int z) {
        if (this.builderRules == null) {
            return 1.0D;
        }
        long cell = BlockPos.asLong(x, y, z);
        if (this.builderRules.isKeptScaffold(cell)) {
            return 1000.0D;
        }
        if (this.builderRules.isBlueprintCorrect(cell)) {
            return 10.0D;
        }
        return 1.0D;
    }

    /**
     * 用只读世界视图取某格的挖掘总代价：
     * 视图返回基础动作代价（挖掘耗时 + 切换工具 + 工具耐久 + 掉落物处理），
     * 这里再叠加可配置的额外偏好惩罚 {@link #breakBlockAdditionalPenalty()}。
     * 不可挖掘 / 不可破坏格返回 {@link ActionCosts#COST_INF}。
     */
    public double breakCostAt(PathWorldView world, int x, int y, int z) {
        if (!this.options.allowBreak() || world == null) {
            return ActionCosts.COST_INF;
        }
        if (this.isProtectedBlock(x, y, z)) {
            // 已经按蓝图正确放置且朝向匹配的方块基本不可挖：只有先放错/放反（不在保护集合）才允许拆除。
            return ActionCosts.COST_INF;
        }
        double base = world.getBreakCost(x, y, z);
        if (!Double.isFinite(base) || base <= 0.0D || base >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        double penalty = this.options.breakBlockAdditionalPenalty();
        if (!Double.isFinite(penalty) || penalty < 0.0D) {
            penalty = 0.0D;
        }
        // 世界视图的 getBreakCost（PathBlockRules）给的是 ceil(1/delta) + 切换/耐久/掉落等附加项；
        // 对齐 Soprano：非瞬破再加起手点击 1 tick 与破坏后等待 5 tick。瞬破（1 tick + 掉落附加）保持不变。
        double adjustedBase = base;
        if (base > ActionCosts.BREAK_DROP_COST + 1.0D + 1.0E-6D) {
            adjustedBase += 1.0D + ActionCosts.BREAK_IDLE_TICKS;
        }
        double total = (adjustedBase + penalty) * breakCostMultiplierAt(x, y, z);
        if (!Double.isFinite(total) || total <= 0.0D || total >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return total;
    }

    // ------------------------------------------------------------------
    // 移动速度修正
    // ------------------------------------------------------------------

    /**
     * 水中每格移动耗时（tick）：允许游泳且可疾跑时为 {@link ActionCosts#SWIM_ONE_BLOCK_COST}（速泳），
     * 否则为 {@link ActionCosts#WALK_ONE_IN_WATER_COST}（涉水/水底走，1.96 m/s 的步行速度）。
     * 本模组未捕获 1.21.1 的水下移动效率属性（深海探索者），未做进一步混合。
     */
    public double waterWalkSpeed(boolean fastSwimming) {
        return fastSwimming ? ActionCosts.SWIM_ONE_BLOCK_COST : ActionCosts.WALK_ONE_IN_WATER_COST;
    }

    /** 按当前冻结的允许游泳/水中疾跑状态取水中每格耗时。 */
    public double waterWalkSpeed() {
        return waterWalkSpeed(this.canSwimSprint());
    }

    /**
     * 灵魂沙上步行一格耗时（未做启发式下限夹取，对应 Soprano
     * {@code CalculationContext.soulSandWalkCost(int)}）：无灵魂疾行时约 7.976 tick/格（58% 速度）；
     * 有灵魂疾行附魔时减去减速并叠加行走速度加成（1 级约 1.405× 步行速度）。
     */
    public static double soulSandWalkCost(int soulSpeedLevel) {
        if (soulSpeedLevel <= 0) {
            return ActionCosts.WALK_ONE_OVER_SOUL_SAND_COST;
        }
        return ActionCosts.WALK_ONE_BLOCK_COST
                / (1.0D + (0.0405D + 0.0105D * (soulSpeedLevel - 1)) / 0.1D);
    }

    /**
     * 当前冻结玩家状态下的灵魂沙步行一格耗时：与 Soprano 一样，把结果夹在
     * {@code costHeuristic / SPRINT_MULTIPLIER} 之上，避免灵魂疾行让移动低于启发式；
     * 默认参数下 1 级及以上灵魂疾行等价于普通步行（{@link ActionCosts#WALK_ONE_BLOCK_COST}）。
     */
    public double soulSandWalkCost() {
        double raw = soulSandWalkCost(this.playerState.soulSpeedLevel());
        double floor = ActionCosts.COST_HEURISTIC / ActionCosts.SPRINT_MULTIPLIER;
        return Math.max(raw, floor);
    }

    /** 摔落 {@code blocks} 格造成的伤害（半颗心，Soprano {@code ExperimentalMovement.fallDamage}）。 */
    public static int fallDamage(int blocksFallen) {
        return Math.max(0, blocksFallen - ActionCosts.SAFE_FALL_DISTANCE);
    }

    /** 摔落伤害是否可承受（Soprano {@code canAffordFall}：结算后至少保留 minHealth）。 */
    public static boolean canAffordFall(double health, double damage, double minHealth) {
        return health - damage >= minHealth;
    }

    /** 用当前冻结生命值判断能否承受一次 {@code blocksFallen} 格的地面坠落（至少留 1 点生命）。 */
    public boolean canAffordFall(int blocksFallen) {
        int damage = fallDamage(blocksFallen);
        return damage <= 0 || canAffordFall(this.playerState.health(), damage, 1.0D);
    }

    @Override
    public String toString() {
        return "CalculationContext{"
                + "allowPlace=" + this.options.allowPlace()
                + ", allowBreak=" + this.options.allowBreak()
                + ", allowSprint=" + this.options.allowSprint()
                + ", canSprint=" + canSprint()
                + ", allowParkour=" + this.options.allowParkour()
                + ", allowParkourPlace=" + this.options.allowParkourPlace()
                + ", allowSwimming=" + this.options.allowSwimming()
                + ", allowSwimSprint=" + this.options.allowSwimSprint()
                + ", canSwimSprint=" + canSwimSprint()
                + ", hasThrowaway=" + this.playerState.hasThrowaway()
                + ", throwawayCount=" + this.playerState.throwawayCount()
                + ", hasWaterBucket=" + this.playerState.hasWaterBucketInInventory()
                + ", waterBucketHotbar=" + this.playerState.hasWaterBucketInHotbar()
                + ", canWaterBucketFall=" + canWaterBucketFall()
                + ", inNether=" + this.playerState.inNether()
                + ", food=" + this.playerState.foodLevel()
                + ", health=" + this.playerState.health()
                + ", soulSpeed=" + this.playerState.soulSpeedLevel()
                + ", frostWalker=" + this.playerState.frostWalkerLevel()
                + ", aquaAffinity=" + this.playerState.aquaAffinityLevel()
                + ", respiration=" + this.playerState.respirationLevel()
                + ", tools=" + this.playerState.toolSet()
                + "}";
    }
}
