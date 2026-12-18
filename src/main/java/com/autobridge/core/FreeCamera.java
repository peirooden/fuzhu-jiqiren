package com.autobridge.core;

import com.autobridge.mixin.KeyBindingAccessor;
import com.autobridge.core.KeyBindings;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;
import com.autobridge.api.Services;

/**
 * 自由相机选点（F4）。
 *
 * <p>参考 Freecam：相机位置/朝向与玩家实体完全分离，WASD 平移、跳跃键上升、潜行键下降、
 * 疾跑键加速，可穿过方块；期间冻结玩家输入（替换成空 {@link Input}），玩家身体仍正常渲染。
 * 不限制移动距离，可进入未加载区块；左键直接选取<b>相机绝对方块坐标</b>（向下取整）；
 * 右键或 F4 取消。</p>
 */
public final class FreeCamera {

    private static final double HORIZONTAL_SPEED = 0.75D;
    private static final double VERTICAL_SPEED = 0.55D;
    private static final double SPRINT_MULTIPLIER = 1.5D;
    private static final double DIAGONAL_MULTIPLIER = Math.sin(Math.toRadians(45.0D));
    private static final float LOOK_SCALE = 0.15F;

    private static boolean active;

    private static double x;
    private static double y;
    private static double z;

    private static double prevX;
    private static double prevY;
    private static double prevZ;

    private static float yaw;
    private static float pitch;

    private static Input savedInput;
    private static Perspective savedPerspective;
    private static BlockPos targetPreview;

    private FreeCamera() {
    }

    public static boolean isActive() {
        return active;
    }

    public static double getInterpolatedX(float tickDelta) {
        return prevX + (x - prevX) * tickDelta;
    }

    public static double getInterpolatedY(float tickDelta) {
        return prevY + (y - prevY) * tickDelta;
    }

    public static double getInterpolatedZ(float tickDelta) {
        return prevZ + (z - prevZ) * tickDelta;
    }

    public static float getYaw() {
        return yaw;
    }

    public static float getPitch() {
        return pitch;
    }

    public static BlockPos getTargetPreview() {
        return targetPreview;
    }

    public static void addMouseDelta(double deltaX, double deltaY) {
        yaw += (float) deltaX * LOOK_SCALE;
        pitch = MathHelper.clamp(pitch + (float) deltaY * LOOK_SCALE, -90.0F, 90.0F);
    }

    /** 每 tick（START_CLIENT_TICK）调用：处理 F4 开关与自由相机移动。 */
    public static void tick(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) {
            clearState();
            return;
        }
        if (client.currentScreen != null) {
            if (active) {
                exit(client);
            }
            return;
        }

        boolean togglePressed = false;
        if (KeyBindings.freeCamera != null) {
            while (KeyBindings.freeCamera.wasPressed()) {
                togglePressed = true;
            }
        }
        if (togglePressed) {
            if (active) {
                exit(client);
                notifyPlayer(player, "自由相机：已关闭");
            } else if (enter(client, player)) {
                notifyPlayer(player, "自由相机：WASD 移动 · " + keyName(client.options.jumpKey, "跳跃键")
                        + " 上升 · " + keyName(client.options.sneakKey, "潜行键")
                        + " 下降 · " + keyName(client.options.sprintKey, "疾跑键") + " 加速 · 左键选点 · 右键取消");
            }
        }

        if (!active) {
            return;
        }
        if (client.options.getPerspective() != Perspective.FIRST_PERSON) {
            client.options.setPerspective(Perspective.FIRST_PERSON);
        }

        prevX = x;
        prevY = y;
        prevZ = z;

        // 冻结玩家本体：水平速度清零，输入已被替换成空 Input
        player.setVelocity(0.0D, player.getVelocity().y, 0.0D);

