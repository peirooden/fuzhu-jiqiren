package com.autobridge.mining;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.autobridge.core.BlockBreaker;
import com.autobridge.core.InputArbiter;
import com.autobridge.map.ConfluxMapIntegration;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalComposite;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalThreeBlocks;
import com.autobridge.path.model.GoalTwoBlocks;
import com.autobridge.path.world.WorldCacheService;

import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

/**
 * 区域挖掘会话控制器（主线程状态机，对齐 Baritone {@code MineProcess} 的核心逻辑）。
 *
 * <p>职责：
 * <ul>
 *   <li>目标发现：{@link MineScanner} 按 tick 预算分片扫描区域并周期性重扫，合并进已知矿点列表；</li>
 *   <li>目标维护：{@link #pruneKnownOres} 去掉已变化/被拉黑/不再暴露的矿点、统计已挖数量、生成预期掉落物；
 *       掉落物扫描与预期掉落停留；</li>
 *   <li>目标合成：{@link #updateGoal} 把已知矿点合并为 {@link GoalComposite}
 *       （每点按 Baritone {@code coalesce} 生成 {@link GoalThreeBlocks}/{@link GoalTwoBlocks}/{@link GoalBlock}），
 *       掉落物生成 {@link GoalNear}；</li>
 *   <li>同列竖挖：玩家站在已知矿点下方时由共享 {@link BlockBreaker} 直接向上挖掘，期间由
 *       {@link MineProcess} 返回暂停命令让执行器停手；</li>
 *   <li>失败处理：寻路失败按 Baritone {@code blacklistClosestOnFailure} 拉黑最近的已知目标并继续。</li>
 * </ul>
 *
 * <p>不直接操作寻路状态机：目标选择由 {@code PathController} 执行。
 */
public final class MineController {

    public enum State {
        IDLE, ACTIVE, DONE
    }

    /** 供 UI/状态/控制桥读取的只读快照。 */
    public record Progress(boolean active, boolean done, State state, MineArea area,
                           boolean scanning, double scanProgress, int discovered, int mined,
                           int queued, int failures, BlockPos targetBlock, BlockPos targetDrop,
                           String note) {
    }

    /** 掉落物目标必须走到其所在格（半径 0.5 只接受同格坐标），否则会在相邻格提前判定到达而拾取不到。 */
    private static final double DROP_GOAL_RADIUS = 0.5D;
    private static final int MAX_UNREACHABLE_TICKS = 25;
    /** 同列竖挖只处理目标自身且在脚上方 1~2 格的矿石。 */
    private static final int MAX_SHAFT_ABOVE = 2;
    private static final int SCAN_MAX_BLOCKS_PER_TICK = 2048;
    private static final long SCAN_BUDGET_NANOS = 1_000_000L;

    private State state = State.IDLE;
    private MineArea area;
    private MineFilter filter;
    private boolean collectDrops;
    private ClientWorld world;

    private int goalUpdateInterval = 5;
    private int maxOreLocationsCount = 64;
    private boolean blacklistClosestOnFailure = true;
    private boolean scanDroppedItems = true;
    private long dropLoiterDurationMs = 250L;
    private boolean allowOnlyExposedOres = false;
    private boolean forceInternalMining = true;

    private MineScanner scanner;
    private boolean scannerDone;
    private int ticksSinceScannerDone;

    private final List<BlockPos> knownOreLocations = new ArrayList<>();
    private final List<BlockPos> knownDropLocations = new ArrayList<>();
    /** 当前粘滞目标：选定后只在挖掉/拉黑/失效时更换（单目标就近）。 */
    private BlockPos stickyTarget;
    private boolean stickyTargetIsDrop;
    private final Set<Long> blacklisted = new HashSet<>();
    /** 本会话曾经发现过的矿点（用于 discovered 统计，列表裁剪后不重复计数）。 */
    private final Set<Long> discoveredEver = new HashSet<>();
    private final Map<BlockPos, Long> anticipatedDrops = new HashMap<>();

