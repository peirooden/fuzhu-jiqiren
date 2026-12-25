package com.autobridge.supply;

import com.autobridge.path.PathController;
import com.autobridge.ui.UiDraw;
import com.autobridge.ui.UiIcons;
import com.autobridge.ui.UiTextField;
import com.autobridge.ui.UiTheme;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 自动补给模块的独立页面（状态/规划预览、补给箱、补给清单、选品与数量弹窗）。 */
public final class SupplyPage {

    public interface Host {
        Screen pageScreen();

        void pageOpenScreen(Screen screen);

        void pageClose();

        void pageResetScroll();

        void pageAddHit(int x, int y, int w, int h, Runnable action);

        boolean pageDispatchHit(double mouseX, double mouseY);

        void pageBlurFields();

        void pageNotice(String message);

        void pageGhostButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                             String label, int mouseX, int mouseY, Runnable action);

        void pageAccentButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                              String label, int mouseX, int mouseY, Runnable action);

        void pageMiniStep(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                          String label, int mouseX, int mouseY, Runnable action);
    }

    private final UiTextField supplySearch = new UiTextField("", "搜索物品名称/ID…");
    private final UiTextField supplyChestLabel = new UiTextField("", "箱子名称（可选）");
    private final UiTextField supplyQtyField = new UiTextField("", "数量");
    private String supplyFilterQuery;
    private CraftingRecipeIndex supplyFilterIndex;
    private List<Item> supplyFiltered = List.of();
    private int supplyRecipePage;
    private int supplyPickerTab;
    private Item supplyQtyItem;
    private boolean supplyQtyFromCache;
    private int supplyQtyCap = SupplyConfig.MAX_COUNT;
    private int supplyQtyCached;
    private int supplyQtyCraftable;
    private int supplyQtyPopX;
    private int supplyQtyPopY;
    private int supplyQtyPopW;
    private int supplyQtyPopH;
    private Map<Item, Integer> supplyAggregated = Map.of();
    private Map<Item, List<SupplyPlanner.SourceLine>> supplySources = Map.of();
    private final List<SupplyChestRowHit> supplyChestRowHits = new ArrayList<>();
    private SupplyPlanner.Preview supplyPreview;
    private long supplyPreviewComputedAt;
    private Host host;
    private int contentX;
    private int contentW;
    private int viewTop;
    private int viewBottom;
    private boolean locked;
    private String currentDimension = "";
    private int supplyMainTab;
    private int supplyPickerSort;
    private String supplyQtyError = "";
    private String supplyHoverTooltip;
    private String supplyPendingDanger;
    private long supplyPendingDangerUntil;
    private final Map<Item, Integer> supplyCraftableCache = new HashMap<>();
    private String supplyCraftableCacheKey = "";

    private static final DateTimeFormatter SUPPLY_TIME_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT);

    private record SupplyChestRowHit(int x, int y, int w, int h, SupplyConfig.SupplyChest chest) {
    }

    private record StatusLine(OrderedText text, int color) {
    }

    public SupplyPage() {
        supplySearch.maxLength(40).onChange(v -> supplyRecipePage = 0);
        supplyChestLabel.maxLength(24);
        supplyQtyField.maxLength(5).filter(c -> Character.isDigit(c))
                .onChange(v -> supplyQtyError = "")
                .onEnter(f -> confirmSupplyQty());
    }

    public boolean handleRightClick(Host host, double mouseX, double mouseY, int viewTop, int viewBottom) {
        this.host = host;
        this.viewTop = viewTop;
        this.viewBottom = viewBottom;
        if (supplyQtyItem != null) {
            closeSupplyQty();
            return true;
        }
        return handleSupplyChestRightClick(mouseX, mouseY);
    }

    public boolean isQtyPopoverOpen() {
        return supplyQtyItem != null;
    }

    public boolean mouseClicked(Host host, double mouseX, double mouseY, int button,
                                int viewTop, int viewBottom, int contentX, int contentW, boolean inView) {
        if (button != 0) {
            return false;
        }
        this.host = host;
        this.viewTop = viewTop;
        this.viewBottom = viewBottom;
        this.contentX = contentX;
        this.contentW = contentW;
        if (supplyQtyItem != null) {
            if (supplyQtyField.contains(mouseX, mouseY)) {
                supplyQtyField.mouseClicked(mouseX, mouseY);
                return true;
            }
            if (!inView) {
                closeSupplyQty();
                return true;
            }
            host.pageDispatchHit(mouseX, mouseY);
            if (supplyQtyItem != null) {
                supplyQtyField.setFocused(true);
            }
            return true;
        }
        if (inView) {
            if (supplyMainTab == 0 && supplyChestLabel.contains(mouseX, mouseY)) {
                host.pageBlurFields();
                supplyChestLabel.setFocused(true);
                return true;
            }
            if (supplyMainTab == 1 && supplySearch.contains(mouseX, mouseY)) {
                host.pageBlurFields();
                supplySearch.setFocused(true);
                return true;
            }
        }
        return false;
    }

    public boolean keyPressed(Host host, int keyCode, int scanCode, int modifiers) {
        if (supplyQtyItem == null) {
            return false;
        }
        this.host = host;
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            closeSupplyQty();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            confirmSupplyQty();
            return true;
        }
        if (supplyQtyField.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        return true;
    }

    public UiTextField focusedField() {
        if (supplyQtyItem != null) {
            return supplyQtyField;
        }
        if (supplySearch.isFocused()) {
            return supplySearch;
        }
        if (supplyChestLabel.isFocused()) {
            return supplyChestLabel;
        }
        return null;
    }

    public void blurFields() {
        supplySearch.setFocused(false);
        supplyChestLabel.setFocused(false);
        supplyQtyField.setFocused(false);
    }

    private void addPageHit(int x, int y, int w, int h, Runnable action) {
        if (host != null) {
            host.pageAddHit(x, y, w, h, action);
        }
    }

    private void showNotice(String message) {
        if (host != null) {
            host.pageNotice(message);
        }
    }

    private void drawGhostButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                 String label, int mouseX, int mouseY, Runnable action) {
        if (host != null) {
            host.pageGhostButton(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
        }
    }

    private void drawAccentButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                  String label, int mouseX, int mouseY, Runnable action) {
        if (host != null) {
            host.pageAccentButton(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
        }
    }

    private void drawMiniStep(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                              String label, int mouseX, int mouseY, Runnable action) {
        if (host != null) {
            host.pageMiniStep(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
        }
    }
    /** 独立的「自动补给」页：状态/规划预览、补给箱、补给清单与选品区。 */
    public int render(Host host, DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                      int x, int w, int pad, int viewTop, int viewBottom, int scroll) {
        this.host = host;
        this.contentX = x;
        this.contentW = w;
        this.viewTop = viewTop;
        this.viewBottom = viewBottom;
        this.locked = PathController.INSTANCE.isSupplying();
        this.supplyHoverTooltip = null;
        MinecraftClient client = MinecraftClient.getInstance();
        int innerW = w - pad * 2;
        int y = viewTop - scroll + 4;
        PathController controller = PathController.INSTANCE;
        boolean running = controller.isSupplying();
        supplyChestRowHits.clear();
        currentDimension = client != null && client.world != null
                ? client.world.getRegistryKey().getValue().toString() : "";

        CraftingRecipeIndex index = CraftingRecipeIndex.get(client != null ? client.world : null);
        supplyRecipeIndex = index;
        List<SupplyPlanner.ChestStock> stocks = SupplyPlanner.cachedChestStocks(currentDimension);
        supplyAggregated = SupplyPlanner.aggregate(stocks);
        supplySources = SupplyPlanner.sources(stocks);
        Map<Item, Integer> playerCounts = SupplyPlanner.playerCounts(
                client != null ? client.player : null);

        long now = System.currentTimeMillis();
        if (supplyPreview == null || now - supplyPreviewComputedAt >= 400L) {
            supplyPreview = SupplyPlanner.plan(client != null ? client.player : null, index,
                    SupplyConfig.ITEMS, stocks);
            supplyPreviewComputedAt = now;
        }

        y = renderSupplyStatusCard(ctx, tr, mouseX, mouseY, x, y, w, pad, innerW, controller, running, stocks);
        y = renderSupplyMainTabs(ctx, tr, mouseX, mouseY, x, y, w, pad, innerW);
        if (supplyMainTab == 0) {
            y = renderSupplyChestsCard(ctx, tr, mouseX, mouseY, x, y, w, pad, innerW);
            y = renderSupplyWishlistCard(ctx, tr, mouseX, mouseY, x, y, w, pad, innerW, playerCounts);
        } else {
            y = renderSupplyPickerCard(ctx, tr, mouseX, mouseY, x, y, w, pad, innerW, index);
        }

        if (supplyQtyItem != null) {
            renderSupplyQtyPopover(ctx, tr, mouseX, mouseY);
        } else if (supplyHoverTooltip != null && !supplyHoverTooltip.isEmpty()) {
            renderSupplyTooltip(ctx, tr, mouseX, mouseY);
        }
        return y;
    }

    private CraftingRecipeIndex supplyRecipeIndex;

    private void renderSupplyTooltip(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        List<Text> lines = new ArrayList<>();
        for (String part : supplyHoverTooltip.split("\n")) {
            lines.add(Text.literal(part));
        }
        ctx.drawTooltip(tr, lines, mouseX, mouseY);
    }

    private void addWrappedLine(TextRenderer tr, List<StatusLine> out, String text, int color, int width) {
        List<OrderedText> wrapped = tr.wrapLines(Text.literal(text), Math.max(80, width));
        for (OrderedText line : wrapped) {
            out.add(new StatusLine(line, color));
        }
    }

    private boolean guardLocked() {
        if (locked) {
            showNotice("自动补给运行中，停止后才能修改");
            return true;
        }
        return false;
    }

    private boolean dangerArmed(String key) {
        if (supplyPendingDanger == null) {
            return false;
        }
        if (System.currentTimeMillis() > supplyPendingDangerUntil) {
            supplyPendingDanger = null;
            return false;
        }
        return supplyPendingDanger.equals(key);
    }

    private boolean confirmDanger(String key) {
        if (guardLocked()) {
            return false;
        }
        if (dangerArmed(key)) {
            supplyPendingDanger = null;
            return true;
        }
        supplyPendingDanger = key;
        supplyPendingDangerUntil = System.currentTimeMillis() + 3000L;
        showNotice("再点一次确认删除");
        return false;
    }

    private int craftableAmount(Item item) {
        String key = System.identityHashCode(supplyRecipeIndex) + "|" + supplyAggregated.hashCode();
        if (!key.equals(supplyCraftableCacheKey)) {
            supplyCraftableCache.clear();
            supplyCraftableCacheKey = key;
        }
        return supplyCraftableCache.computeIfAbsent(item,
                i -> SupplyPlanner.craftableAmount(i, supplyRecipeIndex, supplyAggregated));
    }

    private int supplyQuantityCap(Item item, int current) {
        int cached = item == null ? 0 : supplyAggregated.getOrDefault(item, 0);
        int craftable = item == null ? 0 : craftableAmount(item);
        int cap = cached <= 0 && craftable <= 0
                ? SupplyConfig.MAX_COUNT
                : Math.max(cached, craftable);
        cap = Math.max(1, Math.min(SupplyConfig.MAX_COUNT, cap));
        return Math.max(cap, Math.max(0, current));
    }

    private int renderSupplyStatusCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                       int x, int y, int w, int pad, int innerW,
                                       PathController controller, boolean running,
                                       List<SupplyPlanner.ChestStock> stocks) {
        List<StatusLine> lines = new ArrayList<>();
        int activeChests = SupplyConfig.chestsInDimension(currentDimension).size();
        String statusLine = running
                ? controller.getTaskLabel() + " · " + controller.getStatusText()
                : "当前维度箱子 " + activeChests + " 个（已缓存 " + stocks.size() + "）· 清单 "
                + SupplyConfig.ITEMS.size() + " 项 · 规划预估";
        addWrappedLine(tr, lines, statusLine, running ? UiTheme.ACCENT : UiTheme.MUTED, innerW);
        addWrappedLine(tr, lines, "将取：" + supplyPlanTakeText(), UiTheme.TEXT, innerW);
        addWrappedLine(tr, lines, "将合成：" + supplyPlanCraftText(), UiTheme.TEXT, innerW);
        String unmet = supplyPlanUnmetText();
        addWrappedLine(tr, lines, "缺口：" + unmet,
                "无".equals(unmet) ? UiTheme.MUTED : UiTheme.DANGER, innerW);
        SupplyPlanner.Preview preview = supplyPreview;
        if (preview != null && preview.needsBigGrid()) {
            addWrappedLine(tr, lines, "提示：存在 3×3 配方，实际补给时若附近无工作台会自动准备",
                    UiTheme.MUTED, innerW);
        }
        if (activeChests > 0 && stocks.size() < activeChests) {
            addWrappedLine(tr, lines, "提示：" + (activeChests - stocks.size())
                    + " 个当前维度箱子尚无缓存库存，预览未计入它们", UiTheme.MUTED, innerW);
        }
        if (running) {
            addWrappedLine(tr, lines, "运行中：本次使用启动时清单，页面编辑已锁定；用顶部“停止”结束",
                    UiTheme.ACCENT, innerW);
        } else if (SupplyConfig.ITEMS.isEmpty()) {
            addWrappedLine(tr, lines, "提示：切到“添加物品”页选择要拿的物品", UiTheme.MUTED, innerW);
        }
        int textStart = y + 29;
        int textEnd = textStart + lines.size() * 15;
        int cardH = (textEnd - y) + 4 + (running ? 0 : 23) + 8;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "自动补给 · SUPPLY");
        int ty = textStart;
        for (StatusLine line : lines) {
            ctx.drawText(tr, line.text(), x + pad, ty, line.color(), false);
            ty += 15;
        }
        if (!running) {
            int btnY = textEnd + 4;
            drawAccentButton(ctx, tr, "supply:toggle", x + pad, btnY, 96, 23, "开始补给", mouseX, mouseY,
                    this::startSupplyFromConfig);
            ctx.drawText(tr, "开始后会自动关闭面板并运行", x + pad + 104, btnY + 8, UiTheme.MUTED, false);
        }
        return y + cardH + 8;
    }

    private int renderSupplyMainTabs(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                     int x, int y, int w, int pad, int innerW) {
        int tabH = 24;
        int tabW = Math.min(150, Math.max(84, (innerW - 8) / 2));
        drawSupplyTab(ctx, tr, mouseX, mouseY, x + pad, y, tabW, tabH,
                "补给清单 (" + SupplyConfig.ITEMS.size() + ")", supplyMainTab == 0, () -> {
                    if (supplyMainTab != 0) {
                        supplyMainTab = 0;
                        supplyRecipePage = 0;
                        blurFields();
                        host.pageResetScroll();
                    }
                });
        drawSupplyTab(ctx, tr, mouseX, mouseY, x + pad + tabW + 8, y, tabW, tabH,
                "添加物品", supplyMainTab == 1, () -> {
                    if (supplyMainTab != 1) {
                        supplyMainTab = 1;
                        supplyRecipePage = 0;
                        blurFields();
                        host.pageResetScroll();
                    }
                });
        if (innerW >= tabW * 2 + 8 + 90) {
            String hint = "缓存物品种类 " + supplyAggregated.size();
            int hintW = tr.getWidth(hint);
            ctx.drawText(tr, hint, x + w - pad - hintW, y + 8, UiTheme.MUTED, false);
        }
        return y + tabH + 8;
    }

    private String supplyPlanTakeText() {
        SupplyPlanner.Preview preview = supplyPreview;
        if (preview == null || preview.take().isEmpty()) {
            return "无";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Item, Integer> entry : preview.take().entrySet()) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(entry.getKey().getName().getString()).append(" ×").append(entry.getValue());
            List<SupplyPlanner.SourceLine> lines = preview.takeByChest().get(entry.getKey());
            if (lines != null && !lines.isEmpty()) {
                sb.append("（");
                for (int i = 0; i < lines.size(); i++) {
                    if (i > 0) {
                        sb.append(" ");
                    }
                    SupplyPlanner.SourceLine line = lines.get(i);
                    sb.append(line.chestLabel()).append(" ×").append(line.count());
                }
                sb.append("）");
            }
        }
        return sb.toString();
    }

    private String supplyPlanCraftText() {
        SupplyPlanner.Preview preview = supplyPreview;
        if (preview == null || preview.crafts().isEmpty()) {
            return "无";
        }
        StringBuilder sb = new StringBuilder();
        for (SupplyPlanner.CraftLine line : preview.crafts()) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(line.item().getName().getString()).append(" ×").append(line.totalOutput());
            if (line.times() > 1) {
                sb.append("（").append(line.times()).append("次）");
            }
        }
        return sb.toString();
    }

    private String supplyPlanUnmetText() {
        SupplyPlanner.Preview preview = supplyPreview;
        if (preview == null || preview.unmet().isEmpty()) {
            return "无";
        }
        StringBuilder sb = new StringBuilder();
        for (Item item : preview.unmet()) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(item.getName().getString());
        }
        return sb.toString();
    }

    private int renderSupplyChestsCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                       int x, int y, int w, int pad, int innerW) {
        int count = SupplyConfig.CHESTS.size();
        int rowsH = count == 0 ? 24 : count * 38;
        int cardH = 28 + 16 + rowsH + 28 + 10;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "补给箱 · CHESTS");
        drawGhostButton(ctx, tr, "supply:maptoggle", x + w - pad - 102, y + 5, 100, 18,
                "地图标记：" + (SupplyConfig.showMapMarkers ? "开" : "关"), mouseX, mouseY, () -> {
                    SupplyConfig.showMapMarkers = !SupplyConfig.showMapMarkers;
                    SupplyConfig.save();
                    showNotice("地图补给箱标记已" + (SupplyConfig.showMapMarkers ? "开启" : "关闭"));
                });
        int ry = y + 28;
        ctx.drawText(tr, UiDraw.trim(tr, "按距离依次打开（仅当前维度参与补给）；右键箱子行或点“预览”查看缓存库存", innerW),
                x + pad, ry, UiTheme.MUTED, false);
        ry += 16;
        if (count == 0) {
            ctx.drawText(tr, "还没有标记补给箱，用准星对准箱子后点下面按钮添加",
                    x + pad, ry + 5, UiTheme.MUTED, false);
            ry += 24;
        } else {
            for (int i = 0; i < count; i++) {
                final int ci = i;
                SupplyConfig.SupplyChest chest = SupplyConfig.CHESTS.get(i);
                SupplyChestCache.CachedInventory cached =
                        SupplyChestCache.get(chest.dimension(), chest.pos());
                UiDraw.roundedRect(ctx, x + pad - 2, ry, innerW + 4, 36, 5, UiTheme.CARD_ALT);
                String dim = chest.dimension();
                if (dim.startsWith("minecraft:")) {
                    dim = dim.substring("minecraft:".length());
                }
                boolean activeDimension = chest.dimension().equals(currentDimension);
                String line1 = (i + 1) + ". " + chest.displayName(i) + " · [" + dim + "] ("
                        + chest.pos().getX() + ", " + chest.pos().getY() + ", " + chest.pos().getZ() + ")";
                if (!activeDimension) {
                    line1 += " · 其他维度（不参与本次补给）";
                }
                int textW = innerW - 88;
                ctx.drawText(tr, UiDraw.trim(tr, line1, textW), x + pad + 2, ry + 5,
                        activeDimension ? UiTheme.TEXT : UiTheme.MUTED, false);
                String cacheLine;
                if (cached == null) {
                    cacheLine = "缓存：尚无库存缓存（打开一次箱子后更新）";
                } else {
                    int filled = 0;
                    for (ItemStack stack : cached.stacks()) {
                        if (!stack.isEmpty()) {
                            filled++;
                        }
                    }
                    cacheLine = "缓存：" + formatSupplyTime(cached.updatedAt()) + " · "
                            + cached.size() + " 格 · " + filled + " 个物品";
                }
                ctx.drawText(tr, UiDraw.trim(tr, cacheLine, textW), x + pad + 2, ry + 20,
                        cached == null ? UiTheme.MUTED : UiTheme.ACCENT, false);
                drawGhostButton(ctx, tr, "supply:prevchest:" + i, x + w - pad - 4 - 80, ry + 8, 38, 20,
                        "预览", mouseX, mouseY, () -> openSupplyChestPreview(chest));
                String chestDelKey = "chest:" + i;
                drawGhostButton(ctx, tr, "supply:delchest:" + i, x + w - pad - 4 - 38, ry + 8, 38, 20,
                        dangerArmed(chestDelKey) ? "确认" : "删除", mouseX, mouseY, () -> {
                            if (!confirmDanger(chestDelKey)) {
                                return;
                            }
                            SupplyConfig.removeChest(ci);
                            supplyPreviewComputedAt = 0L;
                            showNotice("已删除补给箱");
                        });
                supplyChestRowHits.add(new SupplyChestRowHit(x + pad - 2, ry, innerW + 4, 36, chest));
                ry += 38;
            }
        }
        supplyChestLabel.place(x + pad, ry, Math.max(40, innerW - 132), 22);
        supplyChestLabel.render(ctx, tr, mouseX, mouseY);
        drawGhostButton(ctx, tr, "supply:addchest", x + w - pad - 124, ry, 124, 22, "添加准星所指箱子",
                mouseX, mouseY, this::addSupplyChestFromCrosshair);
        return y + cardH + 8;
    }

    private int renderSupplyWishlistCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                         int x, int y, int w, int pad, int innerW,
                                         Map<Item, Integer> playerCounts) {
        int rows = SupplyConfig.ITEMS.size();
        int cardH = 28 + 16 + (rows == 0 ? 24 : rows * 46) + 10;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "补给清单 · WISHLIST");
        if (rows > 0) {
            String clearKey = "clear";
            drawGhostButton(ctx, tr, "supply:clear", x + w - pad - 46, y + 5, 44, 18,
                    dangerArmed(clearKey) ? "确认" : "清空", mouseX, mouseY, () -> {
                        if (!confirmDanger(clearKey)) {
                            return;
                        }
                        SupplyConfig.clearItems();
                        supplyPreviewComputedAt = 0L;
                        showNotice("已清空补给清单");
                    });
        }
        int ry = y + 28;
        ctx.drawText(tr, UiDraw.trim(tr,
                        "清单数量 = 本次要拿到/合成的数量，不抵扣背包现有；上限 = 缓存合计或可合成量", innerW),
                x + pad, ry, UiTheme.MUTED, false);
        ry += 16;
        if (rows == 0) {
            ctx.drawText(tr, "补给清单为空：在“添加物品”页从箱子库存或合成表选择物品",
                    x + pad, ry + 5, UiTheme.MUTED, false);
            return y + cardH + 8;
        }
        for (int i = 0; i < rows; i++) {
            final int ci = i;
            SupplyConfig.SupplyItem entry = SupplyConfig.ITEMS.get(i);
            Item item = entry.item();
            int have = playerCounts.getOrDefault(item, 0);
            UiDraw.roundedRect(ctx, x + pad - 2, ry, innerW + 4, 44, 5, UiTheme.CARD_ALT);
            ctx.drawItem(new ItemStack(item), x + pad + 2, ry + 5);
            int right = x + w - pad - 2;
            String takeText = "要拿 " + entry.count();
            String haveText = "背包现有 " + have;
            int takeW = tr.getWidth(takeText);
            int haveW = tr.getWidth(haveText);
            ctx.drawText(tr, takeText, right - takeW - 6 - haveW, ry + 8, UiTheme.ACCENT, false);
            ctx.drawText(tr, haveText, right - haveW, ry + 8, UiTheme.MUTED, false);
            int statusW = takeW + 6 + haveW;
            int nameMax = innerW - 26 - statusW - 12;
            ctx.drawText(tr, UiDraw.trim(tr, item.getName().getString(), Math.max(36, nameMax)),
                    x + pad + 24, ry + 8, UiTheme.TEXT, false);

            int ctrlW = 152;
            int ctrlX = right - ctrlW;
            int ctrlY = ry + 22;
            String sourceText = "来源：" + supplySourceText(item);
            int sourceMax = ctrlX - (x + pad + 2) - 6;
            if (sourceMax >= 24) {
                boolean truncated = tr.getWidth(sourceText) > sourceMax;
                ctx.drawText(tr, UiDraw.trim(tr, sourceText, sourceMax),
                        x + pad + 2, ctrlY + 6, UiTheme.MUTED, false);
                if (truncated && UiDraw.inRect(mouseX, mouseY, x + pad + 2, ctrlY, sourceMax, 20)) {
                    supplyHoverTooltip = sourceText;
                }
            }

            int cx = ctrlX;
            drawMiniStep(ctx, tr, "supply:row:-1:" + i, cx, ctrlY, 28, 20, "−", mouseX, mouseY,
                    () -> adjustWishCount(ci, -1));
            cx += 32;
            int valW = 46;
            boolean valueHovered = UiDraw.inRect(mouseX, mouseY, cx, ctrlY, valW, 20);
            UiDraw.roundedRect(ctx, cx, ctrlY, valW, 20, 6, valueHovered ? UiTheme.ACCENT_DIM : UiTheme.CARD);
            UiDraw.roundedRect(ctx, cx, ctrlY, valW, 20, 6,
                    valueHovered ? UiTheme.ACCENT : UiTheme.BORDER);
            String vs = Integer.toString(entry.count());
            ctx.drawText(tr, vs, cx + (valW - tr.getWidth(vs)) / 2, ctrlY + 6,
                    valueHovered ? UiTheme.ACCENT : UiTheme.TEXT, false);
            if (valueHovered && supplyQtyItem == null) {
                supplyHoverTooltip = "点击编辑要拿数量（可输入 / ±8 / 整组）";
            }
            addPageHit(cx, ctrlY, valW, 20, () -> openSupplyQty(item, true));
            cx += valW + 4;
            drawMiniStep(ctx, tr, "supply:row:+1:" + i, cx, ctrlY, 28, 20, "+", mouseX, mouseY,
                    () -> adjustWishCount(ci, 1));
            cx += 32;
            String itemDelKey = "item:" + i;
            drawGhostButton(ctx, tr, "supply:row:del:" + i, cx, ctrlY, 38, 20,
                    dangerArmed(itemDelKey) ? "确认" : "删除", mouseX, mouseY, () -> {
                        if (!confirmDanger(itemDelKey)) {
                            return;
                        }
                        SupplyConfig.removeItem(ci);
                        supplyPreviewComputedAt = 0L;
                        showNotice("已从补给清单移除");
                    });
            ry += 46;
        }
        return y + cardH + 8;
    }

    private int renderSupplyPickerCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                       int x, int y, int w, int pad, int innerW,
                                       CraftingRecipeIndex index) {
        refreshSupplyPicker(index);
        int cols = innerW >= 620 ? 4 : (innerW >= 470 ? 3 : 2);
        int gap = 8;
        int itemCardW = Math.max(70, (innerW - gap * (cols - 1)) / cols);
        int itemCardH = 56;
        int rowsPerPage = 4;
        int pageSize = cols * rowsPerPage;
        int total = supplyFiltered.size();
        int pages = Math.max(1, (total + pageSize - 1) / pageSize);
        supplyRecipePage = clamp(supplyRecipePage, 0, pages - 1);
        int start = supplyRecipePage * pageSize;
        int shown = Math.max(0, Math.min(pageSize, total - start));
        int rowsUsed = shown == 0 ? 1 : (shown + cols - 1) / cols;
        int gridH = shown == 0 ? 24 : rowsUsed * (itemCardH + gap) - gap;
        boolean stackedControls = innerW < 330;
        int controlsTop = y + 28;
        int gridTop = controlsTop + (stackedControls ? 52 : 26);
        int pagerH = pages > 1 ? 26 : 0;
        int cardH = (gridTop - y) + gridH + pagerH + 10;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "添加物品 · PICKER");

        int sortW = 84;
        String sortLabel = supplyPickerTab == 0
                ? (supplyPickerSort == 0 ? "排序：库存" : "排序：名称")
                : (supplyPickerSort == 0 ? "排序：名称" : "排序：ID");
        drawGhostButton(ctx, tr, "supply:sort", x + w - pad - sortW, y + 5, sortW, 18, sortLabel,
                mouseX, mouseY, () -> {
                    supplyPickerSort = 1 - supplyPickerSort;
                    supplyRecipePage = 0;
                    supplyFilterIndex = null;
                });
        String countText = "共 " + total + " 项";
        int countW = tr.getWidth(countText);
        int countX = x + w - pad - sortW - 8 - countW;
        if (countX > x + pad + 50) {
            ctx.drawText(tr, countText, countX, y + 10, UiTheme.MUTED, false);
        }

        int tabW = stackedControls ? Math.max(60, (innerW - 6) / 2) : 86;
        int tabH = 22;
        drawSupplyTab(ctx, tr, mouseX, mouseY, x + pad, controlsTop, tabW, tabH, "箱子库存",
                supplyPickerTab == 0, () -> {
                    supplyPickerTab = 0;
                    supplyRecipePage = 0;
                    supplyFilterIndex = null;
                    blurFields();
                });
        drawSupplyTab(ctx, tr, mouseX, mouseY, x + pad + tabW + 6, controlsTop, tabW, tabH, "合成表",
                supplyPickerTab == 1, () -> {
                    supplyPickerTab = 1;
                    supplyRecipePage = 0;
                    supplyFilterIndex = null;
                    blurFields();
                });
        int searchX;
        int searchY;
        int searchW;
        if (stackedControls) {
            searchX = x + pad;
            searchY = controlsTop + 26;
            searchW = innerW;
        } else {
            searchX = x + pad + (tabW + 6) * 2;
            searchY = controlsTop;
            searchW = x + w - pad - searchX;
        }
        supplySearch.place(searchX, searchY, Math.max(60, searchW), 22);
        supplySearch.render(ctx, tr, mouseX, mouseY);

        if (shown == 0) {
            String emptyText = supplyPickerTab == 0
                    ? "还没有匹配的当前维度缓存库存；先在游戏里打开一次已标记箱子"
                    : "没有匹配的合成表物品";
            ctx.drawText(tr, UiDraw.trim(tr, emptyText, innerW), x + pad, gridTop + 6,
                    UiTheme.MUTED, false);
        } else {
            for (int n = 0; n < shown; n++) {
                Item item = supplyFiltered.get(start + n);
                int col = n % cols;
                int row = n / cols;
                int cx = x + pad + col * (itemCardW + gap);
                int cy = gridTop + row * (itemCardH + gap);
                boolean hovered = UiDraw.inRect(mouseX, mouseY, cx, cy, itemCardW, itemCardH);
                UiDraw.roundedRect(ctx, cx, cy, itemCardW, itemCardH, 7,
                        hovered ? UiTheme.ACCENT : UiTheme.BORDER);
                UiDraw.roundedRect(ctx, cx + 1, cy + 1, itemCardW - 2, itemCardH - 2, 6,
                        hovered ? UiTheme.ACCENT_DIM : UiTheme.CARD_ALT);
                ctx.drawItem(new ItemStack(item), cx + 7, cy + 6);
                ctx.drawText(tr, UiDraw.trim(tr, item.getName().getString(), itemCardW - 34),
                        cx + 27, cy + 8, hovered ? UiTheme.ACCENT : UiTheme.TEXT, false);
                int wishCount = wishCountOf(item);
                int cachedTotal = supplyAggregated.getOrDefault(item, 0);
                String fullBreakdown = supplySourceCompact(item);
                String breakdown = supplyPickerTab == 0
                        ? fullBreakdown
                        : (supplySources.containsKey(item) ? "缓存 " + cachedTotal : "可从合成表制作");
                ctx.drawText(tr, UiDraw.trim(tr, breakdown, itemCardW - 14),
                        cx + 7, cy + 27, UiTheme.MUTED, false);
                String bottomLeft = supplyPickerTab == 0 ? "可用 " + cachedTotal
                        : (supplySources.containsKey(item) ? "可合成" : "点击选择");
                ctx.drawText(tr, bottomLeft, cx + 7, cy + 40, UiTheme.ACCENT, false);
                if (wishCount > 0) {
                    String targetText = "目标 " + wishCount;
                    ctx.drawText(tr, targetText, cx + itemCardW - 7 - tr.getWidth(targetText),
                            cy + 40, UiTheme.ACCENT, false);
                }
                if (hovered && supplyQtyItem == null) {
                    StringBuilder tip = new StringBuilder();
                    tip.append(item.getName().getString())
                            .append(" (").append(Registries.ITEM.getId(item)).append(")\n");
                    tip.append("缓存来源：").append(fullBreakdown.isEmpty() ? "无" : fullBreakdown).append("\n");
                    tip.append("缓存合计：").append(cachedTotal);
                    if (supplyRecipeIndex != null && !supplyRecipeIndex.recipesFor(item).isEmpty()) {
                        tip.append(" · 可合成");
                    }
                    if (wishCount > 0) {
                        tip.append("\n当前要拿：").append(wishCount);
                    }
                    supplyHoverTooltip = tip.toString();
                }
                addPageHit(cx, cy, itemCardW, itemCardH,
                        () -> openSupplyQty(item, supplyPickerTab == 0));
            }
        }

        if (pages > 1) {
            int pagerY = gridTop + gridH + 4;
            drawGhostButton(ctx, tr, "supply:prevpage", x + pad, pagerY, 54, 20, "上一页", mouseX, mouseY,
                    () -> supplyRecipePage = Math.max(0, supplyRecipePage - 1));
            String pageInfo = "第 " + (supplyRecipePage + 1) + "/" + pages + " 页 · 共 " + total + " 项";
            int infoW = tr.getWidth(pageInfo);
            ctx.drawText(tr, pageInfo, x + pad + Math.max(58, (innerW - infoW) / 2), pagerY + 6,
                    UiTheme.MUTED, false);
            drawGhostButton(ctx, tr, "supply:nextpage", x + w - pad - 54, pagerY, 54, 20, "下一页",
                    mouseX, mouseY,
                    () -> supplyRecipePage = Math.min(pages - 1, supplyRecipePage + 1));
        }
        return y + cardH + 8;
    }

    private void drawSupplyTab(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                               int x, int y, int w, int h, String label, boolean active, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        int border = active
                ? UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hovered ? 0.5F : 0.0F)
                : (hovered ? UiTheme.BORDER_STRONG : UiTheme.BORDER);
        int fill = active
                ? UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hovered ? 0.35F : 0.0F)
                : UiDraw.blend(UiTheme.CARD_ALT, UiTheme.ACCENT_DIM, hovered ? 1.0F : 0.0F);
        UiDraw.roundedRect(ctx, x, y, w, h, 8, border);
        UiDraw.roundedRect(ctx, x + 1, y + 1, w - 2, h - 2, 7, fill);
        ctx.drawText(tr, label, x + (w - tr.getWidth(label)) / 2, y + (h - 8) / 2,
                active ? UiTheme.ON_ACCENT : (hovered ? UiTheme.ACCENT : UiTheme.TEXT), false);
        addPageHit(x, y, w, h, action);
    }

    private void refreshSupplyPicker(CraftingRecipeIndex index) {
        String query = supplySearch.getText().trim().toLowerCase(Locale.ROOT);
        String key = supplyPickerTab + "|" + supplyPickerSort + "|" + query;
        if (supplyPickerTab == 0) {
            List<Item> out = new ArrayList<>();
            for (Map.Entry<Item, Integer> entry : supplyAggregated.entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0
                        && supplyItemMatches(entry.getKey(), query)) {
                    out.add(entry.getKey());
                }
            }
            out.sort((a, b) -> {
                if (supplyPickerSort == 0) {
                    int countCompare = Integer.compare(supplyAggregated.getOrDefault(b, 0),
                            supplyAggregated.getOrDefault(a, 0));
                    if (countCompare != 0) {
                        return countCompare;
                    }
                }
                return a.getName().getString().compareToIgnoreCase(b.getName().getString());
            });
            supplyFiltered = out;
            supplyFilterIndex = index;
            supplyFilterQuery = key;
            return;
        }
        if (index == supplyFilterIndex && key.equals(supplyFilterQuery)) {
            return;
        }
        List<Item> out = new ArrayList<>();
        if (index != null) {
            for (Item item : index.selectableItems()) {
                if (supplyItemMatches(item, query)) {
                    out.add(item);
                }
            }
        }
        out.sort((a, b) -> {
            if (supplyPickerSort == 1) {
                return Registries.ITEM.getId(a).toString().compareToIgnoreCase(
                        Registries.ITEM.getId(b).toString());
            }
            return a.getName().getString().compareToIgnoreCase(b.getName().getString());
        });
        supplyFiltered = out;
        supplyFilterIndex = index;
        supplyFilterQuery = key;
        supplyRecipePage = 0;
    }

    private static boolean supplyItemMatches(Item item, String query) {
        if (item == null) {
            return false;
        }
        if (query == null || query.isEmpty()) {
            return true;
        }
        String name = item.getName().getString().toLowerCase(Locale.ROOT);
        String id = Registries.ITEM.getId(item).toString().toLowerCase(Locale.ROOT);
        return name.contains(query) || id.contains(query);
    }

    private String supplySourceText(Item item) {
        String breakdown = supplySourceCompact(item);
        boolean craftable = supplyRecipeIndex != null && item != null
                && !supplyRecipeIndex.recipesFor(item).isEmpty();
        if (breakdown.isEmpty()) {
            return craftable ? "可合成" : "无缓存来源";
        }
        return craftable ? breakdown + " · 可合成" : breakdown;
    }

    private String supplySourceCompact(Item item) {
        List<SupplyPlanner.SourceLine> lines = supplySources.get(item);
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (SupplyPlanner.SourceLine line : lines) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(line.chestLabel()).append("×").append(line.count());
        }
        return sb.toString();
    }

    private static int wishCountOf(Item item) {
        int index = SupplyConfig.findItemIndex(item);
        return index >= 0 ? SupplyConfig.ITEMS.get(index).count() : 0;
    }

    private void adjustWishCount(int index, int delta) {
        if (guardLocked()) {
            return;
        }
        if (index < 0 || index >= SupplyConfig.ITEMS.size()) {
            return;
        }
        SupplyConfig.SupplyItem current = SupplyConfig.ITEMS.get(index);
        int cap = supplyQuantityCap(current.item(), current.count());
        int next = Math.max(1, Math.min(cap, current.count() + delta));
        if (next == current.count()) {
            if (delta > 0 && current.count() >= cap) {
                showNotice("已达可拿上限 " + cap);
            } else if (delta < 0 && current.count() <= 1) {
                showNotice("最少为 1");
            }
            return;
        }
        SupplyConfig.setItemCount(index, next);
        supplyPreviewComputedAt = 0L;
    }

    private void openSupplyQty(Item item, boolean fromCache) {
        if (supplyQtyItem != null || item == null) {
            return;
        }
        if (guardLocked()) {
            return;
        }
        blurFields();
        int current = wishCountOf(item);
        int cachedTotal = supplyAggregated.getOrDefault(item, 0);
        int craftable = craftableAmount(item);
        int cap = supplyQuantityCap(item, current);
        int initial;
        if (current > 0) {
            initial = current;
        } else if (cachedTotal > 0) {
            initial = Math.min(64, cachedTotal);
        } else {
            initial = SupplyConfig.defaultCount(item);
        }
        initial = clamp(initial, 1, cap);
        supplyQtyItem = item;
        supplyQtyFromCache = cachedTotal > 0;
        supplyQtyCap = cap;
        supplyQtyCached = cachedTotal;
        supplyQtyCraftable = craftable;
        supplyQtyError = "";
        supplyQtyField.setText(Integer.toString(initial));
        supplyQtyField.setFocused(true);
        supplyQtyField.selectAll();
    }

    private void closeSupplyQty() {
        supplyQtyItem = null;
        supplyQtyError = "";
        supplyQtyField.setFocused(false);
    }

    private void adjustQtyField(int delta) {
        int value = parseQtyField(supplyQtyField.getText(), 1);
        setQtyFieldValue(value + delta);
    }

    private void setQtyFieldValue(int requested) {
        if (requested < 1) {
            supplyQtyField.setText("1");
            supplyQtyError = "最少为 1";
            return;
        }
        if (requested > supplyQtyCap) {
            supplyQtyField.setText(Integer.toString(supplyQtyCap));
            supplyQtyError = "上限 " + supplyQtyCap + "，已限制为 " + supplyQtyCap;
            return;
        }
        supplyQtyField.setText(Integer.toString(requested));
        supplyQtyError = "";
    }

    private void confirmSupplyQty() {
        if (supplyQtyItem == null) {
            return;
        }
        String raw = supplyQtyField.getText();
        if (raw == null || raw.isBlank()) {
            supplyQtyError = "请输入 1–" + supplyQtyCap + " 的数字";
            return;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            supplyQtyError = "请输入有效数字";
            return;
        }
        if (parsed < 1) {
            supplyQtyField.setText("1");
            supplyQtyError = "最少为 1，已调整，请确认";
            return;
        }
        if (parsed > supplyQtyCap) {
            supplyQtyField.setText(Integer.toString(supplyQtyCap));
            supplyQtyError = "上限 " + supplyQtyCap + "，已调整，请确认";
            return;
        }
        Item item = supplyQtyItem;
        int existing = SupplyConfig.findItemIndex(item);
        if (existing >= 0) {
            SupplyConfig.setItemCount(existing, parsed);
        } else {
            SupplyConfig.addItem(item, parsed);
        }
        closeSupplyQty();
        supplyPreviewComputedAt = 0L;
        showNotice((existing >= 0 ? "已更新" : "已加入") + "补给清单："
                + item.getName().getString() + " ×" + parsed);
    }

    private static int parseQtyField(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void renderSupplyQtyPopover(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        if (supplyQtyItem == null) {
            return;
        }
        ctx.fill(RenderLayer.getGuiOverlay(), contentX, viewTop, contentX + contentW + 8, viewBottom,
                UiTheme.BACKDROP);
        addPageHit(contentX, viewTop, contentW + 8, Math.max(1, viewBottom - viewTop),
                this::closeSupplyQty);
        int popW = Math.max(220, Math.min(336, contentW - 24));
        int popH = 198;
        int popX = contentX + Math.max(0, (contentW - popW) / 2);
        int popY = viewTop + Math.max(4, (viewBottom - viewTop - popH) / 2);
        supplyQtyPopX = popX;
        supplyQtyPopY = popY;
        supplyQtyPopW = popW;
        supplyQtyPopH = popH;
        addPageHit(popX, popY, popW, popH, () -> {
        });
        ctx.fill(RenderLayer.getGuiOverlay(), popX - 1, popY - 1, popX + popW + 1, popY + popH + 1,
                UiTheme.BORDER_STRONG);
        ctx.fill(RenderLayer.getGuiOverlay(), popX, popY, popX + popW, popY + popH, UiTheme.CARD);
        UiDraw.card(ctx, popX, popY, popW, popH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, popX + 14, popY + 11, "设置补给数量 · QTY");
        Item item = supplyQtyItem;
        ctx.drawItem(new ItemStack(item), popX + 14, popY + 34);
        ctx.drawText(tr, UiDraw.trim(tr, item.getName().getString(), popW - 52),
                popX + 36, popY + 38, UiTheme.TEXT, false);
        StringBuilder avail = new StringBuilder("上限 ").append(supplyQtyCap);
        String breakdown = supplySourceCompact(item);
        if (supplyQtyCached > 0) {
            avail.append(" · 缓存 ").append(supplyQtyCached);
            if (!breakdown.isEmpty()) {
                avail.append("（").append(breakdown).append("）");
            }
        }
        if (supplyQtyCraftable > 0) {
            avail.append(" · 可合成 ").append(supplyQtyCraftable);
        }
        if (supplyQtyCached <= 0 && supplyQtyCraftable <= 0) {
            avail.append(" · 合成表物品");
        }
        ctx.drawText(tr, UiDraw.trim(tr, avail.toString(), popW - 28), popX + 14, popY + 56,
                UiTheme.MUTED, false);
        if (!supplyQtyError.isEmpty()) {
            ctx.drawText(tr, UiDraw.trim(tr, supplyQtyError, popW - 28), popX + 14, popY + 70,
                    UiTheme.DANGER, false);
        } else {
            ctx.drawText(tr, UiDraw.trim(tr, "直接输入数量，或使用快捷按钮；Enter 确认，Esc 取消", popW - 28),
                    popX + 14, popY + 70, UiTheme.MUTED, false);
        }

        int rowY = popY + 88;
        int stepW = 28;
        int inputW = 60;
        int gap = 6;
        int totalW = stepW + gap + inputW + gap + stepW;
        int rowX = popX + (popW - totalW) / 2;
        drawMiniStep(ctx, tr, "supplyq:minus", rowX, rowY, stepW, 24, "−", mouseX, mouseY,
                () -> adjustQtyField(-1));
        supplyQtyField.place(rowX + stepW + gap, rowY, inputW, 24);
        supplyQtyField.render(ctx, tr, mouseX, mouseY);
        drawMiniStep(ctx, tr, "supplyq:plus", rowX + stepW + gap + inputW + gap, rowY, stepW, 24,
                "+", mouseX, mouseY, () -> adjustQtyField(1));

        int quickW = 36;
        int quickGap = 4;
        int quickTotal = quickW * 4 + quickGap * 3;
        int quickX = popX + (popW - quickTotal) / 2;
        int quickAY = popY + 118;
        drawMiniStep(ctx, tr, "supplyq:-8", quickX, quickAY, quickW, 20, "−8", mouseX, mouseY,
                () -> adjustQtyField(-8));
        quickX += quickW + quickGap;
        drawMiniStep(ctx, tr, "supplyq:+8", quickX, quickAY, quickW, 20, "+8", mouseX, mouseY,
                () -> adjustQtyField(8));
        quickX += quickW + quickGap;
        drawMiniStep(ctx, tr, "supplyq:whole", quickX, quickAY, quickW, 20, "整组", mouseX, mouseY,
                () -> setQtyFieldValue(Math.min(item.getMaxCount(), supplyQtyCap)));
        quickX += quickW + quickGap;
        drawMiniStep(ctx, tr, "supplyq:max", quickX, quickAY, quickW, 20, "最大", mouseX, mouseY,
                () -> setQtyFieldValue(supplyQtyCap));

        int quickBY = popY + 142;
        quickX = popX + (popW - quickTotal) / 2;
        int[] quickValues = {8, 16, 32, 64};
        for (int i = 0; i < quickValues.length; i++) {
            final int value = quickValues[i];
            drawMiniStep(ctx, tr, "supplyq:q:" + i, quickX, quickBY, quickW, 20,
                    Integer.toString(value), mouseX, mouseY, () -> setQtyFieldValue(value));
            quickX += quickW + quickGap;
        }

        int btnY = popY + popH - 34;
        int cancelW = 68;
        int okW = 108;
        drawGhostButton(ctx, tr, "supplyq:cancel", popX + 14, btnY, cancelW, 22, "取消", mouseX, mouseY,
                this::closeSupplyQty);
        String okLabel = SupplyConfig.findItemIndex(item) >= 0 ? "更新目标" : "加入清单";
        drawAccentButton(ctx, tr, "supplyq:ok", popX + popW - 14 - okW, btnY, okW, 22, okLabel,
                mouseX, mouseY, this::confirmSupplyQty);
    }

    private boolean handleSupplyChestRightClick(double mouseX, double mouseY) {
        for (int i = supplyChestRowHits.size() - 1; i >= 0; i--) {
            SupplyChestRowHit hit = supplyChestRowHits.get(i);
            if (mouseY >= viewTop && mouseY <= viewBottom
                    && UiDraw.inRect(mouseX, mouseY, hit.x(), hit.y(), hit.w(), hit.h())) {
                openSupplyChestPreview(hit.chest());
                return true;
            }
        }
        return false;
    }

    private void openSupplyChestPreview(SupplyConfig.SupplyChest chest) {
        if (chest == null || host == null) {
            return;
        }
        blurFields();
        host.pageOpenScreen(new SupplyChestPreviewScreen(host.pageScreen(), chest));
    }

    private static String formatSupplyTime(long epochMillis) {
        if (epochMillis <= 0L) {
            return "未知";
        }
        return SUPPLY_TIME_FORMAT.format(
                Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()));
    }

    private void addSupplyChestFromCrosshair() {
        if (guardLocked()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null) {
            showNotice("当前没有玩家");
            return;
        }
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            showNotice("请先用准星对准箱子，再打开面板点此按钮");
            return;
        }
        BlockPos pos = hit.getBlockPos();
        var state = client.world.getBlockState(pos);
        if (!(state.isOf(Blocks.CHEST) || state.isOf(Blocks.TRAPPED_CHEST) || state.isOf(Blocks.BARREL))) {
            showNotice("准星目标不是箱子/陷阱箱/木桶");
            return;
        }
        String dim = client.world.getRegistryKey().getValue().toString();
        String customLabel = supplyChestLabel.getText() == null ? "" : supplyChestLabel.getText().trim();
        String baseName = state.getBlock().getName().getString();
        if (SupplyConfig.addChest(dim, pos, customLabel, baseName)) {
            supplyChestLabel.setText("");
            supplyPreviewComputedAt = 0L;
            int index = SupplyConfig.CHESTS.size() - 1;
            showNotice("已添加补给箱：" + SupplyConfig.CHESTS.get(index).displayName(index));
        } else {
            showNotice("这个箱子已经标记过了");
        }
    }

    private void startSupplyFromConfig() {
        if (guardLocked()) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null) {
            showNotice("当前没有玩家");
            return;
        }
        PathController controller = PathController.INSTANCE;
        SupplyConfig.load();
        if (controller.startSupply()) {
            client.player.sendMessage(Text.literal("已开始自动补给"), true);
            host.pageClose();
        } else {
            showNotice(controller.getStatusText().isEmpty() ? "无法开始自动补给" : controller.getStatusText());
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

