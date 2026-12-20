package com.autobridge.supply;

import com.autobridge.ui.AbScreen;
import com.autobridge.ui.UiDraw;
import com.autobridge.ui.UiIcons;
import com.autobridge.ui.UiTheme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** 地图上右键标记补给箱或补给页点击预览时打开的缓存库存预览。 */
public final class SupplyChestPreviewScreen extends AbScreen {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT);
    private static final int CELL = 20;
    private static final int SLOT = 18;

    private final SupplyConfig.SupplyChest chest;
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int closeX;
    private int closeY;
    private int closeW = 46;
    private int closeH = 20;
    private int gridX;
    private int gridY;
    private int rows = 3;

    public SupplyChestPreviewScreen(Screen parent, SupplyConfig.SupplyChest chest) {
        super(Text.literal("补给箱库存"), parent);
        this.chest = chest;
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        ctx.fill(0, 0, this.width, this.height, UiTheme.BACKDROP);

        SupplyChestCache.CachedInventory cached =
                SupplyChestCache.get(this.chest.dimension(), this.chest.pos());
        int size = cached == null ? 27 : Math.max(9, Math.min(54, cached.size()));
        this.rows = Math.max(3, (size + 8) / 9);
        this.panelW = 9 * CELL - 2 + 28;
        this.panelH = 58 + this.rows * CELL + 26;
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;
        this.gridX = this.panelX + 14;
        this.gridY = this.panelY + 54;
        this.closeX = this.panelX + this.panelW - 14 - this.closeW;
        this.closeY = this.panelY + 12;

        UiDraw.shadow(ctx, this.panelX, this.panelY, this.panelW, this.panelH, 12);
        UiDraw.roundedRect(ctx, this.panelX, this.panelY, this.panelW, this.panelH, 12, UiTheme.BORDER);
        UiDraw.roundedRect(ctx, this.panelX + 1, this.panelY + 1, this.panelW - 2, this.panelH - 2, 11,
                UiTheme.BG);
        UiDraw.cardTitle(ctx, this.textRenderer, UiIcons.ACTIONS, this.panelX + 14, this.panelY + 15,
                "补给箱库存");

        boolean closeHovered = UiDraw.inRect(mouseX, mouseY, this.closeX, this.closeY, this.closeW,
                this.closeH);
        UiDraw.roundedRect(ctx, this.closeX, this.closeY, this.closeW, this.closeH, 8,
                closeHovered ? UiTheme.ACCENT_DIM : UiTheme.CARD_ALT);
        UiDraw.roundedRect(ctx, this.closeX, this.closeY, this.closeW, this.closeH, 8,
                UiDraw.withAlpha(UiTheme.BORDER, 0x90));
        String closeLabel = "× 关闭";
        ctx.drawText(this.textRenderer, closeLabel,
                this.closeX + (this.closeW - this.textRenderer.getWidth(closeLabel)) / 2,
                this.closeY + 6, closeHovered ? UiTheme.ACCENT : UiTheme.MUTED, false);

        String dim = this.chest.dimension();
        if (dim.startsWith("minecraft:")) {
            dim = dim.substring("minecraft:".length());
        }
        String coords = SupplyConfig.displayNameOf(this.chest)
                + " · [" + dim + "] (" + this.chest.pos().getX() + ", "
                + this.chest.pos().getY() + ", " + this.chest.pos().getZ() + ")";
        ctx.drawText(this.textRenderer, UiDraw.trim(this.textRenderer, coords, this.panelW - 28),
                this.panelX + 14, this.panelY + 31, UiTheme.TEXT, false);

        ItemStack hovered = ItemStack.EMPTY;
        if (cached == null) {
            String line1 = "尚无库存缓存";
            String line2 = "在游戏里打开一次这个箱子（或运行自动补给）后会自动更新";
            ctx.drawText(this.textRenderer, line1,
                    this.panelX + (this.panelW - this.textRenderer.getWidth(line1)) / 2,
                    this.gridY + 14, UiTheme.TEXT, false);
            ctx.drawText(this.textRenderer, UiDraw.trim(this.textRenderer, line2, this.panelW - 32),
                    this.panelX + 16, this.gridY + 32, UiTheme.MUTED, false);
        } else {
            String info = "缓存更新：" + TIME_FORMAT.format(
                    Instant.ofEpochMilli(cached.updatedAt()).atZone(ZoneId.systemDefault()))
                    + " · 槽位 " + cached.size() + " · 最近一次打开为准";
            ctx.drawText(this.textRenderer, UiDraw.trim(this.textRenderer, info, this.panelW - 28),
                    this.panelX + 14, this.panelY + 42, UiTheme.MUTED, false);
            int count = Math.min(cached.size(), this.rows * 9);
            for (int slot = 0; slot < count; slot++) {
                int sx = this.gridX + (slot % 9) * CELL;
                int sy = this.gridY + (slot / 9) * CELL;
                boolean slotHovered = UiDraw.inRect(mouseX, mouseY, sx, sy, SLOT, SLOT);
                UiDraw.roundedRect(ctx, sx, sy, SLOT, SLOT, 4,
                        slotHovered ? UiTheme.ACCENT : UiTheme.BORDER);
                UiDraw.roundedRect(ctx, sx + 1, sy + 1, SLOT - 2, SLOT - 2, 3,
                        slotHovered ? UiTheme.ACCENT_DIM : UiTheme.CARD_ALT);
            }
            for (int slot = 0; slot < count; slot++) {
                ItemStack stack = cached.stack(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                int sx = this.gridX + (slot % 9) * CELL;
                int sy = this.gridY + (slot / 9) * CELL;
                ctx.drawItem(stack, sx + 1, sy + 1);
                if (stack.getCount() > 1) {
                    String countText = Integer.toString(stack.getCount());
                    int countW = this.textRenderer.getWidth(countText);
                    ctx.getMatrices().push();
                    ctx.getMatrices().translate(0.0D, 0.0D, 200.0D);
                    ctx.drawText(this.textRenderer, countText,
                            sx + SLOT - 1 - countW, sy + SLOT - 10, 0xFFFFFFFF, true);
                    ctx.getMatrices().pop();
                }
                if (UiDraw.inRect(mouseX, mouseY, sx, sy, SLOT, SLOT)) {
                    hovered = stack;
                }
            }
        }

        String footer;
        if (!hovered.isEmpty()) {
            footer = hovered.getName().getString() + " ×" + hovered.getCount();
        } else if (cached != null && !cached.hasAnyItem()) {
            footer = "这个箱子目前是空的 · 按 ESC 关闭";
        } else {
            footer = "按 ESC 或点击面板外关闭 · 返回";
        }
        ctx.drawText(this.textRenderer, UiDraw.trim(this.textRenderer, footer, this.panelW - 28),
                this.panelX + 14, this.panelY + this.panelH - 18, UiTheme.MUTED, false);
        if (!hovered.isEmpty()) {
            ctx.drawItemTooltip(this.textRenderer, hovered, mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean inPanel = mouseX >= this.panelX && mouseX < this.panelX + this.panelW
                && mouseY >= this.panelY && mouseY < this.panelY + this.panelH;
        boolean onClose = UiDraw.inRect(mouseX, mouseY, this.closeX, this.closeY, this.closeW,
                this.closeH);
        if (!inPanel || onClose) {
            close();
            return true;
        }
        return true;
    }
}
