package com.autobridge.path.movement;

import java.util.Arrays;
import java.util.List;

import com.autobridge.path.cost.CalculationContext;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 沿直线路径的疾跑跳跃规划与飞行控制（移植自 Soprano {@code SprintJump}）。
 *
 * <p>按原版 {@code LivingEntity.travelInAir / jumpFromGround / aiStep} 的物理逐 tick 模拟：
 * 从当前即将起跳的直线路面出发，模拟完整段跑道，挑选落点并决定空中何时按 W（PUSH）、
 * 松开（COAST）或按 S（BACK），同时用小幅 yaw 倾斜抵消横向漂移。
 */
public final class SprintJump {

    /**
     * 是否启用疾跑跳跃模拟（对齐 Soprano 的 {@code sprintJumping=false} 默认值）。
     * 正式配置项需从 {@code PathingConfig} 注入此开关。
     */
    public static boolean enabled = false;
    /** 是否允许对角直线段起跳。 */
    public static boolean diagonals = true;

    // 原版 1.21.1 LivingEntity.travelInAir / jumpFromGround / Player.getFlyingSpeed 常量
    static final double GROUND_FRICTION = 0.6D * 0.91D;
    static final double AIR_FRICTION = 0.91D;
    static final double AIR_ACCEL = 0.026D * 0.98D;
    static final double JUMP_BOOST = 0.2D;
    static final double BACK_ACCEL = 0.02D * 0.98D;
    static final int PUSH = 1;
    static final int COAST = 0;
    static final int BACK = -1;
    private static final double MAX_LEAN_STEP = 0.15D;
    private static final double POS_DEADBAND = 0.02D;
    private static final double VEL_DEADBAND = 0.003D;
    static final double VISIBLE_LEAN = 0.05D;
    private static final double JUMP = 0.42D;
    private static final double GRAVITY = 0.08D;
    private static final double SAFE_FALL = 3.0D;
    private static final double EPS = 1.0E-6D;
    private static final double FLAT_PACE = 0.28D;
    private static final double SLOW_PACE = 0.15D;
    static final int MAX_RUNWAY = 10;
    static final int MAX_TICKS = 40;
    private static final double[] MARGINS = {0.85D, 1.0D, 1.15D};
    private static final double BRAKE_THEN_PUSH = Double.NEGATIVE_INFINITY;
    private static final int[] BRAKES = {COAST, BACK};

    /** 跑酷跳飞越格子的“无地板”哨兵值。 */
    static final double NO_FLOOR = -1000.0D;

    public record Landing(double s, double y, double apex, double v, int ticks, boolean pushed) {
    }

    /** 相对起跳地板高度的一维地板数组，第 0 格是起跳格。 */
    final double[] floors;
    private final double spacing;
    private final double halfWidth;
    private final double groundAccel;
    private double originX;
    private double originZ;
    private double takeoffY;
    private double ux;
    private double uz;
    private double target;
    private double apex;
    int brake = COAST;
    private boolean pushing;
    boolean hop;
    int ticks;
    private int lastThrottle = PUSH;
    private final Lean lean = new Lean();

    SprintJump(double[] floors, double spacing, double groundAccel) {
        this.floors = floors;
        this.spacing = spacing;
        this.halfWidth = 0.3D * spacing;
        this.groundAccel = groundAccel;
    }

