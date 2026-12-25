package com.autobridge.path.movement;

import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.path.cost.CalculationContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import com.autobridge.path.model.PathBlockRules;
/**
 * 疾跑规划器：把原先散落在 {@code PathController.executePath} 里的
 * {@code landSprint / waterSprint / isStraightAhead / canSprint} 等零散判断集中成一个模块，
 * 并按 Baritone {@code PathExecutor.shouldSprintNextTick} 补上安全的“疾跑衔接”。
 *
 * <h2>决策顺序（与原逻辑等价的部分在前）</h2>
 * <ol>
 *   <li>配置关闭疾跑 / 饥饿不足（{@link #canSprint}）→ 不疾跑；</li>
 *   <li><b>平层直行</b>：站在地上、目标同层、接下来仍是同方向直行（{@link #isStraightAhead}）→ 疾跑
 *       （原 {@code landSprint}）；</li>
 *   <li><b>水中速泳</b>：在水里、没有下沉意图、目标同层 → 疾跑（原 {@code waterSprint}；
 *       真正的泳姿由游泳分支接管，这条只是涉水兜底）；</li>
 *   <li><b>traverse → ascend 衔接</b>（Baritone {@code sprintableAscend}）：当前是平层直走、下一步是
 *       同一方向的 +1 上台阶、且再下一步还沿同一方向，同时 2x3 通道全净空、落点有支撑、没有危险方块
 *       → 疾跑冲上台阶（避免上台阶前掉速）；</li>
 *   <li><b>descend → ascend 衔接</b>（Baritone “descend then straight ascend”）：当前是同一方向的下台阶、
 *       下一步就是同方向的 +1 上台阶 → 保留冲刺动量；</li>
 *   <li><b>正在 ascend 且上一步是 descend/traverse</b>：延续上一条的冲刺，直到跳上去。</li>
 * </ol>
 *
 * <h2>安全边界</h2>
 * <ul>
 *   <li>攀爬段、跑酷段、游泳段不会走到这里（执行器提前分派），若误入则一律不疾跑；</li>
 *   <li>在水里且有下沉意图（{@code sink}）时不疾跑（原逻辑，避免浮起来）；</li>
 *   <li>疾跑衔接只在“下一步确实要往上跳”时开启，不会在需要精确对齐/站定的情况下乱疾跑。</li>
 * </ul>
 */
public final class SprintPlanner {

    /** 疾跑规划结果。 */
    public static final class Decision {

        /** 是否请求本 tick 自动疾跑（写 {@code InputArbiter.setSprinting}）。 */
        public final boolean sprint;

        /** 决策来源（调试/日志）。 */
        public final String reason;

        private Decision(boolean sprint, String reason) {
            this.sprint = sprint;
            this.reason = reason;
        }

        public static Decision no(String reason) {
            return new Decision(false, reason);
        }

        public static Decision yes(String reason) {
            return new Decision(true, reason);
        }

        @Override
        public String toString() {
            return "SprintDecision{sprint=" + this.sprint + ", reason=" + this.reason + "}";
        }
    }

    private static final Decision NO_DISABLED = Decision.no("疾跑关闭或饥饿不足");
    private static final Decision NO_NONE = Decision.no("无需疾跑");

    /**
     * 是否启用 Baritone 式的“疾跑衔接”（traverse→ascend / descend→ascend / ascend 延续）。
     *
     * <p>关掉后本类只保留与原实现完全相同的 {@code landSprint} / {@code waterSprint} 判定，
     * 便于实机对比/回滚新增行为（不需要改配置/UI）。
     */
    public static final boolean CHAIN_SPRINT_ENABLED = true;

    /**
     * 是否具备疾跑条件（原 {@code PathController.canSprint}）。
     */
    public static boolean canSprint(ClientPlayerEntity player) {
        if (player == null) {
            return false;
        }
        return player.getHungerManager().getFoodLevel() > 6 || player.getAbilities().allowFlying;
    }

