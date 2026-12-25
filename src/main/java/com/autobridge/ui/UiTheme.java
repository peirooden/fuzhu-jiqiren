package com.autobridge.ui;

/**
 * AutoBridge 主题令牌与皮肤系统。
 *
 * <p>默认皮肤为原版 Minecraft 风格：石质灰面板、像素直角、亮/暗倒角线、绿色强调色。
 * 另提供赛博霓虹与极简终端两套可选皮肤。所有颜色字段均为可变静态字段（非编译期常量），
 * 切换皮肤后下次绘制立即生效。</p>
 */
public final class UiTheme {

    public enum Skin {
        PRO("原版控制台", "VANILLA CONSOLE", "pro"),
        NEON("赛博霓虹", "NEON GRID", "neon"),
        MINIMAL("极简终端", "MINIMAL TERMINAL", "minimal");

        private final String label;
        private final String english;
        private final String id;

        Skin(String label, String english, String id) {
            this.label = label;
            this.english = english;
            this.id = id;
        }

        public String label() {
            return label;
        }

        public String english() {
            return english;
        }

        public String id() {
            return id;
        }
    }

    private static Skin currentSkin = Skin.PRO;

    // ---- 背景与容器 ----
    public static int BG = 0xFFC6C6C6;
    public static int SIDEBAR = 0xFFBDBDBD;
    public static int CARD = 0xFFC6C6C6;
    public static int CARD_ALT = 0xFF8B8B8B;
    public static int FIELD = 0xFF373737;
    public static int BORDER = 0xFF373737;
    public static int BORDER_STRONG = 0xFF555555;
    public static int TEXT = 0xFF2B2B2B;
    public static int MUTED = 0xFF4F4F4F;
    public static int ACCENT = 0xFF3C8527;
    public static int ACCENT_HOVER = 0xFF4C9A2A;
    public static int ACCENT_DOWN = 0xFF2D6B1E;
    public static int ACCENT_DIM = 0xFFA9C69C;
    public static int SUCCESS = 0xFF2D7A1F;
    public static int SUCCESS_DIM = 0xFFB7D4AB;
    public static int WARNING = 0xFF8A5A00;
    public static int WARNING_DIM = 0xFFE5D49B;
    public static int DANGER = 0xFFAA1F1F;
    public static int DANGER_DIM = 0xFFE0B1B1;
    public static int TRACK_OFF = 0xFF757575;
    public static int CHART_GRID = 0xFF9A9A9A;
    public static int SHADOW = 0x66000000;
    public static int BACKDROP = 0x99000000;
    public static int TRANSLUCENT_CARD = 0xF2C6C6C6;
    public static int CARD_HOVER = 0xFFD4D4D4;
    public static int HEADER_BG = 0xFFB8B8B8;
    public static int FIELD_TEXT = 0xFFFFFFFF;
    public static int ON_ACCENT = 0xFFFFFFFF;
    public static int MAP_BG = 0xFF282828;
    public static int BEVEL_LIGHT = 0x80FFFFFF;
    public static int BEVEL_DARK = 0x80000000;

    public static final int RADIUS_CARD = 0;
    public static final int RADIUS_SMALL = 0;
    public static final int RADIUS_PILL = 0;
    public static final int TEXT_HEIGHT = 9;

    private UiTheme() {
    }

    public static Skin skin() {
        return currentSkin;
    }

    public static String skinId() {
        return currentSkin.id;
    }

    public static void applySkin(Skin skin) {
        currentSkin = skin == null ? Skin.PRO : skin;
        switch (currentSkin) {
            case PRO -> applyVanilla();
            case NEON -> applyNeon();
            case MINIMAL -> applyMinimal();
        }
    }

    public static void applySkinByName(String name) {
        String id = name == null ? "pro" : name.trim().toLowerCase(java.util.Locale.ROOT);
        for (Skin s : Skin.values()) {
            if (s.id.equals(id)) {
                applySkin(s);
                return;
            }
        }
        applySkin(Skin.PRO);
    }

    public static Skin nextSkin() {
        Skin[] values = Skin.values();
        return values[(currentSkin.ordinal() + 1) % values.length];
    }

