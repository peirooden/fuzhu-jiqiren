package com.autobridge.core;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

/**
 * 放置目标 + 瞄准角计算（参照 Baritone 的 {@code possibleToPlace} / {@code RayTraceUtils}）。
 *
 * <p>斜向移动时返回两个分量方向（如 W+D → [EAST, SOUTH]）。原版几何上对角格不能直接放
 * （与支撑块不正交相邻），所以对每个分量各算一个候选目标，用真实射线验证能否打到对应侧面，
 * 选探出更深的那个放——自然形成之字形阶梯。
 */
public final class BridgeAim {

    /** 要补的格子及其支撑面。 */
    public record Aim(Direction side, BlockPos support, BlockPos target) {
    }

    /** 一次成功的瞄准：朝向 + 该朝向下的真实射线命中。 */
    public record Aimed(float yaw, float pitch, BlockHitResult hit) {
    }

    private static final Direction[] NONE = new Direction[0];

    /** 轴向死区：分量小于该值不算一个行进方向（避免直视轴附近误加第二方向）。 */
    private static final double AXIS_DEADZONE = 0.1D;

    private BridgeAim() {
    }

    /**
     * 由玩家真实朝向 + WASD 输入算出世界行进方向分量（1~2 个，主轴在前）。
     * 斜向移动会返回两个正交方向。
     */
    public static Direction[] movementDirections(float yaw, float forward, float sideways) {
        if (forward == 0.0F && sideways == 0.0F) {
            return NONE;
        }
        double r = Math.toRadians(yaw);
        double wx = -Math.sin(r) * forward + Math.cos(r) * sideways;
        double wz = Math.cos(r) * forward + Math.sin(r) * sideways;

        Direction dx = Math.abs(wx) >= AXIS_DEADZONE ? (wx >= 0.0D ? Direction.EAST : Direction.WEST) : null;
        Direction dz = Math.abs(wz) >= AXIS_DEADZONE ? (wz >= 0.0D ? Direction.SOUTH : Direction.NORTH) : null;

        if (dx != null && dz != null) {
            return Math.abs(wx) >= Math.abs(wz)
                    ? new Direction[]{dx, dz}
                    : new Direction[]{dz, dx};
        }
        if (dx != null) {
            return new Direction[]{dx};
        }
        if (dz != null) {
            return new Direction[]{dz};
        }
        return NONE;
    }

    /**
     * 给定支撑块与方向，算目标格：{@code target = support.offset(dir)}。
     * 目标格必须是空气；否则返回 null（那边已经有方块）。
     */
    public static Aim compute(World world, BlockPos support, Direction dir) {
        if (support == null || dir == null || dir.getAxis() == Direction.Axis.Y) {
            return null;
        }
        BlockPos target = support.offset(dir);
        if (target.equals(support) || isSolid(world, target)) {
            return null;
        }
        return new Aim(dir, support, target);
    }

    /**
     * 从眼睛朝支撑块朝 target 的那面算朝向，并用该朝向做真实射线检测。
     * 面中心打不到时依次尝试面下方/上方几个点（同 Baritone 的侧面偏移思路）。
     *
     * @return null = 还没探出到能看见这个侧面的位置，或射线被挡住
     */
    public static Aimed aimAtFace(ClientPlayerEntity player, World world, Aim aim, double reach) {
        Vec3d eye = player.getEyePos();
        if (aim.side().getAxis() == Direction.Axis.Y) {
            Aimed aimed = aimAtVerticalFace(world, player, eye, aim.support(), aim.side(), reach);
            if (aimed != null) {
                return aimed;
            }
        } else {
            double[] ys = {0.5D, 0.25D, 0.75D};
            for (double fy : ys) {
                Vec3d point = new Vec3d(
                        aim.support().getX() + 0.5D + aim.side().getOffsetX() * 0.5D,
                        aim.support().getY() + fy,
                        aim.support().getZ() + 0.5D + aim.side().getOffsetZ() * 0.5D);
                Aimed aimed = aimAtPoint(world, player, eye, aim.support(), aim.side(), point, reach);
                if (aimed != null) {
                    return aimed;
                }
            }
        }
        return null;
    }

    /** Aim at any visible face of the given block (used for mining). */
    public static Aimed aimAtBlockFace(ClientPlayerEntity player, World world, BlockPos pos, double reach) {
        Vec3d eye = player.getEyePos();
        for (Direction side : Direction.values()) {
            if (side.getAxis() == Direction.Axis.Y) {
                Aimed aimed = aimAtVerticalFace(world, player, eye, pos, side, reach);
                if (aimed != null) {
                    return aimed;
                }
            } else {
                double[] ys = {0.5D, 0.25D, 0.75D};
                for (double fy : ys) {
                    Vec3d point = new Vec3d(
                            pos.getX() + 0.5D + side.getOffsetX() * 0.5D,
                            pos.getY() + fy,
                            pos.getZ() + 0.5D + side.getOffsetZ() * 0.5D);
                    Aimed aimed = aimAtPoint(world, player, eye, pos, side, point, reach);
                    if (aimed != null) {
                        return aimed;
                    }
                }
            }
        }
        return null;
    }

