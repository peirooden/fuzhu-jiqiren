package com.autobridge.path.cost;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;

import com.autobridge.path.model.ActionCosts;
import com.autobridge.path.model.PathWorldView;
/**
 * 冻结的寻路计算上下文（参考 Baritone {@code pathing.movement.CalculationContext}）。
 *
 * <p>把“搜索开始时的玩家/库存/附魔/配置”一次性在主线程捕获为不可变值对象，之后 {@link com.autobridge.path.PathSearch}
 * 或后台搜索线程只读本类，<b>不会</b>访问 {@link ClientPlayerEntity} 或 {@link ClientWorld}。
 * 与 {@link PathWorldView}（世界数据视图）解耦：本类不持有世界，只在少数重载中接收调用方传入的只读视图
 * （例如 {@link #costOfPlacingAt(PathWorldView, int, int, int)}、{@link #breakCostAt(PathWorldView, int, int, int)}）。
 *
 * <h2>已覆盖的能力</h2>
 * <ul>
 *   <li>放置：{@link #costOfPlacingAt(int, int, int)} / {@link #canPlaceBlock(int, int, int)} /
 *       {@link #canPlaceBlock(PathWorldView, int, int, int)}，与执行器 {@code ensureBlockInHand}
 *       一致地检查快捷栏 + 副手的可放置方块；支持流体源/流动流体禁放设置；</li>
 *   <li>挖掘：{@link #miningDurationTicks(BlockState)} / {@link #miningDurationTicks(BlockState, boolean)}
 *       按最佳工具、效率/急迫/挖掘疲劳、水下速掘（Aqua Affinity）与硬度估算耗时；
 *       {@link #breakCostAt(BlockState)}、{@link #breakCostAt(PathWorldView, int, int, int)}
 *       叠加允许挖掘开关与额外惩罚；</li>
 *   <li>移动：{@link #canSprint()}（允许疾跑且饥饿 &gt; 6）、{@link #waterWalkSpeed(boolean)}
 *       （游泳/涉水，对应 Baritone 的 waterWalkSpeed）、{@link #soulSandSpeedFactor()}（灵魂沙 0.4 减速）、
 *       {@link #allowWalkOnMagmaBlocks()}；</li>
 *   <li>水桶：{@link #hasWaterBucket()}、{@link #hasWaterBucketInHotbar()}、{@link #canWaterBucketFall()}
 *       （允许落地水桶 && 非下界 && 快捷栏/副手有水桶）；{@link #placeBucketCost()}；</li>
 *   <li>附魔：{@link #frostWalkerLevel()}、{@link #hasFrostWalker()}、{@link #hasAquaAffinity()}、
 *       {@link #respirationLevel()}、{@link #toolSet()}。</li>
 * </ul>
 *
 * <h2>明确未实现 / 范围限制</h2>
 * <ul>
 *   <li>没有实现 Baritone 的 {@code allowBreakAnyway} 黑名单/白名单、领地保护（{@code isPossiblyProtected}）、
 *       {@code worldBorder.canPlaceAt} 的放置边界检查；</li>
 *   <li>霜行者只作为附魔等级暴露（{@link #frostWalkerLevel()}），未把水面当冰面纳入 A* 移动生成；</li>
 *   <li>岩浆块可站立只作为设置暴露（{@link #allowWalkOnMagmaBlocks()}），当前 {@code PathBlockRules}
 *       仍按危险方块拒绝岩浆块，寻路默认不会踩岩浆块；</li>
 *   <li>水下挖掘惩罚依赖调用方传入 {@code underwater} 标志（{@link #miningDurationTicks(BlockState, boolean)}），
 *       缓存/快照视图不保存方块状态，故 {@code PathSearch} 仍优先使用视图自带的逐格挖掘代价；</li>
 *   <li>没有捕获潮涌能量/水下移动效率等 1.21.1 之外的属性加成。</li>
 * </ul>
 */
public final class CalculationContext {

    private final PathingOptions options;
    private final PlayerStateSnapshot playerState;

    public CalculationContext(PathingOptions options, PlayerStateSnapshot playerState) {
        if (options == null) {
            throw new NullPointerException("options");
        }
        if (playerState == null) {
            throw new NullPointerException("playerState");
        }
        this.options = options;
        this.playerState = playerState;
    }