    /** 原版 Minecraft 石质 GUI 配色 + 像素倒角。 */
    private static void applyVanilla() {
        BG = 0xFFC6C6C6;
        SIDEBAR = 0xFFBDBDBD;
        CARD = 0xFFC6C6C6;
        CARD_ALT = 0xFF8B8B8B;
        FIELD = 0xFF373737;
        BORDER = 0xFF373737;
        BORDER_STRONG = 0xFF555555;
        TEXT = 0xFF2B2B2B;
        MUTED = 0xFF4F4F4F;
        ACCENT = 0xFF3C8527;
        ACCENT_HOVER = 0xFF4C9A2A;
        ACCENT_DOWN = 0xFF2D6B1E;
        ACCENT_DIM = 0xFFA9C69C;
        SUCCESS = 0xFF2D7A1F;
        SUCCESS_DIM = 0xFFB7D4AB;
        WARNING = 0xFF8A5A00;
        WARNING_DIM = 0xFFE5D49B;
        DANGER = 0xFFAA1F1F;
        DANGER_DIM = 0xFFE0B1B1;
        TRACK_OFF = 0xFF757575;
        CHART_GRID = 0xFF9A9A9A;
        SHADOW = 0x66000000;
        BACKDROP = 0x99000000;
        TRANSLUCENT_CARD = 0xF2C6C6C6;
        CARD_HOVER = 0xFFD4D4D4;
        HEADER_BG = 0xFFB8B8B8;
        FIELD_TEXT = 0xFFFFFFFF;
        ON_ACCENT = 0xFFFFFFFF;
        MAP_BG = 0xFF282828;
        BEVEL_LIGHT = 0x80FFFFFF;
        BEVEL_DARK = 0x80000000;
    }

    private static void applyNeon() {
        BG = 0xFF07040F;
        SIDEBAR = 0xFF0C0718;
        CARD = 0xFF120C22;
        CARD_ALT = 0xFF1A1030;
        FIELD = 0xFF0A0616;
        BORDER = 0xFF2D1B4E;
        BORDER_STRONG = 0xFF5B3A8E;
        TEXT = 0xFFF5F0FF;
        MUTED = 0xFF9C8FC4;
        ACCENT = 0xFFE879F9;
        ACCENT_HOVER = 0xFFF0ABFC;
        ACCENT_DOWN = 0xFFC026D3;
        ACCENT_DIM = 0xFF2A123A;
        SUCCESS = 0xFF4ADE80;
        SUCCESS_DIM = 0xFF10291A;
        WARNING = 0xFFFACC15;
        WARNING_DIM = 0xFF2E260C;
        DANGER = 0xFFFB7185;
        DANGER_DIM = 0xFF3A0F22;
        TRACK_OFF = 0xFF2B2142;
        CHART_GRID = 0xFF1D1433;
        SHADOW = 0x66000000;
        BACKDROP = 0xD005030C;
        TRANSLUCENT_CARD = 0xEE120C22;
        CARD_HOVER = 0xFF211536;
        HEADER_BG = 0xFF0C0718;
        FIELD_TEXT = 0xFFF5F0FF;
        ON_ACCENT = 0xFF120C22;
        MAP_BG = 0xFF05030C;
        BEVEL_LIGHT = 0x44FFFFFF;
        BEVEL_DARK = 0x66FFFFFF;
    }

    private static void applyMinimal() {
        BG = 0xFF0A0A0A;
        SIDEBAR = 0xFF101010;
        CARD = 0xFF151515;
        CARD_ALT = 0xFF1C1C1C;
        FIELD = 0xFF0F0F0F;
        BORDER = 0xFF2A2A2A;
        BORDER_STRONG = 0xFF404040;
        TEXT = 0xFFEDEDED;
        MUTED = 0xFF8A8A8A;
        ACCENT = 0xFFE4E4E7;
        ACCENT_HOVER = 0xFFFAFAFA;
        ACCENT_DOWN = 0xFFA1A1AA;
        ACCENT_DIM = 0xFF27272A;
        SUCCESS = 0xFF86EFAC;
        SUCCESS_DIM = 0xFF17251C;
        WARNING = 0xFFFDE68A;
        WARNING_DIM = 0xFF2A2618;
        DANGER = 0xFFFCA5A5;
        DANGER_DIM = 0xFF2E1717;
        TRACK_OFF = 0xFF27272A;
        CHART_GRID = 0xFF1F1F1F;
        SHADOW = 0x40000000;
        BACKDROP = 0xB8000000;
        TRANSLUCENT_CARD = 0xF2151515;
        CARD_HOVER = 0xFF222222;
        HEADER_BG = 0xFF101010;
        FIELD_TEXT = 0xFFEDEDED;
        ON_ACCENT = 0xFF0A0A0A;
        MAP_BG = 0xFF050505;
        BEVEL_LIGHT = 0x33FFFFFF;
        BEVEL_DARK = 0x66000000;
    }
}
