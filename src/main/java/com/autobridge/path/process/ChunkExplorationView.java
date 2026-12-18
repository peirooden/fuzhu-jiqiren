package com.autobridge.path.process;

/**
 * 探索用的最小区块视图（由 {@code com.autobridge.path.world} 等实现方注入 {@link ExploreProcess}）。
 *
 * <p>刻意保持最小：只回答“某个区块是否已探索”，不涉及磁盘加载、线程、Minecraft 世界对象，
 * 这样 {@link ExploreProcess} 可以完全独立测试，也方便后续接入地图/世界缓存实现。
 *
 * <p>语义约定：
 * <ul>
 *   <li>{@link #isChunkExplored(int, int)}：区块 <b>已经完全探索/记录</b>（地图已有该区块的完整数据）时返回
 *       {@code true}；未知状态（没记录、未加载、无法判断）应按“未探索”返回 {@code false}，
 *       即“未知 = 未探索”，探索器会把它当作待探索目标；</li>
 *   <li>{@link #isChunkKnown(int, int)}：可选能力，表示该区块的数据是否已知/已加载。默认恒为
 *       {@code true}（即“所有区块都算已知”）。只有 {@link ExploreProcess#setSkipUnknownChunks(boolean)}
 *       打开时才会被使用：打开后，{@code isChunkKnown} 为 {@code false} 的区块会被完全跳过
 *       （避免把尚未加载的区块当成探索目标）。</li>
 * </ul>
 *
 * <p>实现必须是纯查询、廉价、线程无关（只在主线程调用），不得抛异常。
 * 常见实现方式：{@code ExploreProcess p = new ExploreProcess((cx, cz) -> mapCache.hasFullData(cx, cz));}
 *
 * <p><b>与 {@code com.autobridge.path.world} 包的对接：</b>world 包当前也有一个同名接口
 * {@code com.autobridge.path.world.ChunkExplorationView}（只含 {@code isChunkExplored(int, int)}）。
 * 两者不需要互相继承——本接口是函数式接口，直接把 world 包实现对象的方法引用传进探索进程即可：
 * {@code new ExploreProcess(worldChunkView::isChunkExplored)}。若还要用“跳过未知区块”，再包一层实现
 * {@link #isChunkKnown(int, int)} 的适配器即可。
 */
@FunctionalInterface
public interface ChunkExplorationView {

    /**
     * 该区块是否已探索。未知情况返回 {@code false}（未知按未探索处理）。
     *
     * @param chunkX 区块 X 坐标（方块坐标 {@code >> 4}）
     * @param chunkZ 区块 Z 坐标（方块坐标 {@code >> 4}）
     */
    boolean isChunkExplored(int chunkX, int chunkZ);

    /**
     * 该区块的数据是否已知/已加载。默认恒为 {@code true}；仅在
     * {@link ExploreProcess#setSkipUnknownChunks(boolean)} 打开时参与筛选。
     */
    default boolean isChunkKnown(int chunkX, int chunkZ) {
        return true;
    }
}
