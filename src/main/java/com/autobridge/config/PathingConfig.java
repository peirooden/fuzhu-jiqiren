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

    /** 是否显示寻路 HUD 提示。 */
    public static boolean showHud = true;

    /** 是否允许打开 AbridgeMap 全屏地图（M 键 / 面板地图入口）。 */
    public static boolean showMinimap = true;

    /** AbridgeMap 全屏地图叠加当前路径与目标标记。 */
    public static boolean minimapPath = true;

    /** AbridgeMap 全屏地图显示 AutoBridge 性能统计。 */
    public static boolean minimapShowStats = false;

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

    /** 是否允许水中游泳疾跑（快速游泳/水中冲刺；关闭后仍可慢速游泳） */
    public static boolean allowSwimSprint = true;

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

    /**
     * 是否允许把岩浆块当作可站立支撑（默认关闭）。该值通过 {@code PathingOptions} 冻结后交给搜索/执行层；
     * 结构视图与 {@code PathBlockRules} 默认重载不直接读取此全局开关。
     */
    public static boolean allowWalkOnMagmaBlocks = false;

    /** 是否启用神桥（GodBridge）高级搭桥移动（默认关闭，同 Soprano allowGodBridge=false）。 */
    public static boolean allowGodBridge = false;

    /** 是否启用独立疾跑跳跃物理模拟（默认关闭，同 Soprano sprintJumping=false）。 */
    public static boolean sprintJumping = false;

    /** 疾跑跳跃模拟是否允许斜向路径。 */
    public static boolean sprintJumpDiagonals = true;

    /** 是否启用顶头跳（HeadHit，默认关闭，同 Soprano headHitters=false）。 */
    public static boolean headHitters = false;

    /** 界面上“寻路到地表”是否启用：地图右键默认走地表模式，关闭后恢复原版目标解析。 */
    public static boolean surfaceNavigation = true;

    /** 界面皮肤标识：pro（专业控制台）/ neon（赛博霓虹）/ minimal（极简终端）。 */
    public static String uiSkin = "pro";

    /** 顶头跳是否允许斜向移动。 */
    public static boolean headHittersDiagonal = true;

    /** 水桶落地允许的最大下落高度（格；需要 allowWaterBucketFall 且快捷栏/副手有水桶）。 */
    public static int maxFallHeightBucket = 5;

    /** 是否优先使用后台线程 + 世界快照异步寻路（失败时自动回退主线程）。 */
    public static boolean useAsyncSearch = true;

    /** 是否允许斜向上下移动（对角上升/下降）。 */
    public static boolean allowDiagonalVertical = true;

    /** 允许直接掉下去的最大高度（格），超过则绕路。 */
    public static int maxFallHeight = 3;

    /** A* 搜索节点上限（仅作硬安全上限；<= 0 表示关闭）。 */
    public static int maxSearchNodes = 30000;

    /** 单次搜索时间片预算（毫秒），主线程分片/异步工作线程每片推进时间。 */
    public static double searchBudgetMs = 2.0D;

    // ---- Soprano/Baritone 风格终止策略：时间预算为主，节点上限仅作安全兜底 ----

    /** 主超时下限/上限/默认值（毫秒）：已找到有效进展（离起点 > 5 格）后的时间预算。 */
    public static final long MIN_PRIMARY_TIMEOUT_MS = 50L;
    public static final long MAX_PRIMARY_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_PRIMARY_TIMEOUT_MS = 500L;

    /** 失败超时下限/上限/默认值（毫秒）：无论是否找到进展，搜索的绝对时间上限。 */
    public static final long MIN_FAILURE_TIMEOUT_MS = 100L;
    public static final long MAX_FAILURE_TIMEOUT_MS = 60_000L;
    public static final long DEFAULT_FAILURE_TIMEOUT_MS = 2_000L;

    /** 预规划（plan ahead）主超时下限/上限/默认值（毫秒）。 */
    public static final long MIN_PLAN_AHEAD_PRIMARY_TIMEOUT_MS = 50L;
    public static final long MAX_PLAN_AHEAD_PRIMARY_TIMEOUT_MS = 60_000L;
    public static final long DEFAULT_PLAN_AHEAD_PRIMARY_TIMEOUT_MS = 4_000L;

    /** 预规划（plan ahead）失败超时下限/上限/默认值（毫秒）。 */
    public static final long MIN_PLAN_AHEAD_FAILURE_TIMEOUT_MS = 100L;
    public static final long MAX_PLAN_AHEAD_FAILURE_TIMEOUT_MS = 120_000L;
    public static final long DEFAULT_PLAN_AHEAD_FAILURE_TIMEOUT_MS = 5_000L;

    /** 未加载区块边界抓取上限范围与默认值（对应 Soprano pathingMaxChunkBorderFetch）。 */
    public static final int MIN_CHUNK_BORDER_FETCH = 1;
    public static final int MAX_CHUNK_BORDER_FETCH = 1_000;
    public static final int DEFAULT_CHUNK_BORDER_FETCH = 50;

    /** 普通搜索主超时（毫秒）：已找到 >5 格有效进展后，超过此时间即结束并返回部分路径。 */
    public static long primaryTimeoutMS = DEFAULT_PRIMARY_TIMEOUT_MS;

    /** 普通搜索失败超时（毫秒）：搜索的绝对时间上限。 */
    public static long failureTimeoutMS = DEFAULT_FAILURE_TIMEOUT_MS;

    /** 预规划主超时（毫秒）。 */
    public static long planAheadPrimaryTimeoutMS = DEFAULT_PLAN_AHEAD_PRIMARY_TIMEOUT_MS;

    /** 预规划失败超时（毫秒）。 */
    public static long planAheadFailureTimeoutMS = DEFAULT_PLAN_AHEAD_FAILURE_TIMEOUT_MS;

    /** 未加载区块边界节点计数上限（替代旧硬编码 16，默认 50）。 */
    public static int pathingMaxChunkBorderFetch = DEFAULT_CHUNK_BORDER_FETCH;

    /** 诊断开关：是否记录移动计时（默认关闭）。 */
    public static boolean recordMovementTimings = false;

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
    public static boolean debugPathPlan = false;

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
        minimapPath = readBool(props, "minimapPath", minimapPath);
        minimapShowStats = readBool(props, "minimapShowStats", minimapShowStats);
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
        allowSwimSprint = readBool(props, "allowSwimSprint", allowSwimSprint);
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
        allowGodBridge = readBool(props, "allowGodBridge", allowGodBridge);
        sprintJumping = readBool(props, "sprintJumping", sprintJumping);
        sprintJumpDiagonals = readBool(props, "sprintJumpDiagonals", sprintJumpDiagonals);
        headHitters = readBool(props, "headHitters", headHitters);
        headHittersDiagonal = readBool(props, "headHittersDiagonal", headHittersDiagonal);
        surfaceNavigation = readBool(props, "surfaceNavigation", surfaceNavigation);
        String rawSkin = props.getProperty("uiSkin");
        if (rawSkin != null && !rawSkin.trim().isEmpty()) {
            uiSkin = rawSkin.trim().toLowerCase(java.util.Locale.ROOT);
        }
        debugPathPlan = readBool(props, "debugPathPlan", debugPathPlan);
        useAsyncSearch = readBool(props, "useAsyncSearch", useAsyncSearch);
        allowDiagonalVertical = readBool(props, "allowDiagonalVertical", allowDiagonalVertical);
        maxFallHeight = readInt(props, "maxFallHeight", maxFallHeight);
        maxFallHeightBucket = readInt(props, "maxFallHeightBucket", maxFallHeightBucket);
        maxSearchNodes = readInt(props, "maxSearchNodes", maxSearchNodes);
        searchBudgetMs = readDouble(props, "searchBudgetMs", searchBudgetMs);
        primaryTimeoutMS = readClampedLong(props, "primaryTimeoutMS", primaryTimeoutMS,
                MIN_PRIMARY_TIMEOUT_MS, MAX_PRIMARY_TIMEOUT_MS);
        failureTimeoutMS = readClampedLong(props, "failureTimeoutMS", failureTimeoutMS,
                MIN_FAILURE_TIMEOUT_MS, MAX_FAILURE_TIMEOUT_MS);
        planAheadPrimaryTimeoutMS = readClampedLong(props, "planAheadPrimaryTimeoutMS",
                planAheadPrimaryTimeoutMS, MIN_PLAN_AHEAD_PRIMARY_TIMEOUT_MS,
                MAX_PLAN_AHEAD_PRIMARY_TIMEOUT_MS);
        planAheadFailureTimeoutMS = readClampedLong(props, "planAheadFailureTimeoutMS",
                planAheadFailureTimeoutMS, MIN_PLAN_AHEAD_FAILURE_TIMEOUT_MS,
                MAX_PLAN_AHEAD_FAILURE_TIMEOUT_MS);
        pathingMaxChunkBorderFetch = readClampedInt(props, "pathingMaxChunkBorderFetch",
                pathingMaxChunkBorderFetch, MIN_CHUNK_BORDER_FETCH, MAX_CHUNK_BORDER_FETCH);
        recordMovementTimings = readBool(props, "recordMovementTimings", recordMovementTimings);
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

        LOGGER.info("[AutoBridge Special] pathing config loaded: hud={} diagonal={} place={} break={} door={} down={} parkour={} ascend={} climb={} swim={} swimSprint={} async={} sprint={} fall={} nodes={} budgetMs={} followRadius={} replan={}tick stuck={}tick weights(parkour={},place={},parkourPlace={}) aStar(weight={},breakPenalty={},jumpPenalty={},waterTransition={},corridor={}) timeouts(primary={}ms,failure={}ms,planAheadPrimary={}ms,planAheadFailure={}ms,chunkBorderFetch={},recordMovementTimings={})",
                showHud, allowDiagonal, allowPlace, allowBreak, allowOpenDoors, allowDownward, allowParkour,
                allowParkourAscend, allowClimb, allowSwimming, allowSwimSprint, useAsyncSearch, allowSprint,
                maxFallHeight, maxSearchNodes, searchBudgetMs, followRadius, followReplanCooldownTicks, stuckTicks,
                parkourWeight, placeWeight, parkourPlaceWeight,
                heuristicWeight, breakBlockAdditionalPenalty, jumpPenalty, waterTransitionPenalty, corridorPruning,
                primaryTimeoutMS, failureTimeoutMS, planAheadPrimaryTimeoutMS, planAheadFailureTimeoutMS,
                pathingMaxChunkBorderFetch, recordMovementTimings);
        LOGGER.info("[AutoBridge Special] movement features: godBridge={} sprintJump={} sprintJumpDiagonals={} headHitters={} headHittersDiagonal={}",
                allowGodBridge, sprintJumping, sprintJumpDiagonals, headHitters, headHittersDiagonal);

        applyMovementFeatureFlags();
        save();
    }

    /** 把配置开关同步到移动层静态功能开关（读取/保存配置和面板操作后调用）。 */
    public static void applyMovementFeatureFlags() {
        com.autobridge.path.movement.GodBridge.enabled = allowGodBridge;
        com.autobridge.path.movement.SprintJump.enabled = sprintJumping;
        com.autobridge.path.movement.SprintJump.diagonals = sprintJumpDiagonals;
        com.autobridge.path.movement.HeadHit.enabled = headHitters;
        com.autobridge.path.movement.HeadHit.diagonals = headHittersDiagonal;
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("configVersion", "12");
        props.setProperty("showHud", String.valueOf(showHud));
        props.setProperty("showMinimap", String.valueOf(showMinimap));
        props.setProperty("minimapPath", String.valueOf(minimapPath));
        props.setProperty("minimapShowStats", String.valueOf(minimapShowStats));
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
        props.setProperty("allowSwimSprint", String.valueOf(allowSwimSprint));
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
        props.setProperty("allowGodBridge", String.valueOf(allowGodBridge));
        props.setProperty("sprintJumping", String.valueOf(sprintJumping));
        props.setProperty("sprintJumpDiagonals", String.valueOf(sprintJumpDiagonals));
        props.setProperty("headHitters", String.valueOf(headHitters));
        props.setProperty("headHittersDiagonal", String.valueOf(headHittersDiagonal));
        props.setProperty("surfaceNavigation", String.valueOf(surfaceNavigation));
        props.setProperty("uiSkin", uiSkin == null ? "pro" : uiSkin);
        props.setProperty("useAsyncSearch", String.valueOf(useAsyncSearch));
        props.setProperty("allowDiagonalVertical", String.valueOf(allowDiagonalVertical));
        props.setProperty("maxFallHeight", String.valueOf(maxFallHeight));
        props.setProperty("debugPathPlan", String.valueOf(debugPathPlan));
        props.setProperty("maxFallHeightBucket", String.valueOf(maxFallHeightBucket));
        props.setProperty("maxSearchNodes", String.valueOf(maxSearchNodes));
        props.setProperty("searchBudgetMs", String.valueOf(searchBudgetMs));
        props.setProperty("primaryTimeoutMS", String.valueOf(primaryTimeoutMS));
        props.setProperty("failureTimeoutMS", String.valueOf(failureTimeoutMS));
        props.setProperty("planAheadPrimaryTimeoutMS", String.valueOf(planAheadPrimaryTimeoutMS));
        props.setProperty("planAheadFailureTimeoutMS", String.valueOf(planAheadFailureTimeoutMS));
        props.setProperty("pathingMaxChunkBorderFetch", String.valueOf(pathingMaxChunkBorderFetch));
        props.setProperty("recordMovementTimings", String.valueOf(recordMovementTimings));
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
        applyMovementFeatureFlags();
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

    private static long readLong(Properties props, String key, long fallback) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[AutoBridge Special] bad {} in pathing config, keeping {}", key, fallback);
            return fallback;
        }
    }

    private static long readClampedLong(Properties props, String key, long fallback,
                                        long min, long max) {
        long value = readLong(props, key, fallback);
        long clamped = Math.max(min, Math.min(max, value));
        if (clamped != value) {
            LOGGER.warn("[AutoBridge Special] {} out of range ({}), clamped to {}", key, value, clamped);
        }
        return clamped;
    }

    private static int readClampedInt(Properties props, String key, int fallback,
                                      int min, int max) {
        int value = readInt(props, key, fallback);
        int clamped = Math.max(min, Math.min(max, value));
        if (clamped != value) {
            LOGGER.warn("[AutoBridge Special] {} out of range ({}), clamped to {}", key, value, clamped);
        }
        return clamped;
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
