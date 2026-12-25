package com.autobridge.path.model;

/**
 * 寻路代价常量（单位：近似 tick，20 tick = 1 秒）。
 *
 * <p>数值对齐 Soprano/Baritone 1.21.4 的 {@code baritone.api.pathing.movement.ActionCosts}
 * （“Costs that match the game”），只保留本模组步行寻路需要的部分：
 * <ul>
 *   <li>步行速度 4.317 m/s → 一格约 {@code 20 / 4.317} tick；</li>
 *   <li>疾跑速度 5.612 m/s → 一格约 {@code 20 / 5.612} tick；</li>
 *   <li>涉水（无深海探索者）{@code 20 / 2.2} tick/格，速泳 {@code 20 / 2.86} tick/格；</li>
 *   <li>灵魂沙按原版每 tick 速度 ×0.4 与地面阻力 0.6×0.91 收敛出的 58% 速度（不是 50%）；</li>
 *   <li>跳跃/坠落使用连续 {@link #distanceToTicks(double)} 插值，与 Soprano 的
 *       {@code FALL_N_BLOCKS_COST} / {@code JUMP_ONE_BLOCK_COST} 一致（跳上一格约 3.16 tick）。</li>
 * </ul>
 */
public final class ActionCosts {

    /** 不可达/无穷大代价。所有合法移动代价都应显著小于该值。 */
    public static final double COST_INF = 1_000_000.0;

    /** 步行一格（4.317 m/s）所需 tick。 */
    public static final double WALK_ONE_BLOCK_COST = 20.0 / 4.317;

    /** 疾跑一格（5.612 m/s）所需 tick。 */
    public static final double SPRINT_ONE_BLOCK_COST = 20.0 / 5.612;

    /** 疾跑相对步行的耗时倍率（Soprano {@code SPRINT_MULTIPLIER}，约 0.769）。 */
    public static final double SPRINT_MULTIPLIER = SPRINT_ONE_BLOCK_COST / WALK_ONE_BLOCK_COST;

    /** 涉水/水底走一格（约 2.2 m/s）所需 tick（Soprano {@code WALK_ONE_IN_WATER_COST}）。 */
    public static final double WALK_ONE_IN_WATER_COST = 20.0 / 2.2;

    /** 旧命名：水中行走一格（与 {@link #WALK_ONE_IN_WATER_COST} 相同）。 */
    public static final double WATER_ONE_BLOCK_COST = WALK_ONE_IN_WATER_COST;

    /** 速泳一格（约 2.86 m/s）所需 tick（Soprano {@code SWIM_ONE_BLOCK_COST}）。 */
    public static final double SWIM_ONE_BLOCK_COST = 20.0 / 2.86;

    /** 划船一格（约 8 m/s，留出加速/拐角余量后的 7 m/s）。 */
    public static final double BOAT_ONE_BLOCK_COST = 20.0 / 7.0;

    /**
     * 灵魂沙上的实际稳态速度比例：原版每 tick 乘 0.4，地面阻力 0.6×0.91，
     * 稳态速度比 {@code (1 - 0.6*0.91) / (1 - 0.4*0.6*0.91)} ≈ 0.5809（58%，不是 50%）。
     */
    public static final double SOUL_SAND_SPEED_FACTOR =
            (1.0D - 0.6D * 0.91D) / (1.0D - 0.4D * 0.6D * 0.91D);

    /** 灵魂沙上步行一格所需 tick（约 7.976，Soprano {@code WALK_ONE_OVER_SOUL_SAND_COST}）。 */
    public static final double WALK_ONE_OVER_SOUL_SAND_COST =
            WALK_ONE_BLOCK_COST / SOUL_SAND_SPEED_FACTOR;

    /** 攀爬梯子/藤蔓向上/脚手架一格（约 2.35 m/s）所需 tick。 */
    public static final double LADDER_UP_ONE_COST = 20.0 / 2.35;

    /** 从梯子/藤蔓向下滑一格（约 3.0 m/s）所需 tick。 */
    public static final double LADDER_DOWN_ONE_COST = 20.0 / 3.0;

    /** 旧命名：攀爬梯子/藤蔓/脚手架一格（向上）。 */
    public static final double CLIMB_ONE_BLOCK_COST = LADDER_UP_ONE_COST;

    /** 潜行行走一格（1.3 m/s）所需 tick。 */
    public static final double SNEAK_ONE_BLOCK_COST = 20.0 / 1.3;

    /** 无疾跑原地助跑跳跃的最大水平距离（格，Minecraft Parkour Wiki 极限值）。 */
    public static final double WALK_JUMP_MAX_DISTANCE = 2.661D;

    /** 疾跑跳跃的最大水平距离（格，Minecraft Parkour Wiki 极限值）。 */
    public static final double SPRINT_JUMP_MAX_DISTANCE = 4.210D;

    /** 从边缘走出一格（离开当前支撑面）的代价：比走整格略低。 */
    public static final double WALK_OFF_BLOCK_COST = WALK_ONE_BLOCK_COST * 0.8;

