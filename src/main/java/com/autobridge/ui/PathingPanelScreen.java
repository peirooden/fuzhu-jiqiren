package com.autobridge.ui;

import com.autobridge.config.BridgeConfig;
import com.autobridge.config.ControlBridgeConfig;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.FreeCamera;
import com.autobridge.map.ConfluxMapIntegration;
import com.autobridge.map.MapSettings;
import com.autobridge.path.PathController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import com.autobridge.api.Services;
import com.autobridge.api.ControlStatusHolder;

/**
 * AutoBridge Special 控制台（Curve Studio 浅紫白风格）。
 *
 * <p>页面：寻路 / 实体追踪 / 自由相机 / 功能模块 / 设置。面板继承 {@link AbScreen}，
 * 打开时不会暂停单人游戏，寻路执行器也会继续 tick。</p>
 */
public class PathingPanelScreen extends AbScreen {

    private static final int PAGE_GOTO = 0;
    private static final int PAGE_ENTITIES = 1;
    private static final int PAGE_CAMERA = 2;
    private static final int PAGE_MODULES = 3;
    private static final int PAGE_SETTINGS = 4;
    private static final int PAGE_MAP = 5;
    private static final int PAGE_COUNT = 6;

    public static final int TAB_GOTO = PAGE_GOTO;
    public static final int TAB_FOLLOW = PAGE_ENTITIES;
    public static final int TAB_SETTINGS = PAGE_SETTINGS;
    public static final int TAB_MAP = PAGE_MAP;

    private static final int[] NAV_ORDER = {PAGE_GOTO, PAGE_MAP, PAGE_ENTITIES, PAGE_CAMERA, PAGE_MODULES, PAGE_SETTINGS};

    private static final String[] PAGE_TITLES = {"寻路", "实体追踪", "自由相机", "功能模块", "设置", "地图"};
    private static final String[] PAGE_SUBS = {
            "目标坐标、路径状态与移动规则",
            "附近实体列表，无需准心即可选择跟随",
            "自由相机选点与视角控制",
            "未来功能入口，统一从这里扩展",
            "寻路参数、数值范围与操作提示",
            "全屏地图（M 打开）"
    };
    private static final String[] NAV_BADGES = {"寻", "实", "相", "模", "设", "图"};
    private static final String[] RANGE_STEPS = {"16", "32", "64", "128"};
    private static final String[] FILTER_LABELS = {"全部", "敌对", "友好", "玩家", "其他"};
    private static final String[] DIR_ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    private static final int[] IDLE_TIMEOUT_SECONDS = {1, 2, 3, 4, 5};
    private static final int[] PLACE_COOLDOWN_STEPS = {0, 1, 2, 3, 4, 5, 10};
    private static final double[] EDGE_HOLD_SPEED_STEPS = {0.1D, 0.2D, 0.3D, 0.4D, 0.5D, 0.6D, 0.8D, 1.0D};

    private final UiAnimator anim = new UiAnimator();
    private final UiTextField xField = new UiTextField("", "X");
    private final UiTextField yField = new UiTextField("", "Y");
    private final UiTextField zField = new UiTextField("", "Z");
    private final UiTextField entitySearch = new UiTextField("", "搜索实体名称或类型…");

    private final int[] pageScroll = new int[PAGE_COUNT];
    private final List<Hit> globalHits = new ArrayList<>();
    private final List<Hit> pageHits = new ArrayList<>();

    private int page;
    private boolean initializedFields;
    private boolean awaitingBridgeKey;
    private String notice = "";
    private long noticeUntil;

    // 布局（每帧重算）
    private int winX;
    private int winY;
    private int winW;
    private int winH;
    private int sidebarW;
    private int contentX;
    private int contentW;
    private int viewTop;
    private int viewBottom;

    // 实体页
    private final List<Entity> entityCache = new ArrayList<>();
    private long nextEntityRefreshAt;
    private boolean entityDirty = true;
    private int entityScroll;
    private int entityMaxScroll;
    private int entityFilter = 0;
    private int entityRangeIndex = 1;
    private UUID selectedUuid;
    private UUID lastClickUuid;
    private long lastClickAt;
    private int entityListTop;
    private int entityListBottom;

    // 滚动条/裁剪
    private int hitClipTop;
    private int hitClipBottom;

    private record Hit(int x, int y, int w, int h, int clipTop, int clipBottom, Runnable action) {
    }

    private record BoolOpt(String label, Supplier<Boolean> get, Runnable toggle) {
    }

    private record CycleOpt(String label, Supplier<String> value, Runnable next) {
    }

    private record NumOpt(String label, double min, double max, double step, boolean integer,
                          Supplier<Double> get, Consumer<Double> set) {
    }

    public PathingPanelScreen(Screen parent) {
        this(parent, PAGE_GOTO);
    }

    public PathingPanelScreen(Screen parent, int initialTab) {
        super(Text.literal("AutoBridge 控制台"), parent);
        int tab = Math.max(0, Math.min(PAGE_COUNT - 1, initialTab));
        this.page = tab == PAGE_MAP ? PAGE_GOTO : tab;
        xField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        yField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        zField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        entitySearch.maxLength(40).onChange(v -> entityDirty = true);
        xField.onEnter(f -> startCoords());
        yField.onEnter(f -> startCoords());
        zField.onEnter(f -> startCoords());
    }

    @Override
    protected void init() {
        super.init();
        if (!initializedFields && this.client != null && this.client.player != null) {
            ClientPlayerEntity p = this.client.player;
            xField.setText(Integer.toString(p.getBlockX()));
            yField.setText(Integer.toString(p.getBlockY()));
            zField.setText(Integer.toString(p.getBlockZ()));
            initializedFields = true;
        }
        globalHits.clear();
        pageHits.clear();
    }

    // ------------------------------------------------------------------ input

    @Override
    public void close() {
        super.close();
    }

