package com.autobridge.core;

import com.autobridge.config.PathingConfig;
import com.autobridge.mixin.EntityAccessor;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;

/**
 * 寻路/交互瞄准的连续时间平滑器。
 *
 * <p>模型：二阶临界阻尼弹簧（ζ=1）+ 目标角速度低通前馈，<b>只对加速度与加加速度（jerk）限幅</b>，
 * 不设任何固定的角速度上限 —— 允许的速度完全由「加速度 + 剩余角度」决定：
 * {@code v_max = sqrt(2·a·|err|)}。因此大角度转向可以非常快，小幅修正自动变慢。
 *
 * <p>状态按渲染帧/客户端 tick 的真实 dt 推进，直接写玩家 yaw/pitch 及 prevYaw/prevPitch，
 * 避免只在 20Hz 跳变造成卡顿感。</p>
 *
 * <p>加速度上限由 {@link PathingConfig#smoothYawAccelMax} / {@link PathingConfig#smoothPitchAccelMax}
 * 提供，可在白紫设置页调整；jerk 上限按固定比例随加速度缩放，保持 S 曲线形状不变。</p>
 *
 * <p>当需要精确物理控制俯仰（游泳水线控制）时使用 {@link #setYawTargetNoPitch(float)}，
 * 由调用方直接写 pitch；其余移动和挖掘/放置/开门瞄准使用 {@link #setTarget(float, float)}。</p>
 */
public final class SmoothAim {

    // 水平转向：临界阻尼弹簧 + 前馈，只限加速度/jerk
    private static final double YAW_OMEGA = 15.0D;
    /** jerk 与加速度的固定比例：保证只调加速度时 S 曲线形状不变。 */
    private static final double YAW_JERK_RATIO = 30.0D;
    private static final double YAW_FF_TAU = 0.06D;
    private static final double YAW_FF_MAX = 260.0D;
    private static final double YAW_FF_JUMP_DEG = 25.0D;

    // 俯仰稍慢、更柔
    private static final double PITCH_OMEGA = 11.0D;
    private static final double PITCH_JERK_RATIO = 30.0D;
    private static final double PITCH_FF_TAU = 0.08D;
    private static final double PITCH_FF_MAX = 180.0D;
    private static final double PITCH_FF_JUMP_DEG = 25.0D;

    /**
     * 精确模式下 ω（弹簧固有频率）的倍数。
     *
     * <h3>为什么提高 ω 而不是加速度</h3>
     * 这是最容易搞错的一点：临界阻尼弹簧的加速度指令是
     * <pre>
     *   desiredAcc = ω²·err + 2ω·(targetVel - vel)
     * </pre>
     * 它<b>只在超过 accelMax 时才被钳位</b>。临界角 {@code err_crit = accelMax / ω²}：
     * 误差小于这个值时，指令值本身就在上限之内，<b>accelMax 完全不参与计算</b>。
     *
     * <p>按本项目默认值算：yaw 的 {@code err_crit = 10000 / 15² ≈ 44°}，
     * 也就是说 90° 以内的转向本来就走不满加速度上限，把 accelMax 翻几倍毫无效果 ——
     * 实测「乘 4 之后速度没变化」正是这个原因。
     *
     * <p>真正决定耗时的是 ω：临界阻尼阶跃响应
     * {@code 1-(1+ωt)e^(-ωt)}，从 90° 收敛到 8° 需要 {@code t ≈ 4/ω}。
     * 所以 ω 乘以 2.5 才能把 267ms 压到 ~107ms。
     *
     * <p>取值 2.5：{@code ω_yaw = 37.5}（90°→8° 约 107ms）、
     * {@code ω_pitch = 27.5}。再高（3.5 以上）会开始有过冲感，
     * 因为这个实现是临界阻尼，提高 ω 会让「到位即停」的观感变硬。
     */
    private static final double PRECISE_OMEGA_MULTIPLIER = 2.5D;

    private static final double TARGET_DT_MIN = 0.01D;
    private static final double TARGET_DT_MAX = 0.15D;
    private static final double FRAME_DT_MIN = 0.0005D;
    private static final double FRAME_DT_MAX = 0.05D;
    private static final long IDLE_RELEASE_NANOS = 1_500_000_000L;

