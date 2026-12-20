package com.autobridge.ui;

import com.autobridge.mining.MineController;
import com.autobridge.path.PathController;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.BuiltBuffer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 区域挖掘的世界内渲染（白紫霓虹风格）：
 *
 * <p>在 Baritone 目标框几何（上下往复的水平框 + 四条竖棱）的基础上做了视觉强化：
 * 外发光层（加宽低透明紫光）、白→紫渐变的竖棱、两条反向移动的扫描带、
 * 旋转的菱形光环，以及当前目标的更亮高亮框。目标最多显示最近的 64 个（与
 * Baritone {@code mineMaxOreLocationsCount} 默认值一致）。</p>
 */
public final class MineRenderer {

    private static final float WHITE_R = 1.0F;
    private static final float WHITE_G = 0.98F;
    private static final float WHITE_B = 1.0F;

    private static final float LILAC_R = 0.86F;
    private static final float LILAC_G = 0.76F;
    private static final float LILAC_B = 1.0F;

    private static final float VIOLET_R = 0.64F;
    private static final float VIOLET_G = 0.40F;
    private static final float VIOLET_B = 1.0F;

    private static final float DEEP_R = 0.46F;
    private static final float DEEP_G = 0.22F;
    private static final float DEEP_B = 0.96F;

    private static final float GLOW_LINE_WIDTH = 6.0F;
    private static final float CORE_LINE_WIDTH = 2.4F;
    private static final int MAX_GOALS = 64;
    private static final double MAX_DISTANCE_SQ = 192.0D * 192.0D;
    private static final double INSET = 0.002D;

    private MineRenderer() {
    }