    /**
     * 判断从当前路径边开始能否规划一次疾跑跳跃。
     *
     * @param path        节点路径（{@code path[i - 1] -> path[i]} 是第 i 个目标节点对应的边）
     * @param targetIndex 当前目标节点下标（>= 1）
     * @param movements   搜索给出的真实 Movement 列表（下标 i 对应 {@code path[i] -> path[i+1]}），可为 null
     */
    public static SprintJump plan(World world, ClientPlayerEntity player, List<BlockPos> path, int targetIndex,
                                  List<Movement> movements, CalculationContext context) {
        if (!enabled || world == null || player == null || path == null
                || targetIndex <= 0 || targetIndex >= path.size()) {
            return null;
        }
        int startIndex = targetIndex - 1;
        BlockPos start = path.get(startIndex);
        BlockPos firstDest = path.get(targetIndex);
        PathMoveType leadType = typeAt(world, path, movements, startIndex, context);
        boolean hop = isHop(leadType, start, firstDest);
        int dx = Integer.signum(firstDest.getX() - start.getX());
        int dy = firstDest.getY() - start.getY();
        int dz = Integer.signum(firstDest.getZ() - start.getZ());
        boolean diagonal = dx != 0 && dz != 0;
        // 模拟不认识药水/模组物理；头顶到 y+3 必须净空
        if (!player.isOnGround() || !sprintsOnJumpTick(player, context)
                || player.isTouchingWater() || player.isInLava() || player.isClimbing()
                || !MoveGeometry.pathPos(world, player, context).equals(start)
                || Math.abs(player.getY() - start.getY()) > 1.0E-3D
                || (diagonal && !diagonals)
                || player.hasStatusEffect(StatusEffects.JUMP_BOOST)
                || player.hasStatusEffect(StatusEffects.SLOW_FALLING)
                || player.hasStatusEffect(StatusEffects.LEVITATION)
                || Math.abs(player.getAttributeValue(EntityAttributes.GENERIC_JUMP_STRENGTH) - JUMP) > EPS
                || Math.abs(player.getAttributeValue(EntityAttributes.GENERIC_GRAVITY) - GRAVITY) > EPS
                || player.getAttributeValue(EntityAttributes.GENERIC_SAFE_FALL_DISTANCE) < SAFE_FALL
                || !solidFloor(world, start.down())
                || !clear(world, start.getX(), start.getY(), start.getZ(), start.getY() + 3)) {
            return null;
        }
        if (dy < -1 || dy > 1) {
            return null;
        }
        double[] floors = new double[MAX_RUNWAY + 1];
        int n = 1;
        for (int edge = startIndex; edge < path.size() - 1 && n <= MAX_RUNWAY; edge++) {
            BlockPos src = path.get(edge);
            BlockPos dest = path.get(edge + 1);
            PathMoveType type = edge == startIndex ? leadType
                    : typeAt(world, path, movements, edge, context);
            int top = Math.max(dest.getY() + 2, start.getY() + 3);
            int cells = Math.max(Math.abs(dest.getX() - src.getX()), Math.abs(dest.getZ() - src.getZ()));
            boolean walking = diagonal
                    ? type == PathMoveType.DIAGONAL && dest.getY() == src.getY()
                    : type == PathMoveType.TRAVERSE || type == PathMoveType.ASCEND
                            || type == PathMoveType.DESCEND || (edge == startIndex && hop);
            // 跳着挖/放都不可靠；对角经过两个侧格，漂移会撞角
            if (!walking || n + cells - 1 > MAX_RUNWAY
                    || dest.getX() - src.getX() != dx * cells
                    || dest.getZ() - src.getZ() != dz * cells
                    || !solidFloor(world, dest.down())
                    || !clear(world, dest.getX(), dest.getY(), dest.getZ(), top)
                    || (diagonal && !(side(world, src.getX() + dx, src.getY(), src.getZ(), top)
                            && side(world, src.getX(), src.getY(), src.getZ() + dz, top)))) {
                break;
            }
            boolean airy = true;
            for (int c = 1; c < cells; c++) {
                airy &= clear(world, src.getX() + dx * c, src.getY(), src.getZ() + dz * c, top);
            }
            if (!airy) {
                break;
            }
            for (int c = 1; c < cells; c++) {
                floors[n++] = NO_FLOOR;
            }
            floors[n++] = dest.getY() - start.getY();
        }
        double spacing = diagonal ? Math.sqrt(2.0D) : 1.0D;
        SprintJump jump = new SprintJump(Arrays.copyOf(floors, n), spacing, player.getMovementSpeed() * 0.98D);
        jump.hop = hop;
        jump.originX = start.getX() + 0.5D;
        jump.originZ = start.getZ() + 0.5D;
        jump.takeoffY = start.getY();
        jump.ux = dx / spacing;
        jump.uz = dz / spacing;
        Vec pos = new Vec(player.getX() - jump.originX, player.getZ() - jump.originZ);
        Vec vel = new Vec(player.getVelocity().x, player.getVelocity().z);
        // 横向漂移会撞角；至少要有 2 格跑道
        if (n < 3 || Math.abs(jump.across(pos)) > 0.25D || Math.abs(jump.across(vel)) > 0.08D
                || !sideOpen(world, start, dx, dz, jump.floors)) {
            return null;
        }
        Double target = jump.plan(jump.along(pos), jump.along(vel));
        if (target == null) {
            return null;
        }
        jump.target = target;
        return jump;
    }

