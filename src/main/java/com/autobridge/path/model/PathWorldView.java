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

    /**
     * 玩家脚/头能否处于此格：空气、可穿过（含水可游、允许开门时的木门/栅栏门、低矮可踩方块等）且非危险方块。
     */
    boolean isPassable(int x, int y, int z);

    /**
     * 能否站在这格方块的上方（即该格是完整支撑面，如满方块/台阶/地毯/雪层），且不是液体/危险方块。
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
     * 挖掉这格方块的总 A* 代价（tick，含 {@link ActionCosts#BREAK_ADDITIONAL_PENALTY} 额外惩罚）；
     * 返回 {@code -1} 表示不可破坏。
     *
     * <p>默认值是旧的无工具信息兜底：{@link ActionCosts#BREAK_BLOCK_COST} + {@link ActionCosts#BREAK_ADDITIONAL_PENALTY}。
     */
    default double getBreakCost(int x, int y, int z) {
        return ActionCosts.BREAK_BLOCK_COST + ActionCosts.BREAK_ADDITIONAL_PENALTY;
    }

    /**
     * 这格是否是水（含流水/含水方块）。用于游泳/涉水的高代价判定。默认 {@code false}。
     */
    default boolean isWater(int x, int y, int z) {
        return false;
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
     * 这格下方是否是灵魂沙（灵魂沙会显著降低行走速度）。默认 {@code false}；
     * 仅 {@link com.autobridge.path.view.ClientPathWorldView} 实现（{@link com.autobridge.path.view.PathSnapshotWorldView} 与缓存视图不保存该信息）。
     */
    default boolean isSoulSand(int x, int y, int z) {
        return false;
    }

    /**
     * 这格是否是岩浆块（{@code allowWalkOnMagmaBlocks} 打开时可作为可站立支撑）。
     * 默认 {@code false}；当前仅 {@link com.autobridge.path.view.ClientPathWorldView} 实现，供后续缓存/执行层扩展。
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