    /**
     * 收敛窗口（度）：误差进入这个范围后，不再走弹簧，而是直接贴合「刹车包络」驱到位。
     *
     * <h3>为什么需要它</h3>
     * 弹簧的加速度指令是 {@code ω²·err}，与误差成正比。误差变小 → 加速度变小 → 速度也变小，
     * 于是它<b>永远不会用满减速能力</b>，按指数渐近逼近。时间常数 {@code 1/ω = 66ms}，
     * 从 8° 收到 1.5° 要 {@code 66·ln(8/1.5) ≈ 111ms} —— 这就是感知到的「拖尾」。
     *
     * <p>进入本窗口后改用 {@code v = √(2a|err|)}（时间最优的刹车曲线）：
     * 从 9° 收到 0 只需 {@code √(2·9/4000) ≈ 67ms}，且同样不超调，
     * 因为它每一步的速度都恰好是「当前减速度还能刹住」的极限。
     *
     * <h3>为什么不设更大</h3>
     * 窗口太大时，弹簧段占总行程太少，大角度转向会失去 S 曲线的柔顺感；
     * 8° 只占 90° 行程的最后 9%，观感上察觉不到切换。
     */
    private static final double SNAP_DEG = 8.0D;

    /** 收敛窗口内的收尾阈值：误差小于它直接吸附，避免浮点尾巴。 */
    private static final double SNAP_ZERO_DEG = 0.35D;

    /**
     * 精确动作（放置 / 挖掘 / 开门）的加速度倍数。
     *
     * <h3>为什么精确动作要更快</h3>
     * 走位瞄准的目标是「看起来自然」，柔和优先；而放置方块、挖掘、开门是<b>功能动作</b>：
     * 视角没到位的每一 tick 都是纯粹的延误，玩家只会觉得「卡」。
     *
     * <p>三者的差别在数值上很明显：走位时 pitch 通常只需在 ±10° 内微调；
     * 而搭桥要低头看向脚下的侧面，pitch 要从 10° 摆到 50° 以上。
     * 按 {@code t = 2√(θ/a)} 算，40° 的俯仰摆动：
     * <pre>
     *   a = 2000 °/s²（走位参数）→ 235 ms
     *   a = 8000 °/s²（本倍数）  → 118 ms
     * </pre>
     *
     * <h3>为什么是 4</h3>
     * 2 倍只省 29%（平方根关系），观感上仍偏慢；4 倍把耗时砍半，
     * 且因为收敛段走的是「恰好能刹住」的刹车曲线，加速到 4 倍也不会过冲。
     */
    private static final double PRECISE_ACCEL_MULTIPLIER = 4.0D;

    /**
     * 精确模式的保持时间（纳秒）。
     *
     * <p>精确动作每 tick 都会重新声明目标，所以这个时间只需覆盖「两次声明之间的间隔」
     * （50 ms / tick）。留 8 倍余量是为了容忍卡顿与丢帧，
     * 同时保证动作结束后走位瞄准能在 400 ms 内自动恢复，不会永久卡死。
     */
    private static final long PRECISE_HOLD_NANOS = 400_000_000L;

    /** 精确模式的截止时刻；在此之前走位瞄准不得改写目标。 */
    private static long preciseUntilNanos;

    /** 本步是否走精确快速通道（由最近一次设置目标的调用决定）。 */
    private static boolean preciseThisStep;

    private static boolean active;
    private static boolean yawSmooth = true;
    private static boolean pitchSmooth = true;

    private static long lastStepNanos;
    private static long lastTargetNanos;
    private static long yawTargetChangeNanos;
    private static long pitchTargetChangeNanos;

    private static double yaw;
    private static double pitch;
    private static double yawVel;
    private static double pitchVel;
    private static double yawAcc;
    private static double pitchAcc;

    private static double targetYaw;
    private static double targetPitch;
    private static double targetYawVel;
    private static double targetPitchVel;

