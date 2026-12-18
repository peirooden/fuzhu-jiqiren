package com.autobridge.path.process;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.Goal;
/**
 * 寻路进程管理器：维护已注册的 {@link PathProcess}，每 tick 选出“当前该听谁的”，
 * 并把它的 {@link PathingCommand} 交给接入方（后续的 {@code PathController}）执行。
 *
 * <p>设计参考 Baritone 的 {@code baritone.utils.PathingControlManager}，但完全解耦：
 * 本类<b>不</b>引用 {@code PathController}/{@code PathSearch}/{@code PathWorldView}，
 * 也不持有 Minecraft 客户端对象；一个 tick 需要的东西全部由 {@link #tick(PathTickContext)} 传入。
 *
 * <h2>控制权规则</h2>
 * <ol>
 *   <li>每 tick 先刷新“活跃集合”：{@link PathProcess#isActive()} 为 {@code true} 的进入候选，
 *       变为 {@code false} 的移出；新激活的排在最前（同优先级时“最近激活者优先”）。</li>
 *   <li>候选按 {@link PathProcess#priority()} 从大到小稳定排序（高优先级先问）。</li>
 *   <li>按顺序问每个候选 {@link PathProcess#onTick(PathTickContext)}：
 *       <ul>
 *         <li>返回 {@code null}：该 process 不再需要控制（实现应已自行复位）——移出候选继续问下一个；</li>
 *         <li>返回 {@link PathingCommandType#DEFER}：本 tick 让给下一个；</li>
 *         <li>返回其他命令：它就是本 tick 的控制者；若它不是“临时 process”（{@link PathProcess#isTemporary()}），
 *             其余低优先级候选立即收到 {@link PathProcess#onLostControl()}（Baritone 同义行为）。</li>
 *       </ul>
 *   </li>
 *   <li>{@code calcFailed} 只传给“上一 tick 正在控制寻路”的那个 process，其余 process 收到 {@code false}
 *       （对齐 Baritone）。</li>
 *   <li>若没有任何 process 给出命令，{@link #tick(PathTickContext)} 返回 {@code null}：
 *       接入方应视为“没有任务”，取消当前路径并清空目标。</li>
 * </ol>
 *
 * <h2>接入 PathController 的方法（后续集成）</h2>
 * <pre>{@code
 * // 初始化（例如在 PathController 构造/静态初始化里）
 * ProcessManager processManager = new ProcessManager();
 * GotoProcess gotoProcess = new GotoProcess(() -> player.getBlockPos());
 * CustomGoalProcess customGoalProcess = new CustomGoalProcess(() -> player.getBlockPos());
 * FollowProcess followProcess = new FollowProcess(PathingConfig.followRadius);
 * ExploreProcess exploreProcess = new ExploreProcess(chunkView); // chunkView 由 world 包实现
 * processManager.register(gotoProcess);
 * processManager.register(customGoalProcess);
 * processManager.register(followProcess);
 * processManager.register(exploreProcess);
 *
 * // 外部入口：startGoto(target) 只需
 * gotoProcess.goTo(target);                       // 进入 GOTO 任务
 * // startFollowEntity(entity) 只需
 * followProcess.followEntity(entity.getId(), () -> { Entity e = world.getEntityById(id); return e == null ? null : e.getBlockPos(); });
 * // 探索只需
 * exploreProcess.explore(centerX, centerZ);
 *
 * // 每 tick（放在 tickStart 里、原本决定“要不要寻路/重算”的位置）
 * PathTickContext ctx = new PathTickContext(
 *         calcFailedLastTick,                 // 上一次寻路计算是否失败
 *         isSafeToCancel,                     // 执行器当前没有不可中断动作
 *         currentPathGoal,                    // 当前路径规划用的 Goal（可空）
 *         currentPathLastPos,                 // 当前路径终点 BlockPos（可空）
 *         player.getBlockPos());
 * PathingCommand command = processManager.tick(ctx);
 * if (command == null) { stopPathingAndClearGoal(); return; }
 * switch (command.getCommandType()) {
 *     case SET_GOAL_AND_PATH -> applyGoalAndMaybeReplan(command.getGoal());       // 目标变了才重算
 *     case REVALIDATE_GOAL_AND_PATH -> { if (!pathing && !computing) applyGoalAndReplan(command.getGoal()); }
 *     case FORCE_REVALIDATE_GOAL_AND_PATH -> {
 *         if (ProcessManager.forceRevalidateGoal(command.getGoal(), currentPathGoal, currentPathLastPos)
 *                 || ProcessManager.revalidateGoal(command.getGoal(), currentPathGoal, currentPathLastPos)) {
 *             softCancelIfSafe(ctx.isSafeToCancel());
 *         }
 *         applyGoalAndReplan(command.getGoal());
 *     }
 *     case CANCEL_AND_SET_GOAL -> { setGoal(command.getGoal()); softCancelIfSafe(ctx.isSafeToCancel()); }
 *     case SET_GOAL_AND_PAUSE -> { applyGoalAndReplan(command.getGoal()); requestPause(); }
 *     case REQUEST_PAUSE -> requestPause();
 *     case SET_GOAL -> setGoal(command.getGoal());
 *     case CANCEL -> { softCancelIfSafe(ctx.isSafeToCancel()); setGoal(null); }
 *     case DEFER -> { }   // 不会出现：管理器已内部消费
 * }
 * }</pre>
 *
 * <p>停止/取消：用户点“停止”时调用 {@link #requestStop()}（保留注册，复位所有 process），
 * 需要彻底清空注册表时用 {@link #clear()}。
 *
 * <p>线程与异常约定：只在主线程调用；{@link PathProcess} 实现不得抛异常，也不得在回调里重入
 * 本管理器（例如在 {@code onLostControl} 里调用 {@link #requestStop()}）。
 */