    /** 起跳 tick 能否让原版把疾跑标记立起来（对齐 vanilla aiStep canStartSprinting）。 */
    static boolean sprintsOnJumpTick(ClientPlayerEntity player, CalculationContext context) {
        return Movement.allowSprint(context) && SprintPlanner.canSprint(player)
                && !player.horizontalCollision
                && !player.hasStatusEffect(StatusEffects.BLINDNESS)
                && !player.isSneaking() && !player.isUsingItem() && !player.isFallFlying();
    }

    /** 跑酷越过 1/2 格缺口的平地跳跃（由步行改为疾跑跳）。 */
    static boolean isHop(PathMoveType type, BlockPos src, BlockPos dest) {
        if (type == null || !type.isParkour()) {
            return false;
        }
        int dx = dest.getX() - src.getX();
        int dz = dest.getZ() - src.getZ();
        int cells = Math.abs(dx) + Math.abs(dz);
        return dest.getY() == src.getY() && (dx == 0 || dz == 0) && (cells == 2 || cells == 3);
    }

    private static PathMoveType typeAt(World world, List<BlockPos> path, List<Movement> movements,
                                       int edge, CalculationContext context) {
        if (movements != null && edge >= 0 && edge < movements.size()) {
            Movement m = movements.get(edge);
            if (m != null) {
                return m.type;
            }
        }
        if (edge < 0 || edge + 1 >= path.size()) {
            return PathMoveType.UNKNOWN;
        }
        return PathMoveClassifier.classify(world, path.get(edge), path.get(edge + 1), context);
    }