    /**
     * 接下来是不是“同方向继续直行”（原 {@code PathController.isStraightAhead}）：
     * 前一段与后一段都在同一层，且水平方向内积 &gt; 0.7（直行 1.0、对角 0.707）。
     */
    public static boolean isStraightAhead(List<BlockPos> path, int index) {
        if (path == null || index < 1 || index + 1 >= path.size()) {
            return false;
        }
        BlockPos prev = path.get(index - 1);
        BlockPos cur = path.get(index);
        BlockPos next = path.get(index + 1);
        if (prev.getY() != cur.getY() || cur.getY() != next.getY()) {
            return false;
        }
        int ax = cur.getX() - prev.getX();
        int az = cur.getZ() - prev.getZ();
        int bx = next.getX() - cur.getX();
        int bz = next.getZ() - cur.getZ();
        double la = Math.sqrt((double) ax * ax + (double) az * az);
        double lb = Math.sqrt((double) bx * bx + (double) bz * bz);
        if (la < 1.0E-6D || lb < 1.0E-6D) {
            return false;
        }
        double dot = (ax * bx + az * bz) / (la * lb);
        return dot > 0.7D;
    }

    /**
     * 本 tick 的疾跑决策。
     *
     * @param world     世界
     * @param player    玩家
     * @param path      当前路径（可为 {@code null}）
     * @param pathIndex 当前路径下标
     * @param current   当前移动（可为 {@code null}）
     * @param next      下一步移动（可为 {@code null}）
     * @param inWater   玩家此刻是否在水里
     * @param sink      是否希望下沉（水中目标更低且不缺氧）
     */
    public Decision decide(World world, ClientPlayerEntity player, List<BlockPos> path, int pathIndex,
                           Movement current, Movement next, boolean inWater, boolean sink) {
        return decide(world, player, path, pathIndex, current, next, inWater, sink, null);
    }

    /** 同上，使用执行上下文中的疾跑/水中疾跑开关（挖矿任务使用独立开关）。 */
    public Decision decide(World world, ClientPlayerEntity player, List<BlockPos> path, int pathIndex,
                           Movement current, Movement next, boolean inWater, boolean sink,
                           CalculationContext context) {
        if (player == null || path == null || pathIndex < 0 || pathIndex >= path.size()) {
            return NO_NONE;
        }
        boolean allowSprint = context != null
                ? context.options().allowSprint() : PathingConfig.allowSprint;
        boolean allowSwimSprint = context != null
                ? context.options().allowSwimSprint() : PathingConfig.allowSwimSprint;
        boolean allowSwimming = context != null
                ? context.options().allowSwimming() : PathingConfig.allowSwimming;
        if (!canSprint(player)) {
            return NO_DISABLED;
        }
        if (inWater) {
            // 水中游泳疾跑使用独立开关，与陆地疾跑互不影响
            if (!allowSwimming || !allowSwimSprint) {
                return NO_DISABLED;
            }
        } else if (!allowSprint) {
            return NO_DISABLED;
        }
        // 攀爬 / 跑酷 / 游泳由各自分支负责疾跑控制，这里一律不插手
        if (current != null && (current.type.isClimb() || current.type.isParkour())) {
            return Decision.no("当前段由攀爬/跑酷分支控制");
        }
        BlockPos target = path.get(pathIndex);
        BlockPos playerPos = MoveGeometry.pathPos(world, player, context);
        boolean nextHigher = target.getY() > playerPos.getY();

        // 1) 原逻辑：平层直行疾跑
        if (!nextHigher && player.isOnGround()
                && target.getY() == playerPos.getY()
                && isStraightAhead(path, pathIndex)) {
            return Decision.yes("平层直行");
        }

        // 2) 原逻辑：水中速泳兜底（有下沉意图时不疾跑）
        if (inWater) {
            if (!sink && target.getY() == playerPos.getY()) {
                return Decision.yes("水中速泳");
            }
            return Decision.no("水中下沉/换层不疾跑");
        }

        // 以下为 Baritone 式的“疾跑衔接”（新增行为，可用 CHAIN_SPRINT_ENABLED 整体关闭）
        if (!CHAIN_SPRINT_ENABLED) {
            return NO_NONE;
        }

        // 3) Baritone sprintableAscend：traverse -> ascend（同一平方向）
        if (pathIndex + 2 < path.size()
                && sprintableAscend(world, path, pathIndex, context)) {
            return Decision.yes("traverse→ascend 衔接");
        }

        // 4) Baritone descend -> straight ascend：保留冲刺动量
        if (descendIntoAscend(path, pathIndex)) {
            return Decision.yes("descend→ascend 衔接");
        }

        // 5) 正在 ascend 段：延续上一步的冲刺（上一步是 descend 同向 / traverse 同向可疾跑上跳）
        if (current != null && current.type.ascends() && pathIndex >= 1) {
            if (descendIntoAscend(path, pathIndex - 1)) {
                return Decision.yes("ascend 段延续 descend 冲刺");
            }
            if (pathIndex >= 2 && sprintableAscend(world, path, pathIndex - 1, context)) {
                return Decision.yes("ascend 段延续 traverse 冲刺");
            }
        }
        return NO_NONE;
    }