public final class ProcessManager {

    /** 已注册的 process（注册顺序）。 */
    private final List<PathProcess> registered = new ArrayList<>();

    /** 活跃候选：最近激活者在前，并按优先级降序稳定排序。 */
    private final List<PathProcess> activeOrder = new ArrayList<>();

    /** 上一 tick 在控制寻路的 process。 */
    private PathProcess inControlLastTick;

    /** 本 tick 在控制寻路的 process。 */
    private PathProcess inControlThisTick;

    /** 本 tick 返回的命令；没有任何 process 想控制时为 {@code null}。 */
    private PathingCommand currentCommand;

    public ProcessManager() {
    }

    // ---------------------------------------------------------------- 注册 / 停止

    /**
     * 注册一个 process（重复注册会被忽略）。注册时会先调用一次 {@link PathProcess#onLostControl()}
     * 以确保它处于干净的初始状态（对齐 Baritone）。
     *
     * <p>注意：因为注册会复位状态，请<b>先</b> {@code register(...)}，<b>再</b>调用
     * {@code goTo(...)} / {@code follow(...)} / {@code explore(...)} 等入口设置任务。
     */
    public void register(PathProcess process) {
        Objects.requireNonNull(process, "process");
        if (this.registered.contains(process)) {
            return;
        }
        process.onLostControl();
        this.registered.add(process);
    }

    /**
     * 注销一个 process：调用 {@link PathProcess#onLostControl()} 并把它从注册表/活跃表移除。
     *
     * @return 是否确实注销了（没注册过则返回 {@code false}）
     */
    public boolean unregister(PathProcess process) {
        if (process == null) {
            return false;
        }
        boolean removed = this.registered.remove(process);
        this.activeOrder.remove(process);
        if (this.inControlThisTick == process) {
            this.inControlThisTick = null;
            this.currentCommand = null;
        }
        if (this.inControlLastTick == process) {
            this.inControlLastTick = null;
        }
        process.onLostControl();
        return removed;
    }

    /**
     * 清空注册表：对所有已注册 process 调用 {@link PathProcess#onLostControl()}，
     * 并复位所有控制状态（当前控制者、命令、活跃表）。
     */
    public void clear() {
        List<PathProcess> copy = new ArrayList<>(this.registered);
        this.registered.clear();
        this.activeOrder.clear();
        this.inControlLastTick = null;
        this.inControlThisTick = null;
        this.currentCommand = null;
        for (PathProcess process : copy) {
            process.onLostControl();
        }
    }

    /**
     * 请求停止：保留注册表，对所有已注册 process 调用 {@link PathProcess#onLostControl()} 并复位控制状态。
     * 用户点“停止”/玩家死亡/切界面等场景都调用这个。
     */
    public void requestStop() {
        this.activeOrder.clear();
        this.inControlLastTick = null;
        this.inControlThisTick = null;
        this.currentCommand = null;
        for (PathProcess process : new ArrayList<>(this.registered)) {
            process.onLostControl();
        }
    }

    /**
     * 是否已注册该 process。
     */
    public boolean isRegistered(PathProcess process) {
        return this.registered.contains(process);
    }

    /**
     * 已注册 process 的只读副本（注册顺序）。
     */
    public List<PathProcess> getRegisteredProcesses() {
        return List.copyOf(this.registered);
    }

    // ---------------------------------------------------------------- 每 tick 驱动

    /**
     * 便捷重载：只有 {@code calcFailed}/{@code isSafeToCancel} 两个布尔量的上下文。
     *
     * @see #tick(PathTickContext)
     */
    public PathingCommand tick(boolean calcFailedLastTick, boolean isSafeToCancel) {
        return tick(new PathTickContext(calcFailedLastTick, isSafeToCancel));
    }