    private final BlockBreaker breaker = new BlockBreaker();
    private boolean shaftMining;
    private BlockPos shaftTarget;
    private int shaftUnreachableTicks;

    private long tickCount;
    private BlockPos lastPlayerPos;
    private int discovered;
    private int mined;
    private int failures;
    private String note = "";

    // ---------------------------------------------------------------- 生命周期

    /** 开始一次新的区域挖掘会话（会清空上一次的所有状态与统计）。 */
    public void start(ClientWorld world, MineArea area, MineFilter filter, boolean collectDrops) {
        if (area == null || filter == null) {
            return;
        }
        reset();
        this.world = world;
        this.area = area;
        this.filter = filter;
        this.collectDrops = collectDrops;
        this.goalUpdateInterval = MineConfig.mineGoalUpdateInterval;
        this.maxOreLocationsCount = MineConfig.mineMaxOreLocationsCount;
        this.blacklistClosestOnFailure = MineConfig.blacklistClosestOnFailure;
        this.scanDroppedItems = MineConfig.mineScanDroppedItems;
        this.dropLoiterDurationMs = MineConfig.mineDropLoiterDurationMs;
        this.allowOnlyExposedOres = MineConfig.allowOnlyExposedOres;
        this.forceInternalMining = MineConfig.forceInternalMining;
        this.scanner = new MineScanner(area, filter, this.maxOreLocationsCount);
        this.scannerDone = false;
        this.state = State.ACTIVE;
        this.note = "扫描区域...";
    }

    /** 复位到未开始状态（停止任务/被抢占时调用）。 */
    public void reset() {
        this.breaker.reset();
        this.state = State.IDLE;
        this.area = null;
        this.filter = null;
        this.world = null;
        this.scanner = null;
        this.scannerDone = false;
        this.ticksSinceScannerDone = 0;
        this.knownOreLocations.clear();
        this.knownDropLocations.clear();
        this.stickyTarget = null;
        this.stickyTargetIsDrop = false;
        this.blacklisted.clear();
        this.discoveredEver.clear();
        this.anticipatedDrops.clear();
        this.shaftMining = false;
        this.shaftTarget = null;
        this.shaftUnreachableTicks = 0;
        this.tickCount = 0;
        this.lastPlayerPos = null;
        this.discovered = 0;
        this.mined = 0;
        this.failures = 0;
        this.note = "";
    }

    /** 暂停/外部界面期间取消正在进行的竖挖（保留会话与统计）。 */
    public void cancelAction() {
        if (this.shaftMining || this.shaftTarget != null) {
            this.breaker.reset();
        }
        this.shaftMining = false;
        this.shaftTarget = null;
        this.shaftUnreachableTicks = 0;
    }

    public boolean isActive() {
        return this.state == State.ACTIVE;
    }

    public boolean isDone() {
        return this.state == State.DONE;
    }

    public State state() {
        return this.state;
    }

    public MineArea area() {
        return this.area;
    }

    public MineFilter filter() {
        return this.filter;
    }

    public boolean isShaftMining() {
        return this.shaftMining;
    }

    // ---------------------------------------------------------------- 每 tick 推进

    /**
     * 每 tick 维护会话状态：增量扫描、校验已知目标、刷新掉落物、驱动同列竖挖。
     * 由 {@code PathController.tickTask} 在任务为 MINE 时、进程决策之前调用。
     */
    public void tickSession(MinecraftClient client, ClientPlayerEntity player, boolean isSafeToCancel) {
        if (this.state != State.ACTIVE || client == null || client.world == null || player == null) {
            return;
        }
        ClientWorld world = client.world;
        this.world = world;
        this.tickCount++;
        this.lastPlayerPos = player.getBlockPos();

        // 1) 增量扫描 + 周期性重扫
        if (this.scanner != null) {
            if (!this.scannerDone) {
                this.scanner.scan(world, SCAN_BUDGET_NANOS, SCAN_MAX_BLOCKS_PER_TICK);
                for (BlockPos found : this.scanner.drainFound()) {
                    addKnownOre(world, found);
                }
                if (this.scanner.isDone()) {
                    this.scannerDone = true;
                    this.ticksSinceScannerDone = 0;
                }
            } else {
                this.ticksSinceScannerDone++;
                if (this.ticksSinceScannerDone >= this.goalUpdateInterval && hasPendingWork()) {
                    this.scanner.reset();
                    this.scannerDone = false;
                    this.ticksSinceScannerDone = 0;
                }
            }
        }

        // 2) 维护已知矿点（统计已挖、清理失效/拉黑/不暴露目标）
        pruneKnownOres(world, player.getBlockPos());

        // 3) 预期掉落物过期清理
        long now = System.currentTimeMillis();
        this.anticipatedDrops.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= now);