    /**
     * 主线程工厂：读取当前 {@link com.autobridge.config.PathingConfig} 与玩家/背包/附魔，冻结为上下文。
     * 搜索期间世界/背包变化不会反映到已捕获的上下文（与 Baritone CalculationContext 同一取舍）。
     *
     * @param world  客户端世界（仅主线程；可为 {@code null}，此时按非下界处理）
     * @param player 玩家（可为 {@code null}，此时按空手/无物品/满饥饿估算）
     */
    public static CalculationContext capture(ClientWorld world, ClientPlayerEntity player) {
        return new CalculationContext(PathingOptions.fromConfig(), PlayerStateSnapshot.capture(world, player));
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

    /** 冻结的配置快照。 */
    public PathingOptions options() {
        return this.options;
    }

    /** 冻结的移动偏好权重（0 禁用、10 最高）。 */
    public MovementWeights weights() {
        return this.options.weights();
    }

    /** 冻结的玩家状态快照。 */
    public PlayerStateSnapshot playerState() {
        return this.playerState;
    }

    /** 冻结的工具集。 */
    public FrozenToolSet toolSet() {
        return this.playerState.toolSet();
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

    /** 跑酷权重带来的额外代价（tick）；权重禁用时返回 {@link ActionCosts#COST_INF}。 */
    public double parkourPenalty(int distance) {
        return this.options.weights().parkourExtraCost(distance);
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

    /** 是否允许放置（配置允许放置 && 快捷栏/副手有可放置方块）。 */
    public boolean hasThrowaway() {
        return this.options.allowPlace() && this.playerState.hasThrowaway();
    }

    /** 冻结时快捷栏 0..8 + 副手的可放置方块总数（与执行器 {@code ensureBlockInHand} 范围一致）。 */
    public int throwawayCount() {
        return this.playerState.throwawayCount();
    }

    /** 任意背包格是否有水桶（仅信息用途）。 */
    public boolean hasWaterBucket() {
        return this.playerState.hasWaterBucketInInventory();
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

    /** 是否下界维度（禁用水桶落地）。 */
    public boolean isInNether() {
        return this.playerState.inNether();
    }

    /** 冻结时的饥饿值。 */
    public int foodLevel() {
        return this.playerState.foodLevel();
    }

    // ------------------------------------------------------------------
    // 附魔
    // ------------------------------------------------------------------

    public int frostWalkerLevel() {
        return this.playerState.frostWalkerLevel();
    }

    public boolean hasFrostWalker() {
        return this.playerState.frostWalkerLevel() > 0;
    }

    public int aquaAffinityLevel() {
        return this.playerState.aquaAffinityLevel();
    }

    public boolean hasAquaAffinity() {
        return this.playerState.aquaAffinityLevel() > 0;
    }

    public int respirationLevel() {
        return this.playerState.respirationLevel();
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
        double cost = this.options.placeBlockCost() + this.options.weights().placeExtraCost();
        if (!Double.isFinite(cost) || cost <= 0.0D || cost >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return cost;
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
        double cost = this.options.placeBlockCost() + this.options.weights().placeExtraCost();
        if (!Double.isFinite(cost) || cost <= 0.0D || cost >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return cost;
    }

    /**
     * 用只读世界视图判断放置代价：视图能区分的只有“是否水格”，因此把水格按流动流体处理
     * （默认 {@code allowPlaceInFluidsFlow = true} 时不会拒绝，行为与旧版一致）。
     */
    public double costOfPlacingAt(PathWorldView world, int x, int y, int z) {
        boolean water = world != null && world.isWater(x, y, z);
        return costOfPlacingAt(x, y, z, false, water);
    }

    /** {@link #costOfPlacingAt(int, int, int)} 的布尔形式。 */
    public boolean canPlaceBlock(int x, int y, int z) {
        return costOfPlacingAt(x, y, z) < ActionCosts.COST_INF;
    }

    /** {@link #costOfPlacingAt(PathWorldView, int, int, int)} 的布尔形式。 */
    public boolean canPlaceBlock(PathWorldView world, int x, int y, int z) {
        return costOfPlacingAt(world, x, y, z) < ActionCosts.COST_INF;
    }

    // ------------------------------------------------------------------
    // 挖掘代价
    // ------------------------------------------------------------------

    /**
     * 挖掉给定方块状态的物理耗时（tick，含工具/附魔/硬度），不检查 {@code allowBreak}；
     * 不可破坏（硬度 &lt; 0）返回 {@code -1}。
     */
    public double miningDurationTicks(BlockState state) {
        return miningDurationTicks(state, false);
    }

    /**
     * 同上；{@code underwater} 为真且无水下速掘（Aqua Affinity）时按原版增加 5 倍耗时。
     * 只依赖冻结的工具集与方块状态，不访问世界/玩家。
     */
    public double miningDurationTicks(BlockState state, boolean underwater) {
        if (state == null) {
            return -1.0D;
        }
        double ticks = this.playerState.toolSet().miningTicks(state, underwater,
                this.playerState.aquaAffinityLevel() > 0);
        if (!Double.isFinite(ticks) || ticks <= 0.0D) {
            return ticks < 0.0D ? -1.0D : ticks;
        }
        return ticks;
    }

    /**
     * 挖掉给定方块状态的总 A* 代价（{@link #miningDurationTicks(BlockState)} + 额外惩罚）；
     * 不允许挖掘或不可破坏时返回 {@link ActionCosts#COST_INF}。
     */
    public double breakCostAt(BlockState state) {
        return breakCostAt(state, false);
    }

    /** 同上，可指定是否处于水下（影响 Aqua Affinity 的水下 5 倍惩罚）。 */
    public double breakCostAt(BlockState state, boolean underwater) {
        if (!this.options.allowBreak()) {
            return ActionCosts.COST_INF;
        }
        double ticks = miningDurationTicks(state, underwater);
        if (!Double.isFinite(ticks) || ticks < 0.0D || ticks >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        double total = ticks + this.options.breakBlockAdditionalPenalty();
        if (!Double.isFinite(total) || total <= 0.0D || total >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return total;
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
        double base = world.getBreakCost(x, y, z);
        if (!Double.isFinite(base) || base <= 0.0D || base >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        double penalty = this.options.breakBlockAdditionalPenalty();
        if (!Double.isFinite(penalty) || penalty < 0.0D) {
            penalty = 0.0D;
        }
        double total = base + penalty;
        if (!Double.isFinite(total) || total <= 0.0D || total >= ActionCosts.COST_INF) {
            return ActionCosts.COST_INF;
        }
        return total;
    }

    /** 对应 Baritone {@code breakCostMultiplierAt}：允许挖掘返回 1.0，否则 {@link ActionCosts#COST_INF}。 */
    public double breakCostMultiplierAt(PathWorldView world, int x, int y, int z) {
        if (!this.options.allowBreak() || world == null) {
            return ActionCosts.COST_INF;
        }
        return 1.0D;
    }

    // ------------------------------------------------------------------
    // 移动速度修正
    // ------------------------------------------------------------------

    /**
     * 水中每格移动耗时（tick）：允许游泳且可疾跑时为 {@link ActionCosts#SWIM_ONE_BLOCK_COST}（速泳），
     * 否则为 {@link ActionCosts#WATER_ONE_BLOCK_COST}（涉水/水底走）。
     * 本模组未捕获 1.21.1 的水下移动效率属性，未做进一步混合。
     */
    public double waterWalkSpeed(boolean fastSwimming) {
        return fastSwimming ? ActionCosts.SWIM_ONE_BLOCK_COST : ActionCosts.WATER_ONE_BLOCK_COST;
    }

    /** 按当前冻结的允许游泳/疾跑状态取水中每格耗时。 */
    public double waterWalkSpeed() {
        return waterWalkSpeed(this.options.allowSwimming() && canSprint());
    }

    /** 灵魂沙上的行走速度倍率（原版约 0.4；&lt; 1 表示减速）。 */
    public double soulSandSpeedFactor() {
        return this.options.soulSandSpeedFactor();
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
                + ", hasThrowaway=" + this.playerState.hasThrowaway()
                + ", throwawayCount=" + this.playerState.throwawayCount()
                + ", hasWaterBucket=" + this.playerState.hasWaterBucketInInventory()
                + ", waterBucketHotbar=" + this.playerState.hasWaterBucketInHotbar()
                + ", canWaterBucketFall=" + canWaterBucketFall()
                + ", inNether=" + this.playerState.inNether()
                + ", food=" + this.playerState.foodLevel()
                + ", frostWalker=" + this.playerState.frostWalkerLevel()
                + ", aquaAffinity=" + this.playerState.aquaAffinityLevel()
                + ", respiration=" + this.playerState.respirationLevel()
                + ", tools=" + this.playerState.toolSet()
                + "}";
    }
}
