package com.autobridge.core;

import com.autobridge.config.BridgeConfig;
import com.autobridge.mixin.KeyBindingAccessor;
import com.autobridge.core.OwnScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import org.lwjgl.glfw.GLFW;
import com.autobridge.api.Services;

/**
 * 全自动搭路主循环（符合原版行为的自动搭路）。
 *
 * <p>两阶段：
 * <ul>
 *   <li><b>待机</b>：模组完全不干预（不潜行、不瞄、不放、不做视角分离），只检测启动手势；</li>
 *   <li><b>接管</b>：走到边缘自动潜行 → 低头瞄准 → 真实射线校验 → 原版交互管理器放置；
 *       画面走 {@link CameraSplit} 的自由视角。</li>
 * </ul>
 *
 * <p>启动手势由 {@link BridgeConfig.StartMode} 决定（A/B/C/E）。手势用「物理按键状态」检测
 * （GLFW 直接读），与模组自己强制按下的潜行键互不干扰。
 */
public class BridgeController implements com.autobridge.api.BridgingService {

    private static final int AIR_GRACE_TICKS = 4;

    /** 边缘记忆（同普通版 SNEAK_EDGE_MEMORY_TICKS）：离开边缘 1 tick 防抖。 */
    private static final int EDGE_MEMORY_TICKS = 1;

    /** 双击潜行键的间隔窗口（tick，约 0.35s）。 */
    private static final int DOUBLE_TAP_WINDOW_TICKS = 7;

    /** E 模式需要连续蹲住多少 tick 才算启动。 */
    private static final int SNEAK_HOLD_TICKS = 2;

    /** 大陀螺模式每 tick 旋转的角度。 */
    private static final float SPIN_DEGREES_PER_TICK = 45.0F;

    /** 大陀螺模式的俯仰角（正数 = 低头）。 */
    private static final float SPIN_PITCH_DEGREES = 45.0F;

    private static final Direction[] HORIZONTALS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    private int tickCounter = 0;

    private int placeCooldown = 0;

    private int airTicks = 0;

    /** 是否已进入「接管」（armed）。 */
    private boolean bridging = false;

    private boolean forcedSneak = false;

    /** 不蹲搭时：本 tick 是否开启原版边缘钳制（供 PlayerEntityClipMixin 读取）。 */
    private boolean clampActive = false;

    // 大陀螺模式
    private float spinYaw = 0.0F;

    private boolean spinWasOn = false;

    private int idleTicks = 0;

    private int confirmedPlaceCount = 0;

    private int firstPlacedAt = -1;

    private int lastPlacedAt = -1;

    private int ticksSinceEdge = EDGE_MEMORY_TICKS;

    private BlockPos pendingPlacePos = null;

    private BridgeValidator.Result lastResult = null;

    private String stateText = "待机";

    private String aimText = "-";

    private String rejectText = "-";

    private String directionText = "-";

    private float overhangDelta = -1.0F;

    // 启动手势状态
    private int sneakHoldCounter = 0;

    private boolean prevSneakPhysical = false;

    private int lastSneakTapTick = -100;

    private boolean prevToggleKeyDown = false;

    // ---------------------------------------------------------------- getters

    @Override
    public boolean isBridging() {
        return bridging;
    }

    public BridgeValidator.Result getLastResult() {
        return lastResult;
    }

    @Override
    public String getStateText() {
        return stateText;
    }

    public String getAimText() {
        return aimText;
    }

    public String getRejectText() {
        return rejectText;
    }

    public String getDirectionText() {
        return directionText;
    }

    public float getOverhangDelta() {
        return overhangDelta;
    }

    @Override
    public int getConfirmedPlaceCount() {
        return confirmedPlaceCount;
    }

    public int getLastPlacedAt() {
        return lastPlacedAt;
    }

    public int getTickCounter() {
        return tickCounter;
    }

    public boolean isForcedSneak() {
        return forcedSneak;
    }

    public boolean isClampActive() {
        return clampActive;
    }

    public double getAverageBlocksPerSecond() {
        int span = tickCounter - firstPlacedAt;
        if (firstPlacedAt < 0 || confirmedPlaceCount <= 0 || span <= 0) {
            return 0.0D;
        }
        return confirmedPlaceCount * 20.0D / span;
    }