        updateMovement(client, player);
        targetPreview = resolveTarget(client.world, x, y, z);
    }

    private static void updateMovement(MinecraftClient client, ClientPlayerEntity player) {
        double yawRad = Math.toRadians(yaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        boolean fast = client.options.sprintKey.isPressed();
        double h = HORIZONTAL_SPEED * (fast ? SPRINT_MULTIPLIER : 1.0D);
        double v = VERTICAL_SPEED * (fast ? SPRINT_MULTIPLIER : 1.0D);

        boolean straight = false;
        boolean strafe = false;
        double dx = 0.0D;
        double dz = 0.0D;

        if (client.options.forwardKey.isPressed()) {
            dx += forwardX * h;
            dz += forwardZ * h;
            straight = true;
        }
        if (client.options.backKey.isPressed()) {
            dx -= forwardX * h;
            dz -= forwardZ * h;
            straight = true;
        }
        if (client.options.rightKey.isPressed()) {
            dx += rightX * h;
            dz += rightZ * h;
            strafe = true;
        }
        if (client.options.leftKey.isPressed()) {
            dx -= rightX * h;
            dz -= rightZ * h;
            strafe = true;
        }
        if (straight && strafe) {
            dx *= DIAGONAL_MULTIPLIER;
            dz *= DIAGONAL_MULTIPLIER;
        }

        boolean up = isRawPressed(client, client.options.jumpKey);
        boolean down = isRawPressed(client, client.options.sneakKey);
        double dy = 0.0D;
        if (up) {
            dy += v;
        }
        if (down) {
            dy -= v;
        }

        double nx = x + dx;
        double ny = y + dy;
        double nz = z + dz;

        ClientWorld world = client.world;
        int bottom = world.getBottomY();
        int top = bottom + world.getHeight() - 1;
        ny = MathHelper.clamp(ny, bottom + 1.0D, top);

        // 不限制距离，也不要求目标区块已加载：自由相机可进入未加载区域
        x = nx;
        y = ny;
        z = nz;
    }

    /** 读取玩家当前绑定的按键（支持鼠标侧键，且不受切换潜行影响）。 */
    private static boolean isRawPressed(MinecraftClient client, KeyBinding binding) {
        if (client == null || binding == null) {
            return false;
        }
        InputUtil.Key key = ((KeyBindingAccessor) binding).autobridge$getBoundKey();
        if (key == null) {
            return binding.isPressed();
        }
        long handle = client.getWindow().getHandle();
        if (key.getCategory() == InputUtil.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(handle, key.getCode()) == GLFW.GLFW_PRESS;
        }
        if (key.getCategory() == InputUtil.Type.KEYSYM) {
            return GLFW.glfwGetKey(handle, key.getCode()) == GLFW.GLFW_PRESS;
        }
        return binding.isPressed();
    }

    private static String keyName(KeyBinding binding, String fallback) {
        try {
            if (binding != null) {
                String name = binding.getBoundKeyLocalizedText().getString();
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }

    public static boolean enter(MinecraftClient client, ClientPlayerEntity player) {
        if (active || client == null || client.world == null || player == null) {
            return false;
        }
        SmoothAim.reset();
        VanillaInteraction.reset(client);
        if (CameraSplit.isSplitActive()) {
            yaw = CameraSplit.getFreeYaw();
            pitch = CameraSplit.getFreePitch();
        } else {
            yaw = player.getYaw();
            pitch = player.getPitch();
        }
        x = prevX = player.getX();
        y = prevY = player.getEyeY();
        z = prevZ = player.getZ();

        savedInput = player.input;
        player.input = new Input();
        player.setVelocity(0.0D, player.getVelocity().y, 0.0D);

        savedPerspective = client.options.getPerspective();
        client.options.setPerspective(Perspective.FIRST_PERSON);

        active = true;
        targetPreview = resolveTarget(client.world, x, y, z);
        return true;
    }

    public static void exit(MinecraftClient client) {
        if (!active) {
            return;
        }
        active = false;
        ClientPlayerEntity player = client == null ? null : client.player;
        if (player != null && savedInput != null) {
            player.input = savedInput;
        }
        if (client != null && savedPerspective != null) {
            client.options.setPerspective(savedPerspective);
        }
        savedInput = null;
        savedPerspective = null;
        targetPreview = null;
    }

    public static boolean confirmTarget(MinecraftClient client) {
        if (!active || client == null || client.player == null || client.world == null) {
            return false;
        }
        ClientPlayerEntity player = client.player;
        BlockPos target = resolveTarget(client.world, x, y, z);
        targetPreview = target;
        if (target == null) {
            notifyPlayer(player, "自由相机：当前位置超出世界高度");
            return false;
        }
        exit(client);
        if (Services.pathing().startGoto(target)) {
            notifyPlayer(player, "前往 (" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ")");
            return true;
        }
        notifyPlayer(player, Services.pathing().getStatusText());
        return false;
    }

    public static void cancel(MinecraftClient client) {
        if (!active) {
            return;
        }
        ClientPlayerEntity player = client == null ? null : client.player;
        exit(client);
        notifyPlayer(player, "自由相机：已取消");
    }

    /** 选点直接使用相机的绝对方块坐标（向下取整）；仅超出世界高度时返回 null。 */
    private static BlockPos resolveTarget(ClientWorld world, double camX, double camY, double camZ) {
        if (world == null) {
            return null;
        }
        int bx = MathHelper.floor(camX);
        int by = MathHelper.floor(camY);
        int bz = MathHelper.floor(camZ);
        int bottom = world.getBottomY();
        int top = bottom + world.getHeight() - 1;
        if (by < bottom || by > top) {
            return null;
        }
        return new BlockPos(bx, by, bz);
    }

    private static void clearState() {
        active = false;
        savedInput = null;
        savedPerspective = null;
        targetPreview = null;
    }

    private static void notifyPlayer(ClientPlayerEntity player, String message) {
        if (player != null && message != null && !message.isEmpty()) {
            player.sendMessage(Text.literal(message), true);
        }
    }
}
