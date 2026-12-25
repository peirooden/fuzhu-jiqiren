package com.autobridge.ui;

import com.autobridge.path.PathController;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.List;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.path.model.GoalSurfaceXZ;
/** 世界内路径折线与目标框渲染。 */
public final class PathRenderer {

    private PathRenderer() {
    }

    public static void register() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(PathRenderer::render);
    }

    private static void render(WorldRenderContext ctx) {
        PathController controller = PathController.INSTANCE;
        List<BlockPos> path = controller.getCurrentPath();
        Goal goal = controller.getCurrentGoal();
        if (!controller.isBusy() && path == null && goal == null) {
            return;
        }
        MatrixStack stack = ctx.matrixStack();
        VertexConsumerProvider consumers = ctx.consumers();
        if (stack == null || consumers == null) {
            return;
        }
        Vec3d cam = ctx.camera().getPos();
        VertexConsumer vc = consumers.getBuffer(RenderLayer.getLines());

        stack.push();
        stack.translate(-cam.x, -cam.y, -cam.z);

        if (path != null && path.size() >= 2) {
            int idx = Math.max(0, Math.min(controller.getPathIndex(), path.size() - 1));
            for (int i = 0; i < path.size() - 1; i++) {
                BlockPos a = path.get(i);
                BlockPos b = path.get(i + 1);
                boolean done = i < idx - 1;
                boolean current = (i == idx - 1 || i == idx);
                float r = done ? 0.55F : (current ? 0.25F : 0.30F);
                float g = done ? 0.55F : (current ? 1.0F : 0.85F);
                float bl = done ? 0.55F : (current ? 0.35F : 1.0F);
                drawSegment(vc, stack,
                        a.getX() + 0.5D, a.getY() + 0.55D, a.getZ() + 0.5D,
                        b.getX() + 0.5D, b.getY() + 0.55D, b.getZ() + 0.5D,
                        r, g, bl, 0.9F);
            }
        }

        if (goal instanceof GoalBlock gb) {
            Box box = new Box(
                    gb.getX() + 0.05D, gb.getY() + 0.05D, gb.getZ() + 0.05D,
                    gb.getX() + 0.95D, gb.getY() + 0.95D, gb.getZ() + 0.95D);
            WorldRenderer.drawBox(stack, vc, box, 1.0F, 0.85F, 0.2F, 0.8F);
        } else if (goal instanceof GoalNear gn) {
            Box box = new Box(
                    gn.getX(), gn.getY(), gn.getZ(),
                    gn.getX() + 1.0D, gn.getY() + 1.0D, gn.getZ() + 1.0D);
            WorldRenderer.drawBox(stack, vc, box, 0.2F, 1.0F, 0.9F, 0.8F);
        } else if (goal instanceof GoalSurfaceXZ surfaceGoal && surfaceGoal.hasPreferredY()) {
            int gy = surfaceGoal.getPreferredY();
            Box box = new Box(
                    surfaceGoal.getX() + 0.05D, gy + 0.05D, surfaceGoal.getZ() + 0.05D,
                    surfaceGoal.getX() + 0.95D, gy + 0.95D, surfaceGoal.getZ() + 0.95D);
            WorldRenderer.drawBox(stack, vc, box, 1.0F, 0.85F, 0.2F, 0.8F);
        }

        stack.pop();
    }

    private static void drawSegment(VertexConsumer vc, MatrixStack stack,
                                    double x1, double y1, double z1,
                                    double x2, double y2, double z2,
                                    float r, float g, float b, float a) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = 0.0F;
        float ny = 1.0F;
        float nz = 0.0F;
        if (len > 1.0E-4D) {
            nx = (float) (-dz / len);
            ny = (float) (dy / len);
            nz = (float) (dx / len);
        }
        MatrixStack.Entry entry = stack.peek();
        vc.vertex(entry, (float) x1, (float) y1, (float) z1).color(r, g, b, a).normal(entry, nx, ny, nz);
        vc.vertex(entry, (float) x2, (float) y2, (float) z2).color(r, g, b, a).normal(entry, nx, ny, nz);
    }
}