    // ---------------------------------------------------------------- tick

    public void tickStart(MinecraftClient client) {
        tickCounter++;
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) {
            shutdown(client);
            return;
        }
        if (FreeCamera.isActive()) {
            if (bridging) {
                stop(client, player, "自由相机选点中");
            }
            releaseSneak(client);
            clampActive = false;
            if (CameraSplit.isSplitActive()) {
                CameraSplit.end(player);
                CameraSplit.reset();
            }
            stateText = "自由相机中";
            return;
        }
        // 大陀螺：
        //  - ENTITY：始终保持视角分离（相机/准星/移动用自由视角，实体朝向用来旋转）
        //  - VISUAL：实体朝向不动，只在渲染模型时加旋转偏移，不强制视角分离
        boolean spinEntity = BridgeConfig.spinMode == BridgeConfig.SpinMode.ENTITY;
        boolean spinOn = BridgeConfig.spinMode != BridgeConfig.SpinMode.OFF;
        if (spinEntity && !CameraSplit.isSplitActive()) {
            CameraSplit.begin(player);
        } else if (!spinEntity && !bridging && !Services.pathing().isBusy()
                && CameraSplit.isSplitActive()) {
            CameraSplit.end(player);
            CameraSplit.reset();
        }
        if (spinOn) {
            if (!spinWasOn) {
                spinYaw = CameraSplit.isSplitActive() ? CameraSplit.getFreeYaw() : player.getYaw();
                spinWasOn = true;
            }
        } else {
            spinWasOn = false;
        }
        if (client.currentScreen != null) {
            if (client.currentScreen instanceof OwnScreen) {
                // 打开自己的界面（寻路面板 / AbridgeMap 地图）：暂停搭路（保留状态），不强制结束
                releaseSneak(client);
                return;
            }
            stop(client, player, "有界面打开");
            return;
        }
        tickAutoBridge(client, player);
    }

    /**
     * 在 {@code END_CLIENT_TICK} 更新实体旋转：此时玩家 tick（含指向 prevYaw 的拷贝）已结束，
     * 写入新的 yaw 会让模型旋转有正常插值；且不干扰本 tick 已经发出的移动/交互包。
     */
    public void tickEnd(MinecraftClient client) {
        if (FreeCamera.isActive()) {
            return;
        }
        BridgeConfig.SpinMode mode = BridgeConfig.spinMode;
        if (mode == BridgeConfig.SpinMode.OFF) {
            return;
        }
        ClientPlayerEntity player = client.player;
        if (player == null) {
            return;
        }
        spinYaw = MathHelper.wrapDegrees(spinYaw + SPIN_DEGREES_PER_TICK);
        if (mode == BridgeConfig.SpinMode.ENTITY) {
            player.setYaw(spinYaw);
            player.setPitch(SPIN_PITCH_DEGREES);
            player.setHeadYaw(spinYaw);
        }
    }

    @Override
    public float getSpinYaw() {
        return spinYaw;
    }

    @Override
    public float getSpinPitch() {
        return SPIN_PITCH_DEGREES;
    }

    private void tickAutoBridge(MinecraftClient client, ClientPlayerEntity player) {
        clampActive = false;
        if (!BridgeConfig.autoMode) {
            stop(client, player, "已关闭");
            return;
        }
        if (Services.pathing().isBusy()) {
            if (bridging) {
                stop(client, player, "寻路接管中");
            }
            return;
        }
        if (placeCooldown > 0) {
            placeCooldown--;
        }
        idleTicks++;
        confirmPendingPlacement(client);

        boolean holdingBlock = BridgeValidator.isHoldingBlock(player);
        boolean wantsToJump = isInputDown(client,
                ((KeyBindingAccessor) client.options.jumpKey).autobridge$getBoundKey());
        BlockPos support = BridgeAim.findFootBlock(player, client.world);
        boolean supported = support != null;

        // ---------- 启动手势采样（物理按键，独立于模组强制的潜行键）----------
        // 潜行键可能是键盘键也可能是鼠标键（用户可能绑在鼠标侧键），按 InputUtil.Key 分类读取。
        boolean sneakPhysical = isInputDown(client,
                ((KeyBindingAccessor) client.options.sneakKey).autobridge$getBoundKey());
        boolean sneakRising = sneakPhysical && !prevSneakPhysical;
        boolean doubleTap = false;
        if (sneakRising) {
            if (tickCounter - lastSneakTapTick <= DOUBLE_TAP_WINDOW_TICKS) {
                doubleTap = true;
                lastSneakTapTick = -100;
            } else {
                lastSneakTapTick = tickCounter;
            }
        }
        boolean toggleDown = isPhysicalKeyDown(client, BridgeConfig.toggleKeyCode);
        boolean toggleRising = toggleDown && !prevToggleKeyDown;
        prevSneakPhysical = sneakPhysical;
        prevToggleKeyDown = toggleDown;

        if (!bridging) {
            // ---------- 待机：只检测启动手势，其余一律不干预 ----------
            if (!tryStart(client, player, holdingBlock, supported, wantsToJump,
                    sneakPhysical, doubleTap, toggleRising)) {
                setForcedSneak(client, false);
                if (BridgeConfig.spinMode != BridgeConfig.SpinMode.ENTITY) {
                    if (CameraSplit.isSplitActive()) {
                        CameraSplit.end(player);
                    }
                    CameraSplit.reset();
                }
                stateText = idleHint();
                return;
            }
            bridging = true;
            idleTicks = 0;
            ticksSinceEdge = EDGE_MEMORY_TICKS;
        } else if (tryToggleOff(doubleTap, toggleRising)) {
            // ---------- 已接管：B/C 模式的手势可再次切换关闭 ----------
            stop(client, player, "关闭接管");
            return;
        }

        // ---------- 接管中 ----------
        if (!holdingBlock) {
            setForcedSneak(client, false);
            faceFreeLook(player);
            stateText = "等待方块";
            checkTimeout(client, player);
            return;
        }

        float forward = player.input == null ? 0.0F : player.input.movementForward;
        float sideways = player.input == null ? 0.0F : player.input.movementSideways;
        float viewYaw = CameraSplit.isSplitActive() ? CameraSplit.getFreeYaw() : player.getYaw();
        Direction[] dirs = BridgeAim.movementDirections(viewYaw, forward, sideways);

        // 视角分离：有支撑且未按跳跃才启动（空中不启动）
        if (!CameraSplit.isSplitActive() && supported && !wantsToJump) {
            CameraSplit.begin(player);
        }
        if (!CameraSplit.isSplitActive()) {
            setForcedSneak(client, false);
            stateText = wantsToJump ? "按着跳跃键" : "悬空 / 空中";
            checkTimeout(client, player);
            return;
        }

        if (dirs.length == 0) {
            setForcedSneak(client, false);
            faceFreeLook(player);
            stateText = "按住方向键移动";
            checkTimeout(client, player);
            return;
        }

        // 边缘判定（有支撑 + 任一行进分量方向到边界，含 1 tick 记忆）
        boolean onEdgeNow = false;
        if (supported) {
            for (Direction d : dirs) {
                if (atTravelEdge(player, client.world, d)) {
                    onEdgeNow = true;
                    break;
                }
            }
        }
        ticksSinceEdge = onEdgeNow ? 0 : Math.min(ticksSinceEdge + 1, EDGE_MEMORY_TICKS + 1);

        // 普通版同款激活条件：有支撑 + 在边缘 + 手持方块 + 没按跳跃
        boolean active = supported && ticksSinceEdge <= EDGE_MEMORY_TICKS && !wantsToJump;
        boolean noSneak = BridgeConfig.stance == BridgeConfig.Stance.NO_SNEAK;

        // 不蹲搭：不按潜行键，改为开启原版边缘钳制（clipAtLedge 注入）防走落
        clampActive = active && noSneak;
        StringBuilder dirText = new StringBuilder();
        for (Direction d : dirs) {
            if (dirText.length() > 0) {
                dirText.append('+');
            }
            dirText.append(d.getName());
        }
        directionText = dirText.toString();
        setForcedSneak(client, active && !noSneak);

        if (!active) {
            if (!supported) {
                if (++airTicks >= AIR_GRACE_TICKS && BridgeConfig.startMode.usesTimeout()) {
                    stop(client, player, "悬空 / 掉落");
                    return;
                }
                stateText = "悬空 / 空中";
            } else if (wantsToJump) {
                airTicks = 0;
                stateText = "按着跳跃键";
            } else {
                airTicks = 0;
                stateText = "走向边缘";
            }
            faceFreeLook(player);
            checkTimeout(client, player);
            return;
        }
        airTicks = 0;

        // 对每个行进分量方向各算一个候选目标，用真实射线验证，选探出更深的那个放
        double reach = player.getBlockInteractionRange();
        BridgeAim.Aim aim = null;
        BridgeAim.Aimed aimed = null;
        double bestOverhang = -Double.MAX_VALUE;
        double maxOverhang = -1.0D;
        boolean anyTarget = false;
        for (Direction d : dirs) {
            BridgeAim.Aim candidate = BridgeAim.compute(client.world, support, d);
            if (candidate == null) {
                continue;
            }
            anyTarget = true;
            double oh = BridgeAim.overhang(player, candidate);
            if (oh > maxOverhang) {
                maxOverhang = oh;
            }
            BridgeAim.Aimed am = BridgeAim.aimAtFace(player, client.world, candidate, reach);
            if (am == null) {
                continue;
            }
            if (oh > bestOverhang) {
                bestOverhang = oh;
                aim = candidate;
                aimed = am;
            }
        }
        if (!anyTarget) {
            lastResult = null;
            overhangDelta = -1.0F;
            aimText = "-";
            faceFreeLook(player);
            stateText = "前方已有方块，不需要放";
            checkTimeout(client, player);
            return;
        }
        overhangDelta = (float) maxOverhang;
        if (aim == null || aimed == null) {
            lastResult = null;
            faceFreeLook(player);
            aimText = String.format("待探出  δ=%.3f", overhangDelta);
            stateText = "到边缘探出后再放";
            checkTimeout(client, player);
            return;
        }
        overhangDelta = (float) bestOverhang;

        // 应用瞄准角：实体低头瞄准（服务端看到的），画面仍由 CameraMixin 显示自由视角
        player.setYaw(aimed.yaw());
        player.setPitch(aimed.pitch());
        player.setHeadYaw(aimed.yaw());
        VanillaInteraction.wantEntityAimCrosshair();
        aimText = "目标" + shortPos(aim.target()) + " 面=" + aim.side().getName()
                + String.format(" yaw=%.1f pitch=%.1f δ=%.3f", aimed.yaw(), aimed.pitch(), overhangDelta);

        if (placeCooldown > 0) {
            stateText = "放置冷却";
            checkTimeout(client, player);
            return;
        }

        // 用原版准星射线校验实际命中面；通过后按住原版使用键，由原版 doItemUse 发包/挥手/限速
        VanillaInteraction.refreshCrosshair(client);
        HitResult crosshair = client.crosshairTarget;
        if (!(crosshair instanceof BlockHitResult hit)) {
            lastResult = BridgeValidator.Result.fail("准星未命中目标面");
            rejectText = lastResult.reason();
            stateText = "等待准星：" + lastResult.reason();
            checkTimeout(client, player);
            return;
        }
        lastResult = BridgeValidator.validate(client, aim, hit);
        if (!lastResult.ok()) {
            rejectText = lastResult.reason();
            stateText = "拒绝：" + lastResult.reason();
            checkTimeout(client, player);
            return;
        }

        VanillaInteraction.wantUse();
        placeCooldown = Math.max(0, BridgeConfig.placeCooldownTicks);
        pendingPlacePos = aim.target();
        rejectText = "-";
        stateText = BridgeConfig.stance == BridgeConfig.Stance.NO_SNEAK ? "搭路中（不蹲）" : "搭路中（潜行）";
        checkTimeout(client, player);
    }

    // ---------------------------------------------------------------- 启动手势

    private boolean tryStart(MinecraftClient client, ClientPlayerEntity player, boolean holdingBlock,
                             boolean supported, boolean wantsToJump, boolean sneakPhysical,
                             boolean doubleTap, boolean toggleRising) {
        boolean canArm = holdingBlock && !wantsToJump;
        BridgeConfig.StartMode mode = BridgeConfig.startMode;
        if (mode != BridgeConfig.StartMode.SNEAK_HOLD) {
            sneakHoldCounter = 0;
        }
        return switch (mode) {
            case SNEAK_EDGE -> {
                // A：自己按潜行 + 站在边缘 + 手持方块 → 立即启动
                yield canArm && supported && sneakPhysical && atSurfaceEdge(player, client.world);
            }
            case SNEAK_HOLD -> {
                // E：同 A，但连续蹲住 SNEAK_HOLD_TICKS 才启动
                if (canArm && supported && sneakPhysical && atSurfaceEdge(player, client.world)) {
                    sneakHoldCounter++;
                    if (sneakHoldCounter >= SNEAK_HOLD_TICKS) {
                        sneakHoldCounter = 0;
                        yield true;
                    }
                } else {
                    sneakHoldCounter = 0;
                }
                yield false;
            }
            case DOUBLE_SNEAK -> doubleTap && canArm;
            case KEYBIND -> toggleRising && canArm;
        };
    }

    private static boolean tryToggleOff(boolean doubleTap, boolean toggleRising) {
        return switch (BridgeConfig.startMode) {
            case DOUBLE_SNEAK -> doubleTap;
            case KEYBIND -> toggleRising;
            default -> false;
        };
    }

    private static String idleHint() {
        return switch (BridgeConfig.startMode) {
            case SNEAK_EDGE -> "待机 —— 手持方块，蹲在边缘即开始";
            case SNEAK_HOLD -> "待机 —— 手持方块，蹲在边缘保持一下即开始";
            case DOUBLE_SNEAK -> "待机 —— 手持方块，双击潜行键开始";
            case KEYBIND -> BridgeConfig.toggleKeyCode < 0
                    ? "待机 —— 先在设置页（]）自动搭路分组绑定一个键"
                    : "待机 —— 手持方块，按专用键开始";
        };
    }

    private static boolean isInputDown(MinecraftClient client, InputUtil.Key key) {
        if (key == null) {
            return false;
        }
        long handle = client.getWindow().getHandle();
        return switch (key.getCategory()) {
            case KEYSYM -> {
                int code = key.getCode();
                yield code >= GLFW.GLFW_KEY_SPACE && code <= GLFW.GLFW_KEY_LAST
                        && GLFW.glfwGetKey(handle, code) == GLFW.GLFW_PRESS;
            }
            case MOUSE -> {
                int code = key.getCode();
                yield code >= 0 && code <= GLFW.GLFW_MOUSE_BUTTON_LAST
                        && GLFW.glfwGetMouseButton(handle, code) == GLFW.GLFW_PRESS;
            }
            default -> false;
        };
    }

    private static boolean isPhysicalKeyDown(MinecraftClient client, int keyCode) {
        // 只接受合法 GLFW 键盘码，越界时 glfwGetKey 会每帧报 GLFW_INVALID_ENUM。
        if (keyCode < GLFW.GLFW_KEY_SPACE || keyCode > GLFW.GLFW_KEY_LAST) {
            return false;
        }
        long handle = client.getWindow().getHandle();
        return GLFW.glfwGetKey(handle, keyCode) == GLFW.GLFW_PRESS;
    }

    /**
     * 「站在某块的表面边缘」：脚下有支撑，且所站格的中心或任一水平相邻格是空气。
     * 比行进方向 + edgeMargin 的判定宽松，用作启动手势里的“边缘”条件。
     */
    private static boolean atSurfaceEdge(ClientPlayerEntity player, World world) {
        Box box = player.getBoundingBox();
        int y = MathHelper.floor(box.minY - 0.08D);
        BlockPos base = new BlockPos(MathHelper.floor(player.getX()), y, MathHelper.floor(player.getZ()));
        if (!isSolid(world, base)) {
            return true; // 已探出
        }
        for (Direction d : HORIZONTALS) {
            if (!isSolid(world, base.offset(d))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否已到「行进方向的方块边缘」——沿用本模组的 {@code edgeMargin} 设定：
     * 玩家中心距该方向边界不足 edgeMargin 且边界外是空气，或中心已探出到空气格上方。
     * 调用方已保证有脚下支撑（supported），不会把空中误判成边缘。
     */
    private static boolean atTravelEdge(ClientPlayerEntity player, World world, Direction dir) {
        Box box = player.getBoundingBox();
        int y = MathHelper.floor(box.minY - 0.08D);
        double cx = player.getX();
        double cz = player.getZ();
        int bx = MathHelper.floor(cx);
        int bz = MathHelper.floor(cz);
        if (!isSolid(world, new BlockPos(bx, y, bz))) {
            return true; // 中心已探出到空气格上方（仍由旁边方块支撑）
        }
        double m = Math.max(0.0D, BridgeConfig.edgeMargin);
        return switch (dir) {
            case EAST -> ((bx + 1) - cx < m) && !isSolid(world, new BlockPos(bx + 1, y, bz));
            case WEST -> (cx - bx < m) && !isSolid(world, new BlockPos(bx - 1, y, bz));
            case SOUTH -> ((bz + 1) - cz < m) && !isSolid(world, new BlockPos(bx, y, bz + 1));
            case NORTH -> (cz - bz < m) && !isSolid(world, new BlockPos(bx, y, bz - 1));
            default -> false;
        };
    }

    private void setForcedSneak(MinecraftClient client, boolean want) {
        if (want) {
            if (!client.options.sneakKey.isPressed()) {
                client.options.sneakKey.setPressed(true);
                forcedSneak = true;
            }
        } else if (forcedSneak) {
            client.options.sneakKey.setPressed(false);
            forcedSneak = false;
        }
    }

    private void releaseSneak(MinecraftClient client) {
        if (forcedSneak) {
            client.options.sneakKey.setPressed(false);
            forcedSneak = false;
        }
    }

    /** 没有可瞄准目标时，让实体朝向跟随自由视角（服务端/准星都恢复自然）。 */
    private static void faceFreeLook(ClientPlayerEntity player) {
        if (BridgeConfig.spinMode == BridgeConfig.SpinMode.ENTITY || !CameraSplit.isSplitActive()) {
            return;
        }
        player.setYaw(CameraSplit.getFreeYaw());
        player.setPitch(CameraSplit.getFreePitch());
    }

    private void confirmPendingPlacement(MinecraftClient client) {
        if (pendingPlacePos == null || client.world == null) {
            return;
        }
        if (isSolid(client.world, pendingPlacePos)) {
            confirmedPlaceCount++;
            lastPlacedAt = tickCounter;
            if (firstPlacedAt < 0) {
                firstPlacedAt = tickCounter;
            }
            idleTicks = 0;
            pendingPlacePos = null;
        }
    }

    private void checkTimeout(MinecraftClient client, ClientPlayerEntity player) {
        if (!BridgeConfig.startMode.usesTimeout()) {
            return;
        }
        int timeout = Math.max(1, BridgeConfig.idleTimeoutTicks);
        if (bridging && idleTicks >= timeout) {
            stop(client, player, "太久没有成功放置");
        }
    }

    @Override
    public void stopFromControl(String reason) {
        MinecraftClient client = MinecraftClient.getInstance();
        stop(client, client == null ? null : client.player, reason == null ? "AI 停止" : reason);
    }

    private void stop(MinecraftClient client, ClientPlayerEntity player, String reason) {
        VanillaInteraction.releaseNow(client);
        releaseSneak(client);
        if (BridgeConfig.spinMode != BridgeConfig.SpinMode.ENTITY) {
            if (player != null && CameraSplit.isSplitActive()) {
                CameraSplit.end(player);
            }
            CameraSplit.reset();
        }
        clampActive = false;
        bridging = false;
        idleTicks = 0;
        pendingPlacePos = null;
        airTicks = 0;
        ticksSinceEdge = EDGE_MEMORY_TICKS;
        sneakHoldCounter = 0;
        lastResult = null;
        aimText = "-";
        rejectText = "-";
        directionText = "-";
        overhangDelta = -1.0F;
        stateText = reason;
    }

    private void shutdown(MinecraftClient client) {
        VanillaInteraction.releaseNow(client);
        releaseSneak(client);
        CameraSplit.reset();
        clampActive = false;
        bridging = false;
        idleTicks = 0;
        pendingPlacePos = null;
        airTicks = 0;
        ticksSinceEdge = EDGE_MEMORY_TICKS;
        sneakHoldCounter = 0;
        stateText = "无玩家或世界";
        lastResult = null;
    }

    private static boolean isSolid(World world, BlockPos pos) {
        return !world.getBlockState(pos).getCollisionShape(world, pos).isEmpty();
    }

    private static String shortPos(BlockPos pos) {
        return "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }
}