    private static boolean sideOpen(World world, BlockPos start, int dx, int dz, double[] floors) {
        // 垂直行进方向
        int sx = -dz;
        int sz = dx;
        for (int i = 0; i < Math.min(3, floors.length); i++) {
            int x = start.getX() + dx * i;
            int z = start.getZ() + dz * i;
            for (int sign = -1; sign <= 1; sign += 2) {
                int px = x + sx * sign;
                int pz = z + sz * sign;
                for (int y = start.getY(); y <= start.getY() + 1; y++) {
                    BlockPos pos = new BlockPos(px, y, pz);
                    if (!PathBlockRules.canFullyPassThrough(world, pos)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean solidFloor(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        return PathBlockRules.canWalkOn(world, pos, false)
                && state.getBlock().getSlipperiness() == 0.6F
                && state.getBlock().getVelocityMultiplier() == 1.0F;
    }

    private static boolean side(World world, int x, int y, int z, int top) {
        return solidFloor(world, new BlockPos(x, y - 1, z)) && clear(world, x, y, z, top);
    }

    private static boolean clear(World world, int x, int y, int z, int top) {
        for (int yy = y; yy <= top; yy++) {
            if (!PathBlockRules.canFullyPassThrough(world, new BlockPos(x, yy, z))) {
                return false;
            }
        }
        return true;
    }

    private double along(Vec vec) {
        return vec.x * this.ux + vec.z * this.uz;
    }

    private double across(Vec vec) {
        return vec.z * this.ux - vec.x * this.uz;
    }

    private record Vec(double x, double z) {
    }

    Double plan(double s, double v) {
        if (this.hop && nothingPastTheGap()) {
            return null;
        }
        boolean climb = stepUpAhead(0);
        Double chained = climb ? choose(s, v, MARGINS, true) : null;
        return chained != null || climb && canHop(s, v, MARGINS, true, 1) ? chained : choose(s, v, MARGINS, false);
    }

    private Double choose(double s, double v, double[] margins, boolean chain) {
        if (works(s, v, margins, Double.NaN, chain)) {
            return Double.NaN;
        }
        Landing full = jump(s, v, Double.NaN);
        for (int k = this.floors.length - 1; k >= 1; k--) {
            if (full != null && k * this.spacing > full.s() + this.spacing / 2.0D) {
                continue;
            }
            for (int kind : BRAKES) {
                if (works(s, v, margins, k * this.spacing, kind, chain)) {
                    this.brake = kind;
                    return k * this.spacing;
                }
            }
        }
        return null;
    }

    private boolean works(double s, double v, double[] margins, double target, boolean chain) {
        return works(s, v, margins, target, PUSH, chain);
    }

    private boolean works(double s, double v, double[] margins, double target, int kind, boolean chain) {
        for (double margin : margins) {
            Landing l = jump(s, v * margin, target, kind);
            if (!safe(l) || !this.hop && !Double.isNaN(target)
                    && l.s() - s < (l.y() < -EPS || chain ? SLOW_PACE : FLAT_PACE) * l.ticks()) {
                return false;
            }
            if (!Double.isNaN(target) && l.v() < 0.0D) {
                return false;
            }
        }
        return !chain || chains(jump(s, v, target, kind));
    }

    private boolean nothingPastTheGap() {
        int landing = 1;
        while (landing < this.floors.length && this.floors[landing] <= NO_FLOOR / 2.0D) {
            landing++;
        }
        return landing >= this.floors.length - 1;
    }

    private boolean chains(Landing l) {
        int cell = (int) Math.round(l.s() / this.spacing);
        if (!stepUpAhead(cell)) {
            return true;
        }
        double[] next = new double[this.floors.length - cell];
        Arrays.setAll(next, i -> this.floors[cell + i] - l.y());
        SprintJump jump = new SprintJump(next, this.spacing, this.groundAccel);
        return jump.canHop(l.s() - cell * this.spacing, l.v(), new double[]{1.0D}, false, 0);
    }

    private boolean canHop(double s, double v, double[] margins, boolean chain, int from) {
        for (int wait = 0; wait <= 2 && highest(s) <= EPS; wait++) {
            if (wait >= from && choose(s, v, margins, chain) != null) {
                return true;
            }
            s += v + this.groundAccel;
            v = (v + this.groundAccel) * GROUND_FRICTION;
        }
        return false;
    }

    private boolean stepUpAhead(int cell) {
        for (int k = cell + 1; k < this.floors.length; k++) {
            if (this.floors[k] > this.floors[cell] + EPS) {
                return true;
            }
        }
        return false;
    }

    Landing jump(double s, double v, double target) {
        return jump(s, v, target, this.brake);
    }

    Landing jump(double s, double v, double target, int kind) {
        return fly(s, v + JUMP_BOOST, 0.0D, JUMP, 0.0D, true, target, kind);
    }

    static double airAccel(int throttle) {
        return throttle == PUSH ? AIR_ACCEL : throttle == BACK ? -BACK_ACCEL : 0.0D;
    }

    private Landing fly(double s, double v, double y, double vy, double apex, boolean jumping,
                        double target, int kind) {
        boolean committed = false;
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            boolean jumpTick = jumping && tick == 0;
            int throttle = jumpTick || touchdown(s, y, vy) ? PUSH
                    : target == BRAKE_THEN_PUSH ? (tick == 0 ? kind : PUSH)
                            : throttle(s, v, y, vy, apex, target, kind, committed);
            committed = !jumpTick && throttle == PUSH;
            double disp = v + (jumpTick ? this.groundAccel : airAccel(throttle));
            y += vy;
            apex = Math.max(apex, y);
            boolean landed = vy < 0.0D && y <= highest(s) + EPS;
            y = landed ? highest(s) : y;
            s += disp;
            if (highest(s) > y + EPS) {
                return null;
            }
            if (landed) {
                return new Landing(s, y, apex, disp * AIR_FRICTION, tick + 1, throttle == PUSH);
            }
            v = disp * (jumpTick ? GROUND_FRICTION : AIR_FRICTION);
            vy = (vy - GRAVITY) * 0.98D;
        }
        return null;
    }

    private boolean touchdown(double s, double y, double vy) {
        return vy < 0.0D && y + vy <= highest(s) + EPS;
    }

    private int throttle(double s, double v, double y, double vy, double apex, double target, int kind,
                         boolean committed) {
        if (Double.isNaN(target) || committed) {
            return PUSH;
        }
        Landing late = fly(s, v, y, vy, apex, false, BRAKE_THEN_PUSH, kind);
        return late == null || late.s() >= target ? kind : PUSH;
    }

    boolean safe(Landing l) {
        if (l == null || l.apex() - l.y() >= SAFE_FALL) {
            return false;
        }
        int cell = (int) Math.round(l.s() / this.spacing);
        return cell >= 0 && cell < this.floors.length && Math.abs(this.floors[cell] - l.y()) < EPS
                && highest(l.s() + Math.max(0.0D, l.v()) / (1.0D - GROUND_FRICTION)) != Double.POSITIVE_INFINITY;
    }

    private double highest(double s) {
        double top = Double.NEGATIVE_INFINITY;
        for (int k = (int) Math.floor((s - this.halfWidth) / this.spacing - 0.5D) + 1;
                k <= Math.ceil((s + this.halfWidth) / this.spacing + 0.5D) - 1; k++) {
            if (k >= this.floors.length) {
                return Double.POSITIVE_INFINITY;
            }
            top = Math.max(top, this.floors[Math.max(k, 0)]);
        }
        return top;
    }

    /**
     * 飞行中的单 tick 转向与油门。返回本 tick 应对准的 yaw（度）。
     */
    public float steerYaw(ClientPlayerEntity player) {
        double px = player.getX() - this.originX;
        double pz = player.getZ() - this.originZ;
        double py = player.getY() - this.takeoffY;
        double vx = player.getVelocity().x;
        double vz = player.getVelocity().z;
        double vy = player.getVelocity().y;
        boolean takeoff = this.ticks++ == 0;
        int throttle = PUSH;
        double accel = JUMP_BOOST + this.groundAccel;
        if (!takeoff) {
            this.apex = Math.max(this.apex, py);
            throttle = touchdown(along(new Vec(px, pz)), py, vy) ? PUSH
                    : throttle(along(new Vec(px, pz)), along(new Vec(vx, vz)), py, vy,
                            this.apex, this.target, this.brake, this.pushing);
            this.pushing = throttle == PUSH;
            accel = AIR_ACCEL;
        }
        this.lastThrottle = throttle;
        return yaw(this.ux, this.uz,
                this.lean.next(across(new Vec(px, pz)), across(new Vec(vx, vz)), accel, throttle));
    }

    /** 本 tick 飞行油门：{@link #PUSH} / {@link #COAST} / {@link #BACK}。 */
    public int throttle() {
        return this.lastThrottle;
    }

    /** 已经飞行了多少 tick（含起跳 tick）。 */
    public int ticks() {
        return this.ticks;
    }

    /** 起飞方向单位向量分量（供执行器写世界空间移动向量）。 */
    public double forwardX() {
        return this.ux;
    }

    public double forwardZ() {
        return this.uz;
    }

    /** 本次飞行覆盖的路径节点格数（用于落地后重新对齐路径下标）。 */
    public int runwayCells() {
        return this.floors.length;
    }

    /** 一次飞行内的横向倾斜（yaw 修正），限制每 tick 变化并防止左右抖动。 */
    static final class Lean {
        double value = Double.NaN;
        private int side;
        private int swaps;

        double next(double offset, double drift, double accel, int throttle) {
            if (throttle != PUSH && !Double.isNaN(this.value)) {
                return this.value;
            }
            double want = Math.max(-0.5D, Math.min(0.5D,
                    (-deadband(offset, POS_DEADBAND) * 0.3D - deadband(drift, VEL_DEADBAND)) / accel));
            double lean = Double.isNaN(this.value) ? want
                    : Math.max(this.value - MAX_LEAN_STEP, Math.min(this.value + MAX_LEAN_STEP, want));
            int sign = Math.abs(lean) > VISIBLE_LEAN ? (int) Math.signum(lean) : 0;
            if (sign != 0 && sign != this.side) {
                if (this.side != 0 && this.swaps++ > 0) {
                    lean = 0.0D;
                } else {
                    this.side = sign;
                }
            }
            return this.value = lean;
        }
    }

    private static double deadband(double x, double band) {
        return Math.signum(x) * Math.max(0.0D, Math.abs(x) - band);
    }

    /** 面向路径直线方向并带横向倾斜的 yaw。 */
    static float yaw(double ux, double uz, double lean) {
        double forward = Math.sqrt(1.0D - lean * lean);
        return (float) Math.toDegrees(Math.atan2(uz * forward + ux * lean, ux * forward - uz * lean)) - 90.0F;
    }
}
