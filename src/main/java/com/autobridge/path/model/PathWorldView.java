package com.autobridge.path.model;

/**
 * 寻路算法看到的只读世界视图：只暴露方块可通过性/可站立性/可替换性/可破坏性与区块加载状态。
 *
 * <p>实现必须只在主线程调用（{@link com.autobridge.path.search.PathSearch} 也在主线程分时间片推进），
 * 且不得依赖客户端/服务端的其它可变状态。
 *
 * <p>除 {@link #isPassable}/{@link #isWalkableOn} 外，其余方法都提供了默认实现，
 * 便于旧的测试视图/桩实现继续工作；真实客户端实现见 {@link com.autobridge.path.view.ClientPathWorldView}，
 * 其逐格判定委托给 {@link PathBlockRules}（近似 Baritone 的障碍处理）。
 */
public interface PathWorldView {

    /** 地表高度未知（未加载/空列/视图不支持）时的哨兵值。 */
    int SURFACE_UNKNOWN = Integer.MIN_VALUE;

    /**
     * 指定列（方块 X/Z）的地表脚位 Y：最高非植被可站立支撑面上方一格；水体列取最高水面格 Y。
     * 默认返回 {@link #SURFACE_UNKNOWN}，旧测试视图可继续工作（地表模式只在真实视图启用）。
     */
    default int surfaceFeetY(int x, int z) {
        return SURFACE_UNKNOWN;
    }

    /**
     * 玩家脚/头能否处于此格：空气、可穿过（含水可游、允许开门时的木门/栅栏门、低矮可踩方块等）且非危险方块。
     */
    boolean isPassable(int x, int y, int z);

    /**
     * 能否站在这格方块的上方（即该格是完整支撑面，如满方块/台阶/地毯/雪层），且不是液体/危险方块。
     * 这是结构判定：岩浆块不是结构可站立面，搜索/执行层需结合 {@link #isMagmaBlock} 与冻结选项决定是否踩岩浆块。
     */
    boolean isWalkableOn(int x, int y, int z);

    /**
     * 这格方块能否被玩家挖掉（实心、非液体/危险、硬度 >= 0、可破坏）；不可破坏时返回 {@code false}。
     * 默认不允许，保持旧行为/测试视图兼容。
     */
    default boolean isBreakable(int x, int y, int z) {
        return false;
    }

    /**
     * 这格方块是否“完全可穿过”（Baritone 的 fullyPassable 近似）：只允许空气或纯粹的无碰撞空间，
     * 门/栅栏门/活板门/台阶/地毯/雪层/植物/藤蔓/梯子/脚手架/蜘蛛网/液体/危险方块都返回 {@code false}。
     * 默认与 {@link #isPassable} 相同。
     */
    default boolean isFullyPassable(int x, int y, int z) {
        return isPassable(x, y, z);
    }

    /**
     * 这格方块能否被放置的方块替换（空气、水、草/花等 replaceable 方块为 {@code true}）。
     * 默认与 {@link #isPassable} 相同。
     */
    default boolean isReplaceable(int x, int y, int z) {
        return isPassable(x, y, z);
    }

    /**
     * 挖掉这格方块的基础动作代价（tick：挖掘耗时 + 切换工具 + 工具耐久 + 掉落物处理，不含寻路偏好额外惩罚）；
     * 返回 {@code -1} 表示不可破坏。额外偏好惩罚由 {@code CalculationContext.breakCostAt} 统一叠加。
     *
     * <p>默认值是旧的无工具/无逐格代价兜底：{@link ActionCosts#BREAK_BLOCK_COST}。
     */
    default double getBreakCost(int x, int y, int z) {
        return ActionCosts.BREAK_BLOCK_COST;
    }

    /**
     * 这格是否是水（含流水/含水方块）。用于游泳/涉水的高代价判定。默认 {@code false}。
     */
    default boolean isWater(int x, int y, int z) {
        return false;
    }

    /**
     * 这格是否是熔岩（含流动熔岩/含水方块对应岩浆）。用于放置流体检查；默认 false 保持旧视图兼容。
     */
    default boolean isLava(int x, int y, int z) {
        return false;
    }

    /**
     * 这格液体是否为静止源（源方块）；未知/旧视图默认 false（按流动流体保守处理）。
     */
    default boolean isFluidSource(int x, int y, int z) {
        return false;
    }

    /**
     * 门/栅栏门的朝向轴编码：{@code 0} = 不是门/栅栏门，{@code 1} = X 轴，{@code 2} = Z 轴。
     * 默认 {@code 0}。
     */
    default int doorAxis(int x, int y, int z) {
        return 0;
    }

    /** 节点格内低矮可穿过方块（底部台阶/地毯/雪层）的顶面偏移，单位 1/16 格；无则 0。 */
    default int surfaceOffset16(int x, int y, int z) {
        return 0;
    }

    /**
     * 这格方块是否可攀爬（梯子、藤蔓、脚手架等）。默认 {@code false}。
     */
    default boolean isClimbable(int x, int y, int z) {
        return false;
    }

    /**
     * 这格是否是“水面格”：本身是水且上方不是水（即水面平面的路径节点所在格）。
     * 允许游泳寻路时，这类格子可以跨过深水、不需要水底支撑。默认 {@code false}。
     */
    default boolean isWaterSurface(int x, int y, int z) {
        return false;
    }

    /**
     * 这格是否是灵魂沙（灵魂沙会显著降低行走速度）。默认 {@code false}。
     * 客户端视图、快照视图与区块缓存视图均会保存并返回该信息；未加载/越界格返回 {@code false}。
     */
    default boolean isSoulSand(int x, int y, int z) {
        return false;
    }

    /**
     * true iff the block at (x,y,z) is a bottom-half straight stair whose FACING matches step (dx,dz)
     * horizontal direction (dx/dz one of +/-1/0 cardinal).
     *
     * <p>与 Baritone {@code StairSteps.walkUp} 一致：{@code block instanceof StairsBlock}、
     * {@code HALF == BOTTOM}、{@code SHAPE == STRAIGHT}、{@code FACING} 为水平方向且其
     * X/Z 偏移分别等于 {@code stepX}/{@code stepZ}。未加载/越界格返回 {@code false}。
     */
    default boolean isStairWalkUp(int x, int y, int z, int stepX, int stepZ) {
        return false;
    }

    /**
     * 这格是否是岩浆块。默认 {@code false}；客户端视图、快照视图与区块缓存视图都会保存并返回该位。
     * 视图自身不读取全局开关，搜索/执行层结合冻结选项决定是否把岩浆块当作可站立支撑。
     */
    default boolean isMagmaBlock(int x, int y, int z) {
        return false;
    }

    /**
     * 指定区块是否已加载（未加载的区块不允许作为寻路区域）。
     */
    boolean isChunkLoaded(int chunkX, int chunkZ);

    /**
     * 世界最低可建造 Y（1.21.1 主世界为 -64）。
     */
    int getBottomY();

    /**
     * 世界总高度（1.21.1 主世界为 384），合法 y 范围是 [bottomY, bottomY + height)。
     */
    int getHeight();
}
