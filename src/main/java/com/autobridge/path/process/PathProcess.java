package com.autobridge.path.process;

/**
 * 寻路进程（process）接口：一个 process 是一个“会争抢寻路控制权的高层任务”，
 * 例如前往坐标、跟随实体、自定义目标、探索区块。
 *
 * <p>设计参考 Baritone 的 {@code IBaritoneProcess}，但做了两点简化以适配 AutoBridge：
 * <ul>
 *   <li>只保留“是否想控制 / 想做什么 / 失去控制”三件事，不依赖 {@code IBaritone}、Minecraft server
 *       或任何全局状态；</li>
 *   <li>{@code onTick} 既提供 Baritone 风格的 {@code (calcFailed, isSafeToCancel)} 重载，也提供带
 *       {@link PathTickContext} 的默认重载。子类实现任意一个即可：实现前者最省事，需要玩家坐标
 *       或“当前路径目标”的实现者可以覆盖后者。{@link ProcessManager} 永远调用后者。</li>
 * </ul>
 *
 * <p>约定：
 * <ul>
 *   <li>同一时刻最多只有一个 process 控制寻路（由 {@link ProcessManager} 决定）；</li>
 *   <li>{@link #isActive()} 返回 {@code true} 表示“我现在想控制寻路”；</li>
 *   <li>{@link #onTick} 返回 {@code null} 表示“我已经不需要控制了”（实现里应当同时让步，
 *       例如任务已完成/失败）；返回 {@link PathingCommandType#DEFER} 表示“这一 tick 让给下一个
 *       process”；其他返回值为具体命令；</li>
 *   <li>失去控制权时 {@link #onLostControl()} 会被调用，实现应当把“临时状态/当前目标”复位，
 *       使下一次激活从头开始。</li>
 * </ul>
 *
 * <p>实现必须只在主线程被调用、不得阻塞、不得抛异常。
 */
public interface PathProcess {

    /**
     * 默认优先级（数值越大越优先）。所有普通 process 都可以用这个值；像“临时暂停/躲避”这类
     * 短暂抢占的 process 可以用更大的值，并让 {@link #isTemporary()} 返回 {@code true}。
     */
    double DEFAULT_PRIORITY = 0.0;

    /**
     * 是否想要控制寻路。每个 tick、在选择控制者之前会被调用。
     */
    boolean isActive();

    /**
     * 供 HUD/调试显示的名字（例如“前往 (10, 64, 20)”）。不活跃时也应能安全调用。
     */
    String displayName();

    /**
     * 在控制寻路期间每 tick 调用，返回本 tick 的命令。
     *
     * @param calcFailed     仅当本 process 上一 tick 正在控制寻路、且寻路计算失败时为 {@code true}
     * @param isSafeToCancel 现在取消/暂停执行器是否安全
     * @return 命令；{@code null} 表示“本 process 已不再需要控制”（应当同时让步）；
     *         {@link PathingCommandType#DEFER} 表示让给下一个 process
     */
    PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel);

    /**
     * 带完整上下文的 {@code onTick}。默认转发给
     * {@link #onTick(boolean, boolean)}；需要玩家坐标/当前路径目标的 process 覆盖这个方法即可。
     * {@link ProcessManager} 始终调用这个重载。
     */
    default PathingCommand onTick(PathTickContext context) {
        return onTick(context.isCalcFailed(), context.isSafeToCancel());
    }

    /**
     * 失去控制权（被更高优先级 process 抢占、接入方停止、或被显式移除）时调用。
     * 实现应当把目标、缓存、状态机复位。默认空实现。
     */
    default void onLostControl() {
    }

    /**
     * 是否“临时”process：临时 process 抢占控制权时，被它压住的低优先级 process <b>不会</b>
     * 收到 {@link #onLostControl()}（例如“临时暂停让玩家吃东西”）。默认 {@code false}。
     */
    default boolean isTemporary() {
        return false;
    }

    /**
     * 控制权优先级，数值越大越优先；相同时“最近被激活”的优先。默认 {@link #DEFAULT_PRIORITY}。
     */
    default double priority() {
        return DEFAULT_PRIORITY;
    }

    /**
     * 复位到“未激活/未开始”状态，默认等价于 {@link #onLostControl()}。
     */
    default void reset() {
        onLostControl();
    }

    /**
     * 调试信息（可选，默认等于 {@link #displayName()}）。
     */
    default String debugInfo() {
        return displayName();
    }
}
