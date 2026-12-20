package com.autobridge.path.model;

/**
 * 寻路代价常量（单位：近似 tick，20 tick = 1 秒）。
 *
 * <p>数值按原版移动速度/跳跃与坠落物理自行推算，只保留步行寻路需要的部分：
 * <ul>
 *   <li>步行速度 4.317 m/s → 一格约 {@code 20 / 4.317} tick；</li>
 *   <li>疾跑速度 5.612 m/s → 一格约 {@code 20 / 5.612} tick；</li>
 *   <li>跳跃按初速 0.42 b/t、重力 0.08 b/t²、竖直阻力 0.98/tick 模拟得到上/落一格所需 tick；</li>
 *   <li>坠落按原版自由落体速度公式 {@code v(t) = (0.98^t - 1) * -3.92} 累计位移求出落到各高度所需 tick。</li>
 * </ul>
 */
public final class ActionCosts {

    /** 不可达/无穷大代价。所有合法移动代价都应显著小于该值。 */
    public static final double COST_INF = 1_000_000.0;

    /** 步行一格（4.317 m/s）所需 tick。 */
    public static final double WALK_ONE_BLOCK_COST = 20.0 / 4.317;

    /** 疾跑一格（5.612 m/s）所需 tick。 */
    public static final double SPRINT_ONE_BLOCK_COST = 20.0 / 5.612;

    /** 攀爬梯子/藤蔓/脚手架一格（约 2.35 m/s）所需 tick。 */
    public static final double CLIMB_ONE_BLOCK_COST = 20.0 / 2.35;

    /** 无疾跑原地助跑跳跃的最大水平距离（格，Minecraft Parkour Wiki 极限值）。 */
    public static final double WALK_JUMP_MAX_DISTANCE = 2.661D;

    /** 疾跑跳跃的最大水平距离（格，Minecraft Parkour Wiki 极限值）。 */
    public static final double SPRINT_JUMP_MAX_DISTANCE = 4.210D;

    /** 从边缘走出一格（离开当前支撑面）的代价：比走整格略低。 */
    public static final double WALK_OFF_BLOCK_COST = WALK_ONE_BLOCK_COST * 0.8;

    /** 落地后重新贴回方块中心的代价：走出一格的剩余部分。 */
    public static final double CENTER_AFTER_FALL_COST = WALK_ONE_BLOCK_COST - WALK_OFF_BLOCK_COST;

    /**
     * 向上跳一格（跳上高 1 格的台阶）所需 tick。
     *
     * <p>由原版跳跃运动学推算：起跳竖直初速 0.42 b/t，每 tick 先加 0.08 的重力再乘 0.98 的竖直阻力，
     * 顶点约 1.2522 格。逐 tick 模拟：
     * <ul>
     *   <li>3 tick 后脚底越过 1.0 格（可踏上台阶）；</li>
     *   <li>再 3 tick 到达顶点；</li>
     *   <li>再 3 tick 落回 1.0 格高度（落到台阶顶面）。</li>
     * </ul>
     * 合计约 9 tick，与实测“跳上一格约 8~10 tick”一致。
     */
    public static final double JUMP_ONE_BLOCK_COST = computeJumpOneBlockCost();

    /**
     * 跳跃惩罚：在跳跃本身的 tick 之外额外附加，使“绕路走平路”优先于“频繁上下台阶”。
     */
    public static final double JUMP_PENALTY = 2.0;

    /** 旧的固定挖掘额外惩罚（兼容/离线兜底；通用寻路现由 PathingConfig.breakBlockAdditionalPenalty 配置）。 */
    public static final double BREAK_ADDITIONAL_PENALTY = 2.0;

    /** 旧的固定挖掘代价（测试/无工具信息时的兜底基础耗时）。 */
    public static final double BREAK_BLOCK_COST = 20.0;

    /** 切换到快捷栏中最佳工具槽位的估算耗时（tick）。 */
    public static final double TOOL_SWITCH_COST = 3.0D;

    /** 重新制作/补充一件工具的估算代价（tick），按工具最大耐久均摊到每次破坏。 */
    public static final double TOOL_REPLACEMENT_COST = 240.0D;

    /** 工具只剩最后一次耐久时，破坏方块导致工具损毁的额外风险代价（tick）。 */
    public static final double TOOL_BREAK_RISK_COST = 16.0D;

    /** 破坏方块后拾取掉落物/整理背包的估算代价（tick/块）。 */
    public static final double BREAK_DROP_COST = 2.0D;

    /** 水陆切换的默认额外偏好惩罚（tick/次；实际由 PathingConfig.waterTransitionPenalty 配置）。 */
    public static final double WATER_TRANSITION_PENALTY_DEFAULT = 10.0D;

