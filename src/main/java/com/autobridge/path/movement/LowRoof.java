package com.autobridge.path.movement;

import net.minecraft.block.BlockState;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;

/**
 * 低矮顶盖水域的处理（移植自 Soprano {@code LowRoof}）。
 *
 * <p>水面上方有低顶盖时，客户端泳姿与服务端站立碰撞盒可能不一致；此工具判断目标列是否
 * “站不直”（{@link #tooLow}），并给出换气/进入低洞时的行为（下沉后钻入、保持站立而不是一直顶头）。
 */
public final class LowRoof {

    static final double STANDING_HEIGHT = 1.8D;
    static final double STANDING_EYE = 1.62D;
    /** 原版检查眼睛位置时向下偏移 1/9 格。 */
    static final double EYE_CHECK_DROP = 0.11111111D;

    /** 无疾跑水中下沉预算（tick）：40 tick 足够沉到顶盖下方。 */
    static final int LIP_TICKS = 40;

    public enum Forward {
        GO, HOLD, GIVE_UP
    }

    public interface Column {
        /** 此处水面最高点；本列在脚所在高度没有水时为 {@code NaN}。 */
        double waterTop();

        /** 仅看碰撞盒：脚在 {@code feetY} 时站立盒是否能放下（恰好贴合也算通过）。 */
        boolean standingFits(double feetY);

        /** 站立盒在 {@code feetY} 时最先碰到的顶盖绝对 Y 坐标。 */
        double roofOver(double feetY);
    }

    private LowRoof() {
    }

    /** 游泳时脚应保持的水线高度（与 {@link MovementSwim} 水线控制共用）。 */
    static double waterline(double waterTop, int destY) {
        return Math.max(waterTop - MovementSwim.SWIM_WATERLINE_DEPTH, destY + MovementSwim.SWIM_DEST_CLEARANCE);
    }

    /**
     * 服务端的判定：在站立盒能放下的最高处，眼睛是否仍在水下。
     * 如果眼睛在水下（睡莲、淹水隧道），服务端也会进入泳姿，我们可继续保持游泳；
     * 如果不在水下，服务端保持 1.8 格站立，我们也必须站立。
     */
    public static boolean tooLow(Column column, int destY) {
        double top = column.waterTop();
        if (Double.isNaN(top)) {
            return false;
        }
        double target = waterline(top, destY);
        if (column.standingFits(target)) {
            return false;
        }
        double cap = column.roofOver(target) - STANDING_HEIGHT;
        return cap + STANDING_EYE - EYE_CHECK_DROP >= top;
    }

    /** 从脚所在格向上找这一列水面的最高点。 */
    public static double waterTop(World world, int x, int feetY, int z) {
        BlockPos.Mutable pos = new BlockPos.Mutable(x, feetY, z);
        if (!isWater(world.getFluidState(pos))) {
            pos.setY(feetY - 1);
            if (!isWater(world.getFluidState(pos))) {
                return Double.NaN;
            }
        }
        for (int up = 0; up < Surfacing.REACH; up++) {
            BlockPos.Mutable above = new BlockPos.Mutable(pos.getX(), pos.getY() + 1, pos.getZ());
            if (!isWater(world.getFluidState(above))) {
                return pos.getY() + (double) world.getFluidState(pos).getHeight(world, pos);
            }
            pos.set(above);
        }
        return Double.NaN;
    }

    private static boolean isWater(FluidState fluid) {
        return fluid.isIn(FluidTags.WATER);
    }

    /** 取得某列（按脚所在方块 Y）的低顶盖判定视图。 */
    public static Column column(World world, int x, int feetBlockY, int z) {
        double top = waterTop(world, x, feetBlockY, z);
        return new Column() {
            @Override
            public double waterTop() {
                return top;
            }

            @Override
            public boolean standingFits(double feetY) {
                return LowRoof.standingFits(world, x, z, feetY);
            }

            @Override
            public double roofOver(double feetY) {
                return LowRoof.roofOver(world, x, z, feetY);
            }
        };
    }

    /** 站立碰撞盒（1.8 格高）是否能在该列放下。 */
    static boolean standingFits(World world, int x, int z, double feetY) {
        return firstCollisionTop(world, x, z, feetY, STANDING_HEIGHT) == Double.POSITIVE_INFINITY;
    }

    /** 站立盒最先碰到的碰撞面绝对 Y（没有碰撞返回正无穷）。 */
    static double roofOver(World world, int x, int z, double feetY) {
        return firstCollisionTop(world, x, z, feetY, 4.0D);
    }

    private static double firstCollisionTop(World world, int x, int z, double feetY, double span) {
        double top = feetY + span;
        int y0 = (int) Math.floor(feetY);
        int y1 = (int) Math.floor(top - 1.0E-7D);
        for (int y = y0; y <= y1; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = world.getBlockState(pos);
            VoxelShape shape = state.getCollisionShape(world, pos);
            if (shape.isEmpty()) {
                continue;
            }
            double min = y + shape.getMin(Direction.Axis.Y);
            double max = y + shape.getMax(Direction.Axis.Y);
            if (max > feetY + 1.0E-7D && min < top - 1.0E-7D) {
                return Math.max(min, feetY);
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    /** 低顶盖下是否应保持站立姿态并按跳（下降/上浮阶段不按）。 */
    static boolean jump(boolean ownLow, boolean standingPose, double feetY, int destY) {
        return ownLow && standingPose && feetY < destY + MovementSwim.BOB_CLEARANCE;
    }

    /** 低洞入口是否继续向前移动（只在同层、运行中、非强制瞄准时前推）。 */
    static boolean leanIn(Forward forward, boolean running, boolean forcedAim, int feetBlock, int srcY, int destY) {
        return forward == Forward.GO && running && !forcedAim && srcY == destY && feetBlock < destY;
    }

    /** 从开阔水域进入低顶盖区域的“先下沉再钻入”限时器。 */
    public static final class Lip {

        private int held;

        void reset() {
            this.held = 0;
        }

        public Forward tick(boolean ownLow, boolean destLow, boolean fitsAtDest, boolean running) {
            if (ownLow || !destLow || fitsAtDest) {
                this.held = 0;
                return Forward.GO;
            }
            if (!running) {
                return Forward.HOLD;
            }
            return this.held++ < LIP_TICKS ? Forward.HOLD : Forward.GIVE_UP;
        }
    }
}
