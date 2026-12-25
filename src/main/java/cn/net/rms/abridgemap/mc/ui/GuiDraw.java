package cn.net.rms.abridgemap.mc.ui;

import cn.net.rms.abridgemap.core.util.Argb;
import cn.net.rms.abridgemap.mc.render.GuiShapes;
import cn.net.rms.abridgemap.mc.render.RenderTargetState;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.font.TextRenderer.TextLayerType;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

/** Version-neutral GUI draw state shared by screens, HUD callbacks, and marker renderers. */
public final class GuiDraw {
    /**
     * Reveal alpha for the interface transitions, applied by {@link #beginReveal} around one
     * screen's render pass. The value lives in {@link GuiShapes} so the shape primitives
     * scale the same colors this class's own context-routed outlets do; 1 keeps every
     * outlet on its original fast path.
     */
    private static final float FULL_ALPHA = 1.0f;
    /** Untinted textured-draw tint; matching it keeps those draws on their fast path. */
    private static final int OPAQUE_TINT = 0xFFFFFFFF;

    private final MatrixStack matrices;
    private final DrawContext context;

    private GuiDraw(final DrawContext context) {
        this.context = context;
        this.matrices = context.getMatrices();
    }

    public static GuiDraw of(final DrawContext context) {
        return new GuiDraw(context);
    }

    public MatrixStack matrices() {
        return matrices;
    }

    public void pushTransform() {
        matrices.push();
    }

    public void translate(final float x, final float y) {
        matrices.translate(x, y, 0f);
    }

    public void scale(final float x, final float y) {
        matrices.scale(x, y, 1f);
    }

    public void popTransform() {
        matrices.pop();
    }

    /**
     * Scales all subsequently drawn content around the screen center for one reveal frame;
     * pair with {@link #endScreenTransform()}. Explicit dimensions keep this testable and
     * usable from HUD callers too.
     */
    public void beginScreenTransform(
        final float scaleFactor,
        final float screenWidth,
        final float screenHeight
    ) {
        matrices.push();
        translate(screenWidth / 2f, screenHeight / 2f);
        scale(scaleFactor, scaleFactor);
        translate(-screenWidth / 2f, -screenHeight / 2f);
    }

    public void endScreenTransform() {
        matrices.pop();
    }

    /**
     * Installs this GuiDraw's transform as the context's own pose so draws that bypass this
     * class (vanilla's widget pass, {@link #fill} on 1.21.8+) still land transformed. No-op
     * below 1.21.8, where the context and this GuiDraw already share one MatrixStack; on
     * 1.21.8+ this GuiDraw owns its stack, so the 2x3 pose is folded in exactly like
     * {@code withTextPose} does for text. Pair with {@link #restoreContextPose()}.
     */
    public void applyToContextPose() {
    }

    public void restoreContextPose() {
    }


    /**
     * Multiplies the alpha of every color this class and {@link GuiShapes} emit until
     * {@link #endReveal()}, so a screen reveal fades its own fills, text, and shape draws
     * alike. Item icons are exempt (their model render has no per-call color to scale).
     */
    public static void beginReveal(final float alpha) {
        GuiShapes.setRevealAlpha(Math.max(0.0f, Math.min(FULL_ALPHA, alpha)));
    }

    public static void endReveal() {
        GuiShapes.setRevealAlpha(FULL_ALPHA);
    }

    /**
     * Scales one caller-supplied color by the active reveal; context-routed outlets use this.
     * The scaled alpha never lands in vanilla TextRenderer's forced-opaque zone: 1.17.1's
     * {@code tweakTransparency} rewrites any color whose alpha top bits are zero back to fully
     * opaque, which would flash scoped text at full brightness exactly when its fade sits at
     * zero. The 4/255 floor stays invisible but keeps the rewrite from firing.
     */
    private static final int MIN_REVEALED_ALPHA = 4 << 24;

    private static int revealed(final int color) {
        if (GuiShapes.revealAlpha() == FULL_ALPHA) {
            return color;
        }
        final int scaled = Argb.scaleAlpha(color, GuiShapes.revealAlpha());
        return (scaled & 0xFC000000) == 0 ? scaled | MIN_REVEALED_ALPHA : scaled;
    }