    @Override
    public void removed() {
        super.removed();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (page == PAGE_GOTO && inView(mouseX, mouseY)) {
            if (xField.mouseClicked(mouseX, mouseY) || yField.mouseClicked(mouseX, mouseY)
                    || zField.mouseClicked(mouseX, mouseY)) {
                return true;
            }
        }
        if (page == PAGE_ENTITIES && inView(mouseX, mouseY)) {
            if (entitySearch.mouseClicked(mouseX, mouseY)) {
                return true;
            }
        }
        blurFields();

        if (inView(mouseX, mouseY)) {
            for (int i = pageHits.size() - 1; i >= 0; i--) {
                Hit hit = pageHits.get(i);
                if (mouseY >= hit.clipTop && mouseY <= hit.clipBottom
                        && UiDraw.inRect(mouseX, mouseY, hit.x, hit.y, hit.w, hit.h)) {
                    hit.action.run();
                    return true;
                }
            }
        }
        for (int i = globalHits.size() - 1; i >= 0; i--) {
            Hit hit = globalHits.get(i);
            if (UiDraw.inRect(mouseX, mouseY, hit.x, hit.y, hit.w, hit.h)) {
                hit.action.run();
                return true;
            }
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!inView(mouseX, mouseY)) {
            return false;
        }
        if (page == PAGE_ENTITIES) {
            if (mouseY >= entityListTop && mouseY <= entityListBottom) {
                entityScroll = clamp(entityScroll - (int) Math.round(verticalAmount * 28), 0, entityMaxScroll);
                return true;
            }
            return false;
        }
        pageScroll[page] = clamp(pageScroll[page] - (int) Math.round(verticalAmount * 28),
                0, Math.max(0, pageScrollMax[page]));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (awaitingBridgeKey) {
            awaitingBridgeKey = false;
            if (keyCode != GLFW.GLFW_KEY_ESCAPE) {
                BridgeConfig.setToggleKeyCode(keyCode);
                showNotice("专用按键已绑定：" + bridgeKeyName(keyCode));
            } else {
                showNotice("已取消专用按键绑定");
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (anyFieldFocused()) {
                blurFields();
            } else {
                close();
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_RIGHT_BRACKET) {
            close();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_M && !anyFieldFocused()) {
            openConfluxMap();
            return true;
        }
        UiTextField focused = focusedField();
        if (focused != null && focused.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            cyclePage(modifiers < 0 ? 1 : 1);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        UiTextField focused = focusedField();
        if (focused != null && focused.charTyped(chr, modifiers)) {
            return true;
        }
        return super.charTyped(chr, modifiers);
    }

    private UiTextField focusedField() {
        if (page == PAGE_GOTO) {
            if (xField.isFocused()) return xField;
            if (yField.isFocused()) return yField;
            if (zField.isFocused()) return zField;
        }
        if (page == PAGE_ENTITIES && entitySearch.isFocused()) {
            return entitySearch;
        }
        return null;
    }

    private boolean anyFieldFocused() {
        return focusedField() != null;
    }

    private void blurFields() {
        xField.setFocused(false);
        yField.setFocused(false);
        zField.setFocused(false);
        entitySearch.setFocused(false);
        awaitingBridgeKey = false;
    }

    private boolean inView(double mouseX, double mouseY) {
        return mouseX >= contentX && mouseX <= contentX + contentW + 8
                && mouseY >= viewTop && mouseY <= viewBottom;
    }

    private void cyclePage(int delta) {
        int next = Math.floorMod(page + delta, PAGE_COUNT);
        if (next == PAGE_MAP) {
            next = Math.floorMod(next + delta, PAGE_COUNT);
        }
        page = next;
        blurFields();
        entityDirty = true;
    }

    private void openConfluxMap() {
        if (ConfluxMapIntegration.openMap()) {
            return;
        }
        showNotice(MapSettings.mapEntryEnabled() ? "无法打开地图" : "地图已关闭");
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        TextRenderer tr = this.textRenderer;
        globalHits.clear();
        pageHits.clear();
        int margin = this.width < 560 ? 5 : 9;
        winX = margin;
        winY = margin;
        winW = this.width - margin * 2;
        winH = this.height - margin * 2;
        int sidebarMin = this.width < 620 ? 120 : 136;
        sidebarW = Math.max(sidebarMin, Math.min(176, Math.round(winW * 0.21F)));
        int pad = this.width < 560 ? 9 : 14;
        contentX = winX + sidebarW + pad;
        contentW = winW - sidebarW - pad * 2 - 7;
        int headerH = 46;
        int footerH = 20;
        viewTop = winY + headerH + 5;
        viewBottom = winY + winH - footerH - 4;
        hitClipTop = viewTop;
        hitClipBottom = viewBottom;

        ctx.fill(0, 0, this.width, this.height, UiTheme.BACKDROP);
        UiDraw.shadow(ctx, winX, winY, winW, winH, 14);
        UiDraw.roundedRect(ctx, winX, winY, winW, winH, 14, UiTheme.BORDER);
        UiDraw.roundedRect(ctx, winX + 1, winY + 1, winW - 2, winH - 2, 13, UiTheme.BG);

        renderSidebar(ctx, tr, mouseX, mouseY);
        renderHeader(ctx, tr, mouseX, mouseY, headerH);
        renderFooter(ctx, tr, footerH);

        if (page == PAGE_ENTITIES) {
            renderEntitiesPage(ctx, tr, mouseX, mouseY);
        } else {
            UiDraw.scissor(ctx, contentX - 2, viewTop, contentX + contentW + 7, viewBottom);
            switch (page) {
                case PAGE_GOTO -> renderGotoPage(ctx, tr, mouseX, mouseY);
                case PAGE_CAMERA -> renderCameraPage(ctx, tr, mouseX, mouseY);
                case PAGE_MODULES -> renderModulesPage(ctx, tr, mouseX, mouseY);
                case PAGE_SETTINGS -> renderSettingsPage(ctx, tr, mouseX, mouseY);
                default -> {
                }
            }
            UiDraw.unscissor(ctx);
            drawPageScrollbar(ctx, pageScroll[page], pageScrollMax[page]);
        }
        renderNotice(ctx, tr, footerH);
    }

    private final int[] pageScrollMax = new int[PAGE_COUNT];

    private void renderSidebar(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int sx = winX + 1;
        int sy = winY + 1;
        int sw = sidebarW;
        int sh = winH - 2;
        UiDraw.roundedRect(ctx, sx, sy, sw, sh, 13, UiTheme.SIDEBAR);
        ctx.fill(sx + sw - 1, sy + 12, sx + sw, sy + sh - 12, UiTheme.BORDER);

        int bx = sx + 11;
        int by = sy + 12;
        UiDraw.roundedRect(ctx, bx, by, 24, 24, 7, UiTheme.ACCENT);
        ctx.drawText(tr, "AB", bx + 5, by + 8, 0xFFFFFFFF, false);
        String brand = sw >= 144 ? "CURVE BRIDGE" : "CURVE";
        UiDraw.drawTextScaled(ctx, tr, brand, bx + 30, by + 2, 1.08F, UiTheme.TEXT);
        ctx.drawText(tr, UiDraw.trim(tr, "自动搭路控制台", Math.max(24, sw - 52)),
                bx + 30, by + 14, UiTheme.MUTED, false);

        int navY = sy + 55;
        for (int n = 0; n < NAV_ORDER.length; n++) {
            final int i = NAV_ORDER[n];
            int nx = sx + 8;
            int ny = navY + n * 34;
            int nw = sw - 16;
            int nh = 30;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, nx, ny, nw, nh);
            float selected = anim.update("nav:" + i, page == i ? 1.0F : 0.0F);
            float hover = anim.update("navh:" + i, hovered ? 1.0F : 0.0F);
            int bg = UiDraw.blend(UiDraw.blend(UiTheme.SIDEBAR, UiTheme.CARD_ALT, hover * 0.7F),
                    UiTheme.ACCENT_DIM, selected);
            UiDraw.roundedRect(ctx, nx, ny, nw, nh, 7, bg);
            if (selected > 0.5F) {
                UiDraw.roundedRect(ctx, nx, ny + 7, 3, 16, 2, UiTheme.ACCENT);
            }
            int badgeBg = UiDraw.blend(UiTheme.ACCENT_DIM, UiTheme.ACCENT, selected * 0.92F);
            UiDraw.roundedRect(ctx, nx + 8, ny + 4, 22, 22, 6, badgeBg);
            int iconColor = UiDraw.blend(UiTheme.ACCENT, 0xFFFFFFFF, selected * 0.92F);
            UiIcons.draw(ctx, navIcon(i), nx + 12, ny + 8, 14, iconColor);
            int fg = UiDraw.blend(UiTheme.MUTED, UiTheme.ACCENT, Math.max(selected, hover * 0.55F));
            ctx.drawText(tr, PAGE_TITLES[i], nx + 36, ny + 11, fg, false);

            addGlobalHit(nx, ny, nw, nh, () -> {
                blurFields();
                if (i == PAGE_MAP) {
                    openConfluxMap();
                } else {
                    page = i;
                    entityDirty = true;
                }
            });
        }

        // 底部 profile 卡
        int ph = 50;
        int px = sx + 9;
        int py = sy + sh - ph - 10;
        int pw = sw - 18;
        UiDraw.roundedRect(ctx, px, py, pw, ph, 7, UiTheme.CARD);
        UiDraw.roundedRect(ctx, px, py, pw, ph, 7, UiTheme.BORDER);
        ctx.drawText(tr, UiDraw.trim(tr, "PATHING PROFILE", pw - 14), px + 8, py + 6, UiTheme.MUTED, false);
        PathController c = PathController.INSTANCE;
        String state = c.isBusy() ? (c.isPaused() ? "已暂停" : "运行中") : "待机";
        int dot = c.isBusy() ? (c.isPaused() ? UiTheme.DANGER : UiTheme.SUCCESS) : UiTheme.BORDER_STRONG;
        UiDraw.roundedRect(ctx, px + 8, py + 19, 6, 6, 3, dot);
        ctx.drawText(tr, state, px + 18, py + 18, UiTheme.TEXT, false);
        String profileLine = c.isBusy()
                ? c.getTaskLabel()
                : "v1.0 · Fabric 1.21.1";
        ctx.drawText(tr, UiDraw.trim(tr, profileLine, pw - 14), px + 8, py + 34, UiTheme.MUTED, false);
    }

    private void renderHeader(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY, int headerH) {
        int titleY = winY + 10;
        UiDraw.drawTextScaled(ctx, tr, PAGE_TITLES[page], contentX, titleY, 1.34F, UiTheme.TEXT);
        ctx.drawText(tr, PAGE_SUBS[page], contentX + 1, titleY + 20, UiTheme.MUTED, false);
        ctx.fill(contentX, winY + headerH, contentX + contentW + 7, winY + headerH + 1, UiTheme.BORDER);

        int right = contentX + contentW;
        int by = winY + 11;
        int bh = 22;
        // close
        int closeW = 52;
        int cx = right - closeW;
        drawHeaderButton(ctx, tr, "hclose", cx, by, closeW, bh, "× 关闭", mouseX, mouseY, 2,
                () -> close());

        PathController c = PathController.INSTANCE;
        if (c.isBusy()) {
            int stopW = 44;
            int sx = cx - 6 - stopW;
            drawHeaderButton(ctx, tr, "hstop", sx, by, stopW, bh, "停止", mouseX, mouseY, 1,
                    () -> {
                        c.stop("面板停止");
                        showNotice("已停止寻路");
                    });
            int pauseW = 50;
            int px = sx - 6 - pauseW;
            drawHeaderButton(ctx, tr, "hpause", px, by, pauseW, bh, c.isPaused() ? "继续" : "暂停",
                    mouseX, mouseY, 0, () -> {
                        boolean paused = c.togglePaused();
                        showNotice(paused ? "寻路已暂停（角色暂时不受控）" : "寻路已继续");
                    });
        }
    }

    private void drawHeaderButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                  String label, int mouseX, int mouseY, int style, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hover = anim.update(key, hovered ? 1.0F : 0.0F);
        if (style == 0) { // accent
            int fill = UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hover);
            UiDraw.pillButton(ctx, tr, x, y, w, h, label, fill, 0xFFFFFFFF, false, UiDraw.withAlpha(UiTheme.ACCENT, 0x2A));
        } else if (style == 1) { // danger
            int fill = UiDraw.blend(UiTheme.DANGER_DIM, UiDraw.withAlpha(UiTheme.DANGER, 0x2E), hover);
            UiDraw.ghostButton(ctx, tr, x, y, w, h, label, fill,
                    UiDraw.blend(UiTheme.TEXT, UiTheme.DANGER, hover));
        } else { // ghost
            int fill = UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, hover);
            UiDraw.ghostButton(ctx, tr, x, y, w, h, label, fill,
                    UiDraw.blend(UiTheme.TEXT, UiTheme.ACCENT, hover));
        }
        addGlobalHit(x, y, w, h, action);
    }

    private void renderFooter(DrawContext ctx, TextRenderer tr, int footerH) {
        int lineY = winY + winH - footerH;
        ctx.fill(contentX, lineY, contentX + contentW + 7, lineY + 1, UiTheme.BORDER);
        String hint = "] 面板 · V 准心前往 · Z 停止 · F4 自由相机 · M 地图 · K AI 暂停";
        String right = "Curve Studio UI · Fabric 1.21.1";
        int rw = tr.getWidth(right);
        if (contentW >= rw + 180) {
            ctx.drawText(tr, UiDraw.trim(tr, hint, contentW - rw - 12), contentX + 1, lineY + 7, UiTheme.MUTED, false);
            ctx.drawText(tr, right, contentX + contentW - rw, lineY + 7, UiTheme.MUTED, false);
        } else {
            ctx.drawText(tr, UiDraw.trim(tr, hint, contentW), contentX + 1, lineY + 7, UiTheme.MUTED, false);
        }
    }

    private void renderNotice(DrawContext ctx, TextRenderer tr, int footerH) {
        if (notice == null || notice.isEmpty() || System.currentTimeMillis() > noticeUntil) {
            return;
        }
        String text = UiDraw.trim(tr, notice, Math.max(120, contentW - 20));
        int w = tr.getWidth(text) + 22;
        int h = 22;
        int x = contentX + (contentW - w) / 2;
        int y = winY + winH - footerH - h - 8;
        UiDraw.shadow(ctx, x, y, w, h, 11);
        UiDraw.roundedRect(ctx, x, y, w, h, 11, UiTheme.ACCENT);
        ctx.drawText(tr, text, x + 11, y + 7, 0xFFFFFFFF, false);
    }

    // ------------------------------------------------------------------ page: goto

    private void renderGotoPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int y = viewTop - pageScroll[PAGE_GOTO] + 4;
        int pad = 12;

        // 目标卡
        int cardH = 96;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.TARGET, x + pad, y + 9, "寻路目标");

        int fieldsY = y + 32;
        int gap = 7;
        int fw = (w - pad * 2 - gap * 2) / 3;
        xField.place(x + pad, fieldsY, fw, 23);
        yField.place(x + pad + fw + gap, fieldsY, fw, 23);
        zField.place(x + pad + (fw + gap) * 2, fieldsY, fw, 23);
        ctx.drawText(tr, "X", x + pad + 2, fieldsY - 10, UiTheme.MUTED, false);
        ctx.drawText(tr, "Y", x + pad + fw + gap + 2, fieldsY - 10, UiTheme.MUTED, false);
        ctx.drawText(tr, "Z", x + pad + (fw + gap) * 2 + 2, fieldsY - 10, UiTheme.MUTED, false);
        xField.render(ctx, tr, mouseX, mouseY);
        yField.render(ctx, tr, mouseX, mouseY);
        zField.render(ctx, tr, mouseX, mouseY);

        int btnY = fieldsY + 30;
        int btnH = 25;
        int bw1 = Math.min(92, Math.max(68, w / 4));
        int bw2 = Math.min(82, Math.max(58, w / 5));
        int bx = x + pad;
        drawAccentButton(ctx, tr, "goto:start", bx, btnY, bw1, btnH, "开始前往", mouseX, mouseY, this::startCoords);
        bx += bw1 + 6;
        drawGhostButton(ctx, tr, "goto:fill", bx, btnY, bw2, btnH, "填入当前", mouseX, mouseY, this::fillCurrentCoords);
        bx += bw2 + 6;
        if (bx + bw2 <= x + w - pad) {
            drawGhostButton(ctx, tr, "goto:cross", bx, btnY, bw2, btnH, "准心目标", mouseX, mouseY, this::gotoCrosshair);
        }
        y += cardH + 8;

        // 状态卡
        int statusH = 88;
        UiDraw.card(ctx, x, y, w, statusH);
        UiDraw.cardTitle(ctx, tr, UiIcons.TIMELINE, x + pad, y + 9, "当前任务");
        PathController c = PathController.INSTANCE;
        boolean busy = c.isBusy();
        boolean paused = c.isPaused();
        String badge = paused ? "已暂停" : (busy ? "进行中" : "待机");
        int badgeBg = paused ? UiTheme.DANGER_DIM : (busy ? 0xFFE8F8F1 : UiTheme.ACCENT_DIM);
        int badgeFg = paused ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.MUTED);
        int badgeW = tr.getWidth(badge) + 14;
        UiDraw.chip(ctx, tr, x + w - pad - badgeW, y + 8, badge, badgeBg, badgeFg);

        String task = busy ? c.getTaskLabel() : "等待目标坐标";
        ctx.drawText(tr, UiDraw.trim(tr, task, w - pad * 2), x + pad, y + 28, UiTheme.TEXT, false);
        String status = c.getStatusText();
        if (status.isEmpty()) {
            status = busy ? "准备中…" : "输入坐标，或使用准心/自由相机选点";
        }
        ctx.drawText(tr, UiDraw.trim(tr, status, w - pad * 2), x + pad, y + 41, UiTheme.MUTED, false);

        List<BlockPos> path = c.getCurrentPath();
        int total = path == null ? 0 : path.size();
        int idx = c.getPathIndex();
        float frac = total > 0 ? Math.min(1.0F, idx / (float) total) : 0.0F;
        UiDraw.progressBar(ctx, x + pad, y + 58, w - pad * 2, 7, frac,
                paused ? UiTheme.DANGER : UiTheme.ACCENT);
        String meta = total > 0
                ? String.format(Locale.ROOT, "路径 %d/%d · 节点 %,d%s", idx, total, c.getNodesExpanded(),
                c.isPartialPath() ? " · 部分路径" : "")
                : (busy ? "节点 " + c.getNodesExpanded() : "尚无路径");
        ctx.drawText(tr, UiDraw.trim(tr, meta, w - pad * 2), x + pad, y + 69, UiTheme.MUTED, false);
        y += statusH + 8;

        // 快速开关卡
        BoolOpt[] quick = {
                new BoolOpt("疾跑", () -> PathingConfig.allowSprint, () -> PathingConfig.allowSprint = !PathingConfig.allowSprint),
                new BoolOpt("跑酷", () -> PathingConfig.allowParkour, () -> PathingConfig.allowParkour = !PathingConfig.allowParkour),
                new BoolOpt("放置方块", () -> PathingConfig.allowPlace, () -> PathingConfig.allowPlace = !PathingConfig.allowPlace),
                new BoolOpt("挖掘方块", () -> PathingConfig.allowBreak, () -> PathingConfig.allowBreak = !PathingConfig.allowBreak),
                new BoolOpt("游泳", () -> PathingConfig.allowSwimming, () -> PathingConfig.allowSwimming = !PathingConfig.allowSwimming),
                new BoolOpt("开门", () -> PathingConfig.allowOpenDoors, () -> PathingConfig.allowOpenDoors = !PathingConfig.allowOpenDoors),
                new BoolOpt("异步搜索", () -> PathingConfig.useAsyncSearch, () -> PathingConfig.useAsyncSearch = !PathingConfig.useAsyncSearch),
                new BoolOpt("攀爬", () -> PathingConfig.allowClimb, () -> PathingConfig.allowClimb = !PathingConfig.allowClimb)
        };
        int cols = w >= 360 ? 2 : 1;
        int rows = (quick.length + cols - 1) / cols;
        int toggleCardH = 26 + rows * 25 + 6;
        UiDraw.card(ctx, x, y, w, toggleCardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.SETTINGS, x + pad, y + 9, "快速开关");
        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < quick.length; i++) {
            int col = i % cols;
            int row = i / cols;
            int tx = x + pad + col * colW;
            int ty = y + 27 + row * 25;
            BoolOpt opt = quick[i];
            drawToggleCell(ctx, tr, mouseX, mouseY, tx, ty, colW - 10, 22, opt.label(),
                    "quick:" + i, opt.get().get(), () -> {
                        opt.toggle().run();
                        PathingConfig.save();
                    });
        }
        y += toggleCardH + 2;
        pageScrollMax[PAGE_GOTO] = Math.max(0, y + pageScroll[PAGE_GOTO] - viewBottom);
        pageScroll[PAGE_GOTO] = clamp(pageScroll[PAGE_GOTO], 0, pageScrollMax[PAGE_GOTO]);
    }

    private void startCoords() {
        BlockPos pos = parsePos();
        if (pos == null) {
            showNotice("坐标格式：X / Y / Z 都需要是整数");
            return;
        }
        PathController c = PathController.INSTANCE;
        if (c.startGoto(pos)) {
            showNotice("开始前往 (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")");
        } else {
            showNotice(c.getStatusText().isEmpty() ? "无法前往" : c.getStatusText());
        }
    }

    private void fillCurrentCoords() {
        if (client == null || client.player == null) {
            showNotice("当前没有玩家");
            return;
        }
        ClientPlayerEntity p = client.player;
        xField.setText(Integer.toString(p.getBlockX()));
        yField.setText(Integer.toString(p.getBlockY()));
        zField.setText(Integer.toString(p.getBlockZ()));
        showNotice("已填入当前玩家坐标");
    }

    private void gotoCrosshair() {
        if (client == null || client.player == null) {
            showNotice("当前没有玩家");
            return;
        }
        HitResult target = client.crosshairTarget;
        if (!(target instanceof BlockHitResult hit)) {
            showNotice("准星没有指向方块");
            return;
        }
        BlockPos goal = hit.getBlockPos().offset(hit.getSide());
        if (Services.pathing().startGoto(goal)) {
            showNotice("开始前往 (" + goal.getX() + ", " + goal.getY() + ", " + goal.getZ() + ")");
        } else {
            showNotice(Services.pathing().getStatusText());
        }
    }

    private BlockPos parsePos() {
        try {
            return new BlockPos(Integer.parseInt(xField.getText().trim()),
                    Integer.parseInt(yField.getText().trim()),
                    Integer.parseInt(zField.getText().trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ page: entities

    private void renderEntitiesPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        if (entityDirty || System.currentTimeMillis() >= nextEntityRefreshAt) {
            refreshEntityCache();
            nextEntityRefreshAt = System.currentTimeMillis() + 220L;
            entityDirty = false;
        }
        int x = contentX;
        int w = contentW;
        int top = viewTop;

        int rangeW = 82;
        int searchW = Math.max(100, w - rangeW - 6);
        entitySearch.place(x, top, searchW, 23);
        entitySearch.render(ctx, tr, mouseX, mouseY);
        drawGhostButton(ctx, tr, "ent:range", x + w - rangeW, top, rangeW, 23,
                "范围 " + RANGE_STEPS[entityRangeIndex] + " 格", mouseX, mouseY, () -> {
                    entityRangeIndex = (entityRangeIndex + 1) % RANGE_STEPS.length;
                    entityDirty = true;
                    entityScroll = 0;
                });

        int chipsY = top + 28;
        int chipX = x;
        for (int i = 0; i < FILTER_LABELS.length; i++) {
            String label = FILTER_LABELS[i];
            int cw = tr.getWidth(label) + 16;
            boolean sel = entityFilter == i;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, chipX, chipsY, cw, 18);
            float hov = anim.update("entf:" + i, hovered ? 1.0F : 0.0F);
            int bg = sel ? UiTheme.ACCENT
                    : UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, hov);
            int fg = sel ? 0xFFFFFFFF : UiDraw.blend(UiTheme.MUTED, UiTheme.ACCENT, hov);
            UiDraw.roundedRect(ctx, chipX, chipsY, cw, 18, 9, bg);
            if (!sel) {
                UiDraw.roundedRect(ctx, chipX, chipsY, cw, 1, 0, UiTheme.BORDER);
                UiDraw.roundedRect(ctx, chipX, chipsY + 17, cw, 1, 0, UiTheme.BORDER);
            }
            ctx.drawText(tr, label, chipX + 8, chipsY + 5, fg, false);
            final int filter = i;
            addPageHit(chipX, chipsY, cw, 18, () -> {
                entityFilter = filter;
                entityDirty = true;
                entityScroll = 0;
            });
            chipX += cw + 5;
        }

        int listTop = chipsY + 24;
        int actionH = 31;
        int actionY = viewBottom - actionH;
        int listBottom = actionY - 4;
        entityListTop = listTop;
        entityListBottom = listBottom;

        List<Entity> list = filteredEntities();
        int rowH = 32;
        int gap = 4;
        int totalH = list.size() * (rowH + gap);
        int viewH = Math.max(1, listBottom - listTop);
        entityMaxScroll = Math.max(0, totalH - viewH);
        entityScroll = clamp(entityScroll, 0, entityMaxScroll);

        UiDraw.scissor(ctx, x - 2, listTop, x + w + 2, listBottom);
        hitClipTop = listTop;
        hitClipBottom = listBottom;
        if (list.isEmpty()) {
            UiDraw.card(ctx, x, listTop, w, 46);
            ctx.drawText(tr, "没有符合条件的实体", x + 14, listTop + 14, UiTheme.MUTED, false);
            ctx.drawText(tr, "试试扩大范围、清除搜索或切换筛选", x + 14, listTop + 27, UiTheme.MUTED, false);
        }
        ClientPlayerEntity me = client == null ? null : client.player;
        PathController controller = PathController.INSTANCE;
        for (int i = 0; i < list.size(); i++) {
            Entity e = list.get(i);
            int ry = listTop - entityScroll + i * (rowH + gap);
            if (ry + rowH < listTop || ry > listBottom) {
                continue;
            }
            boolean selected = selectedUuid != null && selectedUuid.equals(e.getUuid());
            boolean hovered = UiDraw.inRect(mouseX, mouseY, x, ry, w, rowH);
            float selAnim = anim.update("entsel:" + e.getId(), selected ? 1.0F : 0.0F);
            float hov = anim.update("enthov:" + e.getId(), hovered ? 1.0F : 0.0F);
            int bg = UiDraw.blend(UiDraw.blend(UiTheme.CARD, UiTheme.CARD_ALT, hov),
                    UiTheme.ACCENT_DIM, selAnim);
            int border = UiDraw.blend(UiTheme.BORDER, UiTheme.ACCENT, selAnim * 0.75F);
            UiDraw.roundedRect(ctx, x, ry, w, rowH, 7, border);
            UiDraw.roundedRect(ctx, x + 1, ry + 1, w - 2, rowH - 2, 6, bg);

            int cat = categoryOf(e);
            int catColor = categoryColor(cat);
            UiDraw.roundedRect(ctx, x + 8, ry + 6, 20, 20, 6, catColor);
            ctx.drawText(tr, categoryGlyph(cat), x + 14, ry + 12, 0xFFFFFFFF, false);

            String name = safe(e.getDisplayName().getString());
            boolean following = controller.isFollowing() && controller.getFollowTargetId() == e.getId();
            String sub = entityTypeName(e);
            if (me != null) {
                double dist = Math.sqrt(e.squaredDistanceTo(me));
                String arrow = "";
                if (e != me) {
                    double yaw = Math.toRadians(me.getYaw());
                    double fx = -Math.sin(yaw);
                    double fz = Math.cos(yaw);
                    double rx = -Math.cos(yaw);
                    double rz = -Math.sin(yaw);
                    double dx = e.getX() - me.getX();
                    double dz = e.getZ() - me.getZ();
                    double relRight = dx * rx + dz * rz;
                    double relForward = dx * fx + dz * fz;
                    int idx = (int) Math.round(Math.atan2(relRight, relForward) / (Math.PI / 4.0D));
                    arrow = DIR_ARROWS[Math.floorMod(idx, 8)] + " ";
                }
                sub = arrow + String.format(Locale.ROOT, "%.1f 格 · ", dist) + sub;
            }
            int followW = 44;
            int rightPad = 8;
            int textW = w - 36 - followW - rightPad - 10;
            String displayName = following ? name + "  · 跟随中" : name;
            ctx.drawText(tr, UiDraw.trim(tr, displayName, textW), x + 34, ry + 4,
                    following ? UiTheme.ACCENT : UiTheme.TEXT, false);
            ctx.drawText(tr, UiDraw.trim(tr, sub, textW), x + 34, ry + 17, UiTheme.MUTED, false);
            if (e instanceof LivingEntity le && le.getMaxHealth() > 0.0F) {
                float hp = Math.max(0.0F, Math.min(1.0F, le.getHealth() / le.getMaxHealth()));
                UiDraw.progressBar(ctx, x + 34, ry + 27, Math.max(18, Math.min(54, textW / 2)), 2, hp,
                        hp > 0.5F ? UiTheme.SUCCESS : (hp > 0.25F ? 0xFFE0A21A : UiTheme.DANGER));
            }

            final Entity target = e;
            addPageHit(x, ry, w - followW - rightPad - 2, rowH, () -> {
                selectedUuid = target.getUuid();
                long now = System.currentTimeMillis();
                if (lastClickUuid != null && lastClickUuid.equals(target.getUuid()) && now - lastClickAt < 320L) {
                    startFollow(target);
                }
                lastClickUuid = target.getUuid();
                lastClickAt = now;
            });

            int fbx = x + w - followW - rightPad;
            int fby = ry + 6;
            boolean fhover = UiDraw.inRect(mouseX, mouseY, fbx, fby, followW, 20);
            float fh = anim.update("entfollow:" + e.getId(), fhover ? 1.0F : 0.0F);
            UiDraw.pillButton(ctx, tr, fbx, fby, followW, 20, "跟随",
                    UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, fh), 0xFFFFFFFF, false,
                    UiDraw.withAlpha(UiTheme.ACCENT, 0x22));
            addPageHit(fbx, fby, followW, 20, () -> {
                selectedUuid = target.getUuid();
                startFollow(target);
            });
        }
        UiDraw.unscissor(ctx);
        hitClipTop = viewTop;
        hitClipBottom = viewBottom;
        drawEntityScrollbar(ctx, x + w + 2, listTop, listBottom, entityScroll, entityMaxScroll, totalH, viewH);

        // 底部操作栏
        UiDraw.card(ctx, x, actionY, w, actionH);
        Entity selected = selectedEntity();
        boolean narrow = w < 350;
        int followW = narrow ? 56 : 70;
        int gotoW = narrow ? 62 : 74;
        int stopW = narrow ? 42 : 48;
        int btnGap = narrow ? 4 : 6;
        int btnTotal = followW + gotoW + stopW + btnGap * 2;
        String selText = selected == null ? (narrow ? "未选择实体" : "未选择实体（点击列表选择）")
                : "已选：" + selected.getDisplayName().getString();
        ctx.drawText(tr, UiDraw.trim(tr, selText, w - 24 - btnTotal), x + 12, actionY + 11,
                selected == null ? UiTheme.MUTED : UiTheme.TEXT, false);
        int bx = x + w - 8 - btnTotal;
        if (selected != null) {
            drawAccentButton(ctx, tr, "ent:follow", bx, actionY + 5, followW, 21,
                    narrow ? "跟随" : "跟随选中", mouseX, mouseY, () -> startFollow(selected));
        } else {
            UiDraw.pillButton(ctx, tr, bx, actionY + 5, followW, 21, narrow ? "跟随" : "跟随选中",
                    UiTheme.BORDER, UiTheme.MUTED, true, 0);
        }
        bx += followW + btnGap;
        if (selected != null) {
            drawGhostButton(ctx, tr, "ent:goto", bx, actionY + 5, gotoW, 21,
                    narrow ? "前往" : "前往位置", mouseX, mouseY, () -> startGotoEntity(selected));
        } else {
            UiDraw.ghostButton(ctx, tr, bx, actionY + 5, gotoW, 21, narrow ? "前往" : "前往位置",
                    UiTheme.CARD_ALT, UiTheme.MUTED);
        }
        bx += gotoW + btnGap;
        drawGhostButton(ctx, tr, "ent:stop", bx, actionY + 5, stopW, 21, "停止", mouseX, mouseY, () -> {
            Services.pathing().stop("面板停止");
            showNotice("已停止寻路/跟随");
        });
    }

    private void refreshEntityCache() {
        entityCache.clear();
        if (client == null || client.player == null || client.world == null) {
            return;
        }
        ClientPlayerEntity me = client.player;
        ClientWorld world = client.world;
        double radius = Double.parseDouble(RANGE_STEPS[entityRangeIndex]);
        Box box = new Box(me.getX() - radius, me.getY() - radius, me.getZ() - radius,
                me.getX() + radius, me.getY() + radius, me.getZ() + radius);
        List<Entity> found = world.getOtherEntities(me, box,
                e -> e != null && e != me && e.isAlive() && !e.isRemoved()
                        && !(e instanceof PlayerEntity p && (p.isSpectator() || p.isCreative() && false)));
        String query = entitySearch.getText().trim().toLowerCase(Locale.ROOT);
        for (Entity e : found) {
            if (Math.sqrt(e.squaredDistanceTo(me)) > radius) {
                continue;
            }
            int cat = categoryOf(e);
            if (entityFilter == 1 && cat != CAT_HOSTILE) continue;
            if (entityFilter == 2 && cat != CAT_PASSIVE) continue;
            if (entityFilter == 3 && cat != CAT_PLAYER) continue;
            if (entityFilter == 4 && cat != CAT_OTHER) continue;
            if (!query.isEmpty()) {
                String hay = (e.getDisplayName().getString() + " " + entityTypeName(e)).toLowerCase(Locale.ROOT);
                if (!hay.contains(query)) {
                    continue;
                }
            }
            entityCache.add(e);
        }
        entityCache.sort(Comparator.comparingDouble(e -> e.squaredDistanceTo(me)));
    }

    private List<Entity> filteredEntities() {
        return entityCache;
    }

    private Entity selectedEntity() {
        if (selectedUuid == null) {
            return null;
        }
        for (Entity e : entityCache) {
            if (selectedUuid.equals(e.getUuid())) {
                return e;
            }
        }
        return null;
    }

    private static final int CAT_HOSTILE = 0;
    private static final int CAT_PASSIVE = 1;
    private static final int CAT_PLAYER = 2;
    private static final int CAT_OTHER = 3;

    private static int categoryOf(Entity e) {
        if (e instanceof PlayerEntity) {
            return CAT_PLAYER;
        }
        SpawnGroup g = e.getType().getSpawnGroup();
        if (g == SpawnGroup.MONSTER) {
            return CAT_HOSTILE;
        }
        if (g == SpawnGroup.CREATURE || g == SpawnGroup.WATER_CREATURE || g == SpawnGroup.AMBIENT
                || g == SpawnGroup.AXOLOTLS || g == SpawnGroup.UNDERGROUND_WATER_CREATURE
                || g == SpawnGroup.WATER_AMBIENT) {
            return CAT_PASSIVE;
        }
        return CAT_OTHER;
    }

    private static int categoryColor(int cat) {
        return switch (cat) {
            case CAT_HOSTILE -> UiTheme.DANGER;
            case CAT_PASSIVE -> UiTheme.SUCCESS;
            case CAT_PLAYER -> UiTheme.ACCENT;
            default -> UiTheme.MUTED;
        };
    }

    private static String categoryGlyph(int cat) {
        return switch (cat) {
            case CAT_HOSTILE -> "敌";
            case CAT_PASSIVE -> "友";
            case CAT_PLAYER -> "人";
            default -> "物";
        };
    }

    private static String entityTypeName(Entity e) {
        try {
            return Text.translatable(e.getType().getTranslationKey()).getString();
        } catch (Exception ex) {
            return e.getType().getTranslationKey();
        }
    }

    private void startFollow(Entity e) {
        if (e == null) {
            return;
        }
        PathController c = PathController.INSTANCE;
        if (c.startFollowEntity(e)) {
            showNotice("正在跟随：" + e.getDisplayName().getString());
        } else {
            showNotice(c.getStatusText().isEmpty() ? "无法跟随该实体" : c.getStatusText());
        }
    }

    private void startGotoEntity(Entity e) {
        if (e == null) {
            return;
        }
        BlockPos pos = e.getBlockPos();
        if (Services.pathing().startGoto(pos)) {
            showNotice("前往实体位置 (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")");
        } else {
            showNotice(Services.pathing().getStatusText());
        }
    }

    private void drawEntityScrollbar(DrawContext ctx, int x, int top, int bottom, int scroll, int maxScroll,
                                     int totalH, int viewH) {
        if (maxScroll <= 0) {
            return;
        }
        int trackH = bottom - top;
        UiDraw.roundedRect(ctx, x, top, 4, trackH, 2, UiTheme.CHART_GRID);
        int thumbH = Math.max(18, Math.round(trackH * (viewH / (float) Math.max(viewH, totalH))));
        int thumbY = top + Math.round((trackH - thumbH) * (scroll / (float) maxScroll));
        UiDraw.roundedRect(ctx, x, thumbY, 4, thumbH, 2, UiTheme.BORDER_STRONG);
    }

    private void drawPageScrollbar(DrawContext ctx, int scroll, int maxScroll) {
        if (maxScroll <= 0) {
            return;
        }
        int x = contentX + contentW + 3;
        int top = viewTop;
        int trackH = viewBottom - viewTop;
        UiDraw.roundedRect(ctx, x, top, 4, trackH, 2, UiTheme.CHART_GRID);
        float visibleFrac = Math.min(1.0F, trackH / (float) (trackH + maxScroll));
        int thumbH = Math.max(18, Math.round(trackH * visibleFrac));
        float scrollFrac = maxScroll > 0 ? scroll / (float) maxScroll : 0.0F;
        int thumbY = top + Math.round((trackH - thumbH) * scrollFrac);
        UiDraw.roundedRect(ctx, x, thumbY, 4, thumbH, 2, UiTheme.BORDER_STRONG);
    }

    // ------------------------------------------------------------------ page: camera

    private void renderCameraPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int y = viewTop - pageScroll[PAGE_CAMERA] + 4;
        int pad = 12;

        int cardH = 142;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.CAMERA, x + pad, y + 9, "自由相机选点");
        ctx.drawText(tr, FreeCamera.isActive() ? "状态：自由相机运行中" : "状态：未启用", x + pad, y + 29,
                FreeCamera.isActive() ? UiTheme.SUCCESS : UiTheme.MUTED, false);
        var camOptions = MinecraftClient.getInstance().options;
        ctx.drawText(tr, "进入后：WASD 移动 · " + camOptions.jumpKey.getBoundKeyLocalizedText().getString()
                + " 上升 · " + camOptions.sneakKey.getBoundKeyLocalizedText().getString()
                + " 下降 · " + camOptions.sprintKey.getBoundKeyLocalizedText().getString() + " 加速",
                x + pad, y + 43, UiTheme.TEXT, false);
        ctx.drawText(tr, "左键确认寻路目标 · 右键 / F4 取消", x + pad, y + 55, UiTheme.TEXT, false);
        ctx.drawText(tr, "注意：自由相机激活时会停止当前寻路任务", x + pad, y + 68, UiTheme.MUTED, false);

        int btnY = y + 84;
        if (FreeCamera.isActive()) {
            drawAccentButton(ctx, tr, "cam:exit", x + pad, btnY, 104, 26, "退出自由相机", mouseX, mouseY, () -> {
                if (client != null) {
                    FreeCamera.exit(client);
                }
                showNotice("已退出自由相机");
            });
        } else {
            drawAccentButton(ctx, tr, "cam:enter", x + pad, btnY, 124, 26, "进入自由相机选点", mouseX, mouseY, () -> {
                if (client != null && client.player != null) {
                    close();
                    FreeCamera.enter(client, client.player);
                }
            });
        }
        drawGhostButton(ctx, tr, "cam:goto_cross", x + pad + 132, btnY, 94, 26, "准心目标", mouseX, mouseY, this::gotoCrosshair);

        BlockPos preview = FreeCamera.getTargetPreview();
        String previewText = preview == null
                ? "当前没有可选目标预览"
                : "预览目标 (" + preview.getX() + ", " + preview.getY() + ", " + preview.getZ() + ")";
        ctx.drawText(tr, previewText, x + pad, y + 121, UiTheme.MUTED, false);
        y += cardH + 8;

        int card2H = 92;
        UiDraw.card(ctx, x, y, w, card2H);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "快捷动作");
        drawGhostButton(ctx, tr, "cam:fill", x + pad, y + 30, 100, 24, "填入当前坐标", mouseX, mouseY, () -> {
            fillCurrentCoords();
            page = PAGE_GOTO;
        });
        drawGhostButton(ctx, tr, "cam:goto", x + pad + 108, y + 30, 88, 24, "打开寻路", mouseX, mouseY, () -> page = PAGE_GOTO);
        ctx.drawText(tr, "自由相机是辅助选点；实体追踪无需准心，直接在列表中选。", x + pad, y + 65,
                UiTheme.MUTED, false);
        y += card2H + 2;
        pageScrollMax[PAGE_CAMERA] = Math.max(0, y + pageScroll[PAGE_CAMERA] - viewBottom);
        pageScroll[PAGE_CAMERA] = clamp(pageScroll[PAGE_CAMERA], 0, pageScrollMax[PAGE_CAMERA]);
    }

    // ------------------------------------------------------------------ page: modules

    private void renderModulesPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int y = viewTop - pageScroll[PAGE_MODULES] + 4;
        int pad = 12;

        ctx.drawText(tr, "功能模块通过 FeatureRegistry 注册，后续新功能可直接加入这里。", x + 2, y + 2,
                UiTheme.MUTED, false);
        y += 16;
        List<FeatureRegistry.Feature> features = FeatureRegistry.features();
        for (int i = 0; i < features.size(); i++) {
            FeatureRegistry.Feature f = features.get(i);
            int cardH = 56;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, cardH);
            float hov = anim.update("mod:" + f.id(), hovered && f.available() ? 1.0F : 0.0F);
            UiDraw.card(ctx, x, y, w, cardH,
                    UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, f.available() ? hov * 0.7F : 0.0F));
            UiDraw.roundedRect(ctx, x + pad, y + 13, 26, 26, 8,
                    f.available() ? UiTheme.ACCENT : UiTheme.CHART_GRID);
            UiIcons.draw(ctx, UiIcons.featureIcon(f.id()), x + pad + 5, y + 18, 16,
                    f.available() ? 0xFFFFFFFF : UiTheme.MUTED);
            ctx.drawText(tr, f.title(), x + pad + 36, y + 12, UiTheme.TEXT, false);
            ctx.drawText(tr, UiDraw.trim(tr, f.subtitle(), w - pad * 2 - 120), x + pad + 36, y + 26, UiTheme.MUTED, false);
            int badgeW = tr.getWidth(f.status()) + 14;
            int badgeX = x + w - pad - badgeW;
            UiDraw.chip(ctx, tr, badgeX, y + 9, f.status(),
                    f.available() ? 0xFFE8F8F1 : UiTheme.ACCENT_DIM,
                    f.available() ? UiTheme.SUCCESS : UiTheme.MUTED);
            if (f.available()) {
                String openLabel = "explore".equals(f.id()) ? "开始" : "打开";
                drawGhostButton(ctx, tr, "mod:open:" + f.id(), badgeX - 58, y + 28, 54, 20, openLabel, mouseX, mouseY,
                        () -> triggerModuleFeature(f.id()));
                addPageHit(x, y, w, cardH, () -> triggerModuleFeature(f.id()));
            }
            y += cardH + 8;
        }
        y += 4;
        pageScrollMax[PAGE_MODULES] = Math.max(0, y + pageScroll[PAGE_MODULES] - viewBottom);
        pageScroll[PAGE_MODULES] = clamp(pageScroll[PAGE_MODULES], 0, pageScrollMax[PAGE_MODULES]);
    }

    private void triggerModuleFeature(String id) {
        if ("entity".equals(id)) {
            page = PAGE_ENTITIES;
            entityDirty = true;
            return;
        }
        if ("explore".equals(id)) {
            PathController controller = PathController.INSTANCE;
            if (controller.isExploring()) {
                showNotice("正在探索区域 · 可用顶部停止按钮结束");
                return;
            }
            if (client == null || client.player == null) {
                showNotice("当前没有玩家");
                return;
            }
            if (controller.startExplore(client.player.getBlockX(), client.player.getBlockZ())) {
                showNotice("已开始区域探索");
            } else {
                showNotice(controller.getStatusText().isEmpty() ? "无法开始区域探索" : controller.getStatusText());
            }
        }
    }

    // ------------------------------------------------------------------ page: settings

    private void renderSettingsPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int y = viewTop - pageScroll[PAGE_SETTINGS] + 4;
        int pad = 12;

        List<BoolOpt> booleans = List.of(
                new BoolOpt("显示寻路 HUD", () -> PathingConfig.showHud, () -> PathingConfig.showHud = !PathingConfig.showHud),
                new BoolOpt("允许斜线移动", () -> PathingConfig.allowDiagonal, () -> PathingConfig.allowDiagonal = !PathingConfig.allowDiagonal),
                new BoolOpt("斜向上下移动", () -> PathingConfig.allowDiagonalVertical, () -> PathingConfig.allowDiagonalVertical = !PathingConfig.allowDiagonalVertical),
                new BoolOpt("允许放置方块", () -> PathingConfig.allowPlace, () -> PathingConfig.allowPlace = !PathingConfig.allowPlace),
                new BoolOpt("允许挖掘方块", () -> PathingConfig.allowBreak, () -> PathingConfig.allowBreak = !PathingConfig.allowBreak),
                new BoolOpt("允许向下挖掘", () -> PathingConfig.allowDownward, () -> PathingConfig.allowDownward = !PathingConfig.allowDownward),
                new BoolOpt("自动开门", () -> PathingConfig.allowOpenDoors, () -> PathingConfig.allowOpenDoors = !PathingConfig.allowOpenDoors),
                new BoolOpt("允许跑酷", () -> PathingConfig.allowParkour, () -> PathingConfig.allowParkour = !PathingConfig.allowParkour),
                new BoolOpt("允许疾跑", () -> PathingConfig.allowSprint, () -> PathingConfig.allowSprint = !PathingConfig.allowSprint),
                new BoolOpt("向上跑酷", () -> PathingConfig.allowParkourAscend, () -> PathingConfig.allowParkourAscend = !PathingConfig.allowParkourAscend),
                new BoolOpt("允许攀爬", () -> PathingConfig.allowClimb, () -> PathingConfig.allowClimb = !PathingConfig.allowClimb),
                new BoolOpt("允许游泳", () -> PathingConfig.allowSwimming, () -> PathingConfig.allowSwimming = !PathingConfig.allowSwimming),
                new BoolOpt("异步快照搜索", () -> PathingConfig.useAsyncSearch, () -> PathingConfig.useAsyncSearch = !PathingConfig.useAsyncSearch),
                new BoolOpt("落地水桶", () -> PathingConfig.allowWaterBucketFall, () -> PathingConfig.allowWaterBucketFall = !PathingConfig.allowWaterBucketFall),
                new BoolOpt("流体源放置", () -> PathingConfig.allowPlaceInFluidsSource, () -> PathingConfig.allowPlaceInFluidsSource = !PathingConfig.allowPlaceInFluidsSource),
                new BoolOpt("流动流体放置", () -> PathingConfig.allowPlaceInFluidsFlow, () -> PathingConfig.allowPlaceInFluidsFlow = !PathingConfig.allowPlaceInFluidsFlow),
                new BoolOpt("踩岩浆块", () -> PathingConfig.allowWalkOnMagmaBlocks, () -> PathingConfig.allowWalkOnMagmaBlocks = !PathingConfig.allowWalkOnMagmaBlocks)
        );
        int cols = w >= 360 ? 2 : 1;
        int rows = (booleans.size() + cols - 1) / cols;
        int cardH = 26 + rows * 25 + 6;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.SETTINGS, x + pad, y + 9, "功能开关");
        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < booleans.size(); i++) {
            BoolOpt opt = booleans.get(i);
            int cx = x + pad + (i % cols) * colW;
            int cy = y + 27 + (i / cols) * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 10, 22, opt.label(),
                    "set:" + i, opt.get().get(), () -> {
                        opt.toggle().run();
                        PathingConfig.save();
                    });
        }
        y += cardH + 8;

        List<NumOpt> nums = List.of(
                new NumOpt("跑酷权重（0禁/10最高）", 0, 10, 1, true,
                        () -> (double) PathingConfig.parkourWeight,
                        v -> PathingConfig.parkourWeight = (int) Math.round(v)),
                new NumOpt("搭方块权重（0禁/10最高）", 0, 10, 1, true,
                        () -> (double) PathingConfig.placeWeight,
                        v -> PathingConfig.placeWeight = (int) Math.round(v)),
                new NumOpt("跑酷落点权重（0禁用）", 0, 10, 1, true,
                        () -> (double) PathingConfig.parkourPlaceWeight,
                        v -> {
                            PathingConfig.parkourPlaceWeight = (int) Math.round(v);
                            PathingConfig.allowParkourPlace = PathingConfig.parkourPlaceWeight > 0;
                        }),
                new NumOpt("最大下落高度（格）", 0, 10, 1, true,
                        () -> (double) PathingConfig.maxFallHeight, v -> PathingConfig.maxFallHeight = (int) Math.round(v)),
                new NumOpt("水桶最大下落高度（格）", 0, 64, 1, true,
                        () -> (double) PathingConfig.maxFallHeightBucket, v -> PathingConfig.maxFallHeightBucket = (int) Math.round(v)),
                new NumOpt("A* 节点上限", 1000, 100000, 5000, true,
                        () -> (double) PathingConfig.maxSearchNodes, v -> PathingConfig.maxSearchNodes = (int) Math.round(v)),
                new NumOpt("搜索时间预算（ms）", 0.5, 10.0, 0.5, false,
                        () -> PathingConfig.searchBudgetMs, v -> PathingConfig.searchBudgetMs = v),
                new NumOpt("跟随距离（格）", 1.0, 16.0, 1.0, false,
                        () -> PathingConfig.followRadius, v -> PathingConfig.followRadius = v),
                new NumOpt("跟随重算间隔（tick）", 2, 60, 2, true,
                        () -> (double) PathingConfig.followReplanCooldownTicks, v -> PathingConfig.followReplanCooldownTicks = (int) Math.round(v)),
                new NumOpt("卡住判定（tick）", 10, 200, 5, true,
                        () -> (double) PathingConfig.stuckTicks, v -> PathingConfig.stuckTicks = (int) Math.round(v))
        );
        int numCardH = 26 + nums.size() * 27 + 34;
        UiDraw.card(ctx, x, y, w, numCardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.MEASURE, x + pad, y + 9, "数值参数");
        for (int i = 0; i < nums.size(); i++) {
            NumOpt opt = nums.get(i);
            int ry = y + 29 + i * 27;
            ctx.drawText(tr, UiDraw.trim(tr, opt.label(), w - pad * 2 - 138), x + pad, ry + 5, UiTheme.TEXT, false);
            double val = opt.get().get();
            String vs = opt.integer() ? String.format(Locale.ROOT, "%d", Math.round(val))
                    : String.format(Locale.ROOT, "%.1f", val);
            int pw = 22;
            int vx = x + w - pad - pw * 2 - 4;
            int valueW = 56;
            int valueX = vx - valueW - 4;
            UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.CARD_ALT);
            UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.BORDER);
            int vw = tr.getWidth(vs);
            ctx.drawText(tr, vs, valueX + (valueW - vw) / 2, ry + 6, UiTheme.ACCENT, false);
            drawMiniStep(ctx, tr, "num-:" + i, vx, ry, pw, 21, "−", mouseX, mouseY, () -> {
                adjustNum(opt, -opt.step());
            });
            drawMiniStep(ctx, tr, "num+:" + i, vx + pw + 4, ry, pw, 21, "+", mouseX, mouseY, () -> {
                adjustNum(opt, opt.step());
            });
        }
        int saveY = y + numCardH - 29;
        drawAccentButton(ctx, tr, "set:save", x + pad, saveY, 92, 23, "保存设置", mouseX, mouseY, () -> {
            PathingConfig.save();
            showNotice("设置已保存到 autobridge_pathing.properties");
        });
        ctx.drawText(tr, "修改会即时生效并自动写入配置文件", x + pad + 102, saveY + 7, UiTheme.MUTED, false);
        y += numCardH + 8;

        y = renderBridgeSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);

        y = renderMapSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);

        int helpH = 68;
        UiDraw.card(ctx, x, y, w, helpH);
        UiDraw.cardTitle(ctx, tr, UiIcons.VIEW, x + pad, y + 9, "操作提示");
        ctx.drawText(tr, " ] 打开/关闭面板 · V 前往准心 · Z 停止 · F4 自由相机 · K 暂停 AI 控制", x + pad, y + 28, UiTheme.MUTED, false);
        ctx.drawText(tr, "打开面板时寻路不会暂停；点击面板「暂停」才会暂停角色控制。", x + pad, y + 42, UiTheme.MUTED, false);
        ctx.drawText(tr, "M 打开全屏地图（无 HUD 小地图）· 实体追踪无需准心", x + pad, y + 55, UiTheme.MUTED, false);
        y += helpH + 2;
        pageScrollMax[PAGE_SETTINGS] = Math.max(0, y + pageScroll[PAGE_SETTINGS] - viewBottom);
        pageScroll[PAGE_SETTINGS] = clamp(pageScroll[PAGE_SETTINGS], 0, pageScrollMax[PAGE_SETTINGS]);
    }

    /** 设置页「自动搭路」分组：原 AutoBridgeConfigScreen 的 BridgeConfig 项全部迁到这里。 */
    private int renderBridgeSettings(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                     int x, int y, int w, int pad) {
        List<BoolOpt> switches = List.of(
                new BoolOpt("自动搭路模式", () -> BridgeConfig.autoMode, () -> {
                    BridgeConfig.autoMode = !BridgeConfig.autoMode;
                    BridgeConfig.save();
                }),
                new BoolOpt("调试 HUD", () -> BridgeConfig.debugHud, () -> {
                    BridgeConfig.debugHud = !BridgeConfig.debugHud;
                    BridgeConfig.save();
                }),
                new BoolOpt("AI 控制桥（端口 " + ControlBridgeConfig.port + "）", () -> ControlBridgeConfig.enabled, () -> {
                    ControlBridgeConfig.enabled = !ControlBridgeConfig.enabled;
                    ControlBridgeConfig.save();
                    ControlStatusHolder.applyConfig();
                })
        );
        List<CycleOpt> cycles = List.of(
                new CycleOpt("启动方式", () -> BridgeConfig.startMode.displayName(), BridgeConfig::cycleStartMode),
                new CycleOpt("搭路姿态", () -> BridgeConfig.stance.displayName(), BridgeConfig::cycleStance),
                new CycleOpt("大陀螺模式", () -> BridgeConfig.spinMode.displayName(), BridgeConfig::cycleSpinMode),
                new CycleOpt("专用按键", () -> awaitingBridgeKey ? "请按一个键…" : bridgeKeyName(BridgeConfig.toggleKeyCode),
                        () -> {
                            blurFields();
                            awaitingBridgeKey = true;
                            showNotice("请按下要绑定的按键（Esc 取消）");
                        }),
                new CycleOpt("接管超时", () -> String.format(Locale.ROOT, "%.0f 秒", BridgeConfig.idleTimeoutTicks / 20.0F),
                        PathingPanelScreen::cycleIdleTimeout),
                new CycleOpt("卡边缘阈值", () -> String.format(Locale.ROOT, "%.2f 格", BridgeConfig.edgeMargin),
                        BridgeConfig::cycleEdgeMargin),
                new CycleOpt("贴边速度", () -> String.format(Locale.ROOT, "%.2f×", BridgeConfig.edgeHoldSpeed),
                        PathingPanelScreen::cycleEdgeHoldSpeed),
                new CycleOpt("放置冷却", () -> Math.max(0, BridgeConfig.placeCooldownTicks) + " tick",
                        PathingPanelScreen::cyclePlaceCooldown)
        );

        int cols = w >= 360 ? 2 : 1;
        int switchRows = (switches.size() + cols - 1) / cols;
        int cycleTop = 27 + switchRows * 25 + 6;
        int cardH = cycleTop + cycles.size() * 27 + 18;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "自动搭路");

        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < switches.size(); i++) {
            BoolOpt opt = switches.get(i);
            int cx = x + pad + (i % cols) * colW;
            int cy = y + 27 + (i / cols) * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 10, 22, opt.label(),
                    "bridge:" + i, opt.get().get(), opt.toggle());
        }
        for (int i = 0; i < cycles.size(); i++) {
            CycleOpt opt = cycles.get(i);
            drawCycleRow(ctx, tr, mouseX, mouseY, x + pad, y + cycleTop + i * 27, w - pad * 2,
                    "bridgecyc:" + i, opt.label(), opt.value().get(), opt.next());
        }
        ctx.drawText(tr, UiDraw.trim(tr, "修改即时生效并写入 autobridge_special.properties", w - pad * 2),
                x + pad, y + cycleTop + cycles.size() * 27 + 2, UiTheme.MUTED, false);
        return y + cardH + 8;
    }

    /** 设置页「地图」分组：全部通过 MapSettings 读写地图配置，不打开任何地图内部界面。 */
    private int renderMapSettings(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                  int x, int y, int w, int pad) {
        int cols = w >= 360 ? 2 : 1;
        int colW = (w - pad * 2) / cols;

        List<BoolOpt> basics = List.of(
                new BoolOpt("地图入口（M）", MapSettings::mapEntryEnabled, MapSettings::toggleMapEntry),
                new BoolOpt("区块网格", MapSettings::chunkGridEnabled, MapSettings::toggleChunkGrid)
        );
        int basicRows = (basics.size() + cols - 1) / cols;
        int basicH = 27 + basicRows * 25 + 4 + 24 + 12;
        UiDraw.card(ctx, x, y, w, basicH);
        UiDraw.cardTitle(ctx, tr, UiIcons.TERRAIN, x + pad, y + 9, "地图");
        drawToggleGrid(ctx, tr, mouseX, mouseY, x, y, colW, pad, cols, "mapbase:", basics);
        drawCycleRow(ctx, tr, mouseX, mouseY, x + pad, y + 27 + basicRows * 25 + 4, w - pad * 2,
                "map:display_mode", "显示模式", MapSettings.displayModeLabel(), MapSettings::toggleDisplayMode);
        y += basicH + 8;

        List<BoolOpt> radar = List.of(
                new BoolOpt("实体雷达", MapSettings::radarEnabled, MapSettings::toggleRadar),
                new BoolOpt("玩家", MapSettings::radarShowPlayers, MapSettings::toggleRadarShowPlayers),
                new BoolOpt("敌对", MapSettings::radarShowHostile, MapSettings::toggleRadarShowHostile),
                new BoolOpt("友好", MapSettings::radarShowPassive, MapSettings::toggleRadarShowPassive),
                new BoolOpt("其他", MapSettings::radarShowOther, MapSettings::toggleRadarShowOther)
        );
        int radarRows = (radar.size() + cols - 1) / cols;
        int radarH = 27 + radarRows * 25 + 8;
        UiDraw.card(ctx, x, y, w, radarH);
        UiDraw.cardTitle(ctx, tr, UiIcons.NAV_ENTITIES, x + pad, y + 9, "实体雷达");
        drawToggleGrid(ctx, tr, mouseX, mouseY, x, y, colW, pad, cols, "mapradar:", radar);
        y += radarH + 8;

        List<BoolOpt> markers = List.of(
                new BoolOpt("结构标记", MapSettings::structureMarkersEnabled, MapSettings::toggleStructureMarkers),
                new BoolOpt("传送门标记", MapSettings::portalMarkersEnabled, MapSettings::togglePortalMarkers),
                new BoolOpt("传送门图标", MapSettings::portalIconsEnabled, MapSettings::togglePortalIcons),
                new BoolOpt("下界传送门", MapSettings::netherPortalsVisible, MapSettings::toggleNetherPortalsVisible),
                new BoolOpt("末地折跃门", MapSettings::endGatewaysVisible, MapSettings::toggleEndGatewaysVisible),
                new BoolOpt("路径叠加", MapSettings::pathOverlayEnabled, MapSettings::togglePathOverlay),
                new BoolOpt("性能统计", MapSettings::statsOverlayEnabled, MapSettings::toggleStatsOverlay)
        );
        int markerRows = (markers.size() + cols - 1) / cols;
        int markerH = 27 + markerRows * 25 + 6 + 14;
        UiDraw.card(ctx, x, y, w, markerH);
        UiDraw.cardTitle(ctx, tr, UiIcons.SEARCH, x + pad, y + 9, "标记与叠加");
        drawToggleGrid(ctx, tr, mouseX, mouseY, x, y, colW, pad, cols, "mapmark:", markers);
        ctx.drawText(tr, UiDraw.trim(tr, "地图设置直接写入地图配置，重新打开地图即生效",
                        w - pad * 2),
                x + pad, y + 27 + markerRows * 25 + 4, UiTheme.MUTED, false);
        y += markerH + 8;

        if (!MapSettings.available()) {
            ctx.drawText(tr, "地图服务尚未就绪：当前显示默认值，进入世界后可修改",
                    x + 2, y, UiTheme.MUTED, false);
            y += 14;
        }
        return y;
    }

    private void drawToggleGrid(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                int x, int y, int colW, int pad, int cols, String key, List<BoolOpt> options) {
        for (int i = 0; i < options.size(); i++) {
            BoolOpt opt = options.get(i);
            int cx = x + pad + (i % cols) * colW;
            int cy = y + 27 + (i / cols) * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 10, 22, opt.label(),
                    key + i, opt.get().get(), opt.toggle());
        }
    }

    private static void cycleIdleTimeout() {
        int current = Math.max(1, Math.round(BridgeConfig.idleTimeoutTicks / 20.0F));
        int idx = 0;
        for (int i = 0; i < IDLE_TIMEOUT_SECONDS.length; i++) {
            if (IDLE_TIMEOUT_SECONDS[i] == current) {
                idx = i;
                break;
            }
        }
        BridgeConfig.idleTimeoutTicks = IDLE_TIMEOUT_SECONDS[(idx + 1) % IDLE_TIMEOUT_SECONDS.length] * 20;
        BridgeConfig.save();
    }

    private static void cyclePlaceCooldown() {
        int current = Math.max(0, BridgeConfig.placeCooldownTicks);
        int idx = 0;
        for (int i = 0; i < PLACE_COOLDOWN_STEPS.length; i++) {
            if (PLACE_COOLDOWN_STEPS[i] == current) {
                idx = i;
                break;
            }
        }
        BridgeConfig.placeCooldownTicks = PLACE_COOLDOWN_STEPS[(idx + 1) % PLACE_COOLDOWN_STEPS.length];
        BridgeConfig.save();
    }

    private static void cycleEdgeHoldSpeed() {
        double current = BridgeConfig.edgeHoldSpeed;
        int idx = 0;
        for (int i = 0; i < EDGE_HOLD_SPEED_STEPS.length; i++) {
            if (Math.abs(EDGE_HOLD_SPEED_STEPS[i] - current) < 1.0E-6D) {
                idx = i;
                break;
            }
        }
        BridgeConfig.edgeHoldSpeed = EDGE_HOLD_SPEED_STEPS[(idx + 1) % EDGE_HOLD_SPEED_STEPS.length];
        BridgeConfig.save();
    }

    private static String bridgeKeyName(int keyCode) {
        if (keyCode <= 0) {
            return "未绑定";
        }
        try {
            return InputUtil.Type.KEYSYM.createFromCode(keyCode).getLocalizedText().getString();
        } catch (Exception e) {
            return "Key " + keyCode;
        }
    }

    private void adjustNum(NumOpt opt, double delta) {
        double v = opt.get().get() + delta;
        v = Math.max(opt.min(), Math.min(opt.max(), v));
        opt.set().accept(v);
        PathingConfig.save();
    }

    private void drawMiniStep(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                              String label, int mouseX, int mouseY, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hov = anim.update(key, hovered ? 1.0F : 0.0F);
        int bg = UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, hov);
        UiDraw.roundedRect(ctx, x, y, w, h, 6, UiTheme.BORDER);
        UiDraw.roundedRect(ctx, x + 1, y + 1, w - 2, h - 2, 5, bg);
        ctx.drawText(tr, label, x + (w - tr.getWidth(label)) / 2, y + 6,
                UiDraw.blend(UiTheme.TEXT, UiTheme.ACCENT, hov), false);
        addPageHit(x, y, w, h, action);
    }

    // ------------------------------------------------------------------ shared widgets

    private void drawToggleCell(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY, int x, int y, int w, int h,
                                String label, String key, boolean on, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hover = anim.update(key + ":h", hovered ? 1.0F : 0.0F);
        float progress = anim.update(key, on ? 1.0F : 0.0F);
        if (hover > 0.01F) {
            UiDraw.roundedRect(ctx, x - 3, y, w + 3, h, 5,
                    UiDraw.withAlpha(UiTheme.ACCENT_DIM, Math.round(110 * hover)));
        }
        ctx.drawText(tr, UiDraw.trim(tr, label, w - 42), x, y + (h - 8) / 2, UiTheme.TEXT, false);
        int tw = 30;
        int th = 16;
        int tx = x + w - tw;
        int ty = y + (h - th) / 2;
        int track = UiDraw.blend(UiTheme.TRACK_OFF, UiTheme.ACCENT, progress);
        UiDraw.roundedRect(ctx, tx, ty, tw, th, th / 2, track);
        int knob = 12;
        int kx = tx + Math.round((tw - knob) * progress);
        UiDraw.roundedRect(ctx, kx, ty + 2, knob, knob, knob / 2, 0xFFFFFFFF);
        addPageHit(x - 3, y, w + 3, h, action);
    }

    /** 循环/绑定行：左边名称，右边可点击的值胶囊（点击后走 action 切到下一个值）。 */
    private void drawCycleRow(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY, int x, int y, int w,
                              String key, String label, String value, Runnable action) {
        int h = 24;
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hov = anim.update(key, hovered ? 1.0F : 0.0F);
        if (hov > 0.01F) {
            UiDraw.roundedRect(ctx, x - 3, y, w + 3, h, 5,
                    UiDraw.withAlpha(UiTheme.ACCENT_DIM, Math.round(110 * hov)));
        }
        String shown = value == null ? "" : value;
        int maxValueW = Math.max(48, Math.min(128, w / 2));
        String trimmedValue = UiDraw.trim(tr, shown, maxValueW - 14);
        int vw = Math.min(maxValueW, Math.max(54, tr.getWidth(trimmedValue) + 18));
        int vx = x + w - vw;
        ctx.drawText(tr, UiDraw.trim(tr, label, Math.max(24, w - vw - 12)), x, y + 8, UiTheme.TEXT, false);
        UiDraw.roundedRect(ctx, vx, y + 2, vw, 20, 6, UiDraw.blend(UiTheme.CARD_ALT, UiTheme.ACCENT_DIM, hov));
        UiDraw.roundedRect(ctx, vx, y + 2, vw, 20, 6, UiDraw.blend(UiTheme.BORDER, UiTheme.ACCENT, hov * 0.8F));
        int tw = tr.getWidth(trimmedValue);
        ctx.drawText(tr, trimmedValue, vx + Math.max(4, (vw - tw) / 2), y + 8,
                UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hov), false);
        addPageHit(x - 3, y, w + 3, h, action);
    }

    private void drawAccentButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                  String label, int mouseX, int mouseY, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hov = anim.update(key, hovered ? 1.0F : 0.0F);
        int fill = UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hov);
        UiDraw.pillButton(ctx, tr, x, y, w, h, label, fill, 0xFFFFFFFF, false,
                UiDraw.withAlpha(UiTheme.ACCENT, 0x2A));
        addPageHit(x, y, w, h, action);
    }

    private void drawGhostButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                 String label, int mouseX, int mouseY, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hov = anim.update(key, hovered ? 1.0F : 0.0F);
        int fill = UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, hov);
        UiDraw.ghostButton(ctx, tr, x, y, w, h, label, fill,
                UiDraw.blend(UiTheme.TEXT, UiTheme.ACCENT, hov));
        addPageHit(x, y, w, h, action);
    }

    private void addGlobalHit(int x, int y, int w, int h, Runnable action) {
        globalHits.add(new Hit(x, y, w, h, Integer.MIN_VALUE, Integer.MAX_VALUE, action));
    }

    private void addPageHit(int x, int y, int w, int h, Runnable action) {
        pageHits.add(new Hit(x, y, w, h, hitClipTop, hitClipBottom, action));
    }

    private void showNotice(String message) {
        notice = message == null ? "" : message;
        noticeUntil = System.currentTimeMillis() + 2600L;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static net.minecraft.util.Identifier navIcon(int index) {
        return switch (index) {
            case PAGE_GOTO -> UiIcons.NAV_GOTO;
            case PAGE_MAP -> UiIcons.TERRAIN;
            case PAGE_ENTITIES -> UiIcons.NAV_ENTITIES;
            case PAGE_CAMERA -> UiIcons.NAV_CAMERA;
            case PAGE_MODULES -> UiIcons.NAV_MODULES;
            default -> UiIcons.NAV_SETTINGS;
        };
    }

    private final class EntityRef {
        Entity entity;
    }
}