    /** 落地后重新贴回方块中心的代价：走出一格的剩余部分。 */
    public static final double CENTER_AFTER_FALL_COST = WALK_ONE_BLOCK_COST - WALK_OFF_BLOCK_COST;

    /** 推荐启发式下界（Soprano {@code costHeuristic} 默认值）。 */
    public static final double COST_HEURISTIC = 3.563D;

    /** 每半颗心摔落伤害折算的 tick 代价（Soprano {@code fallDamageCost} 默认值）。 */
    public static final double FALL_DAMAGE_COST = 20.0D;

    /** 安全摔落距离（格）：超过该高度的摔落会扣血（Soprano {@code SAFE_FALL}）。 */
    public static final int SAFE_FALL_DISTANCE = 3;

    /** 多 tick 破坏后到开始破坏下一格之间的等待（tick）：原版 blockBreakSpeed 6 - 1 = 5。 */
    public static final double BREAK_IDLE_TICKS = 5.0D;

    /** 每破坏一个方块额外附加的偏好惩罚兜底（Soprano {@code blockBreakAdditionalPenalty} 默认 2；现由配置提供）。 */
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

    /** 水中行走相对普通步行的额外代价。 */
    public static final double WATER_EXTRA_COST = WATER_ONE_BLOCK_COST - WALK_ONE_BLOCK_COST;

    /** 游泳相对普通步行的额外代价。 */
    public static final double SWIM_EXTRA_COST = SWIM_ONE_BLOCK_COST - WALK_ONE_BLOCK_COST;

    /** 旧的原地柱式上搭额外惩罚（兼容保留；Soprano 的 MovementPillar 不再额外叠加该值）。 */
    public static final double PILLAR_PENALTY = 2.0;

    /** 坠落代价表覆盖的最大下落格数（索引 0..{@value #FALL_TABLE_MAX_BLOCKS}，与 Soprano 一致为 4096）。 */
    public static final int FALL_TABLE_MAX_BLOCKS = 4096;

    /** 坠落代价表长度（4097）。 */
    public static final int FALL_TABLE_LENGTH = FALL_TABLE_MAX_BLOCKS + 1;

    /**
     * 下落 N 格的代价（tick）：索引 i 表示从静止开始下落 i 格所需的连续 tick 数（含小数），0 为 0。
     * 越界索引请使用 {@link #fallCost(int)}（会夹到最后一项）。
     */
    public static final double[] FALL_N_BLOCKS_COST = buildFallCosts();

    /** 下落 1.25 格所需 tick（约 6.234）。 */
    public static final double FALL_1_25_BLOCKS_COST = distanceToTicks(1.25D);

    /** 下落 0.25 格所需 tick（约 3.071）。 */
    public static final double FALL_0_25_BLOCKS_COST = distanceToTicks(0.25D);

    /**
     * 向上跳一格（跳上高 1 格的台阶）所需 tick（Soprano 公式：约 3.1634）。
     *
     * <p>由抛物线对称性：跳到 1.25 格顶点再落回 1.0 格，从 0 到 1 的上升时间是
     * {@code distanceToTicks(1.25) - distanceToTicks(0.25)}；落地后的剩余时间花在继续前进上，
     * 因此单步上台阶只计这段上升时间。
     */
    public static final double JUMP_ONE_BLOCK_COST = FALL_1_25_BLOCKS_COST - FALL_0_25_BLOCKS_COST;

    /**
     * 跳跃惩罚：在跳跃本身的 tick 之外额外附加，使“绕路走平路”优先于“频繁上下台阶”。
     */
    public static final double JUMP_PENALTY = 2.0;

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
     * 第 {@code ticks} tick 的下落速度（向下为正，Soprano {@code velocity}）：
     * {@code (0.98^ticks - 1) * -3.92}。
     */
    public static double velocity(int ticks) {
        return (Math.pow(0.98D, ticks) - 1.0D) * -3.92D;
    }

    /**
     * 下落 {@code distance} 格所需的连续 tick 数（线性插值最后不足一 tick 的部分），
     * 与 Soprano {@code ActionCosts.distanceToTicks} 完全一致。
     */
    public static double distanceToTicks(double distance) {
        if (distance == 0.0D) {
            return 0.0D; // Avoid 0/0 NaN
        }
        double tmpDistance = distance;
        int tickCount = 0;
        while (true) {
            double fallDistance = velocity(tickCount);
            if (tmpDistance <= fallDistance) {
                return tickCount + tmpDistance / fallDistance;
            }
            tmpDistance -= fallDistance;
            tickCount++;
            if (tickCount > 100000) {
                return tickCount; // defensive; unreachable for sane distances
            }
        }
    }

    /**
     * 计算 0..{@value #FALL_TABLE_MAX_BLOCKS} 格的坠落 tick 数。
     */
    private static double[] buildFallCosts() {
        double[] costs = new double[FALL_TABLE_LENGTH];
        for (int i = 0; i < FALL_TABLE_LENGTH; i++) {
            costs[i] = distanceToTicks(i);
        }
        return costs;
    }
}