    /**
     * Texture-backed counterpart to the color outlets: one axis-aligned textured quad carrying
     * an ARGB tint over the sampled texture. Texture draws that bypass this class's instance
     * methods (the minimap's map tiles) route through here so a fade scales them like every
     * fill and text, instead of special-casing the call sites. An opaque tint is exactly
     * {@link GuiShapes#drawQuad} - the pre-transition fast path.
     */
    public static void drawTexturedQuad(
        final MatrixStack matrices,
        final float x,
        final float y,
        final float width,
        final float height,
        final float u0,
        final float v0,
        final float u1,
        final float v1,
        final int argbTint
    ) {
        if (argbTint == OPAQUE_TINT) {
            GuiShapes.drawQuad(matrices, x, y, width, height, u0, v0, u1, v1);
            return;
        }
        GuiShapes.drawTintedQuad(matrices, x, y, width, height, u0, v0, u1, v1, argbTint);
    }

    /**
     * Fills one axis-aligned rect in float coordinates through this GuiDraw's own transform,
     * without rounding. Unlike {@link #fill(int, int, int, int, int)} this carries transforms
     * pushed with {@link #pushTransform()} (the context's own fill would drop them on 1.21.8+),
     * at the cost of bypassing the shared vertex-consumer batching - pair it with
     * {@link #flushGui()} when earlier buffered fills must stay underneath.
     */
    public void fillRect(
        final float x1,
        final float y1,
        final float x2,
        final float y2,
        final int color
    ) {
        // GuiShapes applies the reveal alpha itself; pre-scaling here would double it.
        GuiShapes.fillRect(matrices, x1, y1, x2 - x1, y2 - y1, color);
    }

    /** Draws the item's normal 16px GUI model, scaled and centered on one marker position. */
    public void drawItemIcon(
        final MinecraftClient client,
        final ItemStack stack,
        final float centerX,
        final float centerY,
        final float size
    ) {
        final float scale = size / 16f;
        final float left = centerX - size / 2f;
        final float top = centerY - size / 2f;
        matrices.push();
        try {
            matrices.translate(left, top, 0);
            matrices.scale(scale, scale, 1f);
            context.drawItem(stack, 0, 0);
        } finally {
            matrices.pop();
        }
        // GUI item models use their own depth through 1.21.3. Release it so every GuiDraw caller
        // keeps ordinary painter's order without component-specific depth state.
        GuiShapes.clearGuiDepth();
    }

    public void renderBackground(
        final Screen screen,
        final int mouseX,
        final int mouseY,
        final float tickDelta
    ) {
        screen.renderBackground(context, mouseX, mouseY, tickDelta);
    }

    public void drawTooltip(
        final Screen screen,
        final TextRenderer renderer,
        final Text text,
        final int mouseX,
        final int mouseY
    ) {
        drawTooltip(screen, renderer, List.of(text), mouseX, mouseY);
    }

    /** One tooltip line per entry; each line still word-wraps at the shared width. */
    public void drawTooltip(
        final Screen screen,
        final TextRenderer renderer,
        final List<Text> lines,
        final int mouseX,
        final int mouseY
    ) {
        final List<OrderedText> wrapped = new ArrayList<>();
        for (final Text line : lines) {
            wrapped.addAll(renderer.wrapLines(line, Math.max(200, screen.width / 2)));
        }
        context.drawOrderedTooltip(renderer, wrapped, mouseX, mouseY);
    }

    public void fill(final int x1, final int y1, final int x2, final int y2, final int color) {
        context.fill(x1, y1, x2, y2, revealed(color));
    }

    /**
     * Fills one rect of a popup (dropdown backdrop, option row, selection stripe, its
     * scrollbar) that must fully cover earlier screen content.
     *
     * <p>The main glyph pass of any text drawn earlier in the frame writes depth at
     * {@code TextRenderer.FORWARD_SHIFT} (z + 0.03, nearer than z=0 fills) while sharing the
     * GUI layer's LEQUAL depth test, so a plain {@link #fill} is depth-rejected at those
     * pixels and the earlier text bleeds through the popup.
     */
    public void fillPopup(final int x1, final int y1, final int x2, final int y2, final int color) {
        // Vanilla's own tooltip path: depth test ALWAYS, no depth write.
        context.fill(RenderLayer.getGuiOverlay(), x1, y1, x2, y2, revealed(color));
    }

