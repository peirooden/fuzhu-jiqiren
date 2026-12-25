package com.autobridge.path.movement;

/**
 * 神桥（GodBridge）几何与单 tick 决策（移植自 Soprano {@code GodBridge}）。
 *
 * <p>纯函数部分只管“玩家中心越过支撑块边缘多少格 {@code e}”与俯仰角/潜行/点击决策；
 * 真正的方块/物品/视线校验与输入写入由 {@link MovementTraverse} 完成。
 */
public final class GodBridge {

    /**
     * 是否启用神桥执行。默认关闭（对齐 Soprano 的 {@code allowGodBridge=false}）：
     * 正式配置项应在 {@code PathingConfig} 中暴露后同步写入此开关。
     */
    public static boolean enabled = false;

    /** 站立时眼睛相对脚底的高度。 */
    public static final double EYE = 1.62D;
    /** 玩家碰撞盒半宽：盒子仍与支撑块重叠时不会掉下去。 */
    public static final double HALF_WIDTH = 0.3D;
    /** 容错余量。 */
    public static final double MARGIN = 0.03D;
    /** 没有方块或潜行时，一个 tick 结束时中心最多越过边缘的距离。 */
    public static final double SAFE_END = HALF_WIDTH - MARGIN;
    /** 原版把按键输入乘上这个系数变为加速度。 */
    public static final double INPUT_SCALE = 0.98D;
    /** 0.6 摩擦方块一个 tick 后保留的速度比例（0.6 * 0.91）。 */
    public static final double GROUND_DRAG = 0.546D;
    /** 最接近平面时的瞄准距离下限。 */
    public static final double MIN_AIM = 0.05D;
    /** 瞄准面深度：0 是上沿，1 是下沿，0.5 最居中。 */
    public static final double FACE_AIM = 0.5D;
    /** 横向偏移容差：进入/继续/放弃神桥。 */
    public static final double ENTRY_LATERAL = 0.3D;
    public static final double BAIL_LATERAL = 0.4D;
    public static final double ENTRY_LATERAL_SPEED = 0.06D;

    public record Plan(boolean click, boolean sneak, boolean abandon, double pitch) {
    }

    /** 每条移动边独立的神桥执行状态。 */
    public static final class Session {
        public enum State {
            UNDECIDED, RIDING, DONE
        }

        public State state = State.UNDECIDED;
        public boolean clicked;
        /** 放弃神桥的这一 tick 让普通潜行搭桥路径强制潜行。 */
        public boolean forceSneak;

        public void reset() {
            this.state = State.UNDECIDED;
            this.clicked = false;
            this.forceSneak = false;
        }

        public boolean consumeForceSneak() {
            boolean v = this.forceSneak;
            this.forceSneak = false;
            return v;
        }
    }

    private GodBridge() {
    }

    /** 按住后退键（不疾跑）每 tick 的加速度。 */
    public static double accel(double speedAttribute) {
        return speedAttribute * INPUT_SCALE;
    }

    /** 本 tick 中心移动距离：带入 tick 的速度加上本 tick 加速度。 */
    public static double step(double velocity, double accel) {
        return velocity + accel;
    }

    /** 本 tick 移动 {@code moved} 后带出 tick 的速度。 */
    public static double carry(double moved) {
        return moved * GROUND_DRAG;
    }

    /** 中心越过边缘 {@code e} 格时，让射线命中面深度 {@link #FACE_AIM} 的俯仰角（度，向下为正）。 */
    public static double aimPitch(double e) {
        return Math.toDegrees(Math.atan2(EYE + FACE_AIM, Math.max(e, MIN_AIM)));
    }

    /** 从越过边缘 {@code e} 的眼睛位置、俯仰角 {@code pitchDegrees} 射出，落到目标面的深度。 */
    public static double depthHit(double pitchDegrees, double e) {
        return e * Math.tan(Math.toRadians(pitchDegrees)) - EYE;
    }

    public static boolean depthOnFace(double depth) {
        return depth >= 0.0D && depth <= 1.0D;
    }

    /** 一个 tick 的完整决策。 */
    public static Plan decide(double e, double velocity, double accel, boolean onFace, boolean clickReady) {
        double next = e + step(velocity, accel);
        double pitch = aimPitch(next);
        if (onFace && clickReady && e > 0.0D) {
            // 放置发生在玩家移动之前，所以点击这一 tick 不需要潜行
            return new Plan(true, false, false, pitch);
        }
        if (next > SAFE_END) {
            // 本 tick 不点击且会走出去：立刻潜行，原版会钳制本 tick 的位移
            return new Plan(false, true, true, pitch);
        }
        return new Plan(false, false, false, pitch);
    }

    /** 玩家中心沿行进方向越过支撑块 ({@code srcX, srcZ}) 边缘的距离（负值表示还在块上）。 */
    public static double pastEdge(double px, double pz, int srcX, int srcZ, int dx, int dz) {
        return (px - (srcX + 0.5D)) * dx + (pz - (srcZ + 0.5D)) * dz - 0.5D;
    }

    /** 速度在行进方向上的分量。 */
    public static double along(double vx, double vz, int dx, int dz) {
        return vx * dx + vz * dz;
    }

    /** 中心偏离桥中线的横向距离。 */
    public static double lateral(double px, double pz, int srcX, int srcZ, int dx, int dz) {
        return -(px - (srcX + 0.5D)) * dz + (pz - (srcZ + 0.5D)) * dx;
    }

    /** 横向速度分量。 */
    public static double lateralSpeed(double vx, double vz, int dx, int dz) {
        return -vx * dz + vz * dx;
    }

    /** 面向来路方向的 yaw：看向刚好与行进方向相反的视线。 */
    public static float facingYaw(int dx, int dz) {
        return (float) Math.toDegrees(Math.atan2(dx, -dz));
    }
}