    /**
     * 服务端当前认为的玩家朝向：即上一次 {@code sendMovementPackets()} 发送给服务端的
     * {@code lastYaw/lastPitch}。
     *
     * <p>放置/使用方块时，{@code PlayerInteractBlockC2SPacket} 只携带 hand 和命中点，服务端
     * 决定楼梯/门/木桶等朝向时读取的是服务端玩家实体自己的 yaw/pitch（来自移动包）。而
     * {@link #update()} 会在渲染帧里连续改写玩家朝向，客户端 tick 开头（START_CLIENT_TICK）
     * 就发交互包，早于本 tick 末尾的 {@code sendMovementPackets()}。因此服务端看到的朝向
     * 至少落后一个 tick；如果渲染帧里已经转到目标角，客户端预测正确但服务端仍用旧朝向，
     * 就会放出旋转了 90°/180° 的楼梯、门、木桶等。
     *
     * <p>这里记录最近一次真正发给服务端的朝向，{@link #isAimed(float)} 额外要求客户端
     * 当前朝向与之完全一致，保证“准星预测通过”时服务端也会用同一个朝向计算方块状态。
     */
    private static boolean hasServerRotation;
    private static int serverRotationEntityId = Integer.MIN_VALUE;
    private static float serverRotationYaw;
    private static float serverRotationPitch;

    private SmoothAim() {
    }

    /**
     * 同时平滑 yaw 和 pitch（走位瞄准）。
     *
     * <p><b>会被精确模式挡住</b>：放置/挖掘/开门通过 {@link #setPreciseTarget} 占用优先窗期间，
     * 本方法直接返回，避免走位瞄准覆盖掉"必须对准"的目标。
     * 这是两者互不干扰的机制保证，而不是靠调用顺序碰巧正确。
     */
    public static void setTarget(float targetYawDeg, float targetPitchDeg) {
        if (isPreciseActive()) {
            return;
        }
        setTargetInternal(targetYawDeg, targetPitchDeg, false);
    }

    /**
     * <b>精确模式</b>：设置目标 + 走快速通道，并占用优先级。
     *
     * <p>用于放置方块、挖掘、开门这类「必须尽快对准，对准才能继续」的动作。
     * 与 {@link #setTarget} 的区别有两点：
     * <ol>
     *   <li>加速度上限乘以 {@link #PRECISE_ACCEL_MULTIPLIER}，转向耗时约减半；</li>
     *   <li>声明优先级，在 {@link #PRECISE_HOLD_NANOS} 内走位瞄准
     *       （{@link #setTarget} / {@link #setYawTarget}）<b>不会</b>覆盖这个目标。</li>
     * </ol>
     *
     * <p>优先级用「时间窗」而不是显式的 begin/end：精确动作每 tick 重新声明一次，
     * 窗自然延续；动作停止后最多 400 ms 自动失效，不会因为漏写释放而卡死。
     */
    public static void setPreciseTarget(float targetYawDeg, float targetPitchDeg) {
        preciseUntilNanos = System.nanoTime() + PRECISE_HOLD_NANOS;
        setTargetInternal(targetYawDeg, targetPitchDeg, true);
    }

    /**
     * 当前是否处于精确模式优先期内。
     *
     * <p>走位瞄准在设置目标前应查询它，避免把放置/挖掘/开门的精确目标覆盖掉。
     */
    public static boolean isPreciseActive() {
        return System.nanoTime() < preciseUntilNanos;
    }

    /** 放弃精确模式（停止任务/切换动作时调用）。 */
    public static void releasePrecise() {
        preciseUntilNanos = 0L;
    }