    /**
     * Paints every fill queued through the shared GUI vertex consumers so far. On these
     * versions those fills stay buffered until a later flush, which paints them over this
     * mod's immediate tessellator draws issued in between; earlier versions fill immediately
     * and 1.21.8+ records GUI elements in order, so it is a no-op there.
     */
    public void flushGui() {
        context.draw();
    }

    public DrawContext context() {
        return context;
    }


    public int drawTextWithShadow(
        final TextRenderer renderer,
        final String text,
        final float x,
        final float y,
        final int color
    ) {
        final int result = renderer.draw(
            text, x, y, revealed(color), true, matrices().peek().getPositionMatrix(),
            context.getVertexConsumers(), TextLayerType.NORMAL, 0, 15728880,
            renderer.isRightToLeft()
        );
        context.draw();
        return result;
    }

    public int drawTextWithShadow(
        final TextRenderer renderer,
        final Text text,
        final float x,
        final float y,
        final int color
    ) {
        final int result = renderer.draw(
            text, x, y, revealed(color), true, matrices().peek().getPositionMatrix(),
            context.getVertexConsumers(), TextLayerType.NORMAL, 0, 15728880
        );
        context.draw();
        return result;
    }

    public int drawTextWithShadow(
        final TextRenderer renderer,
        final OrderedText text,
        final float x,
        final float y,
        final int color
    ) {
        final int result = renderer.draw(
            text, x, y, revealed(color), true, matrices().peek().getPositionMatrix(),
            context.getVertexConsumers(), TextLayerType.NORMAL, 0, 15728880
        );
        context.draw();
        return result;
    }

    /** Like {@link #drawTextWithShadow(TextRenderer, String, float, float, int)} without the shadow. */
    public int drawText(
        final TextRenderer renderer,
        final String text,
        final float x,
        final float y,
        final int color
    ) {
        final int result = renderer.draw(
            text, x, y, revealed(color), false, matrices().peek().getPositionMatrix(),
            context.getVertexConsumers(), TextLayerType.NORMAL, 0, 15728880,
            renderer.isRightToLeft()
        );
        context.draw();
        return result;
    }

    /**
     * UI 文字：浅色文字带原版阴影，深色文字直接绘制。
     * 原版浅灰面板使用深色字，若再叠加阴影会出现类似重影/加粗的效果。
     */
    public int drawUiText(
        final TextRenderer renderer,
        final String text,
        final float x,
        final float y,
        final int color
    ) {
        final int r = (color >>> 16) & 0xFF;
        final int g = (color >>> 8) & 0xFF;
        final int b = color & 0xFF;
        final int a = (color >>> 24) & 0xFF;
        final int luma = (r * 299 + g * 587 + b * 114) / 1000;
        if (a >= 0x80 && luma >= 150) {
            return drawTextWithShadow(renderer, text, x, y, color);
        }
        return drawText(renderer, text, x, y, color);
    }

    /**
     * Draws shadowed text above the item plane like vanilla's slot-count overlay: item models
     * keep their own GUI depth through 1.21.5 (vanilla's drawStackCount lifts z=200 there), so
     * flat text would vanish inside an icon. From 1.21.6 the render-state pipeline needs no lift.
     */
    public int drawTextOverIcons(
        final TextRenderer renderer,
        final String text,
        final float x,
        final float y,
        final int color
    ) {
        matrices.push();
        matrices.translate(0, 0, 200);
        final int result = renderer.draw(
            text, x, y, revealed(color), true, matrices().peek().getPositionMatrix(),
            context.getVertexConsumers(), TextLayerType.NORMAL, 0, 15728880,
            renderer.isRightToLeft()
        );
        matrices.pop();
        context.draw();
        return result;
    }
}