        // 4) 定期刷新掉落物实体
        if (this.tickCount % Math.max(1, this.goalUpdateInterval) == 0) {
            refreshDropLocations(world);
        }

        // 5) 同列竖挖：站在矿点所在列下方时直接向上挖
        tickShaftMining(client, player, world, isSafeToCancel);
        if (!this.shaftMining) {
            if (!this.knownOreLocations.isEmpty() || !this.knownDropLocations.isEmpty()) {
                this.note = "前往目标";
            } else if (!this.anticipatedDrops.isEmpty()) {
                this.note = "等待掉落物...";
            } else if (!this.scannerDone) {
                this.note = "扫描区域...";
            }
        }

        // 6) 完成判定
        if (this.state == State.ACTIVE && this.scannerDone && !hasPendingWork() && !this.shaftMining) {
            this.state = State.DONE;
            this.note = this.failures > 0 ? "挖掘结束（失败 " + this.failures + " 次）" : "挖掘完成";
        }
    }

    private boolean hasPendingWork() {
        return !this.knownOreLocations.isEmpty() || !this.knownDropLocations.isEmpty()
                || !this.anticipatedDrops.isEmpty();
    }

    private void addKnownOre(ClientWorld world, BlockPos pos) {
        if (pos == null || this.area == null || !this.area.contains(pos)) {
            return;
        }
        if (this.blacklisted.contains(pos.asLong()) || this.knownOreLocations.contains(pos)) {
            return;
        }
        if (this.allowOnlyExposedOres && !MineRules.isNextToAir(world, pos)) {
            return;
        }
        BlockPos immutable = pos.toImmutable();
        this.knownOreLocations.add(immutable);
        if (this.discoveredEver.add(immutable.asLong())) {
            this.discovered++;
        }
    }

    private void pruneKnownOres(ClientWorld world, BlockPos playerPos) {
        if (this.knownOreLocations.isEmpty()) {
            this.knownDropLocations.removeIf(p -> this.blacklisted.contains(p.asLong()));
            return;
        }
        Iterator<BlockPos> it = this.knownOreLocations.iterator();
        while (it.hasNext()) {
            BlockPos p = it.next();
            if (this.blacklisted.contains(p.asLong()) || (this.area != null && !this.area.contains(p))) {
                it.remove();
                continue;
            }
            if (!world.getChunkManager().isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) {
                continue; // 区块未加载：保留目标，等加载后再校验
            }
            BlockState state = world.getBlockState(p);
            if (!this.filter.matches(world, p, state)) {
                if (state.isAir()) {
                    this.mined++;
                    if (this.collectDrops && this.dropLoiterDurationMs > 0L) {
                        this.anticipatedDrops.put(p.toImmutable(), System.currentTimeMillis() + this.dropLoiterDurationMs);
                    }
                }
                it.remove();
            } else if (this.allowOnlyExposedOres && !MineRules.isNextToAir(world, p)) {
                it.remove();
            }
        }
        this.knownDropLocations.removeIf(p -> this.blacklisted.contains(p.asLong()));
        if (this.stickyTarget != null) {
            boolean valid = this.stickyTargetIsDrop
                    ? (this.knownDropLocations.contains(this.stickyTarget)
                            || this.anticipatedDrops.containsKey(this.stickyTarget))
                    : this.knownOreLocations.contains(this.stickyTarget);
            if (!valid || this.blacklisted.contains(this.stickyTarget.asLong())) {
                this.stickyTarget = null;
                this.stickyTargetIsDrop = false;
            }
        }
        if (this.knownOreLocations.size() > this.maxOreLocationsCount && playerPos != null) {
            this.knownOreLocations.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(playerPos)));
            if (this.stickyTarget != null && !this.stickyTargetIsDrop
                    && this.knownOreLocations.contains(this.stickyTarget)) {
                List<BlockPos> kept = new ArrayList<>(this.maxOreLocationsCount);
                kept.add(this.stickyTarget);
                for (BlockPos p : this.knownOreLocations) {
                    if (kept.size() >= this.maxOreLocationsCount) {
                        break;
                    }
                    if (!p.equals(this.stickyTarget)) {
                        kept.add(p);
                    }
                }
                this.knownOreLocations.clear();
                this.knownOreLocations.addAll(kept);
            } else {
                while (this.knownOreLocations.size() > this.maxOreLocationsCount) {
                    this.knownOreLocations.remove(this.knownOreLocations.size() - 1);
                }
            }
        }
    }

    /**
     * 单目标就近 + 粘滞：已选目标仍有效就保持不变；否则掉落物优先选最近物品实体，
     * 矿石按「XZ 容差带内优先更高 Y、同高度再比 XZ 距离」选取（容差见 {@link MineConfig#targetToleranceXZ}）。
     */
    private void ensureStickyTarget(BlockPos playerPos) {
        if (this.stickyTarget != null) {
            boolean valid = this.stickyTargetIsDrop
                    ? (this.knownDropLocations.contains(this.stickyTarget)
                            || this.anticipatedDrops.containsKey(this.stickyTarget))
                    : this.knownOreLocations.contains(this.stickyTarget);
            if (valid && !this.blacklisted.contains(this.stickyTarget.asLong())) {
                return;
            }
            this.stickyTarget = null;
            this.stickyTargetIsDrop = false;
        }
        // 掉落物优先：走到物品所在格即可拾取，避免被远处矿石带走而丢下掉落物
        BlockPos bestDrop = null;
        double bestDropDist = Double.MAX_VALUE;
        for (BlockPos p : this.knownDropLocations) {
            if (this.blacklisted.contains(p.asLong())) {
                continue;
            }
            double d = playerPos == null ? 0.0D : p.getSquaredDistance(playerPos);
            if (bestDrop == null || d < bestDropDist) {
                bestDropDist = d;
                bestDrop = p;
            }
        }
        for (BlockPos p : this.anticipatedDrops.keySet()) {
            if (this.blacklisted.contains(p.asLong()) || this.knownDropLocations.contains(p)) {
                continue;
            }
            double d = playerPos == null ? 0.0D : p.getSquaredDistance(playerPos);
            if (bestDrop == null || d < bestDropDist) {
                bestDropDist = d;
                bestDrop = p;
            }
        }
        if (bestDrop != null) {
            this.stickyTarget = bestDrop.toImmutable();
            this.stickyTargetIsDrop = true;
            return;
        }
        // 矿石：先找最近的水平距离，容差带内取 Y 最高的，同高度再比水平距离/垂直距离
        BlockPos best = null;
        double bestScoreXZ = Double.MAX_VALUE;
        int bestY = Integer.MIN_VALUE;
        double bestDist3 = Double.MAX_VALUE;
        double minXZ = Double.MAX_VALUE;
        for (BlockPos p : this.knownOreLocations) {
            if (this.blacklisted.contains(p.asLong())) {
                continue;
            }
            if (playerPos == null) {
                minXZ = 0.0D;
                break;
            }
            double dx = p.getX() - playerPos.getX();
            double dz = p.getZ() - playerPos.getZ();
            double d = Math.hypot(dx, dz);
            if (d < minXZ) {
                minXZ = d;
            }
        }
        if (!Double.isFinite(minXZ)) {
            minXZ = 0.0D;
        }
        double limitXZ = minXZ + Math.max(0, MineConfig.targetToleranceXZ);
        for (BlockPos p : this.knownOreLocations) {
            if (this.blacklisted.contains(p.asLong())) {
                continue;
            }
            double xz;
            double dist3;
            if (playerPos == null) {
                xz = 0.0D;
                dist3 = 0.0D;
            } else {
                xz = Math.hypot(p.getX() - playerPos.getX(), p.getZ() - playerPos.getZ());
                dist3 = p.getSquaredDistance(playerPos);
            }
            if (xz > limitXZ + 1.0E-6D) {
                continue;
            }
            if (best == null
                    || p.getY() > bestY
                    || (p.getY() == bestY && xz < bestScoreXZ - 1.0E-6D)
                    || (p.getY() == bestY && Math.abs(xz - bestScoreXZ) <= 1.0E-6D && dist3 < bestDist3)) {
                best = p;
                bestY = p.getY();
                bestScoreXZ = xz;
                bestDist3 = dist3;
            }
        }
        if (best != null) {
            this.stickyTarget = best.toImmutable();
            this.stickyTargetIsDrop = false;
        }
    }

    private void refreshDropLocations(ClientWorld world) {
        this.knownDropLocations.clear();
        if (!this.collectDrops || !this.scanDroppedItems || this.area == null) {
            return;
        }
        Box box = new Box(
                this.area.minX() - 4, this.area.minY() - 4, this.area.minZ() - 4,
                this.area.maxX() + 5, this.area.maxY() + 5, this.area.maxZ() + 5);
        List<ItemEntity> items = world.getEntitiesByClass(ItemEntity.class, box, item -> {
            if (item == null || !item.isAlive()) {
                return false;
            }
            ItemStack stack = item.getStack();
            return !stack.isEmpty() && this.filter.matchesDrop(stack);
        });
        for (ItemEntity item : items) {
            BlockPos pos = item.getBlockPos();
            if (this.blacklisted.contains(pos.asLong())) {
                continue;
            }
            if (!this.knownDropLocations.contains(pos)) {
                this.knownDropLocations.add(pos.toImmutable());
            }
        }
    }

    private void tickShaftMining(MinecraftClient client, ClientPlayerEntity player, ClientWorld world,
                                 boolean isSafeToCancel) {
        BlockPos target = findShaftTarget(world, player);
        if (target == null) {
            if (this.shaftMining || this.shaftTarget != null) {
                cancelAction();
            }
            return;
        }
        if (this.shaftTarget == null || !this.shaftTarget.equals(target)) {
            this.shaftTarget = target;
            this.shaftUnreachableTicks = 0;
        }
        if (!isSafeToCancel || !player.isOnGround()) {
            if (this.shaftMining) {
                this.breaker.reset();
                this.shaftMining = false;
                this.note = "等待安全位置";
            }
            return;
        }
        InputArbiter.setMovement(0.0F, 0.0F);
        InputArbiter.setSprinting(false);
        BlockBreaker.Result result = this.breaker.tick(client, player, target);
        switch (result) {
            case BROKEN -> {
                notifyBlockChanged(world, target);
                this.shaftMining = false;
                this.shaftTarget = null;
                this.shaftUnreachableTicks = 0;
                this.note = "目标已破坏";
            }
            case AIMING -> {
                this.shaftMining = true;
                this.shaftUnreachableTicks++;
                this.note = "瞄准目标";
                if (this.shaftUnreachableTicks > MAX_UNREACHABLE_TICKS) {
                    markTargetFailed(target, "瞄准超时，跳过");
                }
            }
            case ATTACKING -> {
                this.shaftMining = true;
                this.shaftUnreachableTicks = 0;
                this.note = "挖掘中";
            }
            case OUT_OF_REACH -> {
                this.shaftMining = false;
                this.shaftUnreachableTicks++;
                this.note = "等待可挖掘角度";
                if (this.shaftUnreachableTicks > MAX_UNREACHABLE_TICKS) {
                    markTargetFailed(target, "看不到目标，跳过");
                }
            }
            case TIMEOUT -> markTargetFailed(target, "挖掘超时，跳过");
            case NO_WORLD -> {
            }
        }
    }

    private BlockPos findShaftTarget(ClientWorld world, ClientPlayerEntity player) {
        // 只对当前粘滞矿石执行同列竖挖，且仅限正上方 1~2 格（对应 GoalThreeBlocks 目标带），
        // 避免路过其他矿石列时被意外暂停移动。
        if (this.stickyTarget == null || this.stickyTargetIsDrop) {
            return null;
        }
        BlockPos p = this.stickyTarget;
        if (this.blacklisted.contains(p.asLong())) {
            return null;
        }
        BlockPos feet = player.getBlockPos();
        if (p.getX() != feet.getX() || p.getZ() != feet.getZ()) {
            return null;
        }
        int dy = p.getY() - feet.getY();
        if (dy < 0 || dy > MAX_SHAFT_ABOVE) {
            return null;
        }
        if (world.getBlockState(p).isAir()) {
            return null;
        }
        return p;
    }

    private void markTargetFailed(BlockPos pos, String reason) {
        if (pos == null) {
            return;
        }
        this.blacklisted.add(pos.asLong());
        this.knownOreLocations.remove(pos);
        this.knownDropLocations.remove(pos);
        this.anticipatedDrops.remove(pos);
        if (pos.equals(this.stickyTarget)) {
            this.stickyTarget = null;
            this.stickyTargetIsDrop = false;
        }
        this.failures++;
        this.note = reason;
        this.breaker.reset();
        this.shaftMining = false;
        this.shaftTarget = null;
        this.shaftUnreachableTicks = 0;
    }

    // ---------------------------------------------------------------- 目标合成

    /**
     * 把已知目标合成为本 tick 的寻路目标；无目标且扫描完成时返回 {@code null} 并把会话标记为结束。
     */
    public Goal updateGoal(BlockPos playerPos) {
        if (this.state != State.ACTIVE || this.world == null) {
            return null;
        }
        if (!hasPendingWork() && this.scannerDone) {
            this.state = State.DONE;
            this.note = this.failures > 0 ? "挖掘结束（失败 " + this.failures + " 次）" : "挖掘完成";
            return null;
        }
        ensureStickyTarget(playerPos);
        if (this.stickyTarget != null) {
            if (this.stickyTargetIsDrop) {
                return new GoalNear(this.stickyTarget.getX(), this.stickyTarget.getY(), this.stickyTarget.getZ(),
                        DROP_GOAL_RADIUS);
            }
            return coalesce(this.stickyTarget, this.world);
        }
        if (this.scannerDone) {
            this.state = State.DONE;
            this.note = this.failures > 0 ? "挖掘结束（失败 " + this.failures + " 次）" : "挖掘完成";
            return null;
        }
        if (playerPos != null) {
            return new GoalNear(playerPos.getX(), playerPos.getY(), playerPos.getZ(), 0.5D);
        }
        return null;
    }

    /** Baritone {@code MineProcess.coalesce}：把矿点合并为竖向目标列。 */
    private Goal coalesce(BlockPos loc, ClientWorld world) {
        boolean assumeVerticalShaftMine = !(stateAt(world, loc.up()).getBlock() instanceof FallingBlock);
        if (!this.forceInternalMining) {
            return assumeVerticalShaftMine ? new GoalThreeBlocks(loc) : new GoalTwoBlocks(loc);
        }
        boolean upwardGoal = internalMiningGoal(loc.up(), world);
        boolean downwardGoal = internalMiningGoal(loc.down(), world);
        boolean doubleDownwardGoal = internalMiningGoal(loc.down(2), world);
        if (upwardGoal == downwardGoal) {
            if (doubleDownwardGoal && assumeVerticalShaftMine) {
                return new GoalThreeBlocks(loc);
            }
            return new GoalTwoBlocks(loc);
        }
        if (upwardGoal) {
            return new GoalBlock(loc.getX(), loc.getY(), loc.getZ());
        }
        if (doubleDownwardGoal && assumeVerticalShaftMine) {
            return new GoalTwoBlocks(loc.down());
        }
        return new GoalBlock(loc.getX(), loc.getY() - 1, loc.getZ());
    }

    private boolean internalMiningGoal(BlockPos pos, ClientWorld world) {
        if (this.knownOreLocations.contains(pos) || this.knownDropLocations.contains(pos)) {
            return true;
        }
        BlockState state = stateAt(world, pos);
        if (state.isAir()) {
            return true; // Baritone internalMiningAirException（默认开启）
        }
        return this.filter.matches(world, pos, state) && MineRules.plausibleToBreak(world, pos);
    }

    private static BlockState stateAt(ClientWorld world, BlockPos pos) {
        if (world == null || pos == null || !world.isInBuildLimit(pos)) {
            return net.minecraft.block.Blocks.AIR.getDefaultState();
        }
        return world.getBlockState(pos);
    }

    // ---------------------------------------------------------------- 失败处理

    /** 寻路计算失败（目标不可达）：按 Baritone 语义拉黑最近目标并继续。 */
    public void onPathFailed(BlockPos playerPos) {
        if (this.state != State.ACTIVE) {
            return;
        }
        cancelAction();
        if (!this.blacklistClosestOnFailure) {
            this.state = State.DONE;
            this.note = "无法到达目标，结束挖掘";
            return;
        }
        if (this.stickyTarget != null && !this.blacklisted.contains(this.stickyTarget.asLong())) {
            BlockPos sticky = this.stickyTarget;
            this.blacklisted.add(sticky.asLong());
            this.knownOreLocations.remove(sticky);
            this.knownDropLocations.remove(sticky);
            this.anticipatedDrops.remove(sticky);
            this.stickyTarget = null;
            this.stickyTargetIsDrop = false;
            this.failures++;
            this.note = "无法到达，跳过目标";
            return;
        }
        BlockPos closest = null;
        double bestDist = Double.MAX_VALUE;
        if (playerPos != null) {
            for (BlockPos p : this.knownOreLocations) {
                double d = p.getSquaredDistance(playerPos);
                if (d < bestDist) {
                    bestDist = d;
                    closest = p;
                }
            }
            for (BlockPos p : this.knownDropLocations) {
                double d = p.getSquaredDistance(playerPos);
                if (d < bestDist) {
                    bestDist = d;
                    closest = p;
                }
            }
        }
        if (closest != null) {
            this.blacklisted.add(closest.asLong());
            this.knownOreLocations.remove(closest);
            this.knownDropLocations.remove(closest);
            this.failures++;
            this.note = "无法到达，跳过目标";
        } else if (this.scannerDone) {
            this.state = State.DONE;
            this.note = "无可达目标，结束挖掘";
        } else {
            this.note = "路径计算失败，等待扫描";
        }
    }

    /** 到达当前目标（站定）时由 PathController 调用；实际挖掘动作已由 tickSession 驱动。 */
    public void onArrivedAtGoal(MinecraftClient client, ClientPlayerEntity player) {
        if (this.state != State.ACTIVE) {
            return;
        }
        if (!this.shaftMining) {
            this.note = this.knownOreLocations.isEmpty()
                    ? (this.scannerDone ? "寻找下一个目标..." : "扫描区域...")
                    : "到达目标";
        }
    }

    private static void notifyBlockChanged(ClientWorld world, BlockPos pos) {
        if (world == null || pos == null) {
            return;
        }
        try {
            ConfluxMapIntegration.markBlockChanged(world, pos);
        } catch (RuntimeException ignored) {
        }
        try {
            WorldCacheService.getInstance().markBlockChanged(pos.getX(), pos.getY(), pos.getZ());
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- 查询

    public Progress getProgress() {
        BlockPos targetBlock = currentTargetBlock();
        BlockPos targetDrop = currentTargetDrop();
        return new Progress(
                this.state == State.ACTIVE,
                this.state == State.DONE,
                this.state,
                this.area,
                !this.scannerDone,
                scanProgress(),
                this.discovered,
                this.mined,
                this.knownOreLocations.size() + this.knownDropLocations.size(),
                this.failures,
                targetBlock,
                targetDrop,
                this.note);
    }

    private BlockPos currentTargetBlock() {
        if (this.shaftTarget != null) {
            return this.shaftTarget;
        }
        if (this.stickyTarget != null && !this.stickyTargetIsDrop) {
            return this.stickyTarget;
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos ref = this.lastPlayerPos;
        for (BlockPos p : this.knownOreLocations) {
            if (ref == null) {
                return p;
            }
            double d = p.getSquaredDistance(ref);
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    private BlockPos currentTargetDrop() {
        if (this.stickyTarget != null && this.stickyTargetIsDrop) {
            return this.stickyTarget;
        }
        if (!this.knownDropLocations.isEmpty()) {
            return this.knownDropLocations.get(0);
        }
        for (BlockPos p : this.anticipatedDrops.keySet()) {
            return p;
        }
        return null;
    }

    /** 当前扫描到的候选目标（只读，供世界渲染/调试展示）。 */
    public List<BlockPos> candidateBlocks() {
        List<BlockPos> out = new ArrayList<>(this.knownOreLocations.size() + this.knownDropLocations.size() + 1);
        out.addAll(this.knownOreLocations);
        for (BlockPos drop : this.knownDropLocations) {
            if (!out.contains(drop)) {
                out.add(drop);
            }
        }
        if (this.shaftTarget != null && !out.contains(this.shaftTarget)) {
            out.add(this.shaftTarget);
        }
        return Collections.unmodifiableList(out);
    }

    public double scanProgress() {
        if (this.scanner == null) {
            return 1.0D;
        }
        return this.scanner.progress();
    }

    public int mined() {
        return this.mined;
    }

    public int discovered() {
        return this.discovered;
    }

    public String statusText() {
        if (this.state == State.IDLE) {
            return "";
        }
        if (this.state == State.DONE) {
            return this.note + " · 已挖 " + this.mined + " 个";
        }
        if (this.shaftMining && this.shaftTarget != null) {
            String prefix = this.note == null || this.note.isEmpty() ? "挖掘中" : this.note;
            return prefix + " " + shortPos(this.shaftTarget) + " · 已挖 " + this.mined;
        }
        if (!this.knownDropLocations.isEmpty()) {
            return (this.note == null || this.note.isEmpty() ? "拾取掉落物" : this.note)
                    + " " + shortPos(this.knownDropLocations.get(0)) + " · 已挖 " + this.mined;
        }
        if (!this.anticipatedDrops.isEmpty()) {
            return "等待掉落物 · 已挖 " + this.mined;
        }
        if (!this.knownOreLocations.isEmpty()) {
            String prefix = this.note == null || this.note.isEmpty() ? "前往目标" : this.note;
            return prefix + " · 已挖 " + this.mined + " / 发现 " + this.discovered;
        }
        return "扫描区域 " + Math.round(scanProgress() * 100.0D) + "% · 已挖 " + this.mined
                + " · 发现 " + this.discovered;
    }

    public String displayName() {
        if (this.state == State.IDLE) {
            return "区域挖掘（未激活）";
        }
        if (this.state == State.DONE) {
            return "区域挖掘结束（已挖 " + this.mined + " 个）";
        }
        return "区域挖掘（已挖 " + this.mined + " / 发现 " + this.discovered
                + " · 扫描 " + Math.round(scanProgress() * 100.0D) + "%）";
    }

    private static String shortPos(BlockPos p) {
        return p == null ? "-" : "(" + p.getX() + "," + p.getY() + "," + p.getZ() + ")";
    }
}
