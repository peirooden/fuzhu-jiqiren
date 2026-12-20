package com.autobridge.config;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 寻路（PathController）相关的独立配置。
 *
 * <p>和 {@link BridgeConfig}（搭路设置）互不干扰，保存在 config/autobridge_pathing.properties。</p>
 */
public final class PathingConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Pathing");

    private static final String FILE_NAME = "autobridge_pathing.properties";

    /** 跟随距离可循环档位（格）。 */
    public static final double[] FOLLOW_RADIUS_STEPS = {2.0D, 3.0D, 5.0D, 8.0D};

    /** 是否显示寻路 HUD 提示。 */
    public static boolean showHud = true;

    /** 是否允许打开 Conflux 全屏地图（M 键 / 面板地图入口）。 */
    public static boolean showMinimap = true;

    /** 旧面板地图的群系调色板开关（legacy，保留读取兼容；现由 Conflux 地图设置接管）。 */
    public static boolean minimapBiomeMode = false;

    /** 旧面板地图的区块网格开关（legacy，保留读取兼容）。 */
    public static boolean minimapChunkGrid = false;

    /** 旧面板地图的实体雷达开关（legacy，保留读取兼容）。 */
    public static boolean minimapRadar = true;

    /** Conflux 全屏地图叠加当前路径与目标标记。 */
    public static boolean minimapPath = true;

    /** Conflux 全屏地图显示 AutoBridge 性能统计。 */
    public static boolean minimapShowStats = false;

    /** 旧面板地图的缩放档位（legacy，保留读取兼容）。 */
    public static int minimapZoomIndex = 1;

    /** 是否允许走斜线（8 方向）。 */
    public static boolean allowDiagonal = true;

    /** 寻路时是否允许自动放置方块（搭桥/垫脚上搭）。 */
    public static boolean allowPlace = true;

    /** 寻路时是否允许自动挖掘方块（开路/挖下去）。 */
    public static boolean allowBreak = true;

    /** 是否允许向下挖掘。 */
    public static boolean allowDownward = true;

    /** 是否允许自动开门/栅栏门。 */
    public static boolean allowOpenDoors = true;

    /** 是否允许跑酷跳缺口。 */
    public static boolean allowParkour = true;

    /** 是否允许疾跑（包含疾跑跳 3~4 格）。 */
    public static boolean allowSprint = true;

    /** 是否允许向上跑酷（3 格内且需要疾跑）。 */
    public static boolean allowParkourAscend = true;

    /** 是否允许梯子/藤蔓/脚手架攀爬。 */
    public static boolean allowClimb = true;

    /** 是否允许真正游泳（沿水线游泳，而不是沿水底行走）。 */
    public static boolean allowSwimming = true;

    /** 是否允许跑酷落点放置（默认关闭；实际启用还要求 parkourPlaceWeight > 0）。 */
    public static boolean allowParkourPlace = false;

    /** 跑酷偏好权重：0 禁用，10 最高；三格空档（dist=4）要求 >= 8。 */
    public static int parkourWeight = 4;

    /** 搭方块偏好权重：0 禁用，10 最高。 */
    public static int placeWeight = 4;

    /** 跑酷落点放置权重：0 禁用（默认），10 最高。 */
    public static int parkourPlaceWeight = 0;

    /** 通用寻路加权 A* 的启发式倍率范围与默认值（与挖矿专用权重分开）。 */
    public static final double MIN_HEURISTIC_WEIGHT = 1.0D;
    public static final double MAX_HEURISTIC_WEIGHT = 4.0D;
    public static final double DEFAULT_HEURISTIC_WEIGHT = 3.5D;

    /** 每挖掉一个方块额外附加的偏好惩罚（tick/块）。 */
    public static final double MIN_BREAK_PENALTY = 0.0D;
    public static final double MAX_BREAK_PENALTY = 40.0D;
    public static final double DEFAULT_BREAK_PENALTY = 10.0D;

    /** 每次跳跃（上台阶/斜上/跑酷等）额外附加的偏好惩罚（tick）。 */
    public static final double MIN_JUMP_PENALTY = 0.0D;
    public static final double MAX_JUMP_PENALTY = 20.0D;
    public static final double DEFAULT_JUMP_PENALTY = 8.0D;

    /** 水格与非水格之间切换的额外偏好惩罚（tick/次）。 */
    public static final double MIN_WATER_TRANSITION_PENALTY = 0.0D;
    public static final double MAX_WATER_TRANSITION_PENALTY = 40.0D;
    public static final double DEFAULT_WATER_TRANSITION_PENALTY = 10.0D;

    /** 通用寻路加权 A* 启发式倍率：1.0 近似标准 A*，4.0 最贪心；默认 3.5。 */
    public static double heuristicWeight = DEFAULT_HEURISTIC_WEIGHT;

    /** 挖掘额外偏好惩罚（tick/块）：叠加在挖掘耗时、换工具、耐久、掉落处理之上。 */
    public static double breakBlockAdditionalPenalty = DEFAULT_BREAK_PENALTY;

    /** 跳跃额外偏好惩罚（tick/次）。 */
    public static double jumpPenalty = DEFAULT_JUMP_PENALTY;

    /** 水陆切换额外偏好惩罚（tick/次）：避免岸边/水面之间频繁上岸下水。 */
    public static double waterTransitionPenalty = DEFAULT_WATER_TRANSITION_PENALTY;

    /** 是否启用起终点走廊裁剪（窄走廊 → 宽走廊 → 不裁剪自动放宽）。 */
    public static boolean corridorPruning = true;

    /** 是否允许在下落时用落地水桶抵消摔落（需要快捷栏/副手水桶且不在下界）。 */
    public static boolean allowWaterBucketFall = true;

    /** 是否允许把方块放进流体源格（默认开启，保持旧版可替换判定行为）。 */
    public static boolean allowPlaceInFluidsSource = true;

    /** 是否允许把方块放进流动流体格（默认开启，保持旧版可替换判定行为）。 */
    public static boolean allowPlaceInFluidsFlow = true;

    /** 是否允许把岩浆块当作可站立支撑（默认关闭，与 PathBlockRules 的危险方块语义一致）。 */
    public static boolean allowWalkOnMagmaBlocks = false;

    /** 水桶落地允许的最大下落高度（格；需要 allowWaterBucketFall 且快捷栏/副手有水桶）。 */
    public static int maxFallHeightBucket = 5;

    /** 是否优先使用后台线程 + 世界快照异步寻路（失败时自动回退主线程）。 */
    public static boolean useAsyncSearch = true;

    /** 是否允许斜向上下移动（对角上升/下降）。 */
    public static boolean allowDiagonalVertical = true;

    /** 允许直接掉下去的最大高度（格），超过则绕路。 */
    public static int maxFallHeight = 3;

    /** A* 搜索节点上限。 */
    public static int maxSearchNodes = 30000;

    /** 单次搜索时间预算（毫秒）。 */
    public static double searchBudgetMs = 2.0D;

    /** 跟随实体时保持的距离（格）。 */
    public static double followRadius = 3.0D;

    /** 跟随重新规划路径的最小间隔（tick）。 */
    public static int followReplanCooldownTicks = 8;

    /** 判定卡住的 tick 数。 */
    public static int stuckTicks = 50;

    /**
     * 诊断开关：每次切换到新的路径节点时，把「当前坐标 + 接下来最多 15 个节点」打到日志。
     *
     * <p>用于确认搜索规划出的路径形状（是否之字形、是否含对角、脚位是否正确），
     * 排查执行层的搭桥问题时必开。默认关闭以免刷屏。
     */
    public static boolean debugPathPlan = true;

    /**
     * 瞄准平滑的水平转向加速度上限（度/秒²）。
     *
     * <p>平滑器<b>不设固定角速度上限</b>，允许的速度完全由这里和剩余角度决定：
     * {@code v_max = sqrt(2·a·|err|)}。因此调大这个值会让大角度转向更快、小角度修正也会更利落。
     * jerk 上限按 30× 自动跟随，保证 S 曲线形状不变。
     */
    public static double smoothYawAccelMax = 4000.0D;

    /**
     * 瞄准平滑的俯仰加速度上限（度/秒²）。语义同 {@link #smoothYawAccelMax}，
     * 默认比水平更柔（俯仰大幅摆动更容易让人晕）。
     */
    public static double smoothPitchAccelMax = 2000.0D;

    /** 瞄准加速度的合法区间（度/秒²）。低于下界会让平滑器转不动。 */
    public static final double MIN_SMOOTH_ACCEL = 100.0D;

    /** 瞄准加速度上限的调试余量。 */
    public static final double MAX_SMOOTH_ACCEL = 100_000.0D;

    private PathingConfig() {
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            LOGGER.info("[AutoBridge Special] no pathing config yet, writing defaults to {}", path);
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Special] failed to read pathing config, using defaults: {}", e.toString());
            return;
        }

        showHud = readBool(props, "showHud", showHud);
        showMinimap = readBool(props, "showMinimap", showMinimap);
        minimapBiomeMode = readBool(props, "minimapBiomeMode", minimapBiomeMode);
        minimapChunkGrid = readBool(props, "minimapChunkGrid", minimapChunkGrid);
        minimapRadar = readBool(props, "minimapRadar", minimapRadar);
        minimapPath = readBool(props, "minimapPath", minimapPath);
        minimapShowStats = readBool(props, "minimapShowStats", minimapShowStats);
        minimapZoomIndex = readInt(props, "minimapZoomIndex", minimapZoomIndex);
        allowDiagonal = readBool(props, "allowDiagonal", allowDiagonal);
        allowPlace = readBool(props, "allowPlace", allowPlace);
        allowBreak = readBool(props, "allowBreak", allowBreak);
        allowDownward = readBool(props, "allowDownward", allowDownward);
        allowOpenDoors = readBool(props, "allowOpenDoors", allowOpenDoors);
        allowParkour = readBool(props, "allowParkour", allowParkour);
        allowSprint = readBool(props, "allowSprint", allowSprint);
        allowParkourAscend = readBool(props, "allowParkourAscend", allowParkourAscend);
        allowClimb = readBool(props, "allowClimb", allowClimb);
        allowSwimming = readBool(props, "allowSwimming", allowSwimming);
        allowParkourPlace = readBool(props, "allowParkourPlace", allowParkourPlace);
        parkourWeight = readWeight(props, "parkourWeight", parkourWeight);
        placeWeight = readWeight(props, "placeWeight", placeWeight);
        parkourPlaceWeight = readWeight(props, "parkourPlaceWeight", parkourPlaceWeight);
        heuristicWeight = readClampedDouble(props, "heuristicWeight", heuristicWeight,
                MIN_HEURISTIC_WEIGHT, MAX_HEURISTIC_WEIGHT);
        breakBlockAdditionalPenalty = readClampedDouble(props, "breakBlockAdditionalPenalty",
                breakBlockAdditionalPenalty, MIN_BREAK_PENALTY, MAX_BREAK_PENALTY);
        jumpPenalty = readClampedDouble(props, "jumpPenalty", jumpPenalty,
                MIN_JUMP_PENALTY, MAX_JUMP_PENALTY);
        waterTransitionPenalty = readClampedDouble(props, "waterTransitionPenalty",
                waterTransitionPenalty, MIN_WATER_TRANSITION_PENALTY, MAX_WATER_TRANSITION_PENALTY);
        corridorPruning = readBool(props, "corridorPruning", corridorPruning);
        allowWaterBucketFall = readBool(props, "allowWaterBucketFall", allowWaterBucketFall);
        allowPlaceInFluidsSource = readBool(props, "allowPlaceInFluidsSource", allowPlaceInFluidsSource);
        allowPlaceInFluidsFlow = readBool(props, "allowPlaceInFluidsFlow", allowPlaceInFluidsFlow);
        allowWalkOnMagmaBlocks = readBool(props, "allowWalkOnMagmaBlocks", allowWalkOnMagmaBlocks);
        useAsyncSearch = readBool(props, "useAsyncSearch", useAsyncSearch);
        allowDiagonalVertical = readBool(props, "allowDiagonalVertical", allowDiagonalVertical);
        maxFallHeight = readInt(props, "maxFallHeight", maxFallHeight);
        maxFallHeightBucket = readInt(props, "maxFallHeightBucket", maxFallHeightBucket);
        maxSearchNodes = readInt(props, "maxSearchNodes", maxSearchNodes);
        searchBudgetMs = readDouble(props, "searchBudgetMs", searchBudgetMs);
        followRadius = readDouble(props, "followRadius", followRadius);
        followReplanCooldownTicks = readInt(props, "followReplanCooldownTicks", followReplanCooldownTicks);
        stuckTicks = readInt(props, "stuckTicks", stuckTicks);
        smoothYawAccelMax = readAccel(props, "smoothYawAccelMax", smoothYawAccelMax);
        smoothPitchAccelMax = readAccel(props, "smoothPitchAccelMax", smoothPitchAccelMax);

        // 旧版本（无 configVersion）里 allowParkourAscend 只是“预留未启用”的占位；升级后默认启用。
        if (props.getProperty("configVersion") == null) {
            allowParkourAscend = true;
        }
        int configVersion = readConfigVersion(props);
        if (configVersion < 4) {
            // v4：权重体系上线，跑酷落点放置默认关闭。
            allowParkourPlace = false;
            parkourWeight = 4;
            placeWeight = 4;
            parkourPlaceWeight = 0;
        }

        LOGGER.info("[AutoBridge Special] pathing config loaded: hud={} diagonal={} place={} break={} door={} down={} parkour={} ascend={} climb={} swim={} async={} sprint={} fall={} nodes={} budgetMs={} followRadius={} replan={}tick stuck={}tick weights(parkour={},place={},parkourPlace={}) aStar(weight={},breakPenalty={},jumpPenalty={},waterTransition={},corridor={})",
                showHud, allowDiagonal, allowPlace, allowBreak, allowOpenDoors, allowDownward, allowParkour,
                allowParkourAscend, allowClimb, allowSwimming, useAsyncSearch, allowSprint,
                maxFallHeight, maxSearchNodes, searchBudgetMs, followRadius, followReplanCooldownTicks, stuckTicks,
                parkourWeight, placeWeight, parkourPlaceWeight,
                heuristicWeight, breakBlockAdditionalPenalty, jumpPenalty, waterTransitionPenalty, corridorPruning);

        save();
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("configVersion", "7");
        props.setProperty("showHud", String.valueOf(showHud));
        props.setProperty("showMinimap", String.valueOf(showMinimap));
        props.setProperty("minimapBiomeMode", String.valueOf(minimapBiomeMode));
        props.setProperty("minimapChunkGrid", String.valueOf(minimapChunkGrid));
        props.setProperty("minimapRadar", String.valueOf(minimapRadar));
        props.setProperty("minimapPath", String.valueOf(minimapPath));
        props.setProperty("minimapShowStats", String.valueOf(minimapShowStats));
        props.setProperty("minimapZoomIndex", String.valueOf(minimapZoomIndex));
        props.setProperty("allowDiagonal", String.valueOf(allowDiagonal));
        props.setProperty("allowPlace", String.valueOf(allowPlace));
        props.setProperty("allowBreak", String.valueOf(allowBreak));
        props.setProperty("allowDownward", String.valueOf(allowDownward));
        props.setProperty("allowOpenDoors", String.valueOf(allowOpenDoors));
        props.setProperty("allowParkour", String.valueOf(allowParkour));
        props.setProperty("allowSprint", String.valueOf(allowSprint));
        props.setProperty("allowParkourAscend", String.valueOf(allowParkourAscend));
        props.setProperty("allowClimb", String.valueOf(allowClimb));
        props.setProperty("allowSwimming", String.valueOf(allowSwimming));
        props.setProperty("allowParkourPlace", String.valueOf(allowParkourPlace));
        props.setProperty("parkourWeight", String.valueOf(parkourWeight));
        props.setProperty("placeWeight", String.valueOf(placeWeight));
        props.setProperty("parkourPlaceWeight", String.valueOf(parkourPlaceWeight));
        props.setProperty("heuristicWeight", String.valueOf(heuristicWeight));
        props.setProperty("breakBlockAdditionalPenalty", String.valueOf(breakBlockAdditionalPenalty));
        props.setProperty("jumpPenalty", String.valueOf(jumpPenalty));
        props.setProperty("waterTransitionPenalty", String.valueOf(waterTransitionPenalty));
        props.setProperty("corridorPruning", String.valueOf(corridorPruning));
        props.setProperty("allowWaterBucketFall", String.valueOf(allowWaterBucketFall));
        props.setProperty("allowPlaceInFluidsSource", String.valueOf(allowPlaceInFluidsSource));
        props.setProperty("allowPlaceInFluidsFlow", String.valueOf(allowPlaceInFluidsFlow));
        props.setProperty("allowWalkOnMagmaBlocks", String.valueOf(allowWalkOnMagmaBlocks));
        props.setProperty("useAsyncSearch", String.valueOf(useAsyncSearch));
        props.setProperty("allowDiagonalVertical", String.valueOf(allowDiagonalVertical));
        props.setProperty("maxFallHeight", String.valueOf(maxFallHeight));
        props.setProperty("maxFallHeightBucket", String.valueOf(maxFallHeightBucket));
        props.setProperty("maxSearchNodes", String.valueOf(maxSearchNodes));
        props.setProperty("searchBudgetMs", String.valueOf(searchBudgetMs));
        props.setProperty("followRadius", String.valueOf(followRadius));
        props.setProperty("followReplanCooldownTicks", String.valueOf(followReplanCooldownTicks));
        props.setProperty("stuckTicks", String.valueOf(stuckTicks));
        props.setProperty("smoothYawAccelMax", String.valueOf(smoothYawAccelMax));
        props.setProperty("smoothPitchAccelMax", String.valueOf(smoothPitchAccelMax));
        try (OutputStream out = Files.newOutputStream(configPath())) {
            props.store(out, "AutoBridge Special - pathing settings");
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Special] failed to write pathing config: {}", e.toString());
        }
    }

    /** 在 2.0 / 3.0 / 5.0 / 8.0 之间循环跟随距离并保存。 */
    public static void cycleFollowRadius() {
        int idx = 0;
        for (int i = 0; i < FOLLOW_RADIUS_STEPS.length; i++) {
            if (Math.abs(FOLLOW_RADIUS_STEPS[i] - followRadius) < 1.0E-6D) {
                idx = i;
                break;
            }
        }
        followRadius = FOLLOW_RADIUS_STEPS[(idx + 1) % FOLLOW_RADIUS_STEPS.length];
        save();
    }

    private static boolean readBool(Properties props, String key, boolean fallback) {
        String raw = props.getProperty(key);
        return raw == null ? fallback : Boolean.parseBoolean(raw.trim());
    }

    private static int readWeight(Properties props, String key, int fallback) {
        int value = readInt(props, key, fallback);
        return Math.max(0, Math.min(10, value));
    }

    private static int readConfigVersion(Properties props) {
        String raw = props.getProperty("configVersion");
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int readInt(Properties props, String key, int fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Special] bad {} in pathing config, keeping {}", key, fallback);
            return fallback;
        }
    }

    private static double readDouble(Properties props, String key, double fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Special] bad {} in pathing config, keeping {}", key, fallback);
            return fallback;
        }
    }

    private static double readClampedDouble(Properties props, String key, double fallback,
                                            double min, double max) {
        double value = readDouble(props, key, fallback);
        if (!Double.isFinite(value)) {
            value = fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    /**
     * 读取瞄准加速度上限并夹到安全区间。
     *
     * <p>必须夹紧：加速度 &lt;= 0 会让平滑器永远转不动（{@code v_max = sqrt(2·a·|err|)} 恒为 0），
     * 表现为"寻路完全不转向"。上限 100000 是给极端调试留的余量，正常手感在数千量级。
     */
    private static double readAccel(Properties props, String key, double fallback) {
        double value = readDouble(props, key, fallback);
        if (!Double.isFinite(value) || value < MIN_SMOOTH_ACCEL || value > MAX_SMOOTH_ACCEL) {
            LOGGER.warn("[AutoBridge Special] {} out of range ({}), clamped to [{}, {}]",
                    key, value, MIN_SMOOTH_ACCEL, MAX_SMOOTH_ACCEL);
            return Math.max(MIN_SMOOTH_ACCEL, Math.min(MAX_SMOOTH_ACCEL, value));
        }
        return value;
    }
}
