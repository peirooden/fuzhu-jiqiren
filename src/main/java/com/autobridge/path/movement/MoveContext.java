package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.path.cost.CalculationContext;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 单 tick 执行上下文：把当前 tick 的客户端/玩家/世界/路径信息打包传给 {@link Movement#tick(MoveContext)}。
 *
 * <p>Movement 子类只通过它读取执行期快照并通过 {@link #executor}/{@link #host} 调用稳定的公共 API
 * （输入接管、失败记录、状态文案等），不再让 PathExecutor 暴露大量内部游标。
 */
public final class MoveContext {

    public final PathExecutor executor;
    public final MovementHost host;
    public final MinecraftClient client;
    public final ClientPlayerEntity player;
    public final World world;
    public final List<BlockPos> path;
    public final BlockPos playerPos;
    public final BlockPos prevNode;
    public final BlockPos target;
    public final int pathIndex;
    public final ExecutionState execution;
    public final CalculationContext calculationContext;

    public MoveContext(PathExecutor executor, MovementHost host, MinecraftClient client, ClientPlayerEntity player,
                       World world, List<BlockPos> path, BlockPos playerPos, BlockPos prevNode, BlockPos target,
                       int pathIndex, ExecutionState execution, CalculationContext calculationContext) {
        this.executor = executor;
        this.host = host;
        this.client = client;
        this.player = player;
        this.world = world;
        this.path = path;
        this.playerPos = playerPos;
        this.prevNode = prevNode;
        this.target = target;
        this.pathIndex = pathIndex;
        this.execution = execution;
        this.calculationContext = calculationContext;
    }

    public CalculationContext calculationContext() {
        return this.calculationContext;
    }

    public PathExecutor executor() {
        return this.executor;
    }

    public MovementHost host() {
        return this.host;
    }

    public ExecutionState state() {
        return this.execution;
    }

    /** 当前边的起点节点（与 PathExecutor 的 fromNode 语义一致）。 */
    public BlockPos fromNode() {
        if (this.pathIndex > 0 && this.path != null && this.pathIndex - 1 < this.path.size()) {
            return this.path.get(this.pathIndex - 1);
        }
        return this.playerPos;
    }
}
