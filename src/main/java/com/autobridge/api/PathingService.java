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

    /** 开始跟随实体；目标无效或正忙时返回 {@code false}。 */
    boolean startFollowEntity(Entity entity);

    /** 停止当前寻路任务，reason 会显示在状态文本里。 */
    void stop(String reason);
}