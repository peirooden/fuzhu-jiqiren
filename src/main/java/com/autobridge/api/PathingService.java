package com.autobridge.api;

import net.minecraft.entity.Entity;

import net.minecraft.util.math.BlockPos;

/**
 * 寻路模块对外暴露的只读/命令接口。
 *
 * <p>上层模块（{@code core}、{@code ui}、{@code control}、{@code map}）只依赖本接口，
 * 不直接引用寻路实现 {@code com.autobridge.path.PathController}。这样寻路实现可以反过来
 * 依赖这些模块的能力（相机分离、平滑瞄准、原版输入），而不会形成包级循环依赖。
 */
public interface PathingService {

    /** 当前是否有寻路任务在执行。 */
    boolean isBusy();

    /** 最近一次状态文本，用于 HUD / 控制桥回报。 */
    String getStatusText();

    /** 按方块坐标开始寻路；目标不可达或正忙时返回 {@code false}。 */
    boolean startGoto(BlockPos target);

    /**
     * 按 X/Z 开始“地表寻路”；目标区块已加载时解析真实可站立地表落点，
     * 未加载时保留地表目标并在接近后校准。目标不可达或正忙时返回 {@code false}。
     *
     * @param predictedFeetY 地图预测的地表脚位 Y；未知时传 {@code GoalSurfaceXZ.UNKNOWN_Y}
     */
    boolean startSurfaceGoto(int x, int z, int predictedFeetY);

    /** 开始跟随实体；目标无效或正忙时返回 {@code false}。 */
    boolean startFollowEntity(Entity entity);

    /** 停止当前寻路任务，reason 会显示在状态文本里。 */
    void stop(String reason);

    /** 当前任务是否被暂停（冻结执行但保留任务状态）。 */
    boolean isPaused();

    /** 暂停/恢复当前任务；建筑施工任务会同步调用 BuildController.pause()/resume()。 */
    void setPaused(boolean value);
}