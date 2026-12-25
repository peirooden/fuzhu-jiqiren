package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.path.cost.CalculationContext;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.item.ItemStack;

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

    /**
     * 当前路径对应的 Movement 对象列表（长度 = path.size()-1）。
     * 旧路径来源（预规划拼接/直接立柱/局部前缀拼接）可能为空，执行器需回退分类。
     */
    default List<Movement> movements() {
        return List.of();
    }

    /** 是否允许把该物品当搭路/垫脚方块使用（挖矿任务会排除当前要采集的资源掉落物）。 */
    default boolean isThrowawayAllowed(ItemStack stack) {
        return PathBlockRules.isBridgePlaceable(stack);
    }

    /**
     * 该格是否允许用该 throwaway 物品放置（按格检查；Builder 会按蓝图/账本/清理集合判断）。
     */
    default boolean isThrowawayAllowedAt(World world, BlockPos cell, ItemStack stack) {
        return isThrowawayAllowed(stack);
    }

    /**
     * 如果该格是蓝图里 aimProof 的可顺手放置目标，返回应放置的目标物品；否则 null。
     * 执行器据此优先挑选正确物品，避免在蓝图目标格乱放 throwaway。
     */
    default Item blueprintPlaceItemAt(BlockPos cell) {
        return null;
    }

    /**
     * 该格是否允许放置该蓝图目标物品（与普通 throwaway 规则区分；Builder 只允许 aimProof 目标物品）。
     */
    default boolean isBlueprintPlacementAllowedAt(World world, BlockPos cell, ItemStack stack) {
        Item item = cell == null ? null : blueprintPlaceItemAt(cell);
        return item != null && item != net.minecraft.item.Items.AIR && stack != null && !stack.isEmpty()
                && stack.getItem() == item;
    }

    /** 蓝图顺手放目标的期望状态（用于点击前校验最终状态）；非蓝图放置返回 null。 */
    default BlockState blueprintPlaceStateAt(BlockPos cell) {
        return null;
    }

    /**
     * 可恢复的移动失败（放置缺方块/无法破坏等）：BUILD 任务返回 true 表示已转交站位切换/重算，
     * 普通任务返回 false 走原 stopTask 语义。
     */
    default boolean recoverFromMovementFailure(String reason) {
        return false;
    }

    /**
     * 该方块是否受硬保护、禁止为通行而挖掘。建筑施工不启用硬保护（正确蓝图与脚手架在搜索层按
     * 10x/1000x 高倍率绕行，被困时仍允许拆开），仅普通任务/扩展可覆盖。
     */
    default boolean isProtectedFromBreaking(World world, BlockPos pos) {
        return false;
    }

    /** 执行期挖掉方块后的回调（Builder 用于 detour 记账；普通任务忽略）。 */
    default void notePathDugBlock(World world, BlockPos pos) {
    }

    /**
     * 带破坏前状态的破块回调：Builder 只有在方块原本是该格正确的蓝图目标时才记 detour。
     */
    default void notePathDugBlock(World world, BlockPos pos, BlockState before) {
        notePathDugBlock(world, pos);
    }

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

    /** 记录一条执行失败的边（进入下次搜索的失败记忆；世界变了导致的失效不应记）。 */
    default void recordFailedMove(BlockPos src, BlockPos dest) {
    }

    /** 记录一条游泳卡住的边（进入下次搜索的游泳卡住记忆）。 */
    default void recordSwimStall(BlockPos src, BlockPos dest) {
    }
}
