package com.autobridge.ui;

import com.autobridge.build.BuildPathingConfig;
import com.autobridge.config.BridgeConfig;
import com.autobridge.config.ControlBridgeConfig;
import com.autobridge.config.PathingConfig;
import com.autobridge.core.FreeCamera;
import com.autobridge.food.EatConfig;
import com.autobridge.map.AbridgeMapIntegration;
import com.autobridge.map.MapSettings;
import com.autobridge.mining.MineConfig;
import com.autobridge.mining.MineFilter;
import com.autobridge.mining.MineOre;
import com.autobridge.path.PathController;
import com.autobridge.path.movement.MoveGeometry;
import com.autobridge.supply.SupplyPage;
import com.autobridge.visual.VisualConfig;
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
import net.minecraft.item.ItemStack;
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
import java.util.Map;
import java.util.Set;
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
public class PathingPanelScreen extends AbScreen implements SupplyPage.Host, com.autobridge.build.BuildPage.Host {

    private static final int PAGE_GOTO = 0;
    private static final int PAGE_ENTITIES = 1;
    private static final int PAGE_CAMERA = 2;
    private static final int PAGE_MODULES = 3;
    private static final int PAGE_SETTINGS = 4;
    private static final int PAGE_MAP = 5;
    private static final int PAGE_MINING = 6;
    private static final int PAGE_SUPPLY = 7;
    private static final int PAGE_BUILD = 8;
    private static final int PAGE_BUILD_CONFIG = 9;
    private static final int PAGE_OVERVIEW = 10;
    private static final int PAGE_BRIDGE = 11;
    private static final int PAGE_COUNT = 12;

    public static final int TAB_GOTO = PAGE_GOTO;
    public static final int TAB_FOLLOW = PAGE_ENTITIES;
    public static final int TAB_SETTINGS = PAGE_SETTINGS;
    public static final int TAB_MAP = PAGE_MAP;
    public static final int TAB_MINING = PAGE_MINING;

    private static final int WS_OVERVIEW = 0;
    private static final int WS_TASKS = 1;
    private static final int WS_MAP = 2;
    private static final int WS_TUNING = 3;
    private static final int WS_MODULES = 4;

    private static final String[] WS_TITLES = {"总览", "任务", "地图", "调校", "模块"};
    private static final String[] WS_EN = {"OVERVIEW", "TASKS", "MAP", "TUNING", "MODULES"};
    private static final String[] WS_SUBS = {
            "运行状态、任务总览与常用快捷开关",
            "寻路 / 实体 / 挖矿 / 补给 / 施工 / 自动搭路",
            "全屏地图入口、图层与地图叠加控制",
            "移动特性、寻路算法、建筑策略、自动化与界面",
            "功能模块、自由相机与扩展入口"
    };
    private static final int[] TASK_TABS = {
            PAGE_GOTO, PAGE_ENTITIES, PAGE_MINING, PAGE_SUPPLY, PAGE_BUILD, PAGE_BRIDGE
    };
    private static final String[] TASK_TAB_LABELS = {"寻路", "实体", "挖矿", "补给", "施工", "搭路"};
    private static final String[] TUNING_TAB_LABELS = {
            "移动特性", "寻路算法", "建筑策略", "自动化", "视觉与界面"
    };
    private static final String[] MODULE_TAB_LABELS = {"模块总览", "自由相机"};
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
    private final UiTextField tuningSearch = new UiTextField("", "搜索当前分组设置 Search...");
    private final SupplyPage supplyPage = new SupplyPage();
    private final com.autobridge.build.BuildPage buildPage = new com.autobridge.build.BuildPage();

    private final int[] pageScroll = new int[PAGE_COUNT];
    private int taskTab = PAGE_GOTO;
    private int tuningTab = 0;
    private int moduleTab = 0;
    private String tuningQuery = "";
    private final List<Hit> globalHits = new ArrayList<>();
    private final List<Hit> pageHits = new ArrayList<>();
    private final List<SliderHit> sliderHits = new ArrayList<>();
    private SliderHit activeSlider;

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

    private record SliderOpt(String label, double min, double max, double step, boolean integer,
                             Supplier<Double> get, Consumer<Double> set, Runnable save) {
    }

    private record SliderHit(SliderOpt opt, int hitX, int hitY, int hitW, int hitH,
                             int trackX, int trackW) {
    }

    public PathingPanelScreen(Screen parent) {
        this(parent, PAGE_GOTO);
    }

    public PathingPanelScreen(Screen parent, int initialTab) {
        super(Text.literal("AutoBridge Pro Console"), parent);
        int tab = Math.max(0, Math.min(PAGE_COUNT - 1, initialTab));
        if (tab == PAGE_BUILD_CONFIG) {
            this.page = PAGE_SETTINGS;
            this.tuningTab = 2;
        } else {
            this.page = tab;
        }
        if (isTaskPage(this.page)) {
            this.taskTab = this.page;
        } else if (this.page == PAGE_CAMERA) {
            this.moduleTab = 1;
        } else if (this.page == PAGE_MODULES) {
            this.moduleTab = 0;
        }
        UiTheme.applySkinByName(PathingConfig.uiSkin);
        xField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        yField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        zField.maxLength(10).filter(c -> Character.isDigit(c) || c == '-');
        entitySearch.maxLength(40).onChange(v -> entityDirty = true);
        tuningSearch.maxLength(40)
                .onChange(v -> tuningQuery = v == null ? "" : v.trim().toLowerCase(Locale.ROOT));
        xField.onEnter(f -> startCoords());
        yField.onEnter(f -> startCoords());
        zField.onEnter(f -> startCoords());
    }

