package com.autobridge.path.movement;

import com.autobridge.core.BridgeAim;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.InputArbiter;
import com.autobridge.core.LedgeClamp;
import com.autobridge.core.SmoothAim;
import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * 同列立柱上搭（在脚下放置方块后跳上，对齐 Baritone {@code MovementPillar}）。
 */
public final class MovementPillar extends Movement {

    public MovementPillar(BlockPos from, BlockPos to, PathMoveType type) {
        super(from, to, type);
    }

    @Override
    public MovementState updateState(MoveContext ctx, MovementState state) {
        return updateStandardMovement(ctx, state);
    }

    /**
     * 立柱（垫脚上搭）：在自己脚下往上放一格。
     *
     * <ol>
     *   <li>潜行：起步/等待时不会滑出这一列；</li>
     *   <li>先瞄准脚下顶面（必须在按跳跃之前把视角转好）；</li>
     *   <li>站位对准并站稳：离柱心超过 0.17 格或水平速度过大时先走回中心，不跳；</li>
     *   <li>起跳并等脚底升到目标格之上（{@code minY >= support.y + 1}）；</li>
     *   <li>按使用键，由原版 {@code doItemUse} 放置。</li>
     * </ol>
     */
    static boolean tickPillarPlacement(Movement move, MoveContext ctx, MovementState state,
                                       BlockPos support, double reach) {
        World world = ctx.world;
        ClientPlayerEntity player = ctx.player;

        // ① 潜行 + 停疾跑
        LedgeClamp.setActive(false);
        InputArbiter.setSprinting(false);
        ctx.executor().setPathSneak(ctx.client, true);
        state.setInput(MovementState.Input.SNEAK, true);

        if (!canWalkOn(world, support.down(), ctx.calculationContext())) {
            move.failNoRecord(ctx, state, "柱式上搭缺少支撑");
            return true;
        }
        // 放置期间 execute 跳过偏离检查：掉下柱子或横向被击飞/走偏时立刻重算，
        // 否则会带着起跳/瞄准一直等到 160 tick 放置超时才处理。
        double supportCx = support.getX() + 0.5D;
        double supportCz = support.getZ() + 0.5D;
        if (MoveGeometry.pathPos(world, player, ctx.calculationContext()).getY() < support.getY()
                || Math.hypot(player.getX() - supportCx, player.getZ() - supportCz) > 1.25D) {
            move.fail(ctx, state, "立柱偏离");
            return true;
        }

        // ③ 先瞄准脚下顶面。放在按跳跃之前，给平滑瞄准留出时间。
        BridgeAim.Aim aim = new BridgeAim.Aim(Direction.UP, support.down(), support);
        BridgeAim.Aimed aimed = null;

        // 脚底是可替换低方块（单层雪/高草）时，射线先打到的可能是它：优先尝试直接瞄 support 自己的顶面。
        BlockState supportState = world.getBlockState(support);
        if (!supportState.isAir() && PathBlockRules.isReplaceable(supportState)) {
            BridgeAim.Aim replaceAim = new BridgeAim.Aim(Direction.UP, support, support);
            BridgeAim.Aimed replaceAimed = BridgeAim.aimAtFace(player, world, replaceAim, reach);
            if (replaceAimed != null
                    && BridgeValidator.validate(ctx.client, replaceAim, replaceAimed.hit()).ok()) {
                aim = replaceAim;
                aimed = replaceAimed;
            }
        }
        if (aimed == null) {
            // 几何角度：从眼睛看向 support.down() 顶面中心（正 pitch = 向下看）。
            Vec3d eye = player.getEyePos();
            double tx = support.getX() + 0.5D;
            double ty = support.down().getY() + 1.0D;
            double tz = support.getZ() + 0.5D;
            double dx = eye.x - tx;
            double dy = eye.y - ty;
            double dz = eye.z - tz;
            double flat = Math.sqrt(dx * dx + dz * dz);
            float yaw;
            double pitch;
            if (flat < 0.05D) {
                yaw = player.getYaw();
                pitch = 89.0D;
            } else {
                yaw = (float) Math.toDegrees(Math.atan2(dx, -dz));
                pitch = Math.toDegrees(Math.atan2(dy, flat));
            }
            aimed = new BridgeAim.Aimed(yaw, (float) pitch, null);
        }

        // 立柱：必须在起跳前对准脚下顶面，是精确动作
        move.aimPrecise(state, aimed.yaw(), aimed.pitch());

        // ③ 对准柱心并站稳：偏离中心或还有明显水平速度时先回去，不跳
        double cx = (support.getX() + 0.5D) - player.getX();
        double cz = (support.getZ() + 0.5D) - player.getZ();
        double centerDist = Math.hypot(cx, cz);
        double flatMotion = Math.hypot(player.getVelocity().x, player.getVelocity().z);
        if (player.isOnGround() && (centerDist > 0.17D || flatMotion >= 0.06D)) {
            if (centerDist > 0.05D) {
                double speed = Math.min(1.0D, centerDist / 0.2D);
                InputArbiter.setMovement((float) (cx / centerDist * speed),
                        (float) (cz / centerDist * speed));
            } else {
                InputArbiter.setMovement(0.0F, 0.0F);
            }
            ctx.executor().setForcedJump(ctx.client, false);
            ctx.host().setStatusText("对齐垫脚位置 " + MoveGeometry.shortPos(support) + " ...");
            return true;
        }
        InputArbiter.setMovement(0.0F, 0.0F);

        // 视角还没转到位就继续等 —— 这就是「先瞄准」的含义
        if (!SmoothAim.isAimed(2.0F)) {
            ctx.host().setStatusText("瞄准垫脚位置 " + MoveGeometry.shortPos(support) + " ...");
            ctx.executor().setForcedJump(ctx.client, false);
            return true;
        }

        // ④ 视角已就位：只在仍低于目标格时按跳跃（落地后再按，避免连续起跳）
        if (player.getY() < support.getY() + 1.0D) {
            ctx.executor().setForcedJump(ctx.client, player.isOnGround());
            ctx.host().setStatusText("垫脚上搭 " + MoveGeometry.shortPos(support) + " ...");
        } else {
            ctx.executor().setForcedJump(ctx.client, false);
        }

        // ⑤ 等脚底升到目标格之上
        if (player.getBoundingBox().minY < support.getY() + 1.0D) {
            return true;
        }

        // ⑥ 按使用键（真正的放置由原版 doItemUse 完成）
        move.requestPlaceWithKeys(ctx, aim, aimed);
        return true;
    }
}
