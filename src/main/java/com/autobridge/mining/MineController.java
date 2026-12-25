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

import com.autobridge.config.PathingConfig;
import com.autobridge.core.BlockBreaker;
import com.autobridge.core.InputArbiter;
import com.autobridge.map.AbridgeMapIntegration;
import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalComposite;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalThreeBlocks;
import com.autobridge.path.model.GoalTwoBlocks;
import com.autobridge.path.world.WorldCacheService;
import com.autobridge.util.Log;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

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
    /**
     * 资源类目标（圆石/原木/甘蔗/竹子/沙子）只需走到可及范围内即可直接破坏。
     * 半径必须只包含“同层正交相邻（曼哈顿距离 1）”：这样执行器会走到目标旁边并清掉挡路的树叶/方块，
     * 保证目标至少有一面直接可见可瞄准。之前 2.5 格会停在斜对角/隔着一层树叶的位置，
     * 随后 25 tick 看不到目标就把原木跳过（表现为原地愣住并漏矿）。
     */
    private static final double REACH_MINING_GOAL_RADIUS = 1.0D;
    private static final int MAX_UNREACHABLE_TICKS = 25;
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
    private int allowOnlyExposedOresDistance = 1;
    private boolean forceInternalMining = true;
    private boolean internalMiningAirException = true;
    private int minYLevelWhileMining = 0;
    private int maxYLevelWhileMining = 2031;

    private MineScanner scanner;
    private boolean scannerDone;
    private boolean oreListTrimmed;
    private int ticksSinceScannerDone;

    private final List<BlockPos> knownOreLocations = new ArrayList<>();
    private final List<BlockPos> knownDropLocations = new ArrayList<>();
    private final Set<Long> blacklisted = new HashSet<>();
    /** 本会话曾经发现过的矿点（用于 discovered 统计，列表裁剪后不重复计数）。 */
    private final Set<Long> discoveredEver = new HashSet<>();
    private final Map<BlockPos, Long> anticipatedDrops = new HashMap<>();
    /** 上方有坠落柱、不能直接竖挖的矿点：coalesce 时改走侧向 GoalBlock（Baritone fallsOnShaft）。 */
    private final Set<Long> fallsOnShaft = new HashSet<>();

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
        this.allowOnlyExposedOresDistance = MineConfig.allowOnlyExposedOresDistance;
        this.forceInternalMining = MineConfig.forceInternalMining;
        this.internalMiningAirException = MineConfig.internalMiningAirException;
        this.minYLevelWhileMining = MineConfig.minYLevelWhileMining;
        this.maxYLevelWhileMining = MineConfig.maxYLevelWhileMining;
        this.scanner = new MineScanner(area, filter, this.maxOreLocationsCount);
        this.scannerDone = false;
        this.oreListTrimmed = false;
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
        this.oreListTrimmed = false;
        this.ticksSinceScannerDone = 0;
        this.knownOreLocations.clear();
        this.knownDropLocations.clear();
        this.blacklisted.clear();
        this.discoveredEver.clear();
        this.anticipatedDrops.clear();
        this.fallsOnShaft.clear();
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
        BlockPos playerPosNow = player.getBlockPos();
        this.lastPlayerPos = playerPosNow;
        if (this.scanner != null) {
            this.scanner.setOrigin(playerPosNow);
        }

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
                boolean unloadedPending = this.scanner.hasSkippedUnloaded();
                if (this.goalUpdateInterval > 0 && this.ticksSinceScannerDone >= this.goalUpdateInterval
                        && (hasPendingWork() || this.oreListTrimmed || unloadedPending)) {
                    this.scanner.reset();
                    this.scannerDone = false;
                    this.oreListTrimmed = false;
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

        // 6) 完成判定：扫描完成、没有待处理目标、且上一轮扫描没有因为 maxOreLocationsCount 截断
        //    丢失的矿点（截断时需要再扫一轮把被裁掉的远处矿点找回来）。
        if (this.state == State.ACTIVE && this.scannerDone && !hasPendingWork()
                && !this.shaftMining && !this.oreListTrimmed
                && (this.scanner == null || !this.scanner.hasSkippedUnloaded())) {
            this.state = State.DONE;
            this.note = this.failures > 0 ? "挖掘结束（失败 " + this.failures + " 次）" : "挖掘完成";
        }
    }

    private boolean hasPendingWork() {
        return !this.knownOreLocations.isEmpty() || !this.knownDropLocations.isEmpty()
                || !this.anticipatedDrops.isEmpty();
    }

    private boolean yInMiningRange(ClientWorld world, BlockPos pos) {
        if (world == null || pos == null) {
            return false;
        }
        int minY = world.getBottomY() + this.minYLevelWhileMining;
        return pos.getY() >= minY && pos.getY() <= this.maxYLevelWhileMining;
    }

    private void addKnownOre(ClientWorld world, BlockPos pos) {
        if (pos == null || this.area == null || !this.area.contains(pos)) {
            return;
        }
        if (this.blacklisted.contains(pos.asLong()) || this.knownOreLocations.contains(pos)) {
            return;
        }
        if (!this.yInMiningRange(world, pos)) {
            return;
        }
        if (this.allowOnlyExposedOres
                && !MineRules.isNextToAir(world, pos, this.allowOnlyExposedOresDistance)) {
            return;
        }
        BlockPos immutable = pos.toImmutable();
        this.knownOreLocations.add(immutable);
        if (this.discoveredEver.add(immutable.asLong())) {
            this.discovered++;
        }
    }

    /**
     * 对齐 Baritone {@code MineProcess.prune}：去重、校验已加载区块代码、移除黑名单/越界/
     * 不再可挖/不再暴露的矿点，按玩家距离排序并截断到 {@code maxOreLocationsCount}；
     * 同时清理已被附近可挖矿点覆盖的掉落物目标。
     */
    private void pruneKnownOres(ClientWorld world, BlockPos playerPos) {
        if (this.knownOreLocations.isEmpty()) {
            this.knownDropLocations.removeIf(p -> this.blacklisted.contains(p.asLong()));
            return;
        }
        Iterator<BlockPos> it = this.knownOreLocations.iterator();
        while (it.hasNext()) {
            BlockPos p = it.next();
            if (this.blacklisted.contains(p.asLong()) || (this.area != null && !this.area.contains(p))
                    || !this.yInMiningRange(world, p)) {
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
                    if (this.collectDrops && this.scanDroppedItems && this.dropLoiterDurationMs > 0L) {
                        this.anticipatedDrops.put(p.toImmutable(), System.currentTimeMillis() + this.dropLoiterDurationMs);
                    }
                }
                it.remove();
            } else if (this.allowOnlyExposedOres
                    && !MineRules.isNextToAir(world, p, this.allowOnlyExposedOresDistance)) {
                it.remove();
            }
        }
        // 掉落物与附近仍可挖的矿点重叠时优先挖矿（Baritone prune 的 dropped 去重语义）。
        this.knownDropLocations.removeIf(drop -> {
            if (this.blacklisted.contains(drop.asLong()) || !this.yInMiningRange(world, drop)) {
                return true;
            }
            for (BlockPos ore : this.knownOreLocations) {
                if (ore.getSquaredDistance(drop) <= 9.0D
                        && this.filter.matches(world, ore, world.getBlockState(ore))
                        && MineRules.plausibleToBreak(world, ore)) {
                    return true;
                }
            }
            return false;
        });
        if (playerPos != null) {
            this.knownDropLocations.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(playerPos)));
        }
        while (this.knownDropLocations.size() > this.maxOreLocationsCount) {
            this.knownDropLocations.remove(this.knownDropLocations.size() - 1);
        }
        if (playerPos != null) {
            this.knownOreLocations.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(playerPos)));
        }
        if (this.knownOreLocations.size() > this.maxOreLocationsCount) {
            this.oreListTrimmed = true;
        }
        while (this.knownOreLocations.size() > this.maxOreLocationsCount) {
            this.knownOreLocations.remove(this.knownOreLocations.size() - 1);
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
            case CANNOT_BREAK -> markTargetFailed(target, "当前游戏模式无法破坏该方块");
            case NO_WORLD -> {
            }
        }
    }

    private BlockPos findShaftTarget(ClientWorld world, ClientPlayerEntity player) {
        if (world == null || player == null) {
            return null;
        }
        BlockPos feet = player.getBlockPos();
        Vec3d eye = player.getEyePos();
        double reach = Math.max(2.5D, player.getBlockInteractionRange() - 0.6D);
        double reachSq = reach * reach;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : this.knownOreLocations) {
            if (this.blacklisted.contains(p.asLong()) || !world.isInBuildLimit(p)) {
                continue;
            }
            BlockState state = world.getBlockState(p);
            if (state.isAir()) {
                continue;
            }
            if (!MineRules.safeToMineFromBelow(world, p, feet)) {
                this.fallsOnShaft.add(p.asLong());
                continue;
            }
            Vec3d center = new Vec3d(p.getX() + 0.5D, p.getY() + 0.5D, p.getZ() + 0.5D);
            double eyeDistSq = eye.squaredDistanceTo(center);
            if (eyeDistSq > reachSq) {
                continue;
            }
            if (this.filter != null && this.filter.isReachResource(state)) {
                // 资源类目标不要求同列竖挖：走到交互距离内后由 BlockBreaker 直接破坏
                if (best == null || eyeDistSq < bestDist) {
                    best = p;
                    bestDist = eyeDistSq;
                }
                continue;
            }
            // Baritone 竖挖快捷：同列、脚位及以上、安全的矿石直接抬头挖掉（不要求先走到矿点）
            if (p.getX() != feet.getX() || p.getZ() != feet.getZ() || p.getY() < feet.getY()) {
                continue;
            }
            double shaftDist = p.getSquaredDistance(feet.up());
            if (best == null || shaftDist < bestDist) {
                best = p;
                bestDist = shaftDist;
            }
        }
        return best;
    }

    private void markTargetFailed(BlockPos pos, String reason) {
        if (pos == null) {
            return;
        }
        this.blacklisted.add(pos.asLong());
        this.knownOreLocations.remove(pos);
        this.knownDropLocations.remove(pos);
        this.anticipatedDrops.remove(pos);
        this.failures++;
        this.note = reason;
        if (PathingConfig.debugPathPlan) {
            Log.LOGGER.info("[Mining] target failed pos={} reason={} knownOres={}",
                    shortPos(pos), reason, this.knownOreLocations.size());
        }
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
        // 对齐 Baritone MineProcess.updateGoal：把所有已知矿点/掉落物各自 coalesce 成目标，
        // 统一放进 GoalComposite，由 A* 根据真实路径代价选择最近/最易到达的目标，而不是
        // 先按欧氏距离硬选一个“粘滞目标”。
        List<TargetGoal> targets = new ArrayList<>();
        for (BlockPos drop : this.knownDropLocations) {
            if (this.blacklisted.contains(drop.asLong())) {
                continue;
            }
            targets.add(new TargetGoal(drop, new GoalNear(drop.getX(), drop.getY(), drop.getZ(),
                    DROP_GOAL_RADIUS)));
        }
        if (this.scanDroppedItems && this.collectDrops) {
            for (BlockPos drop : this.anticipatedDrops.keySet()) {
                if (this.blacklisted.contains(drop.asLong()) || this.knownDropLocations.contains(drop)) {
                    continue;
                }
                targets.add(new TargetGoal(drop, new GoalNear(drop.getX(), drop.getY(), drop.getZ(),
                        DROP_GOAL_RADIUS)));
            }
        }
        for (BlockPos ore : this.knownOreLocations) {
            if (this.blacklisted.contains(ore.asLong())) {
                continue;
            }
            BlockState targetState = stateAt(this.world, ore);
            if (this.filter != null && this.filter.isReachResource(targetState)) {
                targets.add(new TargetGoal(ore, new GoalNear(ore.getX(), ore.getY(), ore.getZ(),
                        REACH_MINING_GOAL_RADIUS)));
            } else {
                targets.add(new TargetGoal(ore, coalesce(ore, this.world)));
            }
        }
        if (!targets.isEmpty()) {
            if (playerPos != null) {
                targets.sort(Comparator.comparingDouble(t -> t.pos().getSquaredDistance(playerPos)));
            }
            Goal[] goals = new Goal[targets.size()];
            for (int i = 0; i < targets.size(); i++) {
                goals[i] = targets.get(i).goal();
            }
            return new GoalComposite(goals);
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

    private record TargetGoal(BlockPos pos, Goal goal) {
    }

    /** Baritone {@code MineProcess.coalesce}：把矿点合并为竖向目标列。 */
    private Goal coalesce(BlockPos loc, ClientWorld world) {
        if (this.fallsOnShaft.contains(loc.asLong())) {
            // 处在它下面会吃到上方坠落柱：改从侧面进入矿点，路径会为上方沙/砂砾计费
            return new GoalBlock(loc.getX(), loc.getY(), loc.getZ());
        }
        boolean assumeVerticalShaftMine = !MineRules.isFalling(stateAt(world, loc.up()));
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
        if (this.knownOreLocations.contains(pos) || this.knownDropLocations.contains(pos)
                || this.anticipatedDrops.containsKey(pos)) {
            return true;
        }
        BlockState state = stateAt(world, pos);
        if (state.isAir()) {
            return this.internalMiningAirException; // Baritone internalMiningAirException（默认开启）
        }
        return this.filter.matches(world, pos, state);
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
        BlockPos closest = null;
        double bestDist = Double.MAX_VALUE;
        if (playerPos != null) {
            for (BlockPos p : this.knownOreLocations) {
                if (this.blacklisted.contains(p.asLong())) {
                    continue;
                }
                double d = p.getSquaredDistance(playerPos);
                if (d < bestDist) {
                    bestDist = d;
                    closest = p;
                }
            }
            for (BlockPos p : this.knownDropLocations) {
                if (this.blacklisted.contains(p.asLong())) {
                    continue;
                }
                double d = p.getSquaredDistance(playerPos);
                if (d < bestDist) {
                    bestDist = d;
                    closest = p;
                }
            }
            for (BlockPos p : this.anticipatedDrops.keySet()) {
                if (this.blacklisted.contains(p.asLong())) {
                    continue;
                }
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
            this.anticipatedDrops.remove(closest);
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
            AbridgeMapIntegration.markBlockChanged(world, pos);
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
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos ref = this.lastPlayerPos;
        for (BlockPos p : this.knownDropLocations) {
            if (ref == null) {
                return p;
            }
            double d = p.getSquaredDistance(ref);
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        if (best != null) {
            return best;
        }
        for (BlockPos p : this.anticipatedDrops.keySet()) {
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