    private static void setTargetInternal(float targetYawDeg, float targetPitchDeg, boolean precise) {
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        if (!pitchSmooth) {
            pitch = player.getPitch();
            pitchVel = 0.0D;
            pitchAcc = 0.0D;
            targetPitch = MathHelper.clamp(pitch, -90.0D, 90.0D);
            targetPitchVel = 0.0D;
            pitchTargetChangeNanos = now;
            pitchSmooth = true;
        }
        yawSmooth = true;
        preciseThisStep = precise;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetPitch = MathHelper.clamp(targetPitchDeg, -90.0F, 90.0F);
            targetYawVel = 0.0D;
            targetPitchVel = 0.0D;
            yawTargetChangeNanos = now;
            pitchTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
            updatePitchTarget(targetPitchDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 只平滑 yaw，不改写俯仰（跑酷/下落等保持既有俯仰状态）。 */
    public static void setYawTarget(float targetYawDeg) {
        // 精确动作（放置/挖掘/开门）占用期间不允许走位瞄准改写目标。
        if (isPreciseActive()) {
            return;
        }
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        yawSmooth = true;
        preciseThisStep = false;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetYawVel = 0.0D;
            yawTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 只平滑 yaw；俯仰由调用方直接逐 tick 控制（游泳水线/垂直物理），平滑器不再写 pitch。 */
    public static void setYawTargetNoPitch(float targetYawDeg) {
        // 精确动作占用期间不接管（游泳与放置不会同时发生，这里只是防御）
        if (isPreciseActive()) {
            return;
        }
        ClientPlayerEntity player = currentPlayer();
        if (player == null) {
            return;
        }
        long now = System.nanoTime();
        boolean first = !active;
        if (first) {
            activate(player, now);
        }
        yawSmooth = true;
        pitchSmooth = false;
        preciseThisStep = false;
        if (first) {
            targetYaw = MathHelper.wrapDegrees(targetYawDeg);
            targetYawVel = 0.0D;
            yawTargetChangeNanos = now;
        } else {
            updateYawTarget(targetYawDeg, now);
        }
        lastTargetNanos = now;
    }

    /** 释放平滑器（停止寻路/进入自由相机/手动改视角时调用），不再覆盖玩家朝向。 */
    public static void reset() {
        active = false;
        yawVel = 0.0D;
        pitchVel = 0.0D;
        yawAcc = 0.0D;
        pitchAcc = 0.0D;
        targetYawVel = 0.0D;
        targetPitchVel = 0.0D;
        // 一并清掉精确模式，否则停止后走位瞄准会被残留的优先窗挡住 400ms
        preciseUntilNanos = 0L;
        preciseThisStep = false;
    }

    public static boolean isActive() {
        return active;
    }

    /** 由 ClientPlayerEntityMixin 在 sendMovementPackets 返回后调用，记录服务端已知朝向。 */
    public static void onMovementPacketsSent(int entityId, float sentYaw, float sentPitch) {
        serverRotationEntityId = entityId;
        serverRotationYaw = sentYaw;
        serverRotationPitch = sentPitch;
        hasServerRotation = true;
    }

    /**
     * 客户端当前朝向是否已经确实同步到服务端（最近一次移动包携带的朝向与当前玩家朝向一致）。
     * 交互包与移动包走同一连接，顺序有保证，因此只要移动包已经带着当前朝向发出，
     * 随后的右键放置包在服务端也会读到同一朝向。
     */
    public static boolean isRotationSyncedToServer(ClientPlayerEntity player) {
        if (player == null || !hasServerRotation || player.getId() != serverRotationEntityId) {
            return false;
        }
        return Math.abs(MathHelper.wrapDegrees(player.getYaw() - serverRotationYaw)) <= 1.0E-3F
                && Math.abs(player.getPitch() - serverRotationPitch) <= 1.0E-3F;
    }

    /** 当前平滑后的实际朝向是否已经对准目标（yaw、pitch 误差均不超过 toleranceDeg），且已同步到服务端。 */
    public static boolean isAimed(float toleranceDeg) {
        ClientPlayerEntity player = currentPlayer();
        if (!active || player == null) {
            return true;
        }
        if (yawSmooth && Math.abs(MathHelper.wrapDegrees(targetYaw - player.getYaw())) > toleranceDeg) {
            return false;
        }
        if (pitchSmooth && Math.abs(targetPitch - player.getPitch()) > toleranceDeg) {
            return false;
        }
        // 服务端放置状态取决于服务端实体朝向（上一 tick 的移动包）；未同步完成前不能点击，
        // 否则会出现“客户端预测朝向正确、服务端按旧朝向放反”的楼梯/门/木桶。
        return isRotationSyncedToServer(player);
    }

    /** 每个渲染帧 + 客户端 tick 调用；用真实经过时间推进弹簧，输出写到玩家实体。 */
    public static void update() {
        if (!active) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        ClientPlayerEntity player = currentPlayer();
        if (player == null || client == null || client.world == null || FreeCamera.isActive()) {
            reset();
            return;
        }
        long now = System.nanoTime();
        if (now - lastTargetNanos > IDLE_RELEASE_NANOS) {
            active = false;
            return;
        }
        double dt = (now - lastStepNanos) / 1_000_000_000.0D;
        lastStepNanos = now;
        if (dt < FRAME_DT_MIN) {
            return;
        }
        if (dt > FRAME_DT_MAX) {
            dt = FRAME_DT_MAX;
        }
        if (yawSmooth) {
            stepYaw(dt);
        }
        if (pitchSmooth) {
            stepPitch(dt);
        }
        apply(player);
    }

    private static ClientPlayerEntity currentPlayer() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null || FreeCamera.isActive()) {
            return null;
        }
        return client.player;
    }

    private static void activate(ClientPlayerEntity player, long now) {
        active = true;
        yaw = MathHelper.wrapDegrees(player.getYaw());
        pitch = MathHelper.clamp(player.getPitch(), -90.0F, 90.0F);
        yawVel = 0.0D;
        pitchVel = 0.0D;
        yawAcc = 0.0D;
        pitchAcc = 0.0D;
        targetYaw = yaw;
        targetPitch = pitch;
        targetYawVel = 0.0D;
        targetPitchVel = 0.0D;
        yawSmooth = true;
        pitchSmooth = true;
        lastStepNanos = now;
        lastTargetNanos = now;
        yawTargetChangeNanos = now;
        pitchTargetChangeNanos = now;
    }

    private static void updateYawTarget(float newTargetDeg, long now) {
        double newTarget = MathHelper.wrapDegrees(newTargetDeg);
        double dtTarget = (now - yawTargetChangeNanos) / 1_000_000_000.0D;
        if (dtTarget < TARGET_DT_MIN) {
            targetYaw = newTarget;
            yawTargetChangeNanos = now;
            return;
        }
        dtTarget = Math.min(TARGET_DT_MAX, dtTarget);
        double d = MathHelper.wrapDegrees(newTarget - targetYaw);
        if (Math.abs(d) > YAW_FF_JUMP_DEG) {
            // 目标跳变（换节点 / 掉头 / 俯仰切瞄准）：不把跳变量当角速度前馈，否则会灌进上千°/s 的假速度并自转
            targetYawVel = 0.0D;
        } else {
            double rawVel = Math.abs(d) < 0.05D ? 0.0D : d / dtTarget;
            rawVel = clamp(rawVel, -YAW_FF_MAX, YAW_FF_MAX);
            double alpha = 1.0D - Math.exp(-dtTarget / YAW_FF_TAU);
            targetYawVel += (rawVel - targetYawVel) * alpha;
        }
        targetYaw = newTarget;
        yawTargetChangeNanos = now;
    }

    private static void updatePitchTarget(float newTargetDeg, long now) {
        double newTarget = MathHelper.clamp(newTargetDeg, -90.0D, 90.0D);
        double dtTarget = (now - pitchTargetChangeNanos) / 1_000_000_000.0D;
        if (dtTarget < TARGET_DT_MIN) {
            targetPitch = newTarget;
            pitchTargetChangeNanos = now;
            return;
        }
        dtTarget = Math.min(TARGET_DT_MAX, dtTarget);
        double d = newTarget - targetPitch;
        if (Math.abs(d) > PITCH_FF_JUMP_DEG) {
            targetPitchVel = 0.0D;
        } else {
            double rawVel = Math.abs(d) < 0.05D ? 0.0D : d / dtTarget;
            rawVel = clamp(rawVel, -PITCH_FF_MAX, PITCH_FF_MAX);
            double alpha = 1.0D - Math.exp(-dtTarget / PITCH_FF_TAU);
            targetPitchVel += (rawVel - targetPitchVel) * alpha;
        }
        targetPitch = newTarget;
        pitchTargetChangeNanos = now;
    }

    /**
     * 本步生效的加速度上限。
     *
     * <p>精确模式下乘以 {@link #PRECISE_ACCEL_MULTIPLIER}。
     * 注意：这个值<b>只在误差大于 {@code accelMax/ω²} 时才起作用</b>，
     * 小角度转向的耗时由 ω 决定，见 {@link #PRECISE_OMEGA_MULTIPLIER}。
     */
    private static double effectiveAccel(double base) {
        return fastMode() ? base * PRECISE_ACCEL_MULTIPLIER : base;
    }

    /** 本步生效的 ω（弹簧固有频率）。精确模式下更快，是转向提速的主要来源。 */
    private static double effectiveOmega(double base) {
        return fastMode() ? base * PRECISE_OMEGA_MULTIPLIER : base;
    }

    /**
     * 本帧是否走快速通道。
     *
     * <p><b>必须按「优先窗」判断，不能只看 {@link #preciseThisStep}</b>：
     * {@code update()} 是每个<b>渲染帧</b>调用的（60~200 fps），
     * 而精确动作是在<b>客户端 tick</b>（20 Hz）里声明的。
     * 如果只看 {@code preciseThisStep}，那么每 3~10 帧里只有 1 帧是快通道，
     * 其余帧都退回普通速度 —— 这就是「改了之后感觉没变化」的真正原因。
     *
     * <p>优先窗由 {@link #setPreciseTarget} 每次声明时续期 400ms，
     * 因此只要动作还在继续，窗口就一直开着，所有渲染帧都走快通道。
     */
    private static boolean fastMode() {
        return preciseThisStep || isPreciseActive();
    }

    private static void stepYaw(double dt) {
        double err = MathHelper.wrapDegrees(targetYaw - yaw);

        // 收敛段：误差进入窗口后走时间最优刹车曲线，不再由弹簧渐近逼近。
        if (Math.abs(err) <= SNAP_DEG) {
            convergeYaw(err, dt);
            return;
        }

        double accelMax = effectiveAccel(PathingConfig.smoothYawAccelMax);
        double omega = effectiveOmega(YAW_OMEGA);
        double desiredAcc = omega * omega * err
                + 2.0D * omega * (targetYawVel - yawVel);
        desiredAcc = clamp(desiredAcc, -accelMax, accelMax);
        double maxDeltaAcc = accelMax * YAW_JERK_RATIO * dt;
        yawAcc = clamp(yawAcc + clamp(desiredAcc - yawAcc, -maxDeltaAcc, maxDeltaAcc),
                -accelMax, accelMax);
        // 只有「用当前加速度在剩余角度内能刹停」这一条约束，不再叠加任何固定速度上限。
        // 大角度时该值可达 sqrt(2*a*180)，小角度时自动收紧 —— 这正是纯加速度限幅的物理含义。
        // 保留它是必需的：去掉会让弹簧冲过目标后反向振荡（表现为自旋）。
        //
        // 第二项 |err|/dt 是离散化保护，不是速度上限：它等于「本步恰好抵达目标」所需的速度，
        // 随 dt 自动缩放，不会引入人为的固定值。没有它时，高加速度 + 低帧率下
        // 单步位移可能远超剩余角度，造成越过目标后回摆。
        double speedCap = Math.min(
                Math.sqrt(2.0D * accelMax * Math.abs(err)),
                Math.abs(err) / Math.max(dt, 1.0E-6D));
        yawVel = clamp(yawVel + yawAcc * dt, -speedCap, speedCap);
        yaw = MathHelper.wrapDegrees(yaw + yawVel * dt);
    }

    /**
     * 收敛段的 yaw 推进：贴着时间最优刹车曲线直接到位。
     *
     * <p>速度的目标值就是刹车包络本身 {@code v = √(2a|err|)}：
     * 以这个速度前进，在任意时刻都恰好能用满减速度刹停，因此既最快又不过冲。
     *
     * <p>仍受加速度上限约束（速度变化不超过 {@code a·dt}），所以不会出现速度突变；
     * 但因为误差小、行程短，这段通常只有一两次加速度台阶就结束。
     */
    private static void convergeYaw(double err, double dt) {
        if (Math.abs(err) < SNAP_ZERO_DEG) {
            yaw = targetYaw;
            yawVel = 0.0D;
            yawAcc = 0.0D;
            return;
        }
        double accelMax = effectiveAccel(PathingConfig.smoothYawAccelMax);
        double sign = Math.signum(err);

        // 时间最优刹车速度：从这里开始以 accelMax 减速，恰好停在目标上
        double envelope = Math.sqrt(2.0D * accelMax * Math.abs(err));
        // 单步可达上限：不能让一步跨过目标
        double stepCap = Math.abs(err) / Math.max(dt, 1.0E-6D);
        double wantVel = sign * Math.min(envelope, stepCap);

        double maxDeltaV = accelMax * dt;
        double oldVel = yawVel;
        double newVel = oldVel + clamp(wantVel - oldVel, -maxDeltaV, maxDeltaV);
        // 再次夹到「不越过目标」的范围内，浮点误差也不会跳过
        newVel = clamp(newVel, -stepCap, stepCap);

        yawVel = newVel;
        yaw = MathHelper.wrapDegrees(yaw + newVel * dt);
        // 记录本步实际发生的加速度，供诊断
        yawAcc = clamp((newVel - oldVel) / Math.max(dt, 1.0E-6D), -accelMax, accelMax);
    }

    private static void stepPitch(double dt) {
        double err = targetPitch - pitch;

        // 收敛段：与 yaw 同样的时间最优刹车曲线（见 convergeYaw 的推导）
        if (Math.abs(err) <= SNAP_DEG) {
            convergePitch(err, dt);
            return;
        }

        double accelMax = effectiveAccel(PathingConfig.smoothPitchAccelMax);
        double omega = effectiveOmega(PITCH_OMEGA);
        double desiredAcc = omega * omega * err
                + 2.0D * omega * (targetPitchVel - pitchVel);
        desiredAcc = clamp(desiredAcc, -accelMax, accelMax);
        double maxDeltaAcc = accelMax * PITCH_JERK_RATIO * dt;
        pitchAcc = clamp(pitchAcc + clamp(desiredAcc - pitchAcc, -maxDeltaAcc, maxDeltaAcc),
                -accelMax, accelMax);
        double speedCap = Math.min(
                Math.sqrt(2.0D * accelMax * Math.abs(err)),
                Math.abs(err) / Math.max(dt, 1.0E-6D));
        pitchVel = clamp(pitchVel + pitchAcc * dt, -speedCap, speedCap);
        pitch += pitchVel * dt;
        if (pitch >= 90.0D) {
            pitch = 90.0D;
            if (pitchVel > 0.0D) {
                pitchVel = 0.0D;
            }
        } else if (pitch <= -90.0D) {
            pitch = -90.0D;
            if (pitchVel < 0.0D) {
                pitchVel = 0.0D;
            }
        }
    }

    /** 收敛段的 pitch 推进（与 {@link #convergeYaw} 同构）。 */
    private static void convergePitch(double err, double dt) {
        if (Math.abs(err) < SNAP_ZERO_DEG) {
            pitch = targetPitch;
            pitchVel = 0.0D;
            pitchAcc = 0.0D;
            return;
        }
        double accelMax = effectiveAccel(PathingConfig.smoothPitchAccelMax);
        double sign = Math.signum(err);

        double envelope = Math.sqrt(2.0D * accelMax * Math.abs(err));
        double stepCap = Math.abs(err) / Math.max(dt, 1.0E-6D);
        double wantVel = sign * Math.min(envelope, stepCap);

        double maxDeltaV = accelMax * dt;
        double oldVel = pitchVel;
        double newVel = oldVel + clamp(wantVel - oldVel, -maxDeltaV, maxDeltaV);
        newVel = clamp(newVel, -stepCap, stepCap);

        pitchVel = newVel;
        pitch += newVel * dt;
        pitchAcc = clamp((newVel - oldVel) / Math.max(dt, 1.0E-6D), -accelMax, accelMax);

        if (pitch >= 90.0D) {
            pitch = 90.0D;
            pitchVel = 0.0D;
        } else if (pitch <= -90.0D) {
            pitch = -90.0D;
            pitchVel = 0.0D;
        }
    }

    private static void apply(ClientPlayerEntity player) {
        EntityAccessor accessor = (EntityAccessor) player;
        if (yawSmooth) {
            float outYaw = (float) MathHelper.wrapDegrees(yaw);
            accessor.autobridge$setPrevYaw(outYaw);
            accessor.autobridge$setYaw(outYaw);
            player.prevHeadYaw = outYaw;
            player.headYaw = outYaw;
            player.setHeadYaw(outYaw);
        }
        if (pitchSmooth) {
            float outPitch = (float) MathHelper.clamp(pitch, -90.0D, 90.0D);
            accessor.autobridge$setPrevPitch(outPitch);
            accessor.autobridge$setPitch(outPitch);
        }
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : Math.min(value, max);
    }
}