    /**
     * Baritone {@code PathExecutor.sprintableAscend} 的等价实现：
     * 当前是平层直走（{@code path[index-1] -> path[index]}），下一步（{@code index -> index+1}）是同一方向的
     * +1 上台阶，再下一步（{@code index+1 -> index+2}）仍沿同一水平方向；
     * 且 2x3 通道全净空、两个落点都有支撑、上下没有危险方块。
     */
    static boolean sprintableAscend(World world, List<BlockPos> path, int index) {
        return sprintableAscend(world, path, index, null);
    }

    static boolean sprintableAscend(World world, List<BlockPos> path, int index,
                                    CalculationContext context) {
        if (world == null || path == null || index < 1 || index + 2 >= path.size()) {
            return false;
        }
        BlockPos src = path.get(index - 1);
        BlockPos cur = path.get(index);
        BlockPos next = path.get(index + 1);
        BlockPos nextNext = path.get(index + 2);
        int dx = cur.getX() - src.getX();
        int dz = cur.getZ() - src.getZ();
        if (Math.abs(dx) + Math.abs(dz) != 1) {
            return false; // 当前段必须是 4 向直走
        }
        if (cur.getY() != src.getY()) {
            return false; // 当前段必须平层
        }
        if (next.getX() - cur.getX() != dx || next.getZ() - cur.getZ() != dz) {
            return false; // 下一步必须同一水平方向
        }
        if (next.getY() != cur.getY() + 1) {
            return false; // 下一步必须 +1 上台阶
        }
        if (nextNext.getX() - next.getX() != dx || nextNext.getZ() - next.getZ() != dz) {
            return false; // 再下一步仍沿同一方向（Baritone 的 nextnext 方向检查）
        }
        if (!Movement.canWalkOn(world, cur.down(), context)
                || !Movement.canWalkOn(world, next.down(), context)) {
            return false;
        }
        // 上台阶不能是“需要先挖”的段（Baritone: next.toBreakCached 必须为空），
        // 且台阶落点脚/头/上方一格都要完全可穿过（搜索层 targetApexPass）——否则助跑跳会顶头/卡住。
        if (!PathBlockRules.canFullyPassThrough(world, next)
                || !PathBlockRules.canFullyPassThrough(world, next.up())
                || !PathBlockRules.canFullyPassThrough(world, next.up(2))) {
            return false;
        }
        // 起点列 + 目标列（脚/头/上方一格）必须完全可穿过
        for (int x = 0; x <= 1; x++) {
            for (int y = 0; y < 3; y++) {
                BlockPos chk = new BlockPos(src.getX() + dx * x, src.getY() + y, src.getZ() + dz * x);
                if (!PathBlockRules.canFullyPassThrough(world, chk)) {
                    return false;
                }
            }
        }
        // 起跳列和最前面一格的上方也不能是水/岩浆/仙人掌等“不该走进去”的危险方块
        boolean allowMagma = Movement.allowWalkOnMagmaBlocks(context);
        if (PathBlockRules.avoidWalkingInto(world.getBlockState(src.up(3)), allowMagma)
                || PathBlockRules.avoidWalkingInto(world.getBlockState(next.up(2)), allowMagma)) {
            return false;
        }
        return true;
    }

    /**
     * Baritone {@code MovementDescend} → {@code MovementAscend} 的同方向衔接：
     * {@code path[index-1] -> path[index]} 是同向下一格，{@code path[index] -> path[index+1]} 立刻再上一格，
     * 且水平方向一致（Baritone：{@code current.dir.above().equals(next.dir.below())}）。
     */
    static boolean descendIntoAscend(List<BlockPos> path, int index) {
        if (path == null || index < 1 || index + 1 >= path.size()) {
            return false;
        }
        BlockPos src = path.get(index - 1);
        BlockPos cur = path.get(index);
        BlockPos next = path.get(index + 1);
        if (cur.getY() != src.getY() - 1) {
            return false;
        }
        if (next.getY() != cur.getY() + 1) {
            return false;
        }
        int adx = Math.abs(cur.getX() - src.getX());
        int adz = Math.abs(cur.getZ() - src.getZ());
        if (adx + adz != 1) {
            return false;
        }
        return next.getX() - cur.getX() == cur.getX() - src.getX()
                && next.getZ() - cur.getZ() == cur.getZ() - src.getZ();
    }
}
