package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.path.cost.CalculationContext;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
/**
 * 执行器（{@link PathExecutor}）与其宿主（{@code PathController}）之间的窄接口。
 *
 * <p>执行器只通过它读取“任务/路径/目标”这些<b>规划态</b>，并在需要时把控制权还回去：
 * <ul>
 *   <li>{@link #requestReplan(String)}：局部重算（等价于原 {@code abortPathAndReplan}）；</li>
 *   <li>{@link #stopTask(String)}：直接停止任务（例如没有可放置方块）；</li>
 *   <li>{@link #handleArrival(MinecraftClient, ClientPlayerEntity)}：到达目标的收尾
 *       （GOTO 停止 / EXPLORE 标记区块 / FOLLOW 清路径）；</li>
 *   <li>{@link #handlePathFinished(MinecraftClient, ClientPlayerEntity)}：路径走完后的收尾
 *       （清路径、等待下一段）。</li>
 * </ul>
 *
 * <p>这样执行器不依赖 {@code PathController} 的具体实现，{@code PathController} 也不再持有
 * 任何执行期字段（那些都在 {@link ExecutionState} 里）。
 */
public interface MovementHost {

    /** 当前路径（可能为 {@code null}，表示还没算出来/已走完）。 */
    List<BlockPos> path();

    /** 当前任务目标（可能为 {@code null}）。 */
    Goal goal();

    /** 当前是否为“前往”任务。 */
    boolean isGotoTask();

    /** 当前是否为“区域探索”任务。 */
    boolean isExploreTask();

    /** 当前是否为“跟随实体”任务。 */
    boolean isFollowTask();

    /** 玩家是否已在目标内（且站在可站立方块上）。 */
    boolean isAtGoal(ClientPlayerEntity player);

    /** 写状态文案（HUD / 面板显示用）。 */
    void setStatusText(String text);

    /** 最近一次搜索已展开的节点数（仅用于状态文案）。 */
    int nodesExpanded();

    /** 当前路径是否为部分路径（仅用于状态文案）。 */
    boolean isPartialPath();

    /**
     * 当前路径每个位置的累计估算代价（来自 {@code PathSearch.Result}）；未知时为 {@code null}。
     * 只读，不要在执行器里改。
     */
    double[] pathCosts();

    /** 请求局部重算（保留前缀、清路径、状态文案由宿主负责）。 */
    void requestReplan(String reason);

    /** 直接停止任务。 */
    void stopTask(String reason);

    /** 到达目标时的收尾（GOTO 停止 / EXPLORE 记区块 / FOLLOW 清路径）。 */
    void handleArrival(MinecraftClient client, ClientPlayerEntity player);

    /** 路径走完时的收尾（清路径、准备下一段）。 */
    void handlePathFinished(MinecraftClient client, ClientPlayerEntity player);

    /** 冻结代价上下文（可能为 {@code null}）；用于前瞻的成本校验。 */
    CalculationContext calculationContext();
}