    private static Aimed aimAtVerticalFace(World world, ClientPlayerEntity player, Vec3d eye,
                                           BlockPos blockPos, Direction side, double reach) {
        double y = side == Direction.UP ? blockPos.getY() + 1.0D : blockPos.getY();
        double[][] offsets = {{0.5D, 0.5D}, {0.25D, 0.5D}, {0.75D, 0.5D}, {0.5D, 0.25D}, {0.5D, 0.75D}};
        for (double[] off : offsets) {
            Vec3d point = new Vec3d(blockPos.getX() + off[0], y, blockPos.getZ() + off[1]);
            Aimed aimed = aimAtPoint(world, player, eye, blockPos, side, point, reach);
            if (aimed != null) {
                return aimed;
            }
        }
        return null;
    }

    private static Aimed aimAtPoint(World world, ClientPlayerEntity player, Vec3d eye,
                                    BlockPos blockPos, Direction side, Vec3d point, double reach) {
        double dx = eye.x - point.x;
        double dy = eye.y - point.y;
        double dz = eye.z - point.z;
        float yaw = (float) Math.toDegrees(Math.atan2(dx, -dz));
        double flat = Math.sqrt(dx * dx + dz * dz);
        float pitch = (float) Math.toDegrees(Math.atan2(dy, flat));
        BlockHitResult hit = raycast(world, player, eye, yaw, pitch, reach);
        if (hit != null
                && hit.getBlockPos().equals(blockPos)
                && hit.getSide() == side) {
            return new Aimed(yaw, pitch, hit);
        }
        return null;
    }

    /** 从眼睛沿给定 yaw/pitch 做原版 OUTLINE 射线检测（Baritone RayTraceUtils 的同款做法）。 */
    private static BlockHitResult raycast(World world, ClientPlayerEntity player,
                                          Vec3d eye, float yaw, float pitch, double reach) {
        double yr = Math.toRadians(yaw);
        double pr = Math.toRadians(pitch);
        double dirX = -Math.sin(yr) * Math.cos(pr);
        double dirY = -Math.sin(pr);
        double dirZ = Math.cos(yr) * Math.cos(pr);
        Vec3d end = new Vec3d(eye.x + dirX * reach, eye.y + dirY * reach, eye.z + dirZ * reach);
        BlockHitResult hit = world.raycast(new RaycastContext(
                eye, end, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) {
            return null;
        }
        return hit;
    }

    /**
     * 玩家脚下一层的支撑方块（沿用普通版实现）：优先取脚下正中那格，否则按碰撞箱覆盖范围扫描。
     * 在空中/悬空时返回 null。
     */
    public static BlockPos findFootBlock(ClientPlayerEntity player, World world) {
        Box box = player.getBoundingBox();
        int y = MathHelper.floor(box.minY - 0.08D);
        int bx = MathHelper.floor(player.getX());
        int bz = MathHelper.floor(player.getZ());
        BlockPos center = new BlockPos(bx, y, bz);
        if (isSolid(world, center)) {
            return center;
        }
        int minX = MathHelper.floor(box.minX + 1.0E-4D);
        int maxX = MathHelper.floor(box.maxX - 1.0E-4D);
        int minZ = MathHelper.floor(box.minZ + 1.0E-4D);
        int maxZ = MathHelper.floor(box.maxZ - 1.0E-4D);
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x == bx && z == bz) {
                    continue;
                }
                cursor.set(x, y, z);
                if (isSolid(world, cursor)) {
                    return cursor.toImmutable();
                }
            }
        }
        return null;
    }

    /** 玩家中心越过 support→target 共享边界探出去的距离，正数=已悬在目标格上方。 */
    public static float overhang(ClientPlayerEntity player, Aim aim) {
        Direction d = aim.side();
        BlockPos s = aim.support();
        return switch (d) {
            case EAST -> (float) (player.getX() - (s.getX() + 1));
            case WEST -> (float) (s.getX() - player.getX());
            case SOUTH -> (float) (player.getZ() - (s.getZ() + 1));
            case NORTH -> (float) (s.getZ() - player.getZ());
            default -> -1.0F;
        };
    }

    private static boolean isSolid(World world, BlockPos pos) {
        return !world.getBlockState(pos).getCollisionShape(world, pos).isEmpty();
    }
}