    /** 水中急转（方向变化超过 60°）的额外偏好惩罚（tick/次），用于保持游动直线。 */
    public static final double WATER_TURN_PENALTY = 2.5D;

    /** 放置一个方块（垫脚/搭桥）的代价（Baritone 默认 blockPlacementPenalty）。 */
    public static final double PLACE_BLOCK_COST = 20.0;

    /** 水中行走一格（约 2.2 m/s）所需 tick（Baritone 近似值）。 */
    public static final double WATER_ONE_BLOCK_COST = 20.0 / 2.2;

    /** 游泳/速泳一格（约 2.86 m/s）所需 tick（含陆上疾跑倍率后的 Baritone 估算）。 */
    public static final double SWIM_ONE_BLOCK_COST = 20.0 / 2.86;

    /** 水中行走相对普通步行的额外代价。 */
    public static final double WATER_EXTRA_COST = WATER_ONE_BLOCK_COST - WALK_ONE_BLOCK_COST;

    /** 游泳相对普通步行的额外代价。 */
    public static final double SWIM_EXTRA_COST = SWIM_ONE_BLOCK_COST - WALK_ONE_BLOCK_COST;

    /** 原地柱式上搭的额外惩罚。 */
    public static final double PILLAR_PENALTY = 2.0;

    /** 坠落代价表覆盖的最大下落格数（索引 0..{@value #FALL_TABLE_MAX_BLOCKS}）。 */
    public static final int FALL_TABLE_MAX_BLOCKS = 64;

    /** 坠落代价表长度（至少 65）。 */
    public static final int FALL_TABLE_LENGTH = FALL_TABLE_MAX_BLOCKS + 1;

    /**
     * 下落 N 格的代价（tick）：索引 i 表示从静止开始下落 i 格所需的 tick 数，0 为 0。
     * 越界索引请使用 {@link #fallCost(int)}（会夹到最后一项）。
     */
    public static final double[] FALL_N_BLOCKS_COST = buildFallCosts();

    private ActionCosts() {
    }

    /**
     * 安全地取“下落 {@code blocks} 格”的代价：{@code <= 0} 返回 0，超出表长则用最后一项。
     */
    public static double fallCost(int blocks) {
        if (blocks <= 0) {
            return 0.0;
        }
        return FALL_N_BLOCKS_COST[Math.min(blocks, FALL_N_BLOCKS_COST.length - 1)];
    }

    /**
     * 模拟原版跳跃抛物线，返回“跳上高 1 格台阶”所需 tick 数（约 9）。
     */
    private static double computeJumpOneBlockCost() {
        final double initialVelocity = 0.42;
        final double gravity = 0.08;
        final double drag = 0.98;

        double velocity = initialVelocity;
        double height = 0.0;

        // 阶段 1：脚底越过 1.0 格（此时已可踏上台阶）
        int ticksUp = 0;
        while (height < 1.0 && ticksUp < 100) {
            height += velocity;
            velocity = (velocity - gravity) * drag;
            ticksUp++;
        }
        // 阶段 2：继续上升到顶点（velocity 不再为正）
        int ticksToApex = 0;
        while (velocity > 0.0 && ticksToApex < 100) {
            height += velocity;
            velocity = (velocity - gravity) * drag;
            ticksToApex++;
        }
        // 阶段 3：从顶点落回 1.0 格高度（落到台阶顶面）
        int ticksDown = 0;
        while (height > 1.0 && ticksDown < 100) {
            height += velocity;
            velocity = (velocity - gravity) * drag;
            ticksDown++;
        }
        return Math.max(1.0, ticksUp + ticksToApex + ticksDown);
    }

    /**
     * 用原版自由落体速度公式计算 0..{@value #FALL_TABLE_MAX_BLOCKS} 格的坠落 tick 数。
     * 第 t tick 的下落速度为 {@code v(t) = (0.98^t - 1) * -3.92}（向下为正），
     * 逐 tick 累加位移，第一次累计位移 >= 目标格数时的 tick 数即为结果。
     */
    private static double[] buildFallCosts() {
        double[] costs = new double[FALL_TABLE_LENGTH];
        costs[0] = 0.0;
        for (int blocks = 1; blocks < FALL_TABLE_LENGTH; blocks++) {
            double fallen = 0.0;
            int ticks = 0;
            while (fallen < blocks && ticks < 1000) {
                ticks++;
                double velocity = (Math.pow(0.98, ticks) - 1.0) * -3.92;
                fallen += velocity;
            }
            costs[blocks] = ticks;
        }
        return costs;
    }
}