    @Override
    protected void init() {
        super.init();
        activeSlider = null;
        if (!initializedFields && this.client != null && this.client.player != null) {
            ClientPlayerEntity p = this.client.player;
            BlockPos pos = MoveGeometry.pathPos(this.client.world, p);
            xField.setText(Integer.toString(pos.getX()));
            yField.setText(Integer.toString(pos.getY()));
            zField.setText(Integer.toString(pos.getZ()));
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
        if (button == 1) {
            if (page == PAGE_SUPPLY
                    && supplyPage.handleRightClick(this, mouseX, mouseY, viewTop, viewBottom)) {
                return true;
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (page == PAGE_SUPPLY && supplyPage.mouseClicked(this, mouseX, mouseY, button,
                viewTop, viewBottom, contentX, contentW, inView(mouseX, mouseY))) {
            return true;
        }
        if (page == PAGE_GOTO && inView(mouseX, mouseY)) {
            if (xField.mouseClicked(mouseX, mouseY) || yField.mouseClicked(mouseX, mouseY)
                    || zField.mouseClicked(mouseX, mouseY)) {
                return true;
            }
        }
        if (page == PAGE_SETTINGS && tuningSearch.mouseClicked(mouseX, mouseY)) {
            return true;
        }
        if (page == PAGE_ENTITIES && inView(mouseX, mouseY)) {
            if (entitySearch.mouseClicked(mouseX, mouseY)) {
                return true;
            }
        }
        blurFields();

        if (inView(mouseX, mouseY)) {
            for (int i = sliderHits.size() - 1; i >= 0; i--) {
                SliderHit slider = sliderHits.get(i);
                if (mouseY >= viewTop && mouseY <= viewBottom
                        && UiDraw.inRect(mouseX, mouseY, slider.hitX(), slider.hitY(),
                                slider.hitW(), slider.hitH())) {
                    activeSlider = slider;
                    applySliderAt(slider, mouseX);
                    return true;
                }
            }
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
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (button == 0 && activeSlider != null) {
            applySliderAt(activeSlider, mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && activeSlider != null) {
            applySliderAt(activeSlider, mouseX);
            activeSlider.opt().save().run();
            activeSlider = null;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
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
        if (page == PAGE_SUPPLY && supplyPage.keyPressed(this, keyCode, scanCode, modifiers)) {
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
        if (!anyFieldFocused() && AbridgeMapIntegration.matchesOpenMapKey(keyCode, scanCode)) {
            openAbridgeMap();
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
        if (page == PAGE_SUPPLY) {
            UiTextField field = supplyPage.focusedField();
            if (field != null) {
                return field;
            }
        }
        if (page == PAGE_GOTO) {
            if (xField.isFocused()) return xField;
            if (yField.isFocused()) return yField;
            if (zField.isFocused()) return zField;
        }
        if (page == PAGE_SETTINGS && tuningSearch.isFocused()) {
            return tuningSearch;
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
        tuningSearch.setFocused(false);
        supplyPage.blurFields();
        awaitingBridgeKey = false;
    }

    private boolean inView(double mouseX, double mouseY) {
        return mouseX >= contentX && mouseX <= contentX + contentW + 8
                && mouseY >= viewTop && mouseY <= viewBottom;
    }

    private void cyclePage(int delta) {
        int ws = workspaceForPage(page);
        if (ws == WS_TASKS) {
            int idx = 0;
            for (int i = 0; i < TASK_TABS.length; i++) {
                if (TASK_TABS[i] == page) {
                    idx = i;
                    break;
                }
            }
            selectPage(TASK_TABS[Math.floorMod(idx + delta, TASK_TABS.length)]);
            return;
        }
        if (ws == WS_TUNING) {
            tuningTab = Math.floorMod(tuningTab + delta, TUNING_TAB_LABELS.length);
            pageScroll[PAGE_SETTINGS] = 0;
            return;
        }
        if (ws == WS_MODULES) {
            moduleTab = Math.floorMod(moduleTab + delta, MODULE_TAB_LABELS.length);
            page = moduleTab == 0 ? PAGE_MODULES : PAGE_CAMERA;
            return;
        }
        int next = Math.floorMod(ws + delta, 5);
        selectWorkspace(next);
    }

    private void openAbridgeMap() {
        if (AbridgeMapIntegration.openMap()) {
            return;
        }
        showNotice(MapSettings.mapEntryEnabled() ? "无法打开地图" : "地图已关闭");
    }

    private static boolean isTaskPage(int p) {
        return p == PAGE_GOTO || p == PAGE_ENTITIES || p == PAGE_MINING
                || p == PAGE_SUPPLY || p == PAGE_BUILD || p == PAGE_BRIDGE;
    }

    private static int workspaceForPage(int p) {
        if (p == PAGE_OVERVIEW) return WS_OVERVIEW;
        if (p == PAGE_MAP) return WS_MAP;
        if (p == PAGE_SETTINGS || p == PAGE_BUILD_CONFIG) return WS_TUNING;
        if (p == PAGE_MODULES || p == PAGE_CAMERA) return WS_MODULES;
        return WS_TASKS;
    }

    private static net.minecraft.util.Identifier workspaceIcon(int ws) {
        return switch (ws) {
            case WS_OVERVIEW -> UiIcons.VIEW;
            case WS_TASKS -> UiIcons.ACTIONS;
            case WS_MAP -> UiIcons.TERRAIN;
            case WS_TUNING -> UiIcons.SETTINGS;
            default -> UiIcons.NAV_MODULES;
        };
    }

    private void selectPage(int next) {
        blurFields();
        if (next == PAGE_BUILD_CONFIG) {
            page = PAGE_SETTINGS;
            tuningTab = 2;
            pageScroll[PAGE_SETTINGS] = 0;
            return;
        }
        page = clamp(next, 0, PAGE_COUNT - 1);
        if (isTaskPage(page)) {
            taskTab = page;
        } else if (page == PAGE_CAMERA) {
            moduleTab = 1;
        } else if (page == PAGE_MODULES) {
            moduleTab = 0;
        }
        entityDirty = true;
    }

    private void selectWorkspace(int ws) {
        blurFields();
        switch (ws) {
            case WS_OVERVIEW -> page = PAGE_OVERVIEW;
            case WS_TASKS -> page = isTaskPage(taskTab) ? taskTab : PAGE_GOTO;
            case WS_MAP -> page = PAGE_MAP;
            case WS_TUNING -> page = PAGE_SETTINGS;
            case WS_MODULES -> page = moduleTab == 1 ? PAGE_CAMERA : PAGE_MODULES;
            default -> page = PAGE_OVERVIEW;
        }
        entityDirty = true;
    }

    private void cycleSkin() {
        UiTheme.Skin next = UiTheme.nextSkin();
        UiTheme.applySkin(next);
        PathingConfig.uiSkin = next.id();
        PathingConfig.save();
        showNotice("界面皮肤已切换：" + next.label() + " " + next.english());
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        TextRenderer tr = this.textRenderer;
        globalHits.clear();
        pageHits.clear();
        sliderHits.clear();
        int margin = this.width < 560 ? 5 : 9;
        winX = margin;
        winY = margin;
        winW = this.width - margin * 2;
        winH = this.height - margin * 2;
        int sidebarMin = this.width < 620 ? 118 : 136;
        sidebarW = Math.max(sidebarMin, Math.min(166, Math.round(winW * 0.20F)));
        int pad = this.width < 560 ? 9 : 13;
        contentX = winX + sidebarW + pad;
        contentW = winW - sidebarW - pad * 2 - 7;
        int headerH = 48;
        int footerH = 19;
        int ws = workspaceForPage(page);
        boolean hasSubbar = ws == WS_TASKS || ws == WS_TUNING || ws == WS_MODULES;
        int subH = hasSubbar ? 28 : 0;
        int searchH = ws == WS_TUNING ? 26 : 0;
        viewTop = winY + headerH + 4 + subH + searchH;
        viewBottom = winY + winH - footerH - 4;
        hitClipTop = viewTop;
        hitClipBottom = viewBottom;

        ctx.fill(0, 0, this.width, this.height, UiTheme.BACKDROP);
        UiDraw.card(ctx, winX, winY, winW, winH, UiTheme.BG);

        renderSidebar(ctx, tr, mouseX, mouseY);
        renderHeader(ctx, tr, mouseX, mouseY, headerH);
        if (hasSubbar) {
            renderWorkspaceTabs(ctx, tr, mouseX, mouseY, ws, winY + headerH + 3);
        }
        if (ws == WS_TUNING) {
            int sy = winY + headerH + 4 + subH + 1;
            int sw = Math.min(260, Math.max(150, contentW / 2));
            tuningSearch.place(contentX, sy, sw, 22);
            tuningSearch.render(ctx, tr, mouseX, mouseY);
            ctx.drawText(tr, "SEARCH", contentX + sw + 8, sy + 7, UiTheme.MUTED, false);
            if (!tuningQuery.isEmpty()) {
                ctx.drawText(tr, UiDraw.trim(tr, "过滤: " + tuningQuery, Math.max(0, contentW - sw - 64)),
                        contentX + sw + 52, sy + 7, UiTheme.ACCENT, false);
            }
        }
        renderFooter(ctx, tr, footerH);

        if (page == PAGE_ENTITIES) {
            renderEntitiesPage(ctx, tr, mouseX, mouseY);
        } else {
            UiDraw.scissor(ctx, contentX - 2, viewTop, contentX + contentW + 7, viewBottom);
            switch (page) {
                case PAGE_OVERVIEW -> renderOverviewPage(ctx, tr, mouseX, mouseY);
                case PAGE_GOTO -> renderGotoPage(ctx, tr, mouseX, mouseY);
                case PAGE_CAMERA -> renderCameraPage(ctx, tr, mouseX, mouseY);
                case PAGE_MODULES -> renderModulesPage(ctx, tr, mouseX, mouseY);
                case PAGE_MAP -> renderMapWorkspace(ctx, tr, mouseX, mouseY);
                case PAGE_MINING -> renderMiningPage(ctx, tr, mouseX, mouseY);
                case PAGE_SUPPLY -> renderSupplyPage(ctx, tr, mouseX, mouseY);
                case PAGE_BUILD -> renderBuildPage(ctx, tr, mouseX, mouseY);
                case PAGE_BRIDGE -> renderBridgeTaskPage(ctx, tr, mouseX, mouseY);
                case PAGE_SETTINGS -> renderTuningPage(ctx, tr, mouseX, mouseY);
                default -> {
                }
            }
            UiDraw.unscissor(ctx);
            drawPageScrollbar(ctx, pageScroll[page], pageScrollMax[page]);
        }
    }

    private final int[] pageScrollMax = new int[PAGE_COUNT];

    private void renderSidebar(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int sx = winX + 1;
        int sy = winY + 1;
        int sw = sidebarW;
        int sh = winH - 2;
        UiDraw.card(ctx, sx, sy, sw, sh, UiTheme.SIDEBAR);
        ctx.fill(sx + sw - 1, sy + 4, sx + sw, sy + sh - 4, UiTheme.BORDER);

        int bx = sx + 10;
        int by = sy + 10;
        UiDraw.roundedRect(ctx, bx, by, 24, 24, 0, UiTheme.ACCENT);
        UiDraw.roundedRect(ctx, bx, by, 24, 1, 0, UiTheme.BEVEL_LIGHT);
        ctx.drawText(tr, "AB", bx + 5, by + 8, UiTheme.ON_ACCENT, false);
        String brand = sw >= 144 ? "AUTOBRIDGE" : "AB";
        UiDraw.drawTextScaled(ctx, tr, brand, bx + 30, by + 1, 1.02F, UiTheme.TEXT);
        ctx.drawText(tr, UiDraw.trim(tr, "VANILLA CONSOLE", Math.max(20, sw - 50)),
                bx + 30, by + 13, UiTheme.ACCENT, false);

        int profileH = 62;
        int profileTop = sy + sh - profileH - 9;
        int navY = sy + 48;
        int navStep = 40;
        int navH = 36;
        if (navY + 5 * navStep > profileTop - 6) {
            int available = Math.max(5 * 24, profileTop - 6 - navY);
            navStep = Math.max(24, available / 5);
            navH = Math.max(20, navStep - 2);
        }
        int activeWs = workspaceForPage(page);
        for (int ws = 0; ws < 5; ws++) {
            int nx = sx + 7;
            int ny = navY + ws * navStep;
            int nw = sw - 14;
            int nh = navH;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, nx, ny, nw, nh);
            float selected = anim.update("ws:" + ws, activeWs == ws ? 1.0F : 0.0F);
            float hover = anim.update("wsh:" + ws, hovered ? 1.0F : 0.0F);
            int bg = UiDraw.blend(UiDraw.blend(UiTheme.SIDEBAR, UiTheme.CARD_ALT, hover * 0.85F),
                    UiTheme.ACCENT_DIM, selected);
            UiDraw.card(ctx, nx, ny, nw, nh, bg);
            if (selected > 0.5F) {
                int barH = Math.max(10, nh - 10);
                UiDraw.roundedRect(ctx, nx, ny + (nh - barH) / 2, 3, barH, 2, UiTheme.ACCENT);
            }
            int iconBox = Math.min(22, nh - 4);
            int ix = nx + 8;
            int iy = ny + (nh - iconBox) / 2;
            int iconBg = UiDraw.blend(UiTheme.CARD_ALT, UiTheme.ACCENT, selected * 0.9F);
            UiDraw.roundedRect(ctx, ix, iy, iconBox, iconBox, 0, UiTheme.BORDER);
            UiDraw.roundedRect(ctx, ix + 1, iy + 1, iconBox - 2, iconBox - 2, 0, iconBg);
            UiDraw.roundedRect(ctx, ix + 1, iy + 1, iconBox - 2, 1, 0, UiTheme.BEVEL_LIGHT);
            int iconColor = UiDraw.blend(UiTheme.ACCENT, UiTheme.ON_ACCENT, selected * 0.9F);
            int iconSize = Math.max(9, iconBox - 6);
            UiIcons.draw(ctx, workspaceIcon(ws), ix + (iconBox - iconSize) / 2, iy + (iconBox - iconSize) / 2,
                    iconSize, iconColor);
            int tx = ix + iconBox + 7;
            int fg = UiDraw.blend(UiTheme.MUTED, UiTheme.TEXT, Math.max(selected, hover * 0.6F));
            ctx.drawText(tr, WS_TITLES[ws], tx, ny + (nh >= 32 ? 6 : (nh - 8) / 2), fg, false);
            if (nh >= 32) {
                UiDraw.drawTextScaled(ctx, tr, WS_EN[ws], tx, ny + 19, 0.72F,
                        UiDraw.blend(UiTheme.MUTED, UiTheme.ACCENT, selected * 0.8F));
            }
            final int targetWs = ws;
            addGlobalHit(nx, ny, nw, nh, () -> selectWorkspace(targetWs));
        }

        // 底部 profile 卡片（点击可切换皮肤）
        int ph = profileH;
        int px = sx + 8;
        int py = profileTop;
        int pw = sw - 16;
        boolean hoverProfile = UiDraw.inRect(mouseX, mouseY, px, py, pw, ph);
        UiDraw.card(ctx, px, py, pw, ph, hoverProfile ? UiTheme.CARD_HOVER : UiTheme.CARD);
        ctx.drawText(tr, "PATHING PROFILE", px + 8, py + 6, UiTheme.MUTED, false);
        PathController c = PathController.INSTANCE;
        String state = c.isBusy() ? (c.isPaused() ? "已暂停" : "运行中") : "待机";
        int dot = c.isBusy() ? (c.isPaused() ? UiTheme.DANGER : UiTheme.SUCCESS) : UiTheme.BORDER_STRONG;
        UiDraw.roundedRect(ctx, px + 8, py + 20, 6, 6, 3, dot);
        ctx.drawText(tr, state, px + 18, py + 19, UiTheme.TEXT, false);
        String profileLine = c.isBusy() ? c.getTaskLabel() : "v1.0 · Fabric 1.21.1";
        ctx.drawText(tr, UiDraw.trim(tr, profileLine, pw - 14), px + 8, py + 32, UiTheme.MUTED, false);
        UiDraw.divider(ctx, px + 7, py + 43, pw - 14);
        ctx.drawText(tr, UiDraw.trim(tr, "皮肤 · " + UiTheme.skin().label(), pw - 14),
                px + 8, py + 48, UiTheme.ACCENT, false);
        addGlobalHit(px, py, pw, ph, this::cycleSkin);
    }

    private void renderHeader(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY, int headerH) {
        int ws = workspaceForPage(page);
        int titleY = winY + 8;
        UiDraw.drawTextScaled(ctx, tr, WS_TITLES[ws], contentX, titleY, 1.28F, UiTheme.TEXT);
        int titleW = Math.round(tr.getWidth(WS_TITLES[ws]) * 1.28F);
        UiDraw.drawTextScaled(ctx, tr, WS_EN[ws], contentX + titleW + 8, titleY + 6, 0.74F, UiTheme.ACCENT);
        ctx.drawText(tr, UiDraw.trim(tr, WS_SUBS[ws], Math.max(80, contentW - 170)),
                contentX + 1, titleY + 20, UiTheme.MUTED, false);
        ctx.fill(contentX, winY + headerH, contentX + contentW + 7, winY + headerH + 1, UiTheme.BORDER);

        int right = contentX + contentW;
        int by = winY + 10;
        int bh = 22;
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

    /** 工作区二级标签栏（任务 / 调校 / 模块）。 */
    private void renderWorkspaceTabs(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY, int ws, int y) {
        String[] labels;
        int active;
        if (ws == WS_TASKS) {
            labels = TASK_TAB_LABELS;
            active = 0;
            for (int i = 0; i < TASK_TABS.length; i++) {
                if (TASK_TABS[i] == page) {
                    active = i;
                    break;
                }
            }
        } else if (ws == WS_TUNING) {
            labels = TUNING_TAB_LABELS;
            active = tuningTab;
        } else {
            labels = MODULE_TAB_LABELS;
            active = moduleTab;
        }
        int x = contentX;
        int h = 24;
        for (int i = 0; i < labels.length; i++) {
            String label = labels[i];
            int w = Math.max(48, tr.getWidth(label) + 20);
            if (x + w > contentX + contentW + 2) {
                w = Math.max(30, contentX + contentW + 2 - x);
            }
            if (w <= 0) {
                break;
            }
            int idx = i;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
            float sel = anim.update("sub:" + ws + ":" + i, active == i ? 1.0F : 0.0F);
            float hov = anim.update("subh:" + ws + ":" + i, hovered ? 1.0F : 0.0F);
            int bg = UiDraw.blend(UiDraw.blend(UiTheme.BG, UiTheme.CARD_ALT, hov * 0.9F),
                    UiTheme.ACCENT_DIM, sel);
            UiDraw.card(ctx, x, y, w, h, bg);
            if (sel > 0.5F) {
                UiDraw.roundedRect(ctx, x + 6, y + h - 2, w - 12, 2, 1, UiTheme.ACCENT);
            }
            int fg = UiDraw.blend(UiTheme.MUTED, UiTheme.TEXT, Math.max(sel, hov * 0.65F));
            ctx.drawText(tr, UiDraw.trim(tr, label, w - 12), x + Math.max(6, (w - tr.getWidth(label)) / 2),
                    y + 7, fg, false);
            Runnable action = switch (ws) {
                case WS_TASKS -> () -> {
                    selectPage(TASK_TABS[idx]);
                    pageScroll[page] = 0;
                };
                case WS_TUNING -> () -> {
                    tuningTab = idx;
                    pageScroll[PAGE_SETTINGS] = 0;
                    blurFields();
                };
                default -> () -> {
                    moduleTab = idx;
                    page = idx == 0 ? PAGE_MODULES : PAGE_CAMERA;
                    pageScroll[page] = 0;
                    blurFields();
                };
            };
            addGlobalHit(x, y, w, h, action);
            x += w + 4;
        }
        ctx.fill(contentX, winY + 48 + 3 + 26, contentX + contentW + 7, winY + 48 + 3 + 27, UiTheme.BORDER);
    }

    private void drawHeaderButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                  String label, int mouseX, int mouseY, int style, Runnable action) {
        boolean hovered = UiDraw.inRect(mouseX, mouseY, x, y, w, h);
        float hover = anim.update(key, hovered ? 1.0F : 0.0F);
        if (style == 0) { // accent
            int fill = UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, hover);
            UiDraw.pillButton(ctx, tr, x, y, w, h, label, fill, UiTheme.ON_ACCENT, false, UiDraw.withAlpha(UiTheme.ACCENT, 0x2A));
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
        boolean showNotice = notice != null && !notice.isEmpty() && System.currentTimeMillis() <= noticeUntil;
        String hint = showNotice
                ? notice
                : "] 面板 · V 准心前往 · Z 停止 · F4 自由相机 · M 地图 · K AI 暂停";
        int hintColor = showNotice ? UiTheme.ACCENT : UiTheme.MUTED;
        String right = "PRO CONSOLE · " + UiTheme.skin().english() + " · Fabric 1.21.1";
        int rw = tr.getWidth(right);
        if (contentW >= rw + 180) {
            ctx.drawText(tr, UiDraw.trim(tr, hint, contentW - rw - 12), contentX + 1, lineY + 7, hintColor, false);
            ctx.drawText(tr, right, contentX + contentW - rw, lineY + 7, UiTheme.MUTED, false);
        } else {
            ctx.drawText(tr, UiDraw.trim(tr, hint, contentW), contentX + 1, lineY + 7, hintColor, false);
        }
    }

    // ------------------------------------------------------------------ Pro Console workspaces

    private boolean matchesTuning(String label) {
        if (tuningQuery == null || tuningQuery.isEmpty()) {
            return true;
        }
        return label != null && label.toLowerCase(Locale.ROOT).contains(tuningQuery);
    }

    private void renderOverviewPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int pad = 12;
        int y = viewTop - pageScroll[PAGE_OVERVIEW] + 4;
        PathController c = PathController.INSTANCE;
        boolean busy = c.isBusy();
        boolean paused = c.isPaused();

        // 主状态卡
        int heroH = 118;
        UiDraw.card(ctx, x, y, w, heroH);
        UiDraw.cardTitle(ctx, tr, UiIcons.VIEW, x + pad, y + 9, "控制台状态", "OVERVIEW", UiTheme.ACCENT);
        String badge = paused ? "已暂停" : (busy ? "运行中" : "待机");
        int badgeBg = paused ? UiTheme.DANGER_DIM : (busy ? UiTheme.SUCCESS_DIM : UiTheme.ACCENT_DIM);
        int badgeFg = paused ? UiTheme.DANGER : (busy ? UiTheme.SUCCESS : UiTheme.MUTED);
        int badgeW = tr.getWidth(badge) + 14;
        UiDraw.chip(ctx, tr, x + w - pad - badgeW, y + 8, badge, badgeBg, badgeFg);
        ctx.drawText(tr, UiDraw.trim(tr, busy ? c.getTaskLabel() : "等待任务目标", w - pad * 2),
                x + pad, y + 30, UiTheme.TEXT, false);
        String status = c.getStatusText();
        if (status == null || status.isEmpty()) {
            status = busy ? "准备中…" : "空闲，可从「任务」或「地图」启动寻路/挖掘/施工";
        }
        ctx.drawText(tr, UiDraw.trim(tr, status, w - pad * 2), x + pad, y + 44, UiTheme.MUTED, false);
        List<BlockPos> path = c.getCurrentPath();
        int total = path == null ? 0 : path.size();
        int idx = c.getPathIndex();
        float frac = total > 0 ? Math.min(1.0F, idx / (float) total) : 0.0F;
        UiDraw.progressBar(ctx, x + pad, y + 60, w - pad * 2, 5, frac,
                paused ? UiTheme.DANGER : UiTheme.ACCENT);
        String meta = total > 0
                ? String.format(Locale.ROOT, "PATH %d/%d  ·  NODES %,d%s", idx, total, c.getNodesExpanded(),
                c.isPartialPath() ? "  ·  PARTIAL" : "")
                : (busy ? "NODES " + c.getNodesExpanded() : "PATH -");
        ctx.drawText(tr, UiDraw.trim(tr, meta, w - pad * 2), x + pad, y + 70, UiTheme.MUTED, false);

        int by = y + 86;
        int bh = 24;
        int bx = x + pad;
        if (busy) {
            drawAccentButton(ctx, tr, "ov:pause", bx, by, 72, bh, paused ? "继续" : "暂停", mouseX, mouseY, () -> {
                boolean p = c.togglePaused();
                showNotice(p ? "任务已暂停" : "任务已继续");
            });
            bx += 78;
            drawGhostButton(ctx, tr, "ov:stop", bx, by, 64, bh, "停止", mouseX, mouseY, () -> {
                c.stop("面板停止");
                showNotice("已停止当前任务");
            });
            bx += 70;
        } else {
            drawAccentButton(ctx, tr, "ov:goto", bx, by, 78, bh, "打开任务", mouseX, mouseY,
                    () -> selectPage(taskTab = PAGE_GOTO));
            bx += 84;
        }
        if (bx + 70 <= x + w - pad) {
            drawGhostButton(ctx, tr, "ov:map", bx, by, 68, bh, "打开地图", mouseX, mouseY,
                    () -> selectPage(PAGE_MAP));
            bx += 74;
        }
        if (bx + 68 <= x + w - pad) {
            drawGhostButton(ctx, tr, "ov:tune", bx, by, 66, bh, "打开调校", mouseX, mouseY,
                    () -> selectPage(PAGE_SETTINGS));
        }
        y += heroH + 8;

        // 模块状态卡
        String[] modNames = {"寻路 Pathfinding", "实体追踪 Entities", "自动挖矿 Mining",
                "自动补给 Supply", "建筑施工 Build", "自动搭路 Bridge"};
        int[] modPages = {PAGE_GOTO, PAGE_ENTITIES, PAGE_MINING, PAGE_SUPPLY, PAGE_BUILD, PAGE_BRIDGE};
        boolean[] modActive = {
                busy && !c.isMining() && !c.isSupplying() && !c.isBuilding()
                        && (c.isFollowing() || c.isExploring() || !c.isBuilding()),
                c.isFollowing(), c.isMining(), c.isSupplying(), c.isBuilding(),
                ControlStatusHolder.isEnabled()
        };
        String[] modState = {
                modActive[0] ? (paused ? "已暂停" : "运行中") : "待机",
                modActive[1] ? (paused ? "已暂停" : "跟随中") : "待机",
                modActive[2] ? (paused ? "已暂停" : "挖掘中") : "待机",
                modActive[3] ? (paused ? "已暂停" : "补给中") : "待机",
                modActive[4] ? (paused ? "已暂停" : "施工中") : "待机",
                modActive[5] ? "AI 控制已启用" : "待机"
        };
        int cols = w >= 430 ? 2 : 1;
        int gap = 8;
        int cellW = (w - gap * (cols - 1)) / cols;
        int cellH = 56;
        for (int i = 0; i < modNames.length; i++) {
            int col = i % cols;
            int row = i / cols;
            int cx = x + col * (cellW + gap);
            int cy = y + row * (cellH + gap);
            boolean hovered = UiDraw.inRect(mouseX, mouseY, cx, cy, cellW, cellH);
            int fill = modActive[i]
                    ? UiDraw.blend(UiTheme.CARD, UiTheme.ACCENT_DIM, 0.65F)
                    : UiDraw.blend(UiTheme.CARD, UiTheme.CARD_HOVER, hovered ? 1.0F : 0.0F);
            UiDraw.card(ctx, cx, cy, cellW, cellH, fill);
            UiDraw.roundedRect(ctx, cx + 10, cy + 14, 26, 26, 6,
                    modActive[i] ? UiTheme.ACCENT : UiTheme.CARD_ALT);
            int fgIcon = modActive[i] ? UiTheme.ON_ACCENT : UiTheme.MUTED;
            UiIcons.draw(ctx, UiIcons.NAV_MODULES, cx + 16, cy + 20, 14, fgIcon);
            ctx.drawText(tr, UiDraw.trim(tr, modNames[i], cellW - 78), cx + 44, cy + 10, UiTheme.TEXT, false);
            ctx.drawText(tr, modState[i], cx + 44, cy + 24, modActive[i] ? UiTheme.ACCENT : UiTheme.MUTED, false);
            int dot = modActive[i] ? UiTheme.SUCCESS : UiTheme.BORDER_STRONG;
            UiDraw.roundedRect(ctx, cx + cellW - 18, cy + 12, 6, 6, 3, dot);
            final int target = modPages[i];
            addPageHit(cx, cy, cellW, cellH, () -> {
                pageScroll[target] = 0;
                selectPage(target);
            });
        }
        int rows = (modNames.length + cols - 1) / cols;
        y += rows * (cellH + gap) + 2;

        // 快捷开关
        List<BoolOpt> quick = List.of(
                new BoolOpt("疾跑 Sprint", () -> PathingConfig.allowSprint,
                        () -> PathingConfig.allowSprint = !PathingConfig.allowSprint),
                new BoolOpt("跑酷 Parkour", () -> PathingConfig.allowParkour,
                        () -> PathingConfig.allowParkour = !PathingConfig.allowParkour),
                new BoolOpt("自动放置 Place", () -> PathingConfig.allowPlace,
                        () -> PathingConfig.allowPlace = !PathingConfig.allowPlace),
                new BoolOpt("自动破坏 Break", () -> PathingConfig.allowBreak,
                        () -> PathingConfig.allowBreak = !PathingConfig.allowBreak),
                new BoolOpt("游泳 Swim", () -> PathingConfig.allowSwimming,
                        () -> PathingConfig.allowSwimming = !PathingConfig.allowSwimming),
                new BoolOpt("异步搜索 Async", () -> PathingConfig.useAsyncSearch,
                        () -> PathingConfig.useAsyncSearch = !PathingConfig.useAsyncSearch),
                new BoolOpt("地表寻路 Surface", () -> PathingConfig.surfaceNavigation,
                        () -> PathingConfig.surfaceNavigation = !PathingConfig.surfaceNavigation),
                new BoolOpt("踩岩浆块 Magma Walk", () -> PathingConfig.allowWalkOnMagmaBlocks,
                        () -> PathingConfig.allowWalkOnMagmaBlocks = !PathingConfig.allowWalkOnMagmaBlocks),
                new BoolOpt("神桥 GodBridge", () -> PathingConfig.allowGodBridge,
                        () -> PathingConfig.allowGodBridge = !PathingConfig.allowGodBridge),
                new BoolOpt("疾跑跳跃 Sprint Jump", () -> PathingConfig.sprintJumping,
                        () -> PathingConfig.sprintJumping = !PathingConfig.sprintJumping),
                new BoolOpt("顶头跳 Head Hit", () -> PathingConfig.headHitters,
                        () -> PathingConfig.headHitters = !PathingConfig.headHitters)
        );
        int qCols = w >= 430 ? 3 : (w >= 300 ? 2 : 1);
        int qRows = (quick.size() + qCols - 1) / qCols;
        int qH = 27 + qRows * 25 + 6;
        UiDraw.card(ctx, x, y, w, qH);
        UiDraw.cardTitle(ctx, tr, UiIcons.SETTINGS, x + pad, y + 9, "快捷开关", "QUICK TOGGLES", UiTheme.ACCENT);
        int qColW = (w - pad * 2) / qCols;
        for (int i = 0; i < quick.size(); i++) {
            BoolOpt opt = quick.get(i);
            int col = i % qCols;
            int row = i / qCols;
            int tx = x + pad + col * qColW;
            int ty = y + 27 + row * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, tx, ty, qColW - 8, 22, opt.label(), "ovq:" + i,
                    opt.get().get(), () -> {
                        opt.toggle().run();
                        PathingConfig.save();
                    });
        }
        y += qH + 8;

        // 配置摘要
        int sumH = 78;
        UiDraw.card(ctx, x, y, w, sumH);
        UiDraw.cardTitle(ctx, tr, UiIcons.TIMELINE, x + pad, y + 9, "运行参数摘要", "SUMMARY", UiTheme.ACCENT);
        String line1 = String.format(Locale.ROOT,
                "A* 权重 %.2f  ·  主超时 %dms / 失败 %dms  ·  节点上限 %d",
                PathingConfig.heuristicWeight, PathingConfig.primaryTimeoutMS,
                PathingConfig.failureTimeoutMS, PathingConfig.maxSearchNodes);
        String line2 = String.format(Locale.ROOT,
                "建筑超时 %dms  ·  最大下落 %d  ·  地图键 %s  ·  皮肤 %s",
                BuildPathingConfig.searchTimeoutMs, BuildPathingConfig.maxFallHeight,
                mapKeyLabel(), UiTheme.skin().label());
        ctx.drawText(tr, UiDraw.trim(tr, line1, w - pad * 2), x + pad, y + 29, UiTheme.TEXT, false);
        ctx.drawText(tr, UiDraw.trim(tr, line2, w - pad * 2), x + pad, y + 43, UiTheme.MUTED, false);
        String bridge = ControlStatusHolder.isEnabled()
                ? "AI 控制桥 " + (ControlStatusHolder.isRunning() ? "运行中" : "未运行") + " · " + ControlStatusHolder.getUrl()
                : "AI 控制桥未启用";
        ctx.drawText(tr, UiDraw.trim(tr, bridge, w - pad * 2), x + pad, y + 57, UiTheme.MUTED, false);
        y += sumH + 2;

        pageScrollMax[PAGE_OVERVIEW] = Math.max(0, y + pageScroll[PAGE_OVERVIEW] - viewBottom);
        pageScroll[PAGE_OVERVIEW] = clamp(pageScroll[PAGE_OVERVIEW], 0, pageScrollMax[PAGE_OVERVIEW]);
    }

    private String mapKeyLabel() {
        String key = AbridgeMapIntegration.openMapKeyDisplayName();
        return key == null || key.isEmpty() ? "未绑定" : key;
    }

    private void renderMapWorkspace(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int pad = 12;
        int y = viewTop - pageScroll[PAGE_MAP] + 4;
        int heroH = 94;
        UiDraw.card(ctx, x, y, w, heroH);
        UiDraw.cardTitle(ctx, tr, UiIcons.TERRAIN, x + pad, y + 9, "全屏地图", "FULLSCREEN MAP", UiTheme.ACCENT);
        ctx.drawText(tr, "地图服务：" + (MapSettings.available() ? "已就绪" : "未就绪（进入世界后可用）"),
                x + pad, y + 30, MapSettings.available() ? UiTheme.SUCCESS : UiTheme.WARNING, false);
        ctx.drawText(tr, UiDraw.trim(tr,
                        "当前模式 " + MapSettings.displayModeLabel() + "  ·  打开按键 " + mapKeyLabel(),
                        w - pad * 2), x + pad, y + 44, UiTheme.MUTED, false);
        drawAccentButton(ctx, tr, "map:open", x + pad, y + 62, 142, 24,
                "打开全屏地图  " + mapKeyLabel(), mouseX, mouseY, this::openAbridgeMap);
        drawGhostButton(ctx, tr, "map:center", x + pad + 150, y + 62, 112, 24,
                "玩家居中 Center", mouseX, mouseY, () -> {
                    AbridgeMapIntegration.handleMapAction(0);
                    showNotice("地图已按要求居中（地图打开时生效）");
                });
        y += heroH + 8;
        y = renderMapSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);
        pageScrollMax[PAGE_MAP] = Math.max(0, y + pageScroll[PAGE_MAP] - viewBottom);
        pageScroll[PAGE_MAP] = clamp(pageScroll[PAGE_MAP], 0, pageScrollMax[PAGE_MAP]);
    }

    private void renderBridgeTaskPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int pad = 12;
        int y = viewTop - pageScroll[PAGE_BRIDGE] + 4;
        int heroH = 76;
        UiDraw.card(ctx, x, y, w, heroH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "自动搭路状态", "AUTO BRIDGE", UiTheme.ACCENT);
        boolean enabled = ControlStatusHolder.isEnabled();
        ctx.drawText(tr, enabled
                        ? "AI 控制桥：" + (ControlStatusHolder.isRunning() ? "运行中" : "已启用 / 未运行")
                        : "AI 控制桥：未启用",
                x + pad, y + 30, enabled ? UiTheme.SUCCESS : UiTheme.MUTED, false);
        String url = ControlStatusHolder.getUrl();
        ctx.drawText(tr, UiDraw.trim(tr, url.isEmpty() ? "自动搭路模式由下方开关与启动方式控制" : url, w - pad * 2),
                x + pad, y + 44, UiTheme.MUTED, false);
        ctx.drawText(tr, "F6 / 配置面板可调整启动姿态、贴边速度与接管超时", x + pad, y + 57, UiTheme.MUTED, false);
        y += heroH + 8;
        y = renderBridgeSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);
        pageScrollMax[PAGE_BRIDGE] = Math.max(0, y + pageScroll[PAGE_BRIDGE] - viewBottom);
        pageScroll[PAGE_BRIDGE] = clamp(pageScroll[PAGE_BRIDGE], 0, pageScrollMax[PAGE_BRIDGE]);
    }

    private int renderTuningToggleCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                       int x, int y, int w, int pad, String title, String en,
                                       List<BoolOpt> options, String keyPrefix) {
        List<BoolOpt> filtered = new ArrayList<>();
        for (BoolOpt opt : options) {
            if (matchesTuning(opt.label())) {
                filtered.add(opt);
            }
        }
        if (filtered.isEmpty()) {
            return y;
        }
        int cols = w >= 430 ? 2 : 1;
        int rows = (filtered.size() + cols - 1) / cols;
        int cardH = 28 + rows * 24 + 8;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.SETTINGS, x + pad, y + 9, title, en, UiTheme.ACCENT);
        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < filtered.size(); i++) {
            BoolOpt opt = filtered.get(i);
            int col = i % cols;
            int row = i / cols;
            int cx = x + pad + col * colW;
            int cy = y + 28 + row * 24;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 8, 22, opt.label(),
                    keyPrefix + i, opt.get().get(), () -> {
                        opt.toggle().run();
                        PathingConfig.save();
                    });
        }
        return y + cardH + 8;
    }

    private int renderTuningSliderCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                       int x, int y, int w, int pad, String title, String en,
                                       List<SliderOpt> options, String keyPrefix) {
        List<SliderOpt> filtered = new ArrayList<>();
        for (SliderOpt opt : options) {
            if (matchesTuning(opt.label())) {
                filtered.add(opt);
            }
        }
        if (filtered.isEmpty()) {
            return y;
        }
        int innerW = w - pad * 2;
        int cardH = 28;
        for (SliderOpt opt : filtered) {
            cardH += sliderRowHeight(tr, innerW, opt);
        }
        cardH += 8;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.MEASURE, x + pad, y + 9, title, en, UiTheme.ACCENT);
        int ry = y + 28;
        for (int i = 0; i < filtered.size(); i++) {
            ry += drawSliderOption(ctx, tr, mouseX, mouseY, x, ry, w, pad, innerW,
                    filtered.get(i), keyPrefix + i);
        }
        return y + cardH + 8;
    }

    private int renderTuningNumCard(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                    int x, int y, int w, int pad, String title, String en,
                                    List<NumOpt> options, String keyPrefix) {
        List<NumOpt> filtered = new ArrayList<>();
        for (NumOpt opt : options) {
            if (matchesTuning(opt.label())) {
                filtered.add(opt);
            }
        }
        if (filtered.isEmpty()) {
            return y;
        }
        int cardH = 28 + filtered.size() * 26 + 6;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.MEASURE, x + pad, y + 9, title, en, UiTheme.ACCENT);
        for (int i = 0; i < filtered.size(); i++) {
            NumOpt opt = filtered.get(i);
            int ry = y + 29 + i * 26;
            ctx.drawText(tr, UiDraw.trim(tr, opt.label(), w - pad * 2 - 138), x + pad, ry + 5, UiTheme.TEXT, false);
            double val = opt.get().get();
            String vs = opt.integer() ? String.format(Locale.ROOT, "%d", Math.round(val))
                    : String.format(Locale.ROOT, "%.1f", val);
            int pw = 22;
            int vx = x + w - pad - pw * 2 - 4;
            int valueW = 56;
            int valueX = vx - valueW - 4;
            UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 5, UiTheme.CARD_ALT);
            UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 5, UiTheme.BORDER);
            int vw = tr.getWidth(vs);
            ctx.drawText(tr, vs, valueX + (valueW - vw) / 2, ry + 6, UiTheme.ACCENT, false);
            drawMiniStep(ctx, tr, keyPrefix + "-" + i, vx, ry, pw, 21, "−", mouseX, mouseY,
                    () -> adjustNum(opt, -opt.step()));
            drawMiniStep(ctx, tr, keyPrefix + "+" + i, vx + pw + 4, ry, pw, 21, "+", mouseX, mouseY,
                    () -> adjustNum(opt, opt.step()));
        }
        return y + cardH + 8;
    }

    private int renderSkinSettings(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                   int x, int y, int w, int pad) {
        List<UiTheme.Skin> skins = new ArrayList<>();
        for (UiTheme.Skin skin : UiTheme.Skin.values()) {
            if (matchesTuning(skin.label() + " " + skin.english())) {
                skins.add(skin);
            }
        }
        if (skins.isEmpty()) {
            return y;
        }
        int cols = w >= 430 ? 3 : 1;
        int rows = (skins.size() + cols - 1) / cols;
        int cellH = 50;
        int cardH = 28 + rows * (cellH + 8) + 4;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.VIEW, x + pad, y + 9, "界面皮肤", "APPEARANCE SKIN", UiTheme.ACCENT);
        int gap = 8;
        int cellW = (w - pad * 2 - gap * (cols - 1)) / cols;
        for (int i = 0; i < skins.size(); i++) {
            UiTheme.Skin skin = skins.get(i);
            int col = i % cols;
            int row = i / cols;
            int cx = x + pad + col * (cellW + gap);
            int cy = y + 28 + row * (cellH + 8);
            boolean active = UiTheme.skin() == skin;
            boolean hovered = UiDraw.inRect(mouseX, mouseY, cx, cy, cellW, cellH);
            int fill = active ? UiTheme.ACCENT_DIM
                    : UiDraw.blend(UiTheme.CARD_ALT, UiTheme.CARD_HOVER, hovered ? 1.0F : 0.0F);
            UiDraw.roundedRect(ctx, cx, cy, cellW, cellH, 6, active ? UiTheme.ACCENT : UiTheme.BORDER);
            UiDraw.roundedRect(ctx, cx + 1, cy + 1, cellW - 2, cellH - 2, 5, fill);
            ctx.drawText(tr, skin.label(), cx + 10, cy + 9, active ? UiTheme.ACCENT : UiTheme.TEXT, false);
            UiDraw.drawTextScaled(ctx, tr, skin.english(), cx + 10, cy + 24, 0.72F, UiTheme.MUTED);
            if (active) {
                UiDraw.chip(ctx, tr, cx + cellW - 54, cy + 7, "当前", UiTheme.ACCENT, UiTheme.ON_ACCENT);
            }
            addPageHit(cx, cy, cellW, cellH, () -> {
                PathingConfig.uiSkin = skin.id();
                UiTheme.applySkin(skin);
                PathingConfig.save();
                showNotice("界面皮肤已切换：" + skin.label() + " " + skin.english());
            });
        }
        return y + cardH + 8;
    }

    private void renderTuningPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int pad = 12;
        int scroll = pageScroll[PAGE_SETTINGS];
        int y = viewTop - scroll + 4;

        if (tuningTab == 2) {
            int bottom = buildPage.renderConfig(this, ctx, tr, mouseX, mouseY, x, w, pad, viewTop, scroll);
            pageScrollMax[PAGE_SETTINGS] = Math.max(0, bottom + scroll - viewBottom);
            pageScroll[PAGE_SETTINGS] = clamp(scroll, 0, pageScrollMax[PAGE_SETTINGS]);
            return;
        }

        if (tuningTab == 0) {
            List<BoolOpt> movement = List.of(
                    new BoolOpt("允许斜向移动 (Diagonal)", () -> PathingConfig.allowDiagonal,
                            () -> PathingConfig.allowDiagonal = !PathingConfig.allowDiagonal),
                    new BoolOpt("斜向升降移动 (Diagonal Vertical)", () -> PathingConfig.allowDiagonalVertical,
                            () -> PathingConfig.allowDiagonalVertical = !PathingConfig.allowDiagonalVertical),
                    new BoolOpt("自动放置 (Place)", () -> PathingConfig.allowPlace,
                            () -> PathingConfig.allowPlace = !PathingConfig.allowPlace),
                    new BoolOpt("自动破坏 (Break)", () -> PathingConfig.allowBreak,
                            () -> PathingConfig.allowBreak = !PathingConfig.allowBreak),
                    new BoolOpt("允许向下 (Downward)", () -> PathingConfig.allowDownward,
                            () -> PathingConfig.allowDownward = !PathingConfig.allowDownward),
                    new BoolOpt("自动开门 (Doors)", () -> PathingConfig.allowOpenDoors,
                            () -> PathingConfig.allowOpenDoors = !PathingConfig.allowOpenDoors),
                    new BoolOpt("允许跑酷 (Parkour)", () -> PathingConfig.allowParkour,
                            () -> PathingConfig.allowParkour = !PathingConfig.allowParkour),
                    new BoolOpt("上升跑酷 (Parkour Ascend)", () -> PathingConfig.allowParkourAscend,
                            () -> PathingConfig.allowParkourAscend = !PathingConfig.allowParkourAscend),
                    new BoolOpt("允许疾跑 (Sprint)", () -> PathingConfig.allowSprint,
                            () -> PathingConfig.allowSprint = !PathingConfig.allowSprint),
                    new BoolOpt("允许攀爬 (Climb)", () -> PathingConfig.allowClimb,
                            () -> PathingConfig.allowClimb = !PathingConfig.allowClimb),
                    new BoolOpt("允许游泳 (Swimming)", () -> PathingConfig.allowSwimming,
                            () -> PathingConfig.allowSwimming = !PathingConfig.allowSwimming),
                    new BoolOpt("水中游泳疾跑 (Swim Sprint)", () -> PathingConfig.allowSwimSprint,
                            () -> PathingConfig.allowSwimSprint = !PathingConfig.allowSwimSprint),
                    new BoolOpt("落地水桶 (Water Bucket Fall)", () -> PathingConfig.allowWaterBucketFall,
                            () -> PathingConfig.allowWaterBucketFall = !PathingConfig.allowWaterBucketFall),
                    new BoolOpt("流体源放置 (Fluid Source Place)", () -> PathingConfig.allowPlaceInFluidsSource,
                            () -> PathingConfig.allowPlaceInFluidsSource = !PathingConfig.allowPlaceInFluidsSource),
                    new BoolOpt("流动流体放置 (Fluid Flow Place)", () -> PathingConfig.allowPlaceInFluidsFlow,
                            () -> PathingConfig.allowPlaceInFluidsFlow = !PathingConfig.allowPlaceInFluidsFlow),
                    new BoolOpt("踩岩浆块 (Magma Walk)", () -> PathingConfig.allowWalkOnMagmaBlocks,
                            () -> PathingConfig.allowWalkOnMagmaBlocks = !PathingConfig.allowWalkOnMagmaBlocks),
                    new BoolOpt("神桥 (GodBridge)", () -> PathingConfig.allowGodBridge,
                            () -> PathingConfig.allowGodBridge = !PathingConfig.allowGodBridge),
                    new BoolOpt("疾跑跳跃模拟 (Sprint Jump)", () -> PathingConfig.sprintJumping,
                            () -> PathingConfig.sprintJumping = !PathingConfig.sprintJumping),
                    new BoolOpt("疾跑跳跃斜向 (Sprint Jump Diagonal)", () -> PathingConfig.sprintJumpDiagonals,
                            () -> PathingConfig.sprintJumpDiagonals = !PathingConfig.sprintJumpDiagonals),
                    new BoolOpt("顶头跳 (Head Hit)", () -> PathingConfig.headHitters,
                            () -> PathingConfig.headHitters = !PathingConfig.headHitters),
                    new BoolOpt("顶头跳斜向 (Head Hit Diagonal)", () -> PathingConfig.headHittersDiagonal,
                            () -> PathingConfig.headHittersDiagonal = !PathingConfig.headHittersDiagonal)
            );
            y = renderTuningToggleCard(ctx, tr, mouseX, mouseY, x, y, w, pad,
                    "移动与特性", "MOVEMENT FEATURES", movement, "tune-move:");
            if (tuningQuery.isEmpty()) {
                int noteH = 42;
                UiDraw.card(ctx, x, y, w, noteH);
                ctx.drawText(tr, UiDraw.trim(tr,
                                "开关修改即时生效并写入 autobridge_pathing.properties；稀有/实验特性默认关闭。",
                                w - pad * 2),
                        x + pad, y + 12, UiTheme.MUTED, false);
                ctx.drawText(tr, UiDraw.trim(tr,
                                "GodBridge / Sprint Jump / Head Hit 属于高级移动模型，建议先在小范围测试后启用。",
                                w - pad * 2),
                        x + pad, y + 25, UiTheme.MUTED, false);
                y += noteH + 8;
            }
        } else if (tuningTab == 1) {
            List<BoolOpt> searchToggles = List.of(
                    new BoolOpt("A* 走廊裁剪 (Corridor Pruning)", () -> PathingConfig.corridorPruning,
                            () -> PathingConfig.corridorPruning = !PathingConfig.corridorPruning),
                    new BoolOpt("异步快照搜索 (Async Search)", () -> PathingConfig.useAsyncSearch,
                            () -> PathingConfig.useAsyncSearch = !PathingConfig.useAsyncSearch),
                    new BoolOpt("地表寻路 (Surface Navigation)", () -> PathingConfig.surfaceNavigation,
                            () -> PathingConfig.surfaceNavigation = !PathingConfig.surfaceNavigation)
            );
            y = renderTuningToggleCard(ctx, tr, mouseX, mouseY, x, y, w, pad,
                    "搜索行为", "SEARCH BEHAVIOR", searchToggles, "tune-search:");
            List<SliderOpt> sliders = List.of(
                    new SliderOpt("寻路 A* 权重 (Heuristic Weight) 1.0–4.0", PathingConfig.MIN_HEURISTIC_WEIGHT,
                            PathingConfig.MAX_HEURISTIC_WEIGHT, 0.1D, false,
                            () -> PathingConfig.heuristicWeight,
                            v -> PathingConfig.heuristicWeight = v, PathingConfig::save),
                    new SliderOpt("破坏附加惩罚 (Break Penalty) 0–40", PathingConfig.MIN_BREAK_PENALTY,
                            PathingConfig.MAX_BREAK_PENALTY, 1.0D, true,
                            () -> PathingConfig.breakBlockAdditionalPenalty,
                            v -> PathingConfig.breakBlockAdditionalPenalty = Math.round(v), PathingConfig::save),
                    new SliderOpt("跳跃惩罚 (Jump Penalty) 0–20", PathingConfig.MIN_JUMP_PENALTY,
                            PathingConfig.MAX_JUMP_PENALTY, 0.5D, false,
                            () -> PathingConfig.jumpPenalty,
                            v -> PathingConfig.jumpPenalty = v, PathingConfig::save),
                    new SliderOpt("水陆切换惩罚 (Water Penalty) 0–40", PathingConfig.MIN_WATER_TRANSITION_PENALTY,
                            PathingConfig.MAX_WATER_TRANSITION_PENALTY, 1.0D, true,
                            () -> PathingConfig.waterTransitionPenalty,
                            v -> PathingConfig.waterTransitionPenalty = Math.round(v), PathingConfig::save)
            );
            y = renderTuningSliderCard(ctx, tr, mouseX, mouseY, x, y, w, pad,
                    "A* 动态权重与偏好", "A* WEIGHTING", sliders, "tune-slider:");
            List<NumOpt> nums = List.of(
                    new NumOpt("跑酷权重 (Parkour Weight)", 0, 10, 1, true,
                            () -> (double) PathingConfig.parkourWeight,
                            v -> PathingConfig.parkourWeight = (int) Math.round(v)),
                    new NumOpt("放置权重 (Place Weight)", 0, 10, 1, true,
                            () -> (double) PathingConfig.placeWeight,
                            v -> PathingConfig.placeWeight = (int) Math.round(v)),
                    new NumOpt("跑酷落点权重 (Parkour Place Weight)", 0, 10, 1, true,
                            () -> (double) PathingConfig.parkourPlaceWeight,
                            v -> {
                                PathingConfig.parkourPlaceWeight = (int) Math.round(v);
                                PathingConfig.allowParkourPlace = PathingConfig.parkourPlaceWeight > 0;
                            }),
                    new NumOpt("最大下落高度 (Max Fall)", 0, 10, 1, true,
                            () -> (double) PathingConfig.maxFallHeight,
                            v -> PathingConfig.maxFallHeight = (int) Math.round(v)),
                    new NumOpt("水桶下落高度 (Bucket Fall)", 0, 64, 1, true,
                            () -> (double) PathingConfig.maxFallHeightBucket,
                            v -> PathingConfig.maxFallHeightBucket = (int) Math.round(v)),
                    new NumOpt("A* 节点上限 (Max Nodes)", 1000, 100000, 5000, true,
                            () -> (double) PathingConfig.maxSearchNodes,
                            v -> PathingConfig.maxSearchNodes = (int) Math.round(v)),
                    new NumOpt("搜索切片预算 (Slice ms)", 0.5, 10.0, 0.5, false,
                            () -> PathingConfig.searchBudgetMs, v -> PathingConfig.searchBudgetMs = v),
                    new NumOpt("主超时 (Primary Timeout ms)", PathingConfig.MIN_PRIMARY_TIMEOUT_MS,
                            PathingConfig.MAX_PRIMARY_TIMEOUT_MS, 50, true,
                            () -> (double) PathingConfig.primaryTimeoutMS,
                            v -> PathingConfig.primaryTimeoutMS = Math.round(v)),
                    new NumOpt("失败超时 (Failure Timeout ms)", PathingConfig.MIN_FAILURE_TIMEOUT_MS,
                            PathingConfig.MAX_FAILURE_TIMEOUT_MS, 100, true,
                            () -> (double) PathingConfig.failureTimeoutMS,
                            v -> PathingConfig.failureTimeoutMS = Math.round(v)),
                    new NumOpt("预规划主超时 (Plan Ahead Primary ms)", PathingConfig.MIN_PLAN_AHEAD_PRIMARY_TIMEOUT_MS,
                            PathingConfig.MAX_PLAN_AHEAD_PRIMARY_TIMEOUT_MS, 100, true,
                            () -> (double) PathingConfig.planAheadPrimaryTimeoutMS,
                            v -> PathingConfig.planAheadPrimaryTimeoutMS = Math.round(v)),
                    new NumOpt("预规划失败超时 (Plan Ahead Failure ms)", PathingConfig.MIN_PLAN_AHEAD_FAILURE_TIMEOUT_MS,
                            PathingConfig.MAX_PLAN_AHEAD_FAILURE_TIMEOUT_MS, 500, true,
                            () -> (double) PathingConfig.planAheadFailureTimeoutMS,
                            v -> PathingConfig.planAheadFailureTimeoutMS = Math.round(v)),
                    new NumOpt("边界抓取上限 (Chunk Border Fetch)", PathingConfig.MIN_CHUNK_BORDER_FETCH,
                            PathingConfig.MAX_CHUNK_BORDER_FETCH, 1, true,
                            () -> (double) PathingConfig.pathingMaxChunkBorderFetch,
                            v -> PathingConfig.pathingMaxChunkBorderFetch = (int) Math.round(v)),
                    new NumOpt("跟随半径 (Follow Radius)", 1.0, 16.0, 1.0, false,
                            () -> PathingConfig.followRadius, v -> PathingConfig.followRadius = v),
                    new NumOpt("跟随重规划冷却 (Replan Ticks)", 2, 60, 2, true,
                            () -> (double) PathingConfig.followReplanCooldownTicks,
                            v -> PathingConfig.followReplanCooldownTicks = (int) Math.round(v)),
                    new NumOpt("卡住判定 (Stuck Ticks)", 10, 200, 5, true,
                            () -> (double) PathingConfig.stuckTicks,
                            v -> PathingConfig.stuckTicks = (int) Math.round(v)),
                    new NumOpt("转向加速度上限 (Yaw Accel)", PathingConfig.MIN_SMOOTH_ACCEL,
                            PathingConfig.MAX_SMOOTH_ACCEL, 500, true,
                            () -> PathingConfig.smoothYawAccelMax, v -> PathingConfig.smoothYawAccelMax = v),
                    new NumOpt("俯仰加速度上限 (Pitch Accel)", PathingConfig.MIN_SMOOTH_ACCEL,
                            PathingConfig.MAX_SMOOTH_ACCEL, 500, true,
                            () -> PathingConfig.smoothPitchAccelMax, v -> PathingConfig.smoothPitchAccelMax = v)
            );
            y = renderTuningNumCard(ctx, tr, mouseX, mouseY, x, y, w, pad,
                    "数值与超时", "VALUES & TIMEOUTS", nums, "tune-num:");
        } else if (tuningTab == 3) {
            int linkH = 68;
            UiDraw.card(ctx, x, y, w, linkH);
            UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "自动化任务入口", "AUTOMATION", UiTheme.ACCENT);
            drawGhostButton(ctx, tr, "tune:auto-mining", x + pad, y + 30, Math.min(86, (w - pad * 2 - 12) / 3), 24,
                    "自动挖矿", mouseX, mouseY, () -> selectPage(PAGE_MINING));
            drawGhostButton(ctx, tr, "tune:auto-supply", x + pad + 92, y + 30, Math.min(86, (w - pad * 2 - 12) / 3), 24,
                    "自动补给", mouseX, mouseY, () -> selectPage(PAGE_SUPPLY));
            drawGhostButton(ctx, tr, "tune:auto-build", x + pad + 184, y + 30, Math.min(86, (w - pad * 2 - 12) / 3), 24,
                    "建筑施工", mouseX, mouseY, () -> selectPage(PAGE_BUILD));
            y += linkH + 8;
            y = renderEatSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);
        } else {
            y = renderSkinSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);
            List<BoolOpt> uiToggles = List.of(
                    new BoolOpt("显示寻路 HUD (HUD)", () -> PathingConfig.showHud,
                            () -> PathingConfig.showHud = !PathingConfig.showHud),
                    new BoolOpt("调试路径规划 (Debug Plan)", () -> PathingConfig.debugPathPlan,
                            () -> PathingConfig.debugPathPlan = !PathingConfig.debugPathPlan),
                    new BoolOpt("记录移动计时 (Path Timing)", () -> PathingConfig.recordMovementTimings,
                            () -> PathingConfig.recordMovementTimings = !PathingConfig.recordMovementTimings)
            );
            y = renderTuningToggleCard(ctx, tr, mouseX, mouseY, x, y, w, pad,
                    "HUD 与诊断", "HUD & DIAGNOSTICS", uiToggles, "tune-ui:");
            y = renderVisualSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);
        }

        pageScrollMax[PAGE_SETTINGS] = Math.max(0, y + scroll - viewBottom);
        pageScroll[PAGE_SETTINGS] = clamp(scroll, 0, pageScrollMax[PAGE_SETTINGS]);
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
        int badgeBg = paused ? UiTheme.DANGER_DIM : (busy ? UiTheme.SUCCESS_DIM : UiTheme.ACCENT_DIM);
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
                new BoolOpt("水中游泳疾跑", () -> PathingConfig.allowSwimSprint, () -> PathingConfig.allowSwimSprint = !PathingConfig.allowSwimSprint),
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
        BlockPos pos = MoveGeometry.pathPos(client.world, p);
        xField.setText(Integer.toString(pos.getX()));
        yField.setText(Integer.toString(pos.getY()));
        zField.setText(Integer.toString(pos.getZ()));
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
            int fg = sel ? UiTheme.ON_ACCENT : UiDraw.blend(UiTheme.MUTED, UiTheme.ACCENT, hov);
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
                        hp > 0.5F ? UiTheme.SUCCESS : (hp > 0.25F ? UiTheme.WARNING : UiTheme.DANGER));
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
                    UiDraw.blend(UiTheme.ACCENT, UiTheme.ACCENT_HOVER, fh), UiTheme.ON_ACCENT, false,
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
            selectPage(PAGE_GOTO);
        });
        drawGhostButton(ctx, tr, "cam:goto", x + pad + 108, y + 30, 88, 24, "打开寻路", mouseX, mouseY,
                () -> selectPage(PAGE_GOTO));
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
                    f.available() ? UiTheme.ON_ACCENT : UiTheme.MUTED);
            ctx.drawText(tr, f.title(), x + pad + 36, y + 12, UiTheme.TEXT, false);
            ctx.drawText(tr, UiDraw.trim(tr, f.subtitle(), w - pad * 2 - 120), x + pad + 36, y + 26, UiTheme.MUTED, false);
            int badgeW = tr.getWidth(f.status()) + 14;
            int badgeX = x + w - pad - badgeW;
            UiDraw.chip(ctx, tr, badgeX, y + 9, f.status(),
                    f.available() ? UiTheme.SUCCESS_DIM : UiTheme.ACCENT_DIM,
                    f.available() ? UiTheme.SUCCESS : UiTheme.MUTED);
            if (f.available()) {
                String openLabel = "explore".equals(f.id()) ? "开始" : "打开";
                drawGhostButton(ctx, tr, "mod:open:" + f.id(), badgeX - 58, y + 28, 54, 20, openLabel, mouseX, mouseY,
                        () -> triggerModuleFeature(f.id()));
                addPageHit(x, y, w, cardH, () -> triggerModuleFeature(f.id()));
            }
            y += cardH + 8;
        }
        pageScrollMax[PAGE_MODULES] = Math.max(0, y + pageScroll[PAGE_MODULES] - viewBottom);
        pageScroll[PAGE_MODULES] = clamp(pageScroll[PAGE_MODULES], 0, pageScrollMax[PAGE_MODULES]);
    }

    /** 独立的「区域挖掘」页：矿种多选/自由组合、全部方块模式、范围设置与启动。 */
    private void renderMiningPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int x = contentX;
        int w = contentW;
        int pad = 12;
        int y = viewTop - pageScroll[PAGE_MINING] + 4;
        int innerW = w - pad * 2;
        PathController controller = PathController.INSTANCE;
        boolean running = controller.isMining();
        boolean allMode = MineConfig.mode == MineFilter.Mode.ALL;
        MineOre[] ores = MineOre.values();
        int cols = innerW >= 430 ? 4 : (innerW >= 250 ? 3 : 2);
        int rows = (ores.length + cols - 1) / cols;
        int chipH = 32;
        int gap = 6;
        int oreCardH = 28 + 27 + rows * (chipH + gap) + 28 + 14 + 6;
        UiDraw.card(ctx, x, y, w, oreCardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.MEASURE, x + pad, y + 9, "挖掘目标");
        int ry = y + 28;

        drawToggleCell(ctx, tr, mouseX, mouseY, x + pad, ry, innerW, 22,
                "全部方块模式（不按矿种筛选，石头/泥土等也挖）", "mine:allmode", allMode, () -> {
                    MineConfig.toggleAllBlocksMode();
                    showNotice(MineConfig.mode == MineFilter.Mode.ALL ? "已切换：全部方块模式" : "已切换：按所选矿种挖掘");
                });
        ry += 27;

        int colW = Math.max(70, (innerW - gap * (cols - 1)) / cols);
        for (int i = 0; i < ores.length; i++) {
            MineOre ore = ores[i];
            boolean selected = MineConfig.selectedOres.contains(ore) && !allMode;
            int cx = x + pad + (i % cols) * (colW + gap);
            int cy = ry + (i / cols) * (chipH + gap);
            boolean hovered = UiDraw.inRect(mouseX, mouseY, cx, cy, colW, chipH);
            float hov = anim.update("mineore:" + ore.id(), hovered ? 1.0F : 0.0F);
            int baseFill = selected ? UiTheme.ACCENT_DIM : UiTheme.CARD_ALT;
            int fill = UiDraw.blend(baseFill, UiTheme.ACCENT, hov * (selected ? 0.2F : 0.12F));
            int border = selected ? UiTheme.ACCENT
                    : UiDraw.blend(UiTheme.BORDER, UiTheme.BORDER_STRONG, hov);
            UiDraw.roundedRect(ctx, cx, cy, colW, chipH, 7, border);
            UiDraw.roundedRect(ctx, cx + 1, cy + 1, colW - 2, chipH - 2, 6, fill);
            ctx.drawItem(new ItemStack(ore.icon()), cx + 7, cy + 8);
            String label = UiDraw.trim(tr, ore.label(), Math.max(20, colW - 34));
            int fg = selected ? UiTheme.ACCENT : (allMode ? UiTheme.MUTED : UiTheme.TEXT);
            ctx.drawText(tr, label, cx + 26, cy + (chipH - 8) / 2, fg, false);
            addPageHit(cx, cy, colW, chipH, () -> {
                if (MineConfig.mode == MineFilter.Mode.ALL) {
                    MineConfig.setMode(MineFilter.Mode.ORES);
                    MineConfig.selectOnlyOre(ore);
                    showNotice("已切回矿石模式，仅选中：" + ore.label());
                } else {
                    MineConfig.toggleOre(ore);
                }
            });
        }
        ry += rows * (chipH + gap);

        drawGhostButton(ctx, tr, "mine:oresall", x + pad, ry, 76, 22, "全选矿种", mouseX, mouseY, () -> {
            MineConfig.setMode(MineFilter.Mode.ORES);
            MineConfig.selectAllOres();
            showNotice("已选中全部矿种");
        });
        drawGhostButton(ctx, tr, "mine:oreclear", x + pad + 82, ry, 56, 22, "清空", mouseX, mouseY, () -> {
            MineConfig.clearOres();
            showNotice("已清空矿种选择");
        });
        String selInfo = allMode ? "当前：全部方块模式"
                : "已选 " + MineConfig.selectedOres.size() + "/" + ores.length + " 种矿";
        ctx.drawText(tr, UiDraw.trim(tr, selInfo, Math.max(30, innerW - 150)),
                x + pad + 148, ry + 7, allMode ? UiTheme.ACCENT : UiTheme.MUTED, false);
        ry += 22 + 6;
        String hint = allMode
                ? "全部方块模式会挖范围内所有可挖方块；点任意矿种可切回矿石模式并单独选中它。"
                : "点矿种可单选/多选自由组合，再点一次取消；也可用下方按钮全选或清空。";
        ctx.drawText(tr, UiDraw.trim(tr, hint, innerW), x + pad, ry, UiTheme.MUTED, false);

        int rangeY = y + oreCardH + 8;
        NumOpt[] nums = {
                new NumOpt("水平半径（格）", MineConfig.MIN_RADIUS, MineConfig.MAX_RADIUS, 2, true,
                        () -> (double) MineConfig.radius,
                        v -> {
                            MineConfig.radius = (int) Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("目标刷新间隔（tick）", MineConfig.MIN_GOAL_UPDATE_INTERVAL,
                        MineConfig.MAX_GOAL_UPDATE_INTERVAL, 1, true,
                        () -> (double) MineConfig.mineGoalUpdateInterval,
                        v -> {
                            MineConfig.mineGoalUpdateInterval = (int) Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("最大矿点数", MineConfig.MIN_MAX_ORE_LOCATIONS,
                        MineConfig.MAX_MAX_ORE_LOCATIONS, 8, true,
                        () -> (double) MineConfig.mineMaxOreLocationsCount,
                        v -> {
                            MineConfig.mineMaxOreLocationsCount = (int) Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("掉落物停留（毫秒）", MineConfig.MIN_DROP_LOITER_MS,
                        MineConfig.MAX_DROP_LOITER_MS, 250, true,
                        () -> (double) MineConfig.mineDropLoiterDurationMs,
                        v -> {
                            MineConfig.mineDropLoiterDurationMs = Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("暴露检测半径", MineConfig.MIN_EXPOSED_RADIUS,
                        MineConfig.MAX_EXPOSED_RADIUS, 1, true,
                        () -> (double) MineConfig.allowOnlyExposedOresDistance,
                        v -> {
                            MineConfig.allowOnlyExposedOresDistance = (int) Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("挖矿最低 Y 偏移（相对世界底）", 0, 384, 8, true,
                        () -> (double) MineConfig.minYLevelWhileMining,
                        v -> {
                            MineConfig.minYLevelWhileMining = (int) Math.round(v);
                            MineConfig.save();
                        }),
                new NumOpt("挖矿最高 Y", -64, 2031, 16, true,
                        () -> (double) MineConfig.maxYLevelWhileMining,
                        v -> {
                            MineConfig.maxYLevelWhileMining = (int) Math.round(v);
                            MineConfig.save();
                        })
        };
        BoolOpt[] bools = {
                new BoolOpt("自动拾取掉落物", () -> MineConfig.collectDrops, () -> {
                    MineConfig.collectDrops = !MineConfig.collectDrops;
                    MineConfig.save();
                }),
                new BoolOpt("寻路失败时拉黑最近矿点继续", () -> MineConfig.blacklistClosestOnFailure, () -> {
                    MineConfig.blacklistClosestOnFailure = !MineConfig.blacklistClosestOnFailure;
                    MineConfig.save();
                }),
                new BoolOpt("扫描并拾取掉落物实体", () -> MineConfig.mineScanDroppedItems, () -> {
                    MineConfig.mineScanDroppedItems = !MineConfig.mineScanDroppedItems;
                    MineConfig.save();
                }),
                new BoolOpt("只挖暴露的矿石", () -> MineConfig.allowOnlyExposedOres, () -> {
                    MineConfig.allowOnlyExposedOres = !MineConfig.allowOnlyExposedOres;
                    MineConfig.save();
                }),
                new BoolOpt("合并竖向矿脉目标", () -> MineConfig.forceInternalMining, () -> {
                    MineConfig.forceInternalMining = !MineConfig.forceInternalMining;
                    MineConfig.save();
                }),
                new BoolOpt("空气也视作内部矿目标", () -> MineConfig.internalMiningAirException, () -> {
                    MineConfig.internalMiningAirException = !MineConfig.internalMiningAirException;
                    MineConfig.save();
                }),
                new BoolOpt("挖矿寻路允许疾跑", () -> MineConfig.allowSprint, () -> {
                    MineConfig.allowSprint = !MineConfig.allowSprint;
                    MineConfig.save();
                }),
                new BoolOpt("挖矿寻路允许水中游泳疾跑", () -> MineConfig.allowSwimSprint, () -> {
                    MineConfig.allowSwimSprint = !MineConfig.allowSwimSprint;
                    MineConfig.save();
                })
        };
        SliderOpt mineWeightOpt = new SliderOpt("挖矿 A* 权重（1.0–10.0，建议 1.5–2.5）",
                MineConfig.MIN_SEARCH_WEIGHT, MineConfig.MAX_SEARCH_WEIGHT, 0.5D, false,
                () -> MineConfig.miningSearchWeight,
                v -> MineConfig.miningSearchWeight = v, MineConfig::save);
        SliderOpt mineBreakOpt = new SliderOpt("挖矿破块额外惩罚（0–40 tick/格，独立）",
                MineConfig.MIN_BREAK_PENALTY, MineConfig.MAX_BREAK_PENALTY, 1.0D, true,
                () -> MineConfig.breakBlockAdditionalPenalty,
                v -> MineConfig.breakBlockAdditionalPenalty = Math.round(v), MineConfig::save);
        int mineWeightRowH = sliderRowHeight(tr, innerW, mineWeightOpt);
        int mineBreakRowH = sliderRowHeight(tr, innerW, mineBreakOpt);
        int rangeH = 28 + nums.length * 27 + mineWeightRowH + mineBreakRowH + bools.length * 27 + 15 + 23 + 12;
        UiDraw.card(ctx, x, rangeY, w, rangeH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, rangeY + 9, "挖掘范围与启动");
        int ry2 = rangeY + 28;
        for (int i = 0; i < nums.length; i++) {
            NumOpt opt = nums[i];
            int rowY = ry2 + i * 27;
            ctx.drawText(tr, UiDraw.trim(tr, opt.label(), innerW - 138), x + pad, rowY + 5, UiTheme.TEXT, false);
            double rawValue = opt.get().get();
            String vs = opt.integer() ? String.format(Locale.ROOT, "%d", Math.round(rawValue))
                    : String.format(Locale.ROOT, "%.1f", rawValue);
            int pw = 22;
            int vx = x + w - pad - pw * 2 - 4;
            int valueW = 56;
            int valueX = vx - valueW - 4;
            UiDraw.roundedRect(ctx, valueX, rowY, valueW, 21, 6, UiTheme.CARD_ALT);
            UiDraw.roundedRect(ctx, valueX, rowY, valueW, 21, 6, UiTheme.BORDER);
            int vw = tr.getWidth(vs);
            ctx.drawText(tr, vs, valueX + (valueW - vw) / 2, rowY + 6, UiTheme.ACCENT, false);
            drawMiniStep(ctx, tr, "mine-num-:" + i, vx, rowY, pw, 21, "−", mouseX, mouseY,
                    () -> adjustMineNum(opt, -opt.step()));
            drawMiniStep(ctx, tr, "mine-num+:" + i, vx + pw + 4, rowY, pw, 21, "+", mouseX, mouseY,
                    () -> adjustMineNum(opt, opt.step()));
        }
        ry2 += nums.length * 27;
        ry2 += drawSliderOption(ctx, tr, mouseX, mouseY, x, ry2, w, pad, innerW, mineWeightOpt, "mine:slider:weight");
        ry2 += drawSliderOption(ctx, tr, mouseX, mouseY, x, ry2, w, pad, innerW, mineBreakOpt, "mine:slider:break");
        for (int i = 0; i < bools.length; i++) {
            BoolOpt opt = bools[i];
            drawToggleCell(ctx, tr, mouseX, mouseY, x + pad, ry2, innerW, 22,
                    opt.label(), "mine:bool:" + i, opt.get().get(), opt.toggle());
            ry2 += 27;
        }
        String statusLine;
        if (running) {
            statusLine = controller.getTaskLabel() + " · " + controller.getStatusText();
        } else {
            String targetText = allMode ? "全部方块" : "已选 " + MineConfig.selectedOres.size() + " 种矿";
            statusLine = "以玩家为中心 · " + targetText + " · 水平半径 " + MineConfig.radius
                    + " · 整列高度扫描";
        }
        ctx.drawText(tr, UiDraw.trim(tr, statusLine, innerW), x + pad, ry2, UiTheme.MUTED, false);
        int btnY = ry2 + 15;
        if (running) {
            drawGhostButton(ctx, tr, "mine:toggle", x + pad, btnY, 96, 23, "停止挖掘", mouseX, mouseY, () -> {
                controller.stop("已停止区域挖掘");
                showNotice("已停止区域挖掘");
            });
        } else {
            drawAccentButton(ctx, tr, "mine:toggle", x + pad, btnY, 96, 23, "开始挖掘", mouseX, mouseY,
                    this::startMiningFromConfig);
            ctx.drawText(tr, "点击开始后会自动关闭面板并立即挖矿", x + pad + 104, btnY + 8, UiTheme.MUTED, false);
        }
        int bottom = rangeY + rangeH;
        pageScrollMax[PAGE_MINING] = Math.max(0, bottom + pageScroll[PAGE_MINING] - viewBottom);
        pageScroll[PAGE_MINING] = clamp(pageScroll[PAGE_MINING], 0, pageScrollMax[PAGE_MINING]);
    }

    private void renderSupplyPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int bottom = supplyPage.render(this, ctx, tr, mouseX, mouseY, contentX, contentW, 12, viewTop, viewBottom, pageScroll[PAGE_SUPPLY]);
        pageScrollMax[PAGE_SUPPLY] = Math.max(0, bottom + pageScroll[PAGE_SUPPLY] - viewBottom);
        pageScroll[PAGE_SUPPLY] = clamp(pageScroll[PAGE_SUPPLY], 0, pageScrollMax[PAGE_SUPPLY]);
    }

    private void renderBuildPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int bottom = buildPage.render(this, ctx, tr, mouseX, mouseY, contentX, contentW, 12, viewTop, viewBottom, pageScroll[PAGE_BUILD]);
        pageScrollMax[PAGE_BUILD] = Math.max(0, bottom + pageScroll[PAGE_BUILD] - viewBottom);
        pageScroll[PAGE_BUILD] = clamp(pageScroll[PAGE_BUILD], 0, pageScrollMax[PAGE_BUILD]);
    }

    private void renderBuildConfigPage(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY) {
        int bottom = buildPage.renderConfig(this, ctx, tr, mouseX, mouseY, contentX, contentW, 12, viewTop, pageScroll[PAGE_BUILD_CONFIG]);
        pageScrollMax[PAGE_BUILD_CONFIG] = Math.max(0, bottom + pageScroll[PAGE_BUILD_CONFIG] - viewBottom);
        pageScroll[PAGE_BUILD_CONFIG] = clamp(pageScroll[PAGE_BUILD_CONFIG], 0, pageScrollMax[PAGE_BUILD_CONFIG]);
    }

    private static void adjustMineNum(NumOpt opt, double delta) {
        double v = Math.max(opt.min(), Math.min(opt.max(), opt.get().get() + delta));
        opt.set().accept(v);
    }

    private void startMiningFromConfig() {
        if (client == null || client.player == null) {
            showNotice("当前没有玩家");
            return;
        }
        if (MineConfig.mode == MineFilter.Mode.ORES && !MineConfig.hasSelectedOres()) {
            showNotice("请至少选择一种矿，或开启全部方块模式");
            return;
        }
        PathController controller = PathController.INSTANCE;
        if (controller.startMining(client.player.getBlockPos(), MineConfig.radius,
                MineConfig.buildFilter(), MineConfig.collectDrops)) {
            client.player.sendMessage(Text.literal("已开始区域挖掘"), true);
            close();
        } else {
            showNotice(controller.getStatusText().isEmpty() ? "无法开始区域挖掘" : controller.getStatusText());
        }
    }

    private void triggerModuleFeature(String id) {
        if ("entity".equals(id)) {
            selectPage(PAGE_ENTITIES);
            entityDirty = true;
            return;
        }
        if ("mining".equals(id)) {
            selectPage(PAGE_MINING);
            entityDirty = true;
            return;
        }
        if ("supply".equals(id)) {
            selectPage(PAGE_SUPPLY);
            entityDirty = true;
            return;
        }
        if ("build".equals(id)) {
            selectPage(PAGE_BUILD);
            entityDirty = true;
            return;
        }
        if ("visual".equals(id)) {
            selectWorkspace(WS_TUNING);
            tuningTab = 4;
            pageScroll[PAGE_SETTINGS] = 0;
            blurFields();
            showNotice("已打开「调校 · 视觉与界面」：夜视与伽马");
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
                new BoolOpt("A* 走廊裁剪", () -> PathingConfig.corridorPruning, () -> PathingConfig.corridorPruning = !PathingConfig.corridorPruning),
                new BoolOpt("允许斜线移动", () -> PathingConfig.allowDiagonal, () -> PathingConfig.allowDiagonal = !PathingConfig.allowDiagonal),
                new BoolOpt("斜向上下移动", () -> PathingConfig.allowDiagonalVertical, () -> PathingConfig.allowDiagonalVertical = !PathingConfig.allowDiagonalVertical),
                new BoolOpt("允许放置方块", () -> PathingConfig.allowPlace, () -> PathingConfig.allowPlace = !PathingConfig.allowPlace),
                new BoolOpt("允许挖掘方块", () -> PathingConfig.allowBreak, () -> PathingConfig.allowBreak = !PathingConfig.allowBreak),
                new BoolOpt("允许向下挖掘", () -> PathingConfig.allowDownward, () -> PathingConfig.allowDownward = !PathingConfig.allowDownward),
                new BoolOpt("自动开门", () -> PathingConfig.allowOpenDoors, () -> PathingConfig.allowOpenDoors = !PathingConfig.allowOpenDoors),
                new BoolOpt("允许跑酷", () -> PathingConfig.allowParkour, () -> PathingConfig.allowParkour = !PathingConfig.allowParkour),
                new BoolOpt("允许陆地疾跑", () -> PathingConfig.allowSprint, () -> PathingConfig.allowSprint = !PathingConfig.allowSprint),
                new BoolOpt("向上跑酷", () -> PathingConfig.allowParkourAscend, () -> PathingConfig.allowParkourAscend = !PathingConfig.allowParkourAscend),
                new BoolOpt("允许攀爬", () -> PathingConfig.allowClimb, () -> PathingConfig.allowClimb = !PathingConfig.allowClimb),
                new BoolOpt("允许游泳", () -> PathingConfig.allowSwimming, () -> PathingConfig.allowSwimming = !PathingConfig.allowSwimming),
                new BoolOpt("允许水中游泳疾跑", () -> PathingConfig.allowSwimSprint, () -> PathingConfig.allowSwimSprint = !PathingConfig.allowSwimSprint),
                new BoolOpt("异步快照搜索", () -> PathingConfig.useAsyncSearch, () -> PathingConfig.useAsyncSearch = !PathingConfig.useAsyncSearch),
                new BoolOpt("地表寻路", () -> PathingConfig.surfaceNavigation, () -> PathingConfig.surfaceNavigation = !PathingConfig.surfaceNavigation),
                new BoolOpt("落地水桶", () -> PathingConfig.allowWaterBucketFall, () -> PathingConfig.allowWaterBucketFall = !PathingConfig.allowWaterBucketFall),
                new BoolOpt("流体源放置", () -> PathingConfig.allowPlaceInFluidsSource, () -> PathingConfig.allowPlaceInFluidsSource = !PathingConfig.allowPlaceInFluidsSource),
                new BoolOpt("流动流体放置", () -> PathingConfig.allowPlaceInFluidsFlow, () -> PathingConfig.allowPlaceInFluidsFlow = !PathingConfig.allowPlaceInFluidsFlow),
                new BoolOpt("踩岩浆块", () -> PathingConfig.allowWalkOnMagmaBlocks, () -> PathingConfig.allowWalkOnMagmaBlocks = !PathingConfig.allowWalkOnMagmaBlocks),
                new BoolOpt("神桥（GodBridge）", () -> PathingConfig.allowGodBridge, () -> PathingConfig.allowGodBridge = !PathingConfig.allowGodBridge),
                new BoolOpt("疾跑跳跃模拟", () -> PathingConfig.sprintJumping, () -> PathingConfig.sprintJumping = !PathingConfig.sprintJumping),
                new BoolOpt("顶头跳", () -> PathingConfig.headHitters, () -> PathingConfig.headHitters = !PathingConfig.headHitters)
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

        int innerW = w - pad * 2;
        List<SliderOpt> sliders = List.of(
                new SliderOpt("寻路 A* 权重（1.0–4.0）", PathingConfig.MIN_HEURISTIC_WEIGHT,
                        PathingConfig.MAX_HEURISTIC_WEIGHT, 0.1D, false,
                        () -> PathingConfig.heuristicWeight,
                        v -> PathingConfig.heuristicWeight = v, PathingConfig::save),
                new SliderOpt("普通寻路破块惩罚（0–40 tick/格）", PathingConfig.MIN_BREAK_PENALTY,
                        PathingConfig.MAX_BREAK_PENALTY, 1.0D, true,
                        () -> PathingConfig.breakBlockAdditionalPenalty,
                        v -> PathingConfig.breakBlockAdditionalPenalty = Math.round(v), PathingConfig::save),
                new SliderOpt("挖矿破块惩罚（0–40 tick/格，独立）", MineConfig.MIN_BREAK_PENALTY,
                        MineConfig.MAX_BREAK_PENALTY, 1.0D, true,
                        () -> MineConfig.breakBlockAdditionalPenalty,
                        v -> MineConfig.breakBlockAdditionalPenalty = Math.round(v), MineConfig::save),
                new SliderOpt("挖矿 A* 权重（1.0–10.0，建议 1.5–2.5）", MineConfig.MIN_SEARCH_WEIGHT,
                        MineConfig.MAX_SEARCH_WEIGHT, 0.5D, false,
                        () -> MineConfig.miningSearchWeight,
                        v -> MineConfig.miningSearchWeight = v, MineConfig::save),
                new SliderOpt("跳跃惩罚（0–20 tick/次）", PathingConfig.MIN_JUMP_PENALTY,
                        PathingConfig.MAX_JUMP_PENALTY, 0.5D, false,
                        () -> PathingConfig.jumpPenalty,
                        v -> PathingConfig.jumpPenalty = v, PathingConfig::save),
                new SliderOpt("水陆切换惩罚（0–40 tick/次）", PathingConfig.MIN_WATER_TRANSITION_PENALTY,
                        PathingConfig.MAX_WATER_TRANSITION_PENALTY, 1.0D, true,
                        () -> PathingConfig.waterTransitionPenalty,
                        v -> PathingConfig.waterTransitionPenalty = Math.round(v), PathingConfig::save)
        );
        int sliderCardH = 28;
        for (SliderOpt opt : sliders) {
            sliderCardH += sliderRowHeight(tr, innerW, opt);
        }
        sliderCardH += 28;
        UiDraw.card(ctx, x, y, w, sliderCardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.MEASURE, x + pad, y + 9, "A* 与动作偏好");
        int sliderY = y + 28;
        for (int i = 0; i < sliders.size(); i++) {
            sliderY += drawSliderOption(ctx, tr, mouseX, mouseY, x, sliderY, w, pad, innerW,
                    sliders.get(i), "set:slider:" + i);
        }
        ctx.drawText(tr, UiDraw.trim(tr,
                        "权重越高越贪心；破块/跳跃/水陆惩罚越高越少挖/跳/上岸；挖矿破块惩罚与挖矿 A* 权重只作用于挖矿特调搜索",
                        innerW), x + pad, sliderY + 5, UiTheme.MUTED, false);
        y += sliderCardH + 8;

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
                        () -> (double) PathingConfig.stuckTicks, v -> PathingConfig.stuckTicks = (int) Math.round(v)),
                new NumOpt("转向加速度上限（°/s²）", PathingConfig.MIN_SMOOTH_ACCEL,
                        PathingConfig.MAX_SMOOTH_ACCEL, 500, true,
                        () -> PathingConfig.smoothYawAccelMax,
                        v -> PathingConfig.smoothYawAccelMax = v),
                new NumOpt("俯仰加速度上限（°/s²）", PathingConfig.MIN_SMOOTH_ACCEL,
                        PathingConfig.MAX_SMOOTH_ACCEL, 500, true,
                        () -> PathingConfig.smoothPitchAccelMax,
                        v -> PathingConfig.smoothPitchAccelMax = v)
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

        y = renderEatSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);

        y = renderVisualSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);

        y = renderMapSettings(ctx, tr, mouseX, mouseY, x, y, w, pad);

        int helpH = 68;
        UiDraw.card(ctx, x, y, w, helpH);
        UiDraw.cardTitle(ctx, tr, UiIcons.VIEW, x + pad, y + 9, "操作提示");
        ctx.drawText(tr, " ] 打开/关闭面板 · V 前往准心 · Z 停止 · F4 自由相机 · K 暂停 AI 控制", x + pad, y + 28, UiTheme.MUTED, false);
        ctx.drawText(tr, "打开面板时寻路不会暂停；点击面板「暂停」才会暂停角色控制。", x + pad, y + 42, UiTheme.MUTED, false);
        String mapKey = AbridgeMapIntegration.openMapKeyDisplayName();
        String mapHint = mapKey == null || mapKey.isEmpty()
                ? "全屏地图按键未绑定（可在原版「控制 → 按键绑定 → 地图」设置）· 实体追踪无需准心"
                : mapKey + " 打开全屏地图（键位可在原版「控制 → 按键绑定 → 地图」自定义）· 实体追踪无需准心";
        ctx.drawText(tr, mapHint, x + pad, y + 55, UiTheme.MUTED, false);
        y += helpH + 2;
        pageScrollMax[PAGE_SETTINGS] = Math.max(0, y + pageScroll[PAGE_SETTINGS] - viewBottom);
        pageScroll[PAGE_SETTINGS] = clamp(pageScroll[PAGE_SETTINGS], 0, pageScrollMax[PAGE_SETTINGS]);
    }

    /** 设置页「自动进食」分组：独立 EatConfig 读写。 */
    private int renderEatSettings(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                  int x, int y, int w, int pad) {
        List<BoolOpt> switches = List.of(
                new BoolOpt("自动吃食物", () -> EatConfig.enabled, () -> {
                    EatConfig.enabled = !EatConfig.enabled;
                    EatConfig.save();
                }),
                new BoolOpt("允许负面效果食物", () -> EatConfig.allowHarmful, () -> {
                    EatConfig.allowHarmful = !EatConfig.allowHarmful;
                    EatConfig.save();
                }),
                new BoolOpt("背包食物换到快捷栏", () -> EatConfig.allowInventorySwap, () -> {
                    EatConfig.allowInventorySwap = !EatConfig.allowInventorySwap;
                    EatConfig.save();
                })
        );
        int cols = w >= 360 ? 2 : 1;
        int rows = (switches.size() + cols - 1) / cols;
        int cardH = 27 + rows * 25 + 27 + 20 + 6;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.ACTIONS, x + pad, y + 9, "自动进食");
        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < switches.size(); i++) {
            BoolOpt opt = switches.get(i);
            int cx = x + pad + (i % cols) * colW;
            int cy = y + 27 + (i / cols) * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 10, 22, opt.label(),
                    "eat:" + i, opt.get().get(), opt.toggle());
        }
        int ry = y + 27 + rows * 25;
        int innerW = w - pad * 2;
        ctx.drawText(tr, UiDraw.trim(tr, "进食阈值（饥饿值 ≤ 此值触发）", innerW - 138),
                x + pad, ry + 5, UiTheme.TEXT, false);
        String vs = Integer.toString(EatConfig.threshold);
        int pw = 22;
        int vx = x + w - pad - pw * 2 - 4;
        int valueW = 56;
        int valueX = vx - valueW - 4;
        UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.CARD_ALT);
        UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.BORDER);
        ctx.drawText(tr, vs, valueX + (valueW - tr.getWidth(vs)) / 2, ry + 6, UiTheme.ACCENT, false);
        drawMiniStep(ctx, tr, "eat-num-", vx, ry, pw, 21, "−", mouseX, mouseY,
                () -> adjustEatThreshold(-1));
        drawMiniStep(ctx, tr, "eat-num+", vx + pw + 4, ry, pw, 21, "+", mouseX, mouseY,
                () -> adjustEatThreshold(1));
        ctx.drawText(tr, UiDraw.trim(tr, "地面自动吃，优先高饱和度并默认屏蔽负面食物；吃完恢复原选中槽与任务。", innerW),
                x + pad, ry + 27, UiTheme.MUTED, false);
        return y + cardH + 8;
    }

    private static void adjustEatThreshold(int delta) {
        EatConfig.threshold = EatConfig.clamp(EatConfig.threshold + delta,
                EatConfig.MIN_THRESHOLD, EatConfig.MAX_THRESHOLD);
        EatConfig.save();
    }

    /** 设置页「夜视与伽马」分组：独立 VisualConfig 读写。 */
    private int renderVisualSettings(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                     int x, int y, int w, int pad) {
        List<BoolOpt> switches = List.of(
                new BoolOpt("夜视（全亮渲染）", () -> VisualConfig.nightVision, () -> {
                    VisualConfig.nightVision = !VisualConfig.nightVision;
                    VisualConfig.save();
                }),
                new BoolOpt("应用伽马值", () -> VisualConfig.gammaEnabled, () -> {
                    VisualConfig.gammaEnabled = !VisualConfig.gammaEnabled;
                    VisualConfig.save();
                })
        );
        int cols = w >= 360 ? 2 : 1;
        int rows = (switches.size() + cols - 1) / cols;
        int cardH = 27 + rows * 25 + 27 + 20 + 6;
        UiDraw.card(ctx, x, y, w, cardH);
        UiDraw.cardTitle(ctx, tr, UiIcons.VIEW, x + pad, y + 9, "夜视与伽马");
        int colW = (w - pad * 2) / cols;
        for (int i = 0; i < switches.size(); i++) {
            BoolOpt opt = switches.get(i);
            int cx = x + pad + (i % cols) * colW;
            int cy = y + 27 + (i / cols) * 25;
            drawToggleCell(ctx, tr, mouseX, mouseY, cx, cy, colW - 10, 22, opt.label(),
                    "visual:" + i, opt.get().get(), opt.toggle());
        }
        int ry = y + 27 + rows * 25;
        int innerW = w - pad * 2;
        ctx.drawText(tr, UiDraw.trim(tr, "伽马值（0.0–" + String.format(Locale.ROOT, "%.1f", VisualConfig.MAX_GAMMA) + "，默认拉满）", innerW - 138),
                x + pad, ry + 5, UiTheme.TEXT, false);
        String vs = String.format(Locale.ROOT, "%.1f", VisualConfig.gamma);
        int pw = 22;
        int vx = x + w - pad - pw * 2 - 4;
        int valueW = 56;
        int valueX = vx - valueW - 4;
        UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.CARD_ALT);
        UiDraw.roundedRect(ctx, valueX, ry, valueW, 21, 6, UiTheme.BORDER);
        ctx.drawText(tr, vs, valueX + (valueW - tr.getWidth(vs)) / 2, ry + 6, UiTheme.ACCENT, false);
        drawMiniStep(ctx, tr, "visual-num-", vx, ry, pw, 21, "−", mouseX, mouseY,
                () -> adjustVisualGamma(-0.5D));
        drawMiniStep(ctx, tr, "visual-num+", vx + pw + 4, ry, pw, 21, "+", mouseX, mouseY,
                () -> adjustVisualGamma(0.5D));
        ctx.drawText(tr, UiDraw.trim(tr, "夜视直接提供全亮渲染；伽马接管原版亮度选项并突破 1.0 上限（15.0=1500%）。", innerW),
                x + pad, ry + 27, UiTheme.MUTED, false);
        return y + cardH + 8;
    }

    private static void adjustVisualGamma(double delta) {
        VisualConfig.gamma = Math.max(VisualConfig.MIN_GAMMA,
                Math.min(VisualConfig.MAX_GAMMA, VisualConfig.gamma + delta));
        VisualConfig.save();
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
                new BoolOpt("地图入口", MapSettings::mapEntryEnabled, MapSettings::toggleMapEntry),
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

    private boolean sliderSingleLine(TextRenderer tr, int innerW, String label) {
        int labelSpan = Math.min(300, tr.getWidth(label) + 14);
        return innerW - 108 - labelSpan - 10 >= 110;
    }

    private int sliderRowHeight(TextRenderer tr, int innerW, SliderOpt opt) {
        return sliderSingleLine(tr, innerW, opt.label()) ? 28 : 44;
    }

    private static double quantizeSliderValue(SliderOpt opt, double value) {
        double min = opt.min();
        double max = opt.max();
        double clamped = Math.max(min, Math.min(max, value));
        if (opt.integer()) {
            return Math.max(min, Math.min(max, Math.round(clamped)));
        }
        double step = Math.max(1.0E-6D, opt.step());
        double snapped = min + Math.round((clamped - min) / step) * step;
        if (Math.abs(snapped - Math.round(snapped)) < 1.0E-9D) {
            snapped = Math.round(snapped);
        }
        return Math.max(min, Math.min(max, snapped));
    }

    private static void setSliderValue(SliderOpt opt, double value) {
        opt.set().accept(quantizeSliderValue(opt, value));
    }

    private static void applySliderAt(SliderHit hit, double mouseX) {
        double ratio = hit.trackW() <= 0 ? 0.0D : (mouseX - hit.trackX()) / (double) hit.trackW();
        ratio = Math.max(0.0D, Math.min(1.0D, ratio));
        SliderOpt opt = hit.opt();
        setSliderValue(opt, opt.min() + ratio * (opt.max() - opt.min()));
    }

    private int drawSliderOption(DrawContext ctx, TextRenderer tr, int mouseX, int mouseY,
                                 int x, int rowY, int w, int pad, int innerW, SliderOpt opt, String key) {
        boolean oneLine = sliderSingleLine(tr, innerW, opt.label());
        int rowH = oneLine ? 28 : 44;
        double min = opt.min();
        double max = opt.max();
        double value = quantizeSliderValue(opt, opt.get().get());
        String valueStr = opt.integer()
                ? String.format(Locale.ROOT, "%d", Math.round(value))
                : String.format(Locale.ROOT, "%.1f", value);

        int pw = 22;
        int valueW = 56;
        int vx = x + w - pad - pw * 2 - 4;
        int valueX = vx - valueW - 4;
        int boxY = rowY + (oneLine ? 2 : 0);
        int labelW = oneLine ? Math.min(300, tr.getWidth(opt.label()) + 14) - 6 : innerW - 112;
        ctx.drawText(tr, UiDraw.trim(tr, opt.label(), Math.max(30, labelW)),
                x + pad, boxY + 6, UiTheme.TEXT, false);
        UiDraw.roundedRect(ctx, valueX, boxY, valueW, 21, 6, UiTheme.CARD_ALT);
        UiDraw.roundedRect(ctx, valueX, boxY, valueW, 21, 6, UiTheme.BORDER);
        int vw = tr.getWidth(valueStr);
        ctx.drawText(tr, valueStr, valueX + (valueW - vw) / 2, boxY + 6, UiTheme.ACCENT, false);
        drawMiniStep(ctx, tr, key + "-", vx, boxY, pw, 21, "−", mouseX, mouseY, () -> {
            setSliderValue(opt, opt.get().get() - opt.step());
            opt.save().run();
        });
        drawMiniStep(ctx, tr, key + "+", vx + pw + 4, boxY, pw, 21, "+", mouseX, mouseY, () -> {
            setSliderValue(opt, opt.get().get() + opt.step());
            opt.save().run();
        });

        int trackX;
        int trackW;
        int trackY;
        if (oneLine) {
            int labelSpan = Math.min(300, tr.getWidth(opt.label()) + 14);
            trackX = x + pad + labelSpan;
            trackW = Math.max(40, valueX - trackX - 10);
            trackY = rowY + 11;
        } else {
            trackX = x + pad;
            trackW = innerW;
            trackY = rowY + 26;
        }
        double ratio = max > min ? (value - min) / (max - min) : 0.0D;
        ratio = Math.max(0.0D, Math.min(1.0D, ratio));
        boolean hovered = UiDraw.inRect(mouseX, mouseY, trackX - 5, trackY - 7, trackW + 10, 20);
        boolean active = activeSlider != null && activeSlider.opt() == opt;
        UiDraw.roundedRect(ctx, trackX, trackY, trackW, 6, 3, UiTheme.BORDER_STRONG);
        UiDraw.roundedRect(ctx, trackX, trackY, trackW, 6, 3, UiTheme.TRACK_OFF);
        int fillW = (int) Math.round(trackW * ratio);
        if (fillW > 0) {
            UiDraw.roundedRect(ctx, trackX, trackY, Math.max(3, fillW), 6, 3, UiTheme.ACCENT);
        }
        int knobW = 12;
        int knobH = 16;
        int knobCx = trackX + (int) Math.round(trackW * ratio);
        int knobX = Math.max(trackX, Math.min(trackX + trackW, knobCx)) - knobW / 2;
        int knobY = trackY - (knobH - 6) / 2;
        UiDraw.roundedRect(ctx, knobX, knobY, knobW, knobH, 5,
                (hovered || active) ? UiTheme.ACCENT : UiTheme.BORDER_STRONG);
        UiDraw.roundedRect(ctx, knobX + 3, knobY + 3, knobW - 6, knobH - 6, 2, UiTheme.BG);
        sliderHits.add(new SliderHit(opt, trackX - 5, trackY - 7, trackW + 10, 20, trackX, trackW));
        return rowH;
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
        int tw = 28;
        int th = 14;
        int tx = x + w - tw;
        int ty = y + (h - th) / 2;
        int track = UiDraw.blend(UiTheme.TRACK_OFF, UiTheme.ACCENT, progress);
        ctx.fill(tx - 1, ty - 1, tx + tw + 1, ty + th + 1, UiTheme.BORDER);
        ctx.fill(tx, ty, tx + tw, ty + th, track);
        ctx.fill(tx, ty, tx + tw, ty + 1, UiTheme.BEVEL_DARK);
        int knob = 10;
        int kx = tx + Math.round((tw - knob) * progress);
        ctx.fill(kx, ty + 1, kx + knob, ty + th - 1, UiTheme.BORDER);
        ctx.fill(kx + 1, ty + 2, kx + knob - 1, ty + th - 2, UiTheme.CARD);
        ctx.fill(kx + 1, ty + 2, kx + knob - 1, ty + 3, UiTheme.BEVEL_LIGHT);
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
        UiDraw.pillButton(ctx, tr, x, y, w, h, label, fill, UiTheme.ON_ACCENT, false,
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

    // ------------------------------------------------------------------ SupplyPage.Host

    @Override
    public Screen pageScreen() {
        return this;
    }

    @Override
    public void pageOpenScreen(Screen screen) {
        if (this.client != null) {
            this.client.setScreen(screen);
        }
    }

    @Override
    public void pageClose() {
        close();
    }

    @Override
    public void pageResetScroll() {
        pageScroll[PAGE_SUPPLY] = 0;
    }

    @Override
    public void pageAddHit(int x, int y, int w, int h, Runnable action) {
        addPageHit(x, y, w, h, action);
    }

    @Override
    public boolean pageDispatchHit(double mouseX, double mouseY) {
        if (!inView(mouseX, mouseY)) {
            return false;
        }
        for (int i = pageHits.size() - 1; i >= 0; i--) {
            Hit hit = pageHits.get(i);
            if (mouseY >= hit.clipTop && mouseY <= hit.clipBottom
                    && UiDraw.inRect(mouseX, mouseY, hit.x, hit.y, hit.w, hit.h)) {
                hit.action.run();
                return true;
            }
        }
        return false;
    }

    @Override
    public void pageBlurFields() {
        blurFields();
    }

    @Override
    public void pageNotice(String message) {
        showNotice(message);
    }

    @Override
    public void pageGhostButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                String label, int mouseX, int mouseY, Runnable action) {
        drawGhostButton(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
    }

    @Override
    public void pageAccentButton(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                                 String label, int mouseX, int mouseY, Runnable action) {
        drawAccentButton(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
    }

    @Override
    public void pageMiniStep(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                             String label, int mouseX, int mouseY, Runnable action) {
        drawMiniStep(ctx, tr, key, x, y, w, h, label, mouseX, mouseY, action);
    }

    @Override
    public void pageToggle(DrawContext ctx, TextRenderer tr, String key, int x, int y, int w, int h,
                           String label, boolean on, int mouseX, int mouseY, Runnable action) {
        drawToggleCell(ctx, tr, mouseX, mouseY, x, y, w, h, label, key, on, action);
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
            case PAGE_MINING -> UiIcons.MEASURE;
            case PAGE_SUPPLY -> UiIcons.ACTIONS;
            case PAGE_BUILD -> UiIcons.NAV_MODULES;
            case PAGE_BUILD_CONFIG -> UiIcons.SETTINGS;
            default -> UiIcons.NAV_SETTINGS;
        };
    }

    private final class EntityRef {
        Entity entity;
    }
}