    /**
     * 推进一 tick：刷新活跃集合、按优先级选控制者、调用其 {@link PathProcess#onTick(PathTickContext)}。
     *
     * @param context 本 tick 的执行器/计算上下文（{@code calcFailed} 只对上一 tick 的控制者生效）
     * @return 本 tick 的命令；没有任何 process 愿意控制时返回 {@code null}
     *         （接入方应取消当前路径并清空目标）
     */
    public PathingCommand tick(PathTickContext context) {
        Objects.requireNonNull(context, "context");
        PathProcess previous = this.inControlThisTick;
        this.inControlLastTick = previous;
        this.inControlThisTick = null;
        refreshActiveProcesses();

        List<PathProcess> candidates = new ArrayList<>(this.activeOrder);
        for (int i = 0; i < candidates.size(); i++) {
            PathProcess process = candidates.get(i);
            if (!this.activeOrder.contains(process)) {
                continue; // 已被其它回调移除/停止
            }
            boolean calcFailedForProcess = process == previous && context.isCalcFailed();
            PathingCommand command = process.onTick(context.withCalcFailed(calcFailedForProcess));
            if (command == null) {
                // 该 process 表示“不再需要控制”。若它仍报告活跃，强制复位，避免每 tick 空转。
                if (process.isActive()) {
                    process.onLostControl();
                }
                this.activeOrder.remove(process);
                continue;
            }
            if (command.getCommandType() == PathingCommandType.DEFER) {
                continue;
            }
            this.inControlThisTick = process;
            if (!process.isTemporary()) {
                for (int j = i + 1; j < candidates.size(); j++) {
                    candidates.get(j).onLostControl();
                }
            }
            this.currentCommand = command;
            return command;
        }
        this.currentCommand = null;
        return null;
    }

    /**
     * 同步活跃集合与排序：见类注释“控制权规则”第 1、2 条。
     */
    private void refreshActiveProcesses() {
        for (PathProcess process : this.registered) {
            boolean nowActive = process.isActive();
            boolean present = this.activeOrder.contains(process);
            if (nowActive) {
                if (!present) {
                    this.activeOrder.add(0, process); // 新激活的排最前（同优先级时最近激活者优先）
                }
            } else if (present) {
                this.activeOrder.remove(process);
            }
        }
        this.activeOrder.removeIf(process -> !this.registered.contains(process));
        if (this.activeOrder.size() > 1) {
            this.activeOrder.sort(Comparator.comparingDouble(PathProcess::priority).reversed());
        }
    }

    // ---------------------------------------------------------------- 查询

    /**
     * 本 tick 正在控制寻路的 process；没有则为 {@code null}。
     */
    public PathProcess getCurrentProcess() {
        return this.inControlThisTick;
    }

    /**
     * 上一 tick 正在控制寻路的 process；没有则为 {@code null}。
     */
    public PathProcess getLastTickProcess() {
        return this.inControlLastTick;
    }

    /**
     * 本 tick 返回的命令；没有 process 愿意控制时为 {@code null}。
     */
    public PathingCommand getCurrentCommand() {
        return this.currentCommand;
    }

    /**
     * 是否有 process 正在控制（等价于 {@code getCurrentProcess() != null}）。
     */
    public boolean isActive() {
        return this.inControlThisTick != null;
    }

    /**
     * 当前控制者的显示名；没有时为 {@code ""}。
     */
    public String getDisplayName() {
        PathProcess process = this.inControlThisTick;
        if (process == null) {
            return "";
        }
        String name = process.displayName();
        return name == null ? "" : name;
    }

    /**
     * 活跃候选的只读副本（按优先级降序/最近激活顺序排列）。
     */
    public List<PathProcess> getActiveProcesses() {
        return List.copyOf(this.activeOrder);
    }

    // ---------------------------------------------------------------- 目标校验辅助（对齐 Baritone）

    /**
     * “目标失效”检查（Baritone {@code revalidateGoal}）：旧目标已经覆盖当前路径终点，而新目标不再覆盖它，
     * 说明这条路径已经到不了新目标，可以取消。
     *
     * @param newGoal         新目标（{@code null} 视为失效）
     * @param intendedGoal    当前路径规划时用的目标（可空）
     * @param currentPathDest 当前路径终点（可空）
     */
    public static boolean revalidateGoal(Goal newGoal, Goal intendedGoal, BlockPos currentPathDest) {
        if (intendedGoal == null || currentPathDest == null) {
            return false;
        }
        if (!intendedGoal.isInGoal(currentPathDest)) {
            return false;
        }
        return newGoal == null || !newGoal.isInGoal(currentPathDest);
    }

    /**
     * “强制重算”检查（Baritone {@code forceRevalidate}）：新目标为空、或者当前路径终点不满足新目标且
     * 新目标与旧目标不同，则需要取消旧路径重新规划。
     *
     * @param newGoal         新目标（可空）
     * @param intendedGoal    当前路径规划时用的目标（可空）
     * @param currentPathDest 当前路径终点（可空）
     */
    public static boolean forceRevalidateGoal(Goal newGoal, Goal intendedGoal, BlockPos currentPathDest) {
        if (newGoal == null) {
            return true;
        }
        if (currentPathDest == null) {
            return false;
        }
        if (newGoal.isInGoal(currentPathDest)) {
            return false;
        }
        return !newGoal.equals(intendedGoal);
    }
}