    public static void register() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(MineRenderer::render);
    }

    private static void render(WorldRenderContext ctx) {
        PathController controller = PathController.INSTANCE;
        if (!controller.isMining()) {
            return;
        }
        MineController.Progress progress = controller.getMiningProgress();
        if (progress == null) {
            return;
        }
        MatrixStack stack = ctx.matrixStack();
        if (stack == null || ctx.camera() == null) {
            return;
        }
        Vec3d cam = ctx.camera().getPos();
        List<BlockPos> goals = collectGoals(controller, progress, cam);
        if (goals.isEmpty()) {
            return;
        }
        Set<Long> highlighted = new HashSet<>();
        if (progress.targetBlock() != null) {
            highlighted.add(progress.targetBlock().asLong());
        }
        if (progress.targetDrop() != null) {
            highlighted.add(progress.targetDrop().asLong());
        }

        stack.push();
        stack.translate(-cam.x, -cam.y, -cam.z);
        MatrixStack.Entry entry = stack.peek();
        double time = (System.nanoTime() % 1_000_000_000_000L) / 1_000_000_000.0D;

        // 外发光层
        BufferBuilder glow = Tessellator.getInstance().begin(VertexFormat.DrawMode.LINES, VertexFormats.LINES);
        for (BlockPos pos : goals) {
            emitGoalBox(glow, entry, pos, time, highlighted.contains(pos.asLong()), true);
        }
        BuiltBuffer glowBuilt = glow.endNullable();
        if (glowBuilt != null) {
            setupBlend(GLOW_LINE_WIDTH);
            BufferRenderer.drawWithGlobalProgram(glowBuilt);
            glowBuilt.close();
            restoreState();
        }

        // 核心线条层
        BufferBuilder core = Tessellator.getInstance().begin(VertexFormat.DrawMode.LINES, VertexFormats.LINES);
        for (BlockPos pos : goals) {
            emitGoalBox(core, entry, pos, time, highlighted.contains(pos.asLong()), false);
        }
        BuiltBuffer coreBuilt = core.endNullable();
        stack.pop();
        if (coreBuilt == null) {
            return;
        }
        setupBlend(CORE_LINE_WIDTH);
        BufferRenderer.drawWithGlobalProgram(coreBuilt);
        coreBuilt.close();
        restoreState();
    }

    private static void setupBlend(float lineWidth) {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(
                GlStateManager.SrcFactor.SRC_ALPHA,
                GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SrcFactor.ONE,
                GlStateManager.DstFactor.ZERO);
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.disableDepthTest();
        RenderSystem.lineWidth(lineWidth);
        RenderSystem.setShader(GameRenderer::getRenderTypeLinesProgram);
    }

    private static void restoreState() {
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.lineWidth(1.0F);
        RenderSystem.disableBlend();
    }

    private static List<BlockPos> collectGoals(PathController controller, MineController.Progress progress, Vec3d cam) {
        List<BlockPos> goals = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        BlockPos target = progress.targetBlock();
        if (target != null && seen.add(target.asLong())) {
            goals.add(target);
        }
        BlockPos drop = progress.targetDrop();
        if (drop != null && seen.add(drop.asLong())) {
            goals.add(drop);
        }
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos pos : controller.getMiningCandidateBlocks()) {
            if (pos == null || seen.contains(pos.asLong())) {
                continue;
            }
            double dx = pos.getX() + 0.5D - cam.x;
            double dy = pos.getY() + 0.5D - cam.y;
            double dz = pos.getZ() + 0.5D - cam.z;
            if (dx * dx + dy * dy + dz * dz > MAX_DISTANCE_SQ) {
                continue;
            }
            candidates.add(pos);
            if (candidates.size() >= 1024) {
                break;
            }
        }
        candidates.sort(Comparator.comparingDouble(pos -> {
            double dx = pos.getX() + 0.5D - cam.x;
            double dy = pos.getY() + 0.5D - cam.y;
            double dz = pos.getZ() + 0.5D - cam.z;
            return dx * dx + dy * dy + dz * dz;
        }));
        for (BlockPos pos : candidates) {
            if (goals.size() >= MAX_GOALS) {
                break;
            }
            if (seen.add(pos.asLong())) {
                goals.add(pos);
            }
        }
        return goals;
    }

    private static void emitGoalBox(BufferBuilder buffer, MatrixStack.Entry entry, BlockPos pos,
                                    double time, boolean highlighted, boolean glow) {
        double offset = ((pos.getX() * 31 + pos.getY() * 17 + pos.getZ() * 13) & 255) / 255.0D;
        double phase = (time * 1.35D + offset) % (Math.PI * 2.0D);
        double band = 0.34D + 0.02D * Math.sin(time * 3.0D + offset * 9.0D);
        double wave = Math.cos(phase) * band;
        double y1 = pos.getY() + 0.5D + wave;
        double y2 = pos.getY() + 0.5D - wave;
        double pulse = 0.5D + 0.5D * Math.sin(time * 2.4D + offset * 6.0D);

        if (glow) {
            double expand = 0.055D + (highlighted ? 0.03D : 0.0D);
            double minX = pos.getX() - expand;
            double maxX = pos.getX() + 1.0D + expand;
            double minZ = pos.getZ() - expand;
            double maxZ = pos.getZ() + 1.0D + expand;
            double baseY = pos.getY() - expand;
            double topY = pos.getY() + 1.0D + expand;
            float a = (float) ((highlighted ? 0.30D : 0.20D) * (0.65D + 0.35D * pulse));
            emitCubeEdges(buffer, entry, minX, baseY, minZ, maxX, topY, maxZ,
                    DEEP_R, DEEP_G, DEEP_B, a, VIOLET_R, VIOLET_G, VIOLET_B, a * 0.75F);
            return;
        }

        double minX = pos.getX() + INSET;
        double maxX = pos.getX() + 1.0D - INSET;
        double minZ = pos.getZ() + INSET;
        double maxZ = pos.getZ() + 1.0D - INSET;
        double baseY = pos.getY();
        double topY = pos.getY() + 1.0D;

        float bright = (float) (highlighted ? 1.0D : 0.82D + 0.18D * pulse);
        float alpha = (float) (highlighted ? 1.0D : 0.78D + 0.22D * pulse);
        emitCubeEdges(buffer, entry, minX, baseY, minZ, maxX, topY, maxZ,
                lerp(DEEP_R, WHITE_R, pulse), lerp(DEEP_G, WHITE_G, pulse), lerp(DEEP_B, WHITE_B, pulse), alpha * bright,
                VIOLET_R, VIOLET_G, VIOLET_B, alpha * bright * 0.9F);

        // 上下水平框
        float capA = alpha * (float) (0.70D + 0.30D * pulse);
        emitHorizontalSquare(buffer, entry, minX, maxX, minZ, maxZ, baseY,
                WHITE_R, WHITE_G, WHITE_B, capA * 0.7F, LILAC_R, LILAC_G, LILAC_B, capA * 0.7F);
        emitHorizontalSquare(buffer, entry, minX, maxX, minZ, maxZ, topY,
                LILAC_R, LILAC_G, LILAC_B, capA, VIOLET_R, VIOLET_G, VIOLET_B, capA);

        // 两条上下往复扫描带：外方框 + 旋转菱形光环
        emitScanBand(buffer, entry, pos, y1, phase, pulse, highlighted);
        emitScanBand(buffer, entry, pos, y2, phase + Math.PI, pulse, highlighted);

        if (highlighted) {
            double inset = 0.22D;
            double ix1 = pos.getX() + inset;
            double ix2 = pos.getX() + 1.0D - inset;
            double iz1 = pos.getZ() + inset;
            double iz2 = pos.getZ() + 1.0D - inset;
            double iy1 = pos.getY() + 0.12D;
            double iy2 = pos.getY() + 0.88D;
            float innerA = (float) (0.55D + 0.35D * pulse);
            emitCubeEdges(buffer, entry, ix1, iy1, iz1, ix2, iy2, iz2,
                    WHITE_R, WHITE_G, WHITE_B, innerA, LILAC_R, LILAC_G, LILAC_B, innerA * 0.8F);
        }
    }

    private static void emitScanBand(BufferBuilder buffer, MatrixStack.Entry entry, BlockPos pos,
                                     double y, double angle, double pulse, boolean highlighted) {
        double minX = pos.getX() + 0.04D;
        double maxX = pos.getX() + 0.96D;
        double minZ = pos.getZ() + 0.04D;
        double maxZ = pos.getZ() + 0.96D;
        float alpha = (float) ((highlighted ? 0.95D : 0.68D) * (0.65D + 0.35D * pulse));
        float bright = (float) (0.75D + 0.25D * pulse);
        emitHorizontalSquare(buffer, entry, minX, maxX, minZ, maxZ, y,
                WHITE_R, WHITE_G, WHITE_B, alpha * bright,
                LILAC_R, LILAC_G, LILAC_B, alpha * bright * 0.8F);

        // 旋转菱形光环
        double cx = pos.getX() + 0.5D;
        double cz = pos.getZ() + 0.5D;
        double radius = 0.56D;
        double[] xs = new double[4];
        double[] zs = new double[4];
        for (int i = 0; i < 4; i++) {
            double a = angle + i * (Math.PI / 2.0D);
            xs[i] = cx + Math.cos(a) * radius;
            zs[i] = cz + Math.sin(a) * radius;
        }
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            float t0 = i / 4.0F;
            float t1 = (i + 1) / 4.0F;
            float r0 = lerp(WHITE_R, VIOLET_R, t0);
            float g0 = lerp(WHITE_G, VIOLET_G, t0);
            float b0 = lerp(WHITE_B, VIOLET_B, t0);
            float r1 = lerp(WHITE_R, VIOLET_R, t1);
            float g1 = lerp(WHITE_G, VIOLET_G, t1);
            float b1 = lerp(WHITE_B, VIOLET_B, t1);
            emitLine(buffer, entry, xs[i], y, zs[i], xs[j], y, zs[j],
                    r0, g0, b0, alpha, r1, g1, b1, alpha);
        }
    }

    private static void emitCubeEdges(BufferBuilder buffer, MatrixStack.Entry entry,
                                      double minX, double minY, double minZ,
                                      double maxX, double maxY, double maxZ,
                                      float r0, float g0, float b0, float a0,
                                      float r1, float g1, float b1, float a1) {
        // 四角竖棱：底部偏亮白，顶部偏紫
        emitLine(buffer, entry, minX, minY, minZ, minX, maxY, minZ, r0, g0, b0, a0, r1, g1, b1, a1);
        emitLine(buffer, entry, maxX, minY, minZ, maxX, maxY, minZ, r0, g0, b0, a0, r1, g1, b1, a1);
        emitLine(buffer, entry, maxX, minY, maxZ, maxX, maxY, maxZ, r0, g0, b0, a0, r1, g1, b1, a1);
        emitLine(buffer, entry, minX, minY, maxZ, minX, maxY, maxZ, r0, g0, b0, a0, r1, g1, b1, a1);

        emitHorizontalSquare(buffer, entry, minX, maxX, minZ, maxZ, minY, r0, g0, b0, a0, r0, g0, b0, a0);
        emitHorizontalSquare(buffer, entry, minX, maxX, minZ, maxZ, maxY, r1, g1, b1, a1, r1, g1, b1, a1);
    }

    private static void emitHorizontalSquare(BufferBuilder buffer, MatrixStack.Entry entry,
                                             double minX, double maxX, double minZ, double maxZ, double y,
                                             float r0, float g0, float b0, float a0,
                                             float r1, float g1, float b1, float a1) {
        emitLine(buffer, entry, minX, y, minZ, maxX, y, minZ, r0, g0, b0, a0, r1, g1, b1, a1);
        emitLine(buffer, entry, maxX, y, minZ, maxX, y, maxZ, r0, g0, b0, a0, r1, g1, b1, a1);
        emitLine(buffer, entry, maxX, y, maxZ, minX, y, maxZ, r1, g1, b1, a1, r0, g0, b0, a0);
        emitLine(buffer, entry, minX, y, maxZ, minX, y, minZ, r1, g1, b1, a1, r0, g0, b0, a0);
    }

    private static void emitLine(BufferBuilder buffer, MatrixStack.Entry entry,
                                 double x1, double y1, double z1, double x2, double y2, double z2,
                                 float r1, float g1, float b1, float a1,
                                 float r2, float g2, float b2, float a2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = 0.0F;
        float ny = 1.0F;
        float nz = 0.0F;
        if (len > 1.0E-4D) {
            nx = (float) (dx / len);
            ny = (float) (dy / len);
            nz = (float) (dz / len);
        }
        buffer.vertex(entry, (float) x1, (float) y1, (float) z1)
                .color(r1, g1, b1, a1)
                .normal(entry, nx, ny, nz);
        buffer.vertex(entry, (float) x2, (float) y2, (float) z2)
                .color(r2, g2, b2, a2)
                .normal(entry, nx, ny, nz);
    }

    private static float lerp(float a, float b, double t) {
        double clamped = Math.max(0.0D, Math.min(1.0D, t));
        return (float) (a + (b - a) * clamped);
    }
}
