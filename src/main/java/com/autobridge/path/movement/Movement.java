package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;

import com.autobridge.config.PathingConfig;
import com.autobridge.core.BlockBreaker;
import com.autobridge.core.BridgeAim;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.LedgeClamp;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.state.property.Properties;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * 路径上的一条移动边（src -> dest），对应 Baritone/Soprano 的 Movement 本体。
 *
 * <p>搜索阶段不创建它：A* 只通过 {@link Moves} + {@link MutableMoveResult} 为每条候选边定价，
 * 避免热路径对象分配。路径确定后，为最终路径的每条边实例化一个 Movement，由执行器按
 * {@code pathIndex - 1} 复用。
 *
 * <p>执行阶段每个 Movement 持有自己的 {@link MovementState}（状态机 + 目标旋转 + 失败信息），
 * {@link PathExecutor} 每 tick 调用 {@link #tick(MoveContext)}，并根据返回的 {@link MovementStatus}
 * 推进路径或触发重算。共享的清障/放置/挖掘/瞄准逻辑放在本基类作为受保护助手，具体移动类型
 * （游泳/下落/跑酷/攀爬/搭桥/立柱等）在各自子类中实现。
 */
public abstract class Movement {

    // ---------------------------------------------------------------- 共享常量（放置 / 开门）

    protected static final int PLACE_TIMEOUT_TICKS = 160;
    protected static final int BREAK_OUT_OF_REACH_GRACE_TICKS = 20;

    /** 放置前的瞄准容差（度）。 */
    private static final float PLACE_AIM_TOLERANCE_DEG = 5.0F;

    protected static final Direction[] HORIZONTALS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /** 可贴靠锚点的方向（对齐 Baritone {@code HORIZONTALS_BUT_ALSO_DOWN}，不含 UP）。 */
    private static final Direction[] ANCHOR_DIRECTIONS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN};

    /** 瞄准时「向前合并多少个节点」。 */
    protected static final int AIM_MERGE_NODES = 3;

    /** 起点节点（脚所在格）。 */
    public final BlockPos from;

    /** 终点节点（脚所在格）。 */
    public final BlockPos to;

    /** 移动类型（用于前瞻/疾跑/诊断；执行器按子类分派）。 */
    public final PathMoveType type;

    /** 搜索/合成阶段缓存的边代价（tick，含 A* 偏好惩罚）；NaN 表示尚未写入。 */
    private double cost = Double.NaN;

    /** 本移动的持久执行状态（跨 tick 保留，直到 reset/换边）。 */
    private final MovementState currentState = new MovementState();

    /** 每条边独立的游泳卡住检测（Soprano SwimStall：窗口无进展→下潜→放弃重算）。 */
    private final SwimStallDetector swimStallDetector = new SwimStallDetector();

    /** 每条边独立的低顶盖水域入口限时器（Soprano LowRoof.Lip）。 */
    final LowRoof.Lip lowRoofLip = new LowRoof.Lip();

    /** 合法站位缓存（from/to 不变，可安全缓存）。 */
    private List<BlockPos> validPositions;

    protected Movement(BlockPos from, BlockPos to, PathMoveType type) {
        if (from == null || to == null) {
            throw new NullPointerException("from/to");
        }
        this.from = from.toImmutable();
        this.to = to.toImmutable();
        this.type = type == null ? PathMoveType.UNKNOWN : type;
    }

    // ---------------------------------------------------------------- 代价缓存 / 合法位置

    /** 读取已写入的代价；未写入属于内部错误，直接抛出。 */
    public double getCost() {
        if (!Double.isFinite(this.cost)) {
            throw new IllegalStateException("Movement cost not set: " + this);
        }
        return this.cost;
    }

    /** 未写入时返回 NaN，便于诊断/前瞻容错。 */
    public double getCostOrNaN() {
        return this.cost;
    }

    public boolean hasCost() {
        return Double.isFinite(this.cost);
    }

    /** 写入/覆盖代价缓存（Path 合成、搜索路径还原或执行前重算用）。 */
    public void overrideCost(double cost) {
        this.cost = cost;
    }

    /**
     * 实时重算代价（对齐 Soprano {@code Movement.calculateCost/getCost(context)}）。
     * 本模组的边代价由搜索阶段定价并通过 {@link #overrideCost(double)} 写入；默认
     * {@link #calculateCost(CalculationContext)} 返回 NaN，此时保留已有缓存。
     */
    protected double calculateCost(CalculationContext context) {
        return Double.NaN;
    }

    public double getCost(CalculationContext context) {
        if (!Double.isFinite(this.cost)) {
            double calculated = calculateCost(context);
            if (Double.isFinite(calculated)) {
                this.cost = calculated;
            }
        }
        return getCost();
    }

    public double recalculateCost(CalculationContext context) {
        double calculated = calculateCost(context);
        if (Double.isFinite(calculated)) {
            this.cost = calculated;
        }
        return this.cost;
    }

    public int dx() {
        return this.to.getX() - this.from.getX();
    }

    public int dy() {
        return this.to.getY() - this.from.getY();
    }

    public int dz() {
        return this.to.getZ() - this.from.getZ();
    }

    /** 该边允许玩家脚底出现的合法站位几何集合。 */
    public List<BlockPos> validPositions() {
        List<BlockPos> cached = this.validPositions;
        if (cached == null) {
            cached = MoveGeometry.validPositions(this.from, this.to);
            this.validPositions = cached;
        }
        return cached;
    }

    public List<BlockPos> getValidPositions() {
        return validPositions();
    }

    public boolean isValidPosition(BlockPos pos) {
        return pos != null && MoveGeometry.isPositionOnSegment(this.from, this.to, pos);
    }

    // ---------------------------------------------------------------- 生命周期 / 状态机

    public MovementState getState() {
        return this.currentState;
    }

    public MovementStatus getStatus() {
        return this.currentState.getStatus();
    }

    /** 重置本移动的跨 tick 状态（换边/新路径/重新执行时由执行器调用）。 */
    public void reset() {
        this.currentState.reset();
        this.swimStallDetector.reset();
        this.lowRoofLip.reset();
        this.onReset();
    }

    protected void onReset() {
    }

    /** 游泳卡住检测器（MovementSwim 使用；每条边独立状态）。 */
    SwimStallDetector swimStallDetector() {
        return this.swimStallDetector;
    }

    /**
     * 本 tick 的执行入口（由 {@link PathExecutor} 每 tick 对当前路径边调用一次）。
     * 返回本 tick 结束后的 {@link MovementStatus}。
     */
    public final MovementStatus tick(MoveContext ctx) {
        this.currentState.beginTick();
        this.updateState(ctx, this.currentState);
        return this.currentState.getStatus();
    }

    /**
     * 计算本 tick 的状态（对齐 Soprano {@code Movement.updateState}）。
     * 默认走通用地面移动流程（清障 → 支撑放置 → 水/下落 → 普通走/跳）。
     */
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }

    /** 现在取消/暂停/换路径是否安全（对齐 Baritone {@code Movement.safeToCancel}）。 */
    public boolean isSafeToCancel() {
        return isSafeToCancel(this.currentState);
    }

    protected boolean isSafeToCancel(MovementState state) {
        return true;
    }

    public boolean isTargetingBlock() {
        return this.currentState.getTarget().hasToForceRotations();
    }

    // ---------------------------------------------------------------- 失败记录 / 主机回调

    /** 记录本边失败并标记为 UNREACHABLE；由 PathExecutor 统一请求局部重算。 */
    protected MovementState fail(MoveContext ctx, MovementState state, String reason) {
        ctx.executor().recordMoveFailure(this.from, this.to);
        state.markFailureRecorded();
        return state.fail(reason);
    }

    /** 因世界变化导致的失效：不写入 FailedMoves，直接请求重算并标记为已处理。 */
    protected MovementState failNoRecord(MoveContext ctx, MovementState state, String reason) {
        state.fail(reason);
        state.markFailureHandled();
        ctx.host().requestReplan(reason);
        return state;
    }

    /**
     * 任务级失败：记录失败；建筑施工中“缺可放置方块/CANNOT_BREAK”等属于可恢复情况，
     * 交给宿主切换站位/目标（不终止整个 BUILD 任务）；其他任务保持原 stopTask 语义。
     */
    protected MovementState failTask(MoveContext ctx, MovementState state, String reason) {
        ctx.executor().recordMoveFailure(this.from, this.to);
        state.fail(reason);
        state.setStatus(MovementStatus.FAILED);
        state.markFailureRecorded();
        state.markFailureHandled();
        if (ctx.host().recoverFromMovementFailure(reason)) {
            return state;
        }
        ctx.host().stopTask(reason);
        return state;
    }

    protected MovementState success(MovementState state) {
        return state.setStatus(MovementStatus.SUCCESS);
    }

    // ---------------------------------------------------------------- 执行策略 / 配置开关

    static boolean allowSprint(CalculationContext context) {
        return context != null ? context.options().allowSprint() : PathingConfig.allowSprint;
    }

    static boolean allowSwimSprint(CalculationContext context) {
        return context != null ? context.options().allowSwimSprint() : PathingConfig.allowSwimSprint;
    }

    static boolean allowSwimming(CalculationContext context) {
        return context != null ? context.options().allowSwimming() : PathingConfig.allowSwimming;
    }

    /** 冻结的任务开门选项优先；没有上下文时才退回全局配置。 */
    static boolean allowOpenDoors(CalculationContext context) {
        return context != null ? context.allowOpenDoors() : PathingConfig.allowOpenDoors;
    }

    /** 冻结的任务岩浆块行走选项优先；没有上下文时才退回全局配置。 */
    static boolean allowWalkOnMagmaBlocks(CalculationContext context) {
        return context != null ? context.allowWalkOnMagmaBlocks() : PathingConfig.allowWalkOnMagmaBlocks;
    }

    /** 执行期可站立支撑判定：按冻结选项决定岩浆块是否可踩。 */
    static boolean canWalkOn(World world, BlockPos pos, CalculationContext context) {
        return world != null && pos != null
                && PathBlockRules.canWalkOn(world, pos, allowWalkOnMagmaBlocks(context));
    }

    /** 当前任务上下文决定是否允许放置（建筑档案可独立关闭放置权重，不受普通寻路配置影响）。 */
    static boolean allowPlace(CalculationContext context) {
        return context != null
                ? context.allowPlace() && context.weights().placeEnabled()
                : PathingConfig.allowPlace && PathingConfig.placeWeight > 0;
    }

    /** 当前任务冻结的保护格集合是否禁止破坏该坐标（与 Host 的实时保护取并集）。 */
    protected static boolean isProtectedCell(MoveContext ctx, BlockPos pos) {
        if (ctx == null || pos == null) {
            return false;
        }
        CalculationContext context = ctx.calculationContext();
        return context != null && context.isProtectedBlock(pos.getX(), pos.getY(), pos.getZ());
    }

    /** 当前任务冻结的禁放集合（Builder 蓝图目标格）是否禁止在该坐标放置。 */
    protected static boolean isPlaceBlockedCell(MoveContext ctx, BlockPos pos) {
        if (ctx == null || pos == null) {
            return false;
        }
        CalculationContext context = ctx.calculationContext();
        return context != null && context.isPlaceBlocked(pos.getX(), pos.getY(), pos.getZ());
    }

    /** 当前任务上下文决定是否允许跑酷/上升跑酷（建筑档案强制关闭）。 */
    static boolean allowParkour(CalculationContext context, boolean ascend) {
        if (context != null) {
            return context.options().allowParkour()
                    && context.weights().parkourEnabled()
                    && (!ascend || context.options().allowParkourAscend());
        }
        return PathingConfig.allowParkour && PathingConfig.parkourWeight > 0
                && (!ascend || PathingConfig.allowParkourAscend);
    }

    // ---------------------------------------------------------------- 通用流程

    /**
     * 标准移动流程（对齐原 {@code PathExecutor.tickDefaultMovement}）：
     * 清障 → 支撑放置 → 水中游泳 → 下落 → 普通地面移动。
     */
    protected MovementState updateStandardMovement(MoveContext ctx, MovementState state) {
        if (atDestination(ctx)) {
            return success(state);
        }
        if (tickCommonObstacles(ctx, state)) {
            return state;
        }
        if (tickSupportPlacement(ctx, state)) {
            return state;
        }
        BlockPos target = ctx.target;
        ClientPlayerEntity player = ctx.player;
        World world = ctx.world;
        BlockPos playerPos = ctx.playerPos;
        if (ctx.execution.lastPos == null || !ctx.execution.lastPos.equals(playerPos)) {
            ctx.execution.lastPos = playerPos;
        }
        BlockPos fromNode = ctx.fromNode();
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float dirX = 0.0F;
        float dirZ = 0.0F;
        if (horiz > 1.0E-4D) {
            dirX = (float) (dx / horiz);
            dirZ = (float) (dz / horiz);
        }
        boolean inWater = MoveGeometry.isPlayerInWater(world, player, playerPos);
        if (inWater && allowSwimming(ctx.calculationContext()) && SprintPlanner.canSprint(player)) {
            MovementSwim.tickSwim(this, ctx, state, ctx.prevNode, target, ctx.path, dx, dz, horiz, dirX, dirZ);
            return state;
        }
        if (MoveGeometry.isFallStep(fromNode, target)) {
            MovementFall.tickFall(this, ctx, state, ctx.prevNode, target, ctx.path);
            return state;
        }
        return tickGroundMovement(ctx, state);
    }

    /** 当前玩家是否已经满足该边的到达条件（落地/贴梯/水中同列）。 */
    protected static boolean atDestination(MoveContext ctx) {
        BlockPos node = ctx.target;
        BlockPos playerPos = ctx.playerPos;
        if (node == null || playerPos == null || !node.equals(playerPos)) {
            return false;
        }
        boolean climbNode = MoveGeometry.isClimbStep(ctx.world, ctx.prevNode, node);
        boolean groundNode = canWalkOn(ctx.world, node.down(), ctx.calculationContext());
        boolean waterNode = MoveGeometry.isWaterCell(ctx.world, node)
                || MoveGeometry.isWaterCell(ctx.world, node.up())
                || MoveGeometry.isWaterCell(ctx.world, node.down());
        boolean waterReached = waterNode
                && node.getX() == playerPos.getX() && node.getZ() == playerPos.getZ()
                && node.getY() == playerPos.getY()
                && MoveGeometry.isPlayerInWater(ctx.world, ctx.player, playerPos);
        boolean groundedArrival = node.equals(playerPos) && groundNode && ctx.player.isOnGround();
        boolean climbArrival = node.equals(playerPos) && climbNode;
        return groundedArrival || climbArrival || waterReached;
    }

    // ---------------------------------------------------------------- 清障（开门 / 挖掘）

    /**
     * 所有非攀爬移动共享的前置障碍处理：开门、挖掉脚/头挡路格、向下进低洞时挖入口头顶。
     *
     * @return true 表示本 tick 已处理（开门/挖掘已接管输入或已判失败），调用方应直接返回。
     */
    protected boolean tickCommonObstacles(MoveContext ctx, MovementState state) {
        World world = ctx.world;
        BlockPos playerPos = ctx.playerPos;
        BlockPos target = ctx.target;
        CalculationContext context = ctx.calculationContext();
        if (allowOpenDoors(context)) {
            BlockPos blockingDoor = findBlockingDoor(ctx);
            if (blockingDoor == null) {
                blockingDoor = findClosedGate(world, target);
            }
            if (blockingDoor != null) {
                tickOpenDoor(ctx, state, blockingDoor);
                return true;
            }
        }
        ctx.execution.openingDoorPos = null;
        ctx.execution.openingDoorTicks = 0;

        BlockPos blocked = findBlockedCell(world, target, playerPos, context);
        if (blocked != null) {
            if (PathBlockRules.canBreak(world, blocked)) {
                tickBreak(ctx, state, blocked);
            } else {
                fail(ctx, state, "无法破坏方块 " + MoveGeometry.shortPos(blocked));
            }
            return true;
        }

        BlockPos entryHeadroom = findEntryHeadroomBlocked(world, playerPos, target, context);
        if (entryHeadroom != null) {
            if (PathBlockRules.canBreak(world, entryHeadroom)) {
                tickBreak(ctx, state, entryHeadroom);
            } else {
                fail(ctx, state, "低洞入口受阻 " + MoveGeometry.shortPos(entryHeadroom));
            }
            return true;
        }
        return false;
    }

    protected static BlockPos findJumpHeadroomBlocked(World world, ClientPlayerEntity player,
                                                      BlockPos playerPos, BlockPos target) {
        return findJumpHeadroomBlocked(world, player, playerPos, target, null);
    }

    protected static BlockPos findJumpHeadroomBlocked(World world, ClientPlayerEntity player,
                                                      BlockPos playerPos, BlockPos target,
                                                      CalculationContext context) {
        if (target.getY() <= playerPos.getY()) {
            return null;
        }
        boolean allowDoors = allowOpenDoors(context);
        BlockPos[] checks;
        if (target.getX() != playerPos.getX() && target.getZ() != playerPos.getZ()) {
            checks = new BlockPos[]{
                    playerPos.up(2), target.up(),
                    new BlockPos(target.getX(), playerPos.getY() + 2, playerPos.getZ()),
                    new BlockPos(playerPos.getX(), playerPos.getY() + 2, target.getZ())
            };
        } else {
            checks = new BlockPos[]{
                    playerPos.up(2), target.up()
            };
        }
        for (BlockPos check : checks) {
            if (!PathBlockRules.canWalkThrough(world, check, allowDoors)) {
                return check;
            }
        }
        return null;
    }

    /**
     * 从较高地板向下 1 格进入洞穴时，目标列 y+2 的方块会挡住玩家的站立高度；
     * 返回需要挖开的方块，不需要挖返回 null。
     */
    protected static BlockPos findEntryHeadroomBlocked(World world, BlockPos playerPos, BlockPos target) {
        return findEntryHeadroomBlocked(world, playerPos, target, null);
    }

    protected static BlockPos findEntryHeadroomBlocked(World world, BlockPos playerPos, BlockPos target,
                                                       CalculationContext context) {
        if (target.getY() != playerPos.getY() - 1) {
            return null;
        }
        BlockPos headCell = target.up(2);
        if (PathBlockRules.canWalkThrough(world, headCell, allowOpenDoors(context))) {
            return null;
        }
        return headCell;
    }

    protected static BlockPos findBlockedCell(World world, BlockPos target, BlockPos playerPos) {
        return findBlockedCell(world, target, playerPos, null);
    }

    protected static BlockPos findBlockedCell(World world, BlockPos target, BlockPos playerPos,
                                              CalculationContext context) {
        BlockPos head = target.up();
        boolean allowDoors = allowOpenDoors(context);
        boolean descending = playerPos != null && target.getY() < playerPos.getY();
        if (descending) {
            if (!PathBlockRules.canWalkThrough(world, head, allowDoors)) {
                return head;
            }
            if (!PathBlockRules.canWalkThrough(world, target, allowDoors)) {
                return target;
            }
            return null;
        }
        if (!PathBlockRules.canWalkThrough(world, target, allowDoors)) {
            return target;
        }
        if (!PathBlockRules.canWalkThrough(world, head, allowDoors)) {
            return head;
        }
        return null;
    }

    /**
     * 对齐 Baritone {@code MovementHelper.openDoors}：按当前移动类型确定可能需要开门的
     * 起点/终点路径格，再用 {@link PathBlockRules#isDoorPassable} 判断门板是否真的挡住
     * 行进方向。只有确实挡住时才返回门格；不再无条件检查玩家自身所在格。
     */
    protected BlockPos findBlockingDoor(MoveContext ctx) {
        World world = ctx.world;
        if (world == null) {
            return null;
        }
        BlockPos from = this.from;
        BlockPos to = this.to;
        if (this instanceof MovementParkour) {
            int dx = Integer.signum(to.getX() - from.getX());
            int dz = Integer.signum(to.getZ() - from.getZ());
            if (dx == 0 && dz == 0) {
                return null;
            }
            if (dx != 0 && dz != 0) {
                BlockPos door = findBlockingDoorBetween(world, from,
                        new BlockPos(from.getX() + dx, from.getY(), from.getZ()));
                if (door != null) {
                    return door;
                }
                return findBlockingDoorBetween(world, from,
                        new BlockPos(from.getX(), from.getY(), from.getZ() + dz));
            }
            return findBlockingDoorBetween(world, from,
                    new BlockPos(from.getX() + dx, from.getY(), from.getZ() + dz));
        }
        if (this instanceof MovementDiagonal) {
            BlockPos cornerA = new BlockPos(from.getX(), from.getY(), to.getZ());
            BlockPos cornerAUp = new BlockPos(from.getX(), to.getY(), to.getZ());
            BlockPos cornerB = new BlockPos(to.getX(), from.getY(), from.getZ());
            BlockPos cornerBUp = new BlockPos(to.getX(), to.getY(), from.getZ());
            BlockPos door = findBlockingDoorBetween(world, from, cornerA);
            if (door != null) {
                return door;
            }
            door = findBlockingDoorBetween(world, cornerAUp, to);
            if (door != null) {
                return door;
            }
            door = findBlockingDoorBetween(world, from, cornerB);
            if (door != null) {
                return door;
            }
            return findBlockingDoorBetween(world, cornerBUp, to);
        }
        if (this instanceof MovementFall) {
            return findBlockingDoorBetween(world, from,
                    new BlockPos(to.getX(), from.getY(), to.getZ()));
        }
        if (this instanceof MovementAscend) {
            return findBlockingDoorBetween(world, from.up(), to);
        }
        if (this instanceof MovementDescend) {
            return findBlockingDoorBetween(world, from, to.up());
        }
        if (this instanceof MovementTraverse) {
            return findBlockingDoorBetween(world, from, to);
        }
        return null;
    }

    /**
     * 检查相邻水平格 {@code from -> to} 之间是否有一扇关闭/打开状态仍挡住方向的木门。
     * 四个位置与 side 取法完全对齐 Baritone {@code MovementHelper.openDoors}：
     * {@code from, to, from.above(), to.above()}，目标侧用行进方向、起点侧用反方向。
     */
    protected static BlockPos findBlockingDoorBetween(World world, BlockPos from, BlockPos to) {
        if (world == null || from == null || to == null) {
            return null;
        }
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();
        if (dy != 0 || Math.abs(dx) + Math.abs(dz) != 1) {
            return null;
        }
        Direction direction = dx > 0 ? Direction.EAST
                : dx < 0 ? Direction.WEST
                : dz > 0 ? Direction.SOUTH : Direction.NORTH;
        BlockPos fromHead = from.up();
        BlockPos toHead = to.up();
        BlockPos[] positions = {from, to, fromHead, toHead};
        for (BlockPos doorPos : positions) {
            Direction side = doorPos.equals(to) || doorPos.equals(toHead)
                    ? direction
                    : direction.getOpposite();
            BlockState state = world.getBlockState(doorPos);
            if (PathBlockRules.isWoodenDoor(state)
                    && !PathBlockRules.isDoorPassable(state, side)) {
                return doorPos;
            }
        }
        return null;
    }

    /** 栅栏门保持原有支持：目标脚/头格有未打开的栅栏门时返回它。 */
    protected static BlockPos findClosedGate(World world, BlockPos target) {
        if (world == null || target == null) {
            return null;
        }
        BlockPos[] checks = {target, target.up()};
        for (BlockPos pos : checks) {
            BlockState state = world.getBlockState(pos);
            if (state.getBlock() instanceof FenceGateBlock
                    && state.contains(Properties.OPEN)
                    && !state.get(Properties.OPEN)) {
                return pos;
            }
        }
        return null;
    }

    /** 木门统一取下半格作为执行/状态目标；栅栏门等其他方块返回自身。 */
    protected static BlockPos canonicalDoorPos(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return pos;
        }
        BlockState state = world.getBlockState(pos);
        if (state.getBlock() instanceof DoorBlock
                && state.contains(DoorBlock.HALF)
                && state.get(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            BlockPos lower = pos.down();
            if (world.getBlockState(lower).getBlock() instanceof DoorBlock) {
                return lower;
            }
        }
        return pos;
    }

    /** 射线命中同一扇门的任意半格都算命中（点击任意半格都能开关木门）。 */
    protected static boolean isSameDoorHit(World world, BlockPos doorPos, BlockPos hitPos) {
        if (world == null || doorPos == null || hitPos == null) {
            return false;
        }
        BlockPos lower = canonicalDoorPos(world, doorPos);
        if (hitPos.equals(lower)) {
            return true;
        }
        if (!hitPos.equals(lower.up())) {
            return false;
        }
        return world.getBlockState(lower).getBlock() instanceof DoorBlock
                && world.getBlockState(lower.up()).getBlock()
                == world.getBlockState(lower).getBlock();
    }

    protected static boolean isClosedDoor(BlockState state) {
        return PathBlockRules.isOpenableDoor(state)
                && state.contains(Properties.OPEN)
                && !state.get(Properties.OPEN);
    }

    // ---------------------------------------------------------------- 挖掘

    protected void tickBreak(MoveContext ctx, MovementState state, BlockPos pos) {
        World world = ctx.world;
        if (world == null) {
            failNoRecord(ctx, state, "无法破坏方块 " + MoveGeometry.shortPos(pos));
            return;
        }
        if (ctx.host().isProtectedFromBreaking(world, pos)) {
            fail(ctx, state, "受保护蓝图方块不可挖 " + MoveGeometry.shortPos(pos));
            return;
        }
        if (isProtectedCell(ctx, pos)) {
            fail(ctx, state, "保护格不可挖 " + MoveGeometry.shortPos(pos));
            return;
        }
        ExecutionState st = ctx.execution;
        state.setStatus(MovementStatus.PREPPING);
        st.phase = ExecutionState.Phase.BREAKING;
        BlockState beforeBreak = world.getBlockState(pos);
        if (st.breakingPos == null || !st.breakingPos.equals(pos)) {
            st.breakingPos = pos;
            st.breakingBeforeState = beforeBreak;
            st.breakingTicks = 0;
            st.breakingStarted = false;
        } else if (st.breakingBeforeState == null || st.breakingBeforeState.isAir()) {
            st.breakingBeforeState = beforeBreak;
        }
        st.breakingTicks++;

        InputArbiter.clearMovement();
        ctx.executor().setPathSneak(ctx.client, false);
        ctx.executor().setForcedJump(ctx.client, false);
        state.setInput(MovementState.Input.BREAK, true);

        BlockBreaker.Result result = ctx.executor().breaker().tick(ctx.client, ctx.player, pos);
        switch (result) {
            case BROKEN -> {
                PathExecutor.notifyBlockChanged(world, pos);
                BlockState before = st.breakingBeforeState != null ? st.breakingBeforeState : beforeBreak;
                ctx.host().notePathDugBlock(world, pos, before);
                st.breakingPos = null;
                st.breakingBeforeState = null;
                st.breakingTicks = 0;
                st.breakingStarted = false;
                st.phase = ExecutionState.Phase.IDLE;
            }
            case AIMING -> {
                st.breakingStarted = false;
                ctx.host().setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
            }
            case ATTACKING -> {
                st.breakingStarted = true;
                ctx.host().setStatusText("挖掘方块 " + MoveGeometry.shortPos(pos) + " ...");
            }
            case OUT_OF_REACH -> {
                if (st.breakingTicks > BREAK_OUT_OF_REACH_GRACE_TICKS) {
                    ctx.executor().breaker().reset();
                    st.breakingPos = null;
                    st.breakingBeforeState = null;
                    st.breakingTicks = 0;
                    st.breakingStarted = false;
                    fail(ctx, state, "无法破坏方块 " + MoveGeometry.shortPos(pos));
                } else {
                    ctx.host().setStatusText("瞄准方块 " + MoveGeometry.shortPos(pos) + " ...");
                }
            }
            case TIMEOUT -> {
                ctx.executor().breaker().reset();
                st.breakingPos = null;
                st.breakingBeforeState = null;
                st.breakingTicks = 0;
                st.breakingStarted = false;
                fail(ctx, state, "挖掘超时 " + MoveGeometry.shortPos(pos));
            }
            case CANNOT_BREAK -> {
                ctx.executor().breaker().reset();
                st.breakingPos = null;
                st.breakingBeforeState = null;
                st.breakingTicks = 0;
                st.breakingStarted = false;
                st.phase = ExecutionState.Phase.IDLE;
                failTask(ctx, state, "当前游戏模式无法破坏方块 " + MoveGeometry.shortPos(pos));
            }
            case NO_WORLD -> {
            }
        }
    }

    // ---------------------------------------------------------------- 开门

    protected void tickOpenDoor(MoveContext ctx, MovementState state, BlockPos pos) {
        ExecutionState st = ctx.execution;
        World world = ctx.world;
        BlockPos doorPos = canonicalDoorPos(world, pos);
        state.setStatus(MovementStatus.PREPPING);
        state.setInput(MovementState.Input.USE, true);
        st.phase = ExecutionState.Phase.OPENING_DOOR;
        if (st.openingDoorPos == null || !st.openingDoorPos.equals(doorPos)) {
            st.openingDoorPos = doorPos;
            st.openingDoorTicks = 0;
        }
        st.openingDoorTicks++;
        if (st.openingDoorTicks > 80) {
            fail(ctx, state, "开门超时 " + MoveGeometry.shortPos(doorPos));
            return;
        }
        InputArbiter.clearMovement();
        ctx.executor().setPathSneak(ctx.client, false);
        ctx.executor().setForcedJump(ctx.client, false);
        BlockState doorState = world.getBlockState(doorPos);
        boolean closing = doorState.contains(Properties.OPEN) && doorState.get(Properties.OPEN);
        String action = closing ? "关门 " : "开门 ";
        ctx.host().setStatusText("瞄准门 " + MoveGeometry.shortPos(doorPos) + " ...");
        double reach = ctx.player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtDoor(ctx.player, world, doorPos, reach);
        if (aimed == null) {
            return;
        }
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
        state.setTarget(aimed.yaw(), aimed.pitch(), true);
        VanillaInteraction.wantEntityAimCrosshair();
        if (!SmoothAim.isAimed(1.5F)) {
            ctx.host().setStatusText("瞄准门 " + MoveGeometry.shortPos(doorPos) + " ...");
            return;
        }
        VanillaInteraction.refreshCrosshair(ctx.client);
        HitResult target = ctx.client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit)
                || !isSameDoorHit(world, doorPos, hit.getBlockPos())) {
            ctx.host().setStatusText("瞄准门 " + MoveGeometry.shortPos(doorPos) + " ...");
            return;
        }
        ctx.host().setStatusText(action + MoveGeometry.shortPos(doorPos) + " ...");
        VanillaInteraction.wantUse();
    }

    // ---------------------------------------------------------------- 支撑放置 / 搭桥 / 立柱

    /**
     * 落点没支撑时执行放置；返回 true 表示本 tick 已占用（正在放置或已判失败），
     * 返回 false 表示落点已有支撑（或目标本身是水格），可以继续移动。
     */
    protected boolean tickSupportPlacement(MoveContext ctx, MovementState state) {
        BlockPos target = ctx.target;
        BlockPos support = target.down();
        boolean swimmingTarget = MoveGeometry.isSwimTarget(ctx.world, target);
        if (!swimmingTarget && !canWalkOn(ctx.world, support, ctx.calculationContext())) {
            if (!allowPlace(ctx.calculationContext())) {
                ctx.executor().clearPlaceState(ctx.client);
                fail(ctx, state, "放置已禁用");
                return true;
            }
            if (isPlaceBlockedCell(ctx, support)) {
                ctx.executor().clearPlaceState(ctx.client);
                fail(ctx, state, "目标格禁止放置 " + MoveGeometry.shortPos(support));
                return true;
            }
            return tickPlaceSupport(ctx, state, target, support, ctx.path);
        } else {
            ctx.executor().clearPlaceState(ctx.client);
            return false;
        }
    }

    /**
     * 放置一个支撑方块（搭桥 / 补洞 / 立柱），对齐原 {@code PathExecutor.tickPlaceSupport}。
     *
     * @return true = 本 tick 已占用（调用方应立即返回）；false = 支撑已就位，继续走
     */
    protected boolean tickPlaceSupport(MoveContext ctx, MovementState state, BlockPos node,
                                       BlockPos support, List<BlockPos> path) {
        ExecutionState st = ctx.execution;
        st.phase = ExecutionState.Phase.PLACING;
        state.setStatus(MovementStatus.RUNNING);
        World world = ctx.world;
        ClientPlayerEntity player = ctx.player;
        InputArbiter.setSprinting(false);
        LedgeClamp.setActive(false);

        if (canWalkOn(world, support, ctx.calculationContext())) {
            ctx.executor().clearPlaceState(ctx.client);
            return false;
        }
        if (!allowPlace(ctx.calculationContext())) {
            fail(ctx, state, "放置权重为 0");
            return true;
        }
        if (isPlaceBlockedCell(ctx, support)) {
            fail(ctx, state, "目标格禁止放置 " + MoveGeometry.shortPos(support));
            return true;
        }
        if (!ensureBlockInHand(ctx, support)) {
            failTask(ctx, state, "没有可放置的方块（快捷栏或副手）");
            return true;
        }

        if (st.placingPos == null || !st.placingPos.equals(support)) {
            ctx.executor().clearPlaceState(ctx.client);
            st.placingPos = support;
            st.placingTicks = 0;
            st.placeCooldownTicks = 0;
        }

        BlockPos prevStep = (path != null && st.pathIndex > 0
                && st.pathIndex - 1 < path.size())
                ? path.get(st.pathIndex - 1) : null;
        st.placingPillar = MoveGeometry.isPillarStep(prevStep, node);

        st.placingTicks++;
        if (st.placingTicks > PLACE_TIMEOUT_TICKS) {
            fail(ctx, state, "放置超时 " + MoveGeometry.shortPos(support));
            return true;
        }
        double reach = player.getBlockInteractionRange();
        if (st.placingPillar) {
            return MovementPillar.tickPillarPlacement(this, ctx, state, support, reach);
        }
        return MovementTraverse.tickBridgePlacement(this, ctx, state, node, support, prevStep, reach);
    }

    /** 一次放置动作的瞄准结果。 */
    protected record Placement(BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
    }

    /**
     * 为 {@code cell} 找一个当前视线上可见、原版校验能放进去的可贴面
     * （对齐 Baritone {@code MovementHelper.attemptToPlaceABlock}）。
     */
    protected Placement findPlacementForCell(MoveContext ctx, BlockPos cell, Direction[] anchorOrder, double reach) {
        MinecraftClient client = ctx.client;
        ClientPlayerEntity player = ctx.player;
        World world = ctx.world;
        if (isPlaceBlockedCell(ctx, cell)) {
            return null;
        }
        BlockState cellState = world.getBlockState(cell);
        if (!cellState.isAir() && PathBlockRules.isReplaceable(cellState)) {
            BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, world, cell, reach);
            if (aimed != null) {
                BridgeAim.Aim aim = new BridgeAim.Aim(aimed.hit().getSide(), cell, cell);
                if (BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                    return new Placement(aim, aimed);
                }
            }
        }
        for (Direction dir : anchorOrder) {
            BlockPos anchor = cell.offset(dir);
            if (!PathBlockRules.canPlaceAgainst(world, anchor)) {
                continue;
            }
            BridgeAim.Aim aim = new BridgeAim.Aim(dir.getOpposite(), anchor, cell);
            BridgeAim.Aimed aimed = BridgeAim.aimAtFace(player, world, aim, reach);
            if (aimed == null) {
                continue;
            }
            if (!BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                continue;
            }
            return new Placement(aim, aimed);
        }
        return null;
    }

    /**
     * 平滑瞄准后用原版准星射线验证放置面，校验通过则请求按住原版使用键；
     * 真正的放置包、挥手和 4 tick 冷却由原版 {@code doItemUse} 处理。
     */
    protected boolean requestPlaceWithKeys(MoveContext ctx, BridgeAim.Aim aim, BridgeAim.Aimed aimed) {
        MinecraftClient client = ctx.client;
        ClientPlayerEntity player = ctx.player;
        if (client.interactionManager == null || client.world == null) {
            return false;
        }
        if (aim == null || aim.target() == null || isPlaceBlockedCell(ctx, aim.target())) {
            return false;
        }
        if (!SmoothAim.isAimed(PLACE_AIM_TOLERANCE_DEG)) {
            ctx.host().setStatusText("瞄准方块 " + MoveGeometry.shortPos(aim.target()) + " ...");
            return false;
        }
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(client);
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit)) {
            ctx.host().setStatusText("瞄准方块 " + MoveGeometry.shortPos(aim.target()) + " ...");
            return false;
        }
        // 实际点击以当前真实射线为准；蓝图目标额外校验最终放置状态（validateBuild(desired)）。
        BlockState blueprintDesired = aim.target() == null ? null : ctx.host().blueprintPlaceStateAt(aim.target());
        BridgeValidator.Result result = blueprintDesired != null
                ? BridgeValidator.validateBuild(client, aim, hit, blueprintDesired)
                : BridgeValidator.validate(client, aim, hit);
        if (!result.ok()) {
            ctx.host().setStatusText("等待放置：" + result.reason());
            return false;
        }
        ctx.executor().markPendingPlaceNotify(aim.target());
        VanillaInteraction.wantUse();
        return true;
    }

    protected boolean ensureBlockInHand(MoveContext ctx) {
        return ensureBlockInHand(ctx, null);
    }

    /**
     * 为 cell 选择手持方块：
     * 蓝图 aimProof 目标格优先选目标物品（由宿主按格给出），否则按物品+格子的 throwaway 规则挑选。
     */
    protected boolean ensureBlockInHand(MoveContext ctx, BlockPos cell) {
        ClientPlayerEntity player = ctx.player;
        Item blueprintItem = cell == null ? null : ctx.host().blueprintPlaceItemAt(cell);
        if (blueprintItem != null && blueprintItem != net.minecraft.item.Items.AIR) {
            if (matchesBlueprintItem(ctx, cell, player.getMainHandStack(), blueprintItem)) {
                return true;
            }
            if (matchesBlueprintItem(ctx, cell, player.getOffHandStack(), blueprintItem)) {
                return true;
            }
            PlayerInventory inv = player.getInventory();
            int size = Math.min(9, inv.main.size());
            for (int i = 0; i < size; i++) {
                if (matchesBlueprintItem(ctx, cell, inv.main.get(i), blueprintItem)) {
                    inv.selectedSlot = i;
                    return true;
                }
            }
            return false;
        }
        if (cell == null) {
            if (ctx.host().isThrowawayAllowed(player.getMainHandStack())) {
                return true;
            }
            if (ctx.host().isThrowawayAllowed(player.getOffHandStack())) {
                return true;
            }
        } else {
            if (isCellThrowawayAllowed(ctx, cell, player.getMainHandStack())) {
                return true;
            }
            if (isCellThrowawayAllowed(ctx, cell, player.getOffHandStack())) {
                return true;
            }
        }
        PlayerInventory inv = player.getInventory();
        int size = Math.min(9, inv.main.size());
        for (int i = 0; i < size; i++) {
            ItemStack stack = inv.main.get(i);
            boolean ok = cell == null
                    ? ctx.host().isThrowawayAllowed(stack)
                    : isCellThrowawayAllowed(ctx, cell, stack);
            if (ok) {
                inv.selectedSlot = i;
                return true;
            }
        }
        return false;
    }

    private static boolean matchesBlueprintItem(MoveContext ctx, BlockPos cell, ItemStack stack, Item blueprintItem) {
        return stack != null && !stack.isEmpty() && stack.getItem() == blueprintItem
                && ctx.host().isBlueprintPlacementAllowedAt(ctx.world, cell, stack);
    }

    private static boolean isCellThrowawayAllowed(MoveContext ctx, BlockPos cell, ItemStack stack) {
        CalculationContext context = ctx.calculationContext();
        if (context != null && context.hasBuilderRules() && !context.isThrowawayAllowedAt(cell)) {
            return false;
        }
        return ctx.host().isThrowawayAllowedAt(ctx.world, cell, stack);
    }

    /** 锚点方向尝试顺序：优先来向（路径上一步脚下的支撑块），其余水平方向，最后下方。 */
    protected static Direction[] bridgeAnchorOrder(ClientPlayerEntity player, BlockPos support, BlockPos prevNode) {
        Direction prefer = null;
        if (prevNode != null) {
            prefer = horizontalDirectionBetween(support, prevNode.down());
        }
        if (prefer == null) {
            BlockPos playerFoot = new BlockPos(
                    MathHelper.floor(player.getX()), support.getY(), MathHelper.floor(player.getZ()));
            prefer = horizontalDirectionBetween(support, playerFoot);
        }
        if (prefer == null) {
            return ANCHOR_DIRECTIONS;
        }
        Direction[] out = new Direction[ANCHOR_DIRECTIONS.length];
        out[0] = prefer;
        int i = 1;
        for (Direction d : ANCHOR_DIRECTIONS) {
            if (d != prefer) {
                out[i++] = d;
            }
        }
        return out;
    }

    /** 从 {@code from} 指向 {@code to} 的主水平方向；同列返回 null。 */
    protected static Direction horizontalDirectionBetween(BlockPos from, BlockPos to) {
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (dx == 0 && dz == 0) {
            return null;
        }
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    // ---------------------------------------------------------------- 普通地面移动（走/跳/潜行）

    protected MovementState tickGroundMovement(MoveContext ctx, MovementState state) {
        MinecraftClient client = ctx.client;
        ClientPlayerEntity player = ctx.player;
        World world = ctx.world;
        List<BlockPos> path = ctx.path;
        BlockPos playerPos = ctx.playerPos;
        BlockPos prevNode = ctx.prevNode;
        BlockPos target = ctx.target;
        ExecutionState st = ctx.execution;
        BlockPos fromNode = ctx.fromNode();
        double dx = (target.getX() + 0.5D) - player.getX();
        double dz = (target.getZ() + 0.5D) - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float dirX = 0.0F;
        float dirZ = 0.0F;
        if (horiz > 1.0E-4D) {
            dirX = (float) (dx / horiz);
            dirZ = (float) (dz / horiz);
        }
        boolean inWater = MoveGeometry.isPlayerInWater(world, player, playerPos);

        if (ctx.executor().checkStuck(ctx, state, false)) {
            return state;
        }
        if (ctx.executor().checkSegmentTimeout(ctx, state, prevNode, target, false)) {
            return state;
        }
        boolean onClimbable = PathBlockRules.isClimbable(world.getBlockState(playerPos));
        double fromTop = PathBlockRules.supportTopFraction(world, playerPos);
        double toTop = PathBlockRules.supportTopFraction(world, target);
        double feetRise = (target.getY() - playerPos.getY()) + toTop - fromTop;
        if (feetRise > 1.251D && !inWater && !onClimbable) {
            fail(ctx, state, "高度差过大 " + MoveGeometry.shortPos(target));
            return state;
        }
        // 底部直楼梯从满支撑进入时原版每级只抬 0.5 格，会自动走上去；这里与搜索层
        // （Moves.applyAscend 的 WALK_ONE_BLOCK_COST 定价）用同一判定，不按 JUMP、也不检查跳跃净空。
        BlockPos stairSource = fromNode != null ? fromNode : playerPos;
        boolean stairWalkUp = MovementHelper.isStairWalkUp(world, stairSource, target);
        boolean nextHigher = feetRise > 0.6D && !stairWalkUp;
        if (nextHigher) {
            BlockPos headroomBlocked = findJumpHeadroomBlocked(world, player, playerPos, target,
                    ctx.calculationContext());
            if (headroomBlocked != null) {
                if (headroomBlocked.equals(playerPos.up(3))
                        || headroomBlocked.equals(target.up(2))
                        || headroomBlocked.equals(target.up(3))) {
                    fail(ctx, state, "跳跃净空不足 " + MoveGeometry.shortPos(headroomBlocked));
                    return state;
                }
                if (PathBlockRules.canBreak(world, headroomBlocked)) {
                    tickBreak(ctx, state, headroomBlocked);
                } else {
                    fail(ctx, state, "跳跃头顶受阻 " + MoveGeometry.shortPos(headroomBlocked));
                }
                return state;
            }
        }
        boolean surfacing = Surfacing.wantsAir(player, world);
        boolean lowAir = surfacing || (inWater && MoveGeometry.isEyeUnderwater(world, player)
                && player.getAir() < MovementSwim.SURFACE_AT_AIR);
        boolean sink = inWater && target.getY() < playerPos.getY() && !lowAir;
        boolean onMagma = allowWalkOnMagmaBlocks(ctx.calculationContext())
                && PathBlockRules.isMagmaBlock(world, playerPos.down());
        boolean sneak = sink || onMagma;
        ctx.executor().setPathSneak(client, sneak);
        state.setInput(MovementState.Input.SNEAK, sneak);
        boolean diagonalStep = Math.abs(target.getX() - prevNode.getX()) == 1
                && Math.abs(target.getZ() - prevNode.getZ()) == 1;
        boolean jumpAligned = diagonalStep
                ? player.horizontalCollision
                : (inWater || player.horizontalCollision
                        || MoveGeometry.perpendicularOffset(prevNode, target, player) <= 0.35D);
        boolean needJump = (nextHigher && (player.isOnGround() || onClimbable || inWater)
                && (jumpAligned || horiz <= 0.78D)) || lowAir;
        ctx.executor().setForcedJump(client, needJump);
        state.setInput(MovementState.Input.JUMP, needJump);

        SprintPlanner.Decision sprint = ctx.executor().decideSprint(ctx, inWater, sink);
        boolean wantSprint = sprint.sprint && !lowAir && !surfacing;
        st.sprintRequested = wantSprint;
        state.setInput(MovementState.Input.SPRINT, wantSprint);
        state.setInput(MovementState.Input.MOVE, true);

        float speed = 1.0F;
        if (horiz < 0.2D && !wantSprint) {
            speed = (float) Math.max(0.15D, horiz / 0.2D);
        }
        if (horiz > 1.0E-4D) {
            lookAheadAim(state, player, dx, dz, path, st.pathIndex);
        }
        st.phase = ExecutionState.Phase.MOVING;
        state.setStatus(MovementStatus.RUNNING);
        InputArbiter.setMovement(dirX * speed, dirZ * speed);
        InputArbiter.setSprinting(wantSprint);
        ctx.host().setStatusText(ctx.host().isPartialPath()
                ? ("沿部分路径前进 · 节点 " + ctx.host().nodesExpanded())
                : ((wantSprint ? "疾跑中" : "前进中") + " · 节点 " + ctx.host().nodesExpanded()
                        + " · 路径点 " + st.pathIndex + "/" + path.size()));
        return state;
    }

    // ---------------------------------------------------------------- 转向 / 瞄准

    protected static float yawForDirection(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
    }

    /**
     * 计算朝向用的方向向量。
     *
     * <p>取「当前节点之后的第 {@link #AIM_MERGE_NODES} 个节点」作为观察点；
     * 路径剩余不足时退回最后一个节点。这样相邻的多格共用同一个朝向目标。
     *
     * @return {@code {dx, dz}}；返回 {@code null} 表示本轮不应更新朝向
     */
    protected static double[] aimDirection(ClientPlayerEntity player, List<BlockPos> path, int pathIndex,
                                           BlockPos target, double dx, double dz) {
        if (path == null || path.isEmpty()) {
            return Math.hypot(dx, dz) < 1.0E-4D ? null : new double[]{dx, dz};
        }
        int idx = Math.max(0, Math.min(path.size() - 1, pathIndex));

        int lookIndex = Math.min(path.size() - 1, idx + AIM_MERGE_NODES);
        BlockPos look = path.get(lookIndex);
        double lx = look.getX() + 0.5D - player.getX();
        double lz = look.getZ() + 0.5D - player.getZ();

        if (Math.hypot(lx, lz) < 1.0E-4D) {
            return Math.hypot(dx, dz) < 1.0E-4D ? null : new double[]{dx, dz};
        }
        return new double[]{lx, lz};
    }

    /** 只平滑更新 yaw（跑酷/下落/涉水），俯仰状态保持不变。 */
    protected void alignFacing(MovementState state, ClientPlayerEntity player, BlockPos target,
                               List<BlockPos> path, int pathIndex, double dx, double dz) {
        double[] dir = aimDirection(player, path, pathIndex, target, dx, dz);
        if (dir == null) {
            return;
        }
        float yaw = yawForDirection(dir[0], dir[1]);
        SmoothAim.setYawTarget(yaw);
        state.setYawTarget(yaw);
    }

    /** 步行时平滑转向并看向前方路径节点（yaw + 自然俯仰）。 */
    protected static void lookAheadAim(MovementState state, ClientPlayerEntity player, double dx, double dz,
                                       List<BlockPos> path, int pathIndex) {
        BlockPos target = path != null && pathIndex >= 0 && pathIndex < path.size()
                ? path.get(pathIndex) : null;
        double[] dir = aimDirection(player, path, pathIndex, target, dx, dz);
        if (dir == null) {
            return;
        }
        float yaw = yawForDirection(dir[0], dir[1]);

        float pitch = 10.0F;
        if (path != null && !path.isEmpty()) {
            int idx = Math.max(0, Math.min(path.size() - 1, pathIndex));
            int lookIndex = Math.min(path.size() - 1, idx + AIM_MERGE_NODES);
            BlockPos ahead = path.get(lookIndex);
            double lx = ahead.getX() + 0.5D - player.getX();
            double lz = ahead.getZ() + 0.5D - player.getZ();
            double dist = Math.hypot(lx, lz);
            if (dist > 0.25D) {
                double dy = (ahead.getY() + 1.0D) - player.getEyeY();
                pitch = (float) MathHelper.clamp(-Math.toDegrees(Math.atan2(dy, dist)), -35.0F, 35.0F);
            }
        }
        SmoothAim.setTarget(yaw, pitch);
        state.setTarget(yaw, pitch, false);
    }

    /** 精确瞄准目标（开门/放置/立柱/跑酷起跳）。 */
    protected void aimPrecise(MovementState state, float yaw, float pitch) {
        SmoothAim.setPreciseTarget(yaw, pitch);
        state.setTarget(yaw, pitch, true);
    }

    // ---------------------------------------------------------------- 构造 / 描述

    /** 按分类类型构造最接近的 Movement 子类（供旧路径来源的兼容回退使用）。 */
    public static Movement create(BlockPos from, BlockPos to, PathMoveType type, double cost) {
        Movement m;
        PathMoveType t = type == null ? PathMoveType.UNKNOWN : type;
        switch (t) {
            case TRAVERSE, UNKNOWN -> m = new MovementTraverse(from, to, t);
            case ASCEND -> m = new MovementAscend(from, to, t);
            case DESCEND -> m = new MovementDescend(from, to, t);
            case FALL -> m = new MovementFall(from, to, t);
            case DIAGONAL, DIAGONAL_ASCEND, DIAGONAL_DESCEND ->
                    m = new MovementDiagonal(from, to, t);
            case PILLAR -> m = new MovementPillar(from, to, t);
            case DOWNWARD -> m = new MovementDownward(from, to, t);
            case SWIM -> m = new MovementSwim(from, to, t);
            case CLIMB_UP, CLIMB_DOWN -> m = new MovementClimb(from, to, t);
            case PARKOUR, PARKOUR_ASCEND, PARKOUR_PLACE ->
                    m = new MovementParkour(from, to, t);
            default -> m = new MovementTraverse(from, to, t);
        }
        if (Double.isFinite(cost)) {
            m.overrideCost(cost);
        }
        return m;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{type=" + this.type + " "
                + MoveGeometry.shortPos(this.from) + "->" + MoveGeometry.shortPos(this.to)
                + ", cost=" + (Double.isFinite(this.cost) ? String.format("%.2f", this.cost) : "?")
                + ", status=" + this.currentState.getStatus()
                + "}";
    }
}
