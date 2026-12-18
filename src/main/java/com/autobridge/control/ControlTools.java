package com.autobridge.control;

import com.autobridge.core.FreeCamera;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.map.ConfluxMapIntegration;
import com.autobridge.core.OwnScreen;
import com.autobridge.path.view.ClientPathWorldView;
import com.autobridge.path.PathController;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.autobridge.path.model.Goal;
import com.autobridge.path.model.GoalBlock;
import com.autobridge.path.model.GoalNear;
import com.autobridge.api.Services;
import com.autobridge.api.ScreenOpener;
/** MCP/HTTP 控制工具的实现（全部在客户端主线程执行）。 */
public final class ControlTools {

    public static final class ToolException extends Exception {
        public ToolException(String message) {
            super(message);
        }
    }

    private ControlTools() {
    }

    public static JsonObject call(MinecraftClient client, String name, JsonObject args) throws ToolException {
        boolean known = switch (name) {
            case "get_state", "get_inventory", "get_nearby_entities", "find_standable", "navigation_status",
                 "look", "look_at", "set_movement", "stop_movement", "jump", "navigate_to", "follow_entity",
                 "stop_navigation", "send_chat", "stop_all", "open_panel", "close_panel", "screenshot", "ui_click",
                 "ui_scroll", "ui_drag", "minimap_action" -> true;
            default -> false;
        };
        if (!known) {
            throw new ToolException("未知工具：" + name);
        }
        ClientPlayerEntity player = client.player;
        ClientWorld world = client.world;
        if (player == null || world == null) {
            throw new ToolException("玩家尚未进入世界");
        }

        boolean readOnly = switch (name) {
            case "get_state", "get_inventory", "get_nearby_entities", "find_standable", "navigation_status",
                 "screenshot" -> true;
            default -> false;
        };
        boolean stopTool = name.equals("stop_movement") || name.equals("stop_navigation") || name.equals("stop_all")
                || name.equals("close_panel");
        if (!readOnly && !stopTool) {
            if (ControlBridge.isPaused()) {
                throw new ToolException("AI 控制已暂停（在游戏内按 K 恢复）");
            }
            if (FreeCamera.isActive()) {
                throw new ToolException("自由相机选点中，无法执行控制操作（按 F4 关闭）");
            }
            if (client.currentScreen != null && !(client.currentScreen instanceof OwnScreen)) {
                throw new ToolException("当前打开了界面：" + client.currentScreen.getTitle().getString());
            }
        }

        return switch (name) {
            case "get_state" -> stateJson(client, player, world);
            case "get_inventory" -> inventoryJson(player);
            case "get_nearby_entities" -> nearbyEntitiesJson(client, player, world, args);
            case "find_standable" -> findStandableJson(player, world, args);
            case "navigation_status" -> navigationJson();
            case "look" -> look(client, player, args);
            case "look_at" -> lookAt(player, args);
            case "set_movement" -> setMovement(client, player, args);
            case "stop_movement" -> {
                AiControl.clearIntent(client);
                yield movementJson();
            }
            case "jump" -> jump(args);
            case "navigate_to" -> navigateTo(client, player, world, args);
            case "follow_entity" -> followEntity(client, player, world, args);
            case "stop_navigation" -> {
                Services.pathing().stop("AI 停止寻路");
                yield navigationJson();
            }
            case "send_chat" -> sendChat(player, args);
            case "stop_all" -> stopAll(client);
            case "open_panel" -> openPanel(client, args);
            case "close_panel" -> closePanel(client);
            case "screenshot" -> screenshot(client, args);
            case "ui_click" -> uiClick(client, args);
            case "ui_scroll" -> uiScroll(client, args);
            case "ui_drag" -> uiDrag(client, args);
            case "minimap_action" -> minimapAction(client, args);
            default -> throw new ToolException("未知工具：" + name);
        };
    }

    // ---------------------------------------------------------------- read tools

    private static JsonObject stateJson(MinecraftClient client, ClientPlayerEntity player, ClientWorld world) {
        JsonObject out = new JsonObject();
        out.addProperty("control_running", ControlBridge.isRunning());
        out.addProperty("control_paused", ControlBridge.isPaused());
        if (ControlBridge.getUrl() != null) {
            out.addProperty("control_url", ControlBridge.getUrl());
        }

        JsonObject p = new JsonObject();
        p.addProperty("name", player.getName().getString());
        p.addProperty("x", player.getX());
        p.addProperty("y", player.getY());
        p.addProperty("z", player.getZ());
        BlockPos block = player.getBlockPos();
        p.addProperty("block_x", block.getX());
        p.addProperty("block_y", block.getY());
        p.addProperty("block_z", block.getZ());
        p.addProperty("yaw", player.getYaw());
        p.addProperty("pitch", player.getPitch());
        p.addProperty("health", player.getHealth());
        p.addProperty("max_health", player.getMaxHealth());
        p.addProperty("food", player.getHungerManager().getFoodLevel());
        p.addProperty("on_ground", player.isOnGround());
        p.addProperty("sneaking", player.isSneaking());
        p.addProperty("sprinting", player.isSprinting());
        p.addProperty("dimension", world.getRegistryKey().getValue().toString());
        p.addProperty("main_hand", itemId(player.getMainHandStack()));
        p.addProperty("off_hand", itemId(player.getOffHandStack()));
        JsonObject vel = new JsonObject();
        vel.addProperty("x", player.getVelocity().x);
        vel.addProperty("y", player.getVelocity().y);
        vel.addProperty("z", player.getVelocity().z);
        p.add("velocity", vel);
        out.add("player", p);

        JsonObject screen = new JsonObject();
        boolean open = client.currentScreen != null;
        screen.addProperty("open", open);
        screen.addProperty("title", open ? client.currentScreen.getTitle().getString() : "");
        out.add("screen", screen);

        out.add("navigation", navigationJson());
        out.add("minimap", ConfluxMapIntegration.statsJson());
        out.add("direct_movement", movementJson());
        out.add("auto_bridge", autoBridgeJson());
        out.add("free_camera", freeCameraJson());
        return out;
    }

    private static JsonObject inventoryJson(ClientPlayerEntity player) {
        PlayerInventory inv = player.getInventory();
        JsonObject out = new JsonObject();
        out.addProperty("selected_slot", inv.selectedSlot);
        out.add("main_hand", itemJson(player.getMainHandStack()));
        out.add("off_hand", itemJson(player.getOffHandStack()));
        JsonArray slots = new JsonArray();
        for (int i = 0; i < inv.main.size(); i++) {
            ItemStack stack = inv.main.get(i);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            JsonObject slot = new JsonObject();
            slot.addProperty("slot", i);
            slot.addProperty("item", itemId(stack));
            slot.addProperty("count", stack.getCount());
            slots.add(slot);
        }
        out.add("slots", slots);
        return out;
    }

    private static JsonObject nearbyEntitiesJson(MinecraftClient client, ClientPlayerEntity player,
                                                 ClientWorld world, JsonObject args) throws ToolException {
        double radius = clamp(optionalDouble(args, "radius", 16.0D), 1.0D, 64.0D);
        int limit = (int) clamp(optionalInt(args, "limit", 20), 1, 100);
        Box box = new Box(
                player.getX() - radius, player.getY() - radius, player.getZ() - radius,
                player.getX() + radius, player.getY() + radius, player.getZ() + radius);
        List<Entity> entities = world.getOtherEntities(player, box, e -> e != null && e.isAlive());
        List<JsonObject> rows = new ArrayList<>();
        for (Entity e : entities) {
            if (e == player) {
                continue;
            }
            double dist = e.squaredDistanceTo(player);
            JsonObject row = new JsonObject();
            row.addProperty("id", e.getId());
            row.addProperty("type", Registries.ENTITY_TYPE.getId(e.getType()).toString());
            row.addProperty("name", e.getName().getString());
            row.addProperty("x", e.getX());
            row.addProperty("y", e.getY());
            row.addProperty("z", e.getZ());
            row.addProperty("distance", Math.sqrt(dist));
            row.addProperty("alive", e.isAlive());
            row.addProperty("is_player", e instanceof PlayerEntity);
            rows.add(row);
        }
        rows.sort(Comparator.comparingDouble(r -> r.get("distance").getAsDouble()));
        JsonArray list = new JsonArray();
        for (int i = 0; i < rows.size() && i < limit; i++) {
            list.add(rows.get(i));
        }
        JsonObject out = new JsonObject();
        out.addProperty("radius", radius);
        out.addProperty("count", list.size());
        out.add("entities", list);
        return out;
    }

    private static JsonObject findStandableJson(ClientPlayerEntity player, ClientWorld world, JsonObject args)
            throws ToolException {
        int bx = MathHelper.floor(requireDouble(args, "x"));
        int bz = MathHelper.floor(requireDouble(args, "z"));
        int hintY = optionalInt(args, "y_hint", player.getBlockY());
        BlockPos pos = findNearestStandable(world, bx, bz, hintY);
        if (pos == null) {
            throw new ToolException("该列没有可站立的位置（x=" + bx + ", z=" + bz + "）");
        }
        JsonObject out = new JsonObject();
        out.addProperty("x", pos.getX());
        out.addProperty("y", pos.getY());
        out.addProperty("z", pos.getZ());
        return out;
    }

    // ---------------------------------------------------------------- look / move

    private static JsonObject look(MinecraftClient client, ClientPlayerEntity player, JsonObject args)
            throws ToolException {
        ensureNotBridging();
        double yaw = requireDouble(args, "yaw");
        double pitch = requireDouble(args, "pitch");
        SmoothAim.reset();
        VanillaInteraction.reset(client);
        float y = MathHelper.wrapDegrees((float) yaw);
        float p = MathHelper.clamp((float) pitch, -90.0F, 90.0F);
        player.setYaw(y);
        player.setPitch(p);
        player.setHeadYaw(y);
        JsonObject out = new JsonObject();
        out.addProperty("yaw", y);
        out.addProperty("pitch", p);
        return out;
    }

    private static JsonObject lookAt(ClientPlayerEntity player, JsonObject args) throws ToolException {
        ensureNotBridging();
        double tx = requireDouble(args, "x");
        double ty = requireDouble(args, "y");
        double tz = requireDouble(args, "z");
        SmoothAim.reset();
        VanillaInteraction.reset(MinecraftClient.getInstance());
        double dx = tx - player.getX();
        double dy = ty - player.getEyeY();
        double dz = tz - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F);
        float pitch = MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, horiz)), -90.0F, 90.0F);
        player.setYaw(yaw);
        player.setPitch(pitch);
        player.setHeadYaw(yaw);
        JsonObject out = new JsonObject();
        out.addProperty("yaw", yaw);
        out.addProperty("pitch", pitch);
        return out;
    }

    private static JsonObject setMovement(MinecraftClient client, ClientPlayerEntity player, JsonObject args)
            throws ToolException {
        ensureNotBridging();
        boolean forward = optionalBool(args, "forward", false);
        boolean backward = optionalBool(args, "backward", false);
        boolean left = optionalBool(args, "left", false);
        boolean right = optionalBool(args, "right", false);
        boolean jump = optionalBool(args, "jump", false);
        Services.pathing().stop("AI 手动移动");
        AiControl.setIntent(forward, backward, left, right, jump);
        return movementJson();
    }

    private static JsonObject jump(JsonObject args) throws ToolException {
        ensureNotBridging();
        int ticks = (int) clamp(optionalInt(args, "ticks", 3), 1, 20);
        AiControl.jumpFor(ticks);
        JsonObject out = new JsonObject();
        out.addProperty("jump_ticks", ticks);
        return out;
    }

    // ---------------------------------------------------------------- navigation

    private static JsonObject navigateTo(MinecraftClient client, ClientPlayerEntity player, ClientWorld world,
                                         JsonObject args) throws ToolException {
        int bx = MathHelper.floor(requireDouble(args, "x"));
        int bz = MathHelper.floor(requireDouble(args, "z"));
        boolean hasY = hasNumber(args, "y");
        int hintY = hasY ? MathHelper.floor(requireDouble(args, "y")) : player.getBlockY();
        BlockPos goal;
        boolean exact = hasY;
        if (hasY) {
            int bottom = world.getBottomY();
            int top = bottom + world.getHeight() - 1;
            if (hintY < bottom || hintY > top) {
                throw new ToolException("目标高度超出世界范围：" + hintY);
            }
            goal = new BlockPos(bx, hintY, bz);
        } else {
            goal = findNearestStandable(world, bx, bz, hintY);
            if (goal == null) {
                throw new ToolException("目标列没有可站立的位置（x=" + bx + ", z=" + bz + "）");
            }
        }
        AiControl.clearIntent(client);
        if (FreeCamera.isActive()) {
            FreeCamera.exit(client);
        }
        if (!Services.pathing().startGoto(goal)) {
            throw new ToolException(Services.pathing().getStatusText());
        }
        JsonObject out = navigationJson();
        out.addProperty("exact", exact);
        out.addProperty("adjusted", false);
        return out;
    }

    private static JsonObject followEntity(MinecraftClient client, ClientPlayerEntity player, ClientWorld world,
                                          JsonObject args) throws ToolException {
        int entityId = requireInt(args, "entity_id");
        Entity entity = world.getEntityById(entityId);
        if (entity == null || !entity.isAlive() || entity == player) {
            throw new ToolException("无效的跟随目标 entity_id=" + entityId);
        }
        AiControl.clearIntent(client);
        if (FreeCamera.isActive()) {
            FreeCamera.exit(client);
        }
        if (!Services.pathing().startFollowEntity(entity)) {
            throw new ToolException(Services.pathing().getStatusText());
        }
        return navigationJson();
    }

    private static JsonObject openPanel(MinecraftClient client, JsonObject args) throws ToolException {
        if (FreeCamera.isActive()) {
            FreeCamera.exit(client);
        }
        int page = optionalInt(args, "page", 0);
        if (page < 0 || page > 5) {
            page = 0;
        }
        if (page == 5) {
            if (!ConfluxMapIntegration.openMap()) {
                throw new ToolException("地图入口已关闭或无法打开（可在 AutoBridge 设置中启用地图入口）");
            }
            JsonObject out = new JsonObject();
            out.addProperty("opened", true);
            out.addProperty("page", 5);
            return out;
        }
        Screen screen = ScreenOpener.createPathingPanel(page);
        client.setScreen(screen);
        JsonObject out = new JsonObject();
        out.addProperty("opened", true);
        out.addProperty("page", page);
        return out;
    }

    private static JsonObject closePanel(MinecraftClient client) {
        if (client.currentScreen != null) {
            client.setScreen(null);
        }
        JsonObject out = new JsonObject();
        out.addProperty("closed", true);
        return out;
    }

    private static JsonObject screenshot(MinecraftClient client, JsonObject args) throws ToolException {
        String raw = args.has("name") ? args.get("name").getAsString() : "ui";
        String clean = raw.replaceAll("[^a-zA-Z0-9_.-]", "_");
        if (clean.isEmpty()) {
            clean = "ui";
        }
        if (!clean.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) {
            clean = clean + ".png";
        }
        String fileName = "ai_" + clean;
        ScreenshotRecorder.saveScreenshot(client.runDirectory, fileName, client.getFramebuffer(), text -> {
        });
        JsonObject out = new JsonObject();
        out.addProperty("file", new java.io.File(new java.io.File(client.runDirectory, "screenshots"), fileName).getAbsolutePath());
        return out;
    }

    private static JsonObject uiClick(MinecraftClient client, JsonObject args) throws ToolException {
        if (client.currentScreen == null) {
            throw new ToolException("当前没有打开的界面");
        }
        double nx = requireDouble(args, "nx");
        double ny = requireDouble(args, "ny");
        int button = optionalInt(args, "button", 0);
        int sw = Math.max(1, client.getWindow().getScaledWidth());
        int sh = Math.max(1, client.getWindow().getScaledHeight());
        Screen screen = client.currentScreen;
        boolean handled = screen.mouseClicked(nx * sw, ny * sh, button);
        handled |= screen.mouseReleased(nx * sw, ny * sh, button);
        JsonObject out = new JsonObject();
        out.addProperty("handled", handled);
        out.addProperty("x", nx * sw);
        out.addProperty("y", ny * sh);
        return out;
    }

    private static JsonObject uiScroll(MinecraftClient client, JsonObject args) throws ToolException {
        if (client.currentScreen == null) {
            throw new ToolException("当前没有打开的界面");
        }
        double nx = requireDouble(args, "nx");
        double ny = requireDouble(args, "ny");
        double amount = args.has("amount") ? args.get("amount").getAsDouble() : 1.0D;
        int sw = Math.max(1, client.getWindow().getScaledWidth());
        int sh = Math.max(1, client.getWindow().getScaledHeight());
        boolean handled = client.currentScreen.mouseScrolled(nx * sw, ny * sh, 0.0D, amount);
        JsonObject out = new JsonObject();
        out.addProperty("handled", handled);
        return out;
    }

    private static JsonObject uiDrag(MinecraftClient client, JsonObject args) throws ToolException {
        if (client.currentScreen == null) {
            throw new ToolException("当前没有打开的界面");
        }
        double x1 = requireDouble(args, "nx1");
        double y1 = requireDouble(args, "ny1");
        double x2 = requireDouble(args, "nx2");
        double y2 = requireDouble(args, "ny2");
        int steps = Math.max(1, Math.min(60, optionalInt(args, "steps", 8)));
        int sw = Math.max(1, client.getWindow().getScaledWidth());
        int sh = Math.max(1, client.getWindow().getScaledHeight());
        client.currentScreen.mouseClicked(x1 * sw, y1 * sh, 0);
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            double mx = (x1 + (x2 - x1) * t) * sw;
            double my = (y1 + (y2 - y1) * t) * sh;
            client.currentScreen.mouseDragged(mx, my, 0, 0.0D, 0.0D);
        }
        client.currentScreen.mouseReleased(x2 * sw, y2 * sh, 0);
        JsonObject out = new JsonObject();
        out.addProperty("dragged", true);
        out.add("minimap", ConfluxMapIntegration.statsJson());
        return out;
    }

    private static JsonObject minimapAction(MinecraftClient client, JsonObject args) throws ToolException {
        int id = optionalInt(args, "button", 0);
        ConfluxMapIntegration.handleMapAction(id);
        JsonObject out = new JsonObject();
        out.addProperty("button", id);
        out.add("minimap", ConfluxMapIntegration.statsJson());
        return out;
    }

    private static JsonObject sendChat(ClientPlayerEntity player, JsonObject args) throws ToolException {
        String message = requireString(args, "message");
        if (message.isEmpty()) {
            throw new ToolException("message 不能为空");
        }
        if (message.length() > 256) {
            throw new ToolException("message 超过 256 字符");
        }
        if (message.startsWith("/")) {
            player.networkHandler.sendChatCommand(message.substring(1));
        } else {
            player.networkHandler.sendChatMessage(message);
        }
        JsonObject out = new JsonObject();
        out.addProperty("sent", message);
        return out;
    }

    private static JsonObject stopAll(MinecraftClient client) {
        AiControl.clearIntent(client);
        Services.pathing().stop("AI 停止全部");
        Services.bridging().stopFromControl("AI 停止全部");
        if (FreeCamera.isActive()) {
            FreeCamera.exit(client);
        }
        JsonObject out = new JsonObject();
        out.addProperty("stopped", true);
        out.addProperty("control_paused", ControlBridge.isPaused());
        return out;
    }

    // ---------------------------------------------------------------- state helpers

    private static JsonObject navigationJson() {
        PathController c = PathController.INSTANCE;
        JsonObject nav = new JsonObject();
        nav.addProperty("busy", c.isBusy());
        nav.addProperty("task", c.getTaskLabel());
        nav.addProperty("status", c.getStatusText());
        nav.addProperty("following", c.isFollowing());
        nav.addProperty("nodes_expanded", c.getNodesExpanded());
        nav.addProperty("partial", c.isPartialPath());
        Goal goal = c.getCurrentGoal();
        if (goal instanceof GoalBlock gb) {
            JsonObject g = new JsonObject();
            g.addProperty("x", gb.getX());
            g.addProperty("y", gb.getY());
            g.addProperty("z", gb.getZ());
            nav.add("goal", g);
        } else if (goal instanceof GoalNear gn) {
            JsonObject g = new JsonObject();
            g.addProperty("x", gn.getX());
            g.addProperty("y", gn.getY());
            g.addProperty("z", gn.getZ());
            nav.add("goal", g);
        }
        List<BlockPos> path = c.getCurrentPath();
        nav.addProperty("path_points", path == null ? 0 : path.size());
        nav.addProperty("path_index", c.getPathIndex());
        return nav;
    }

    private static JsonObject movementJson() {
        JsonObject m = new JsonObject();
        m.addProperty("forward", AiControl.isForward());
        m.addProperty("backward", AiControl.isBackward());
        m.addProperty("left", AiControl.isLeft());
        m.addProperty("right", AiControl.isRight());
        m.addProperty("jump", AiControl.isJumpIntent());
        m.addProperty("jump_ticks_remaining", AiControl.getJumpTicksLeft());
        return m;
    }

    private static JsonObject autoBridgeJson() {
        JsonObject b = new JsonObject();
        b.addProperty("bridging", Services.isBridging());
        b.addProperty("state", Services.bridging().getStateText());
        b.addProperty("confirmed_places", Services.bridging().getConfirmedPlaceCount());
        return b;
    }

    private static JsonObject freeCameraJson() {
        JsonObject f = new JsonObject();
        f.addProperty("active", FreeCamera.isActive());
        if (FreeCamera.isActive()) {
            f.addProperty("x", FreeCamera.getInterpolatedX(1.0F));
            f.addProperty("y", FreeCamera.getInterpolatedY(1.0F));
            f.addProperty("z", FreeCamera.getInterpolatedZ(1.0F));
            f.addProperty("yaw", FreeCamera.getYaw());
            f.addProperty("pitch", FreeCamera.getPitch());
            BlockPos target = FreeCamera.getTargetPreview();
            if (target != null) {
                JsonObject t = new JsonObject();
                t.addProperty("x", target.getX());
                t.addProperty("y", target.getY());
                t.addProperty("z", target.getZ());
                f.add("target", t);
            }
        }
        return f;
    }

    private static JsonObject itemJson(ItemStack stack) {
        JsonObject obj = new JsonObject();
        if (stack == null || stack.isEmpty()) {
            obj.addProperty("item", "minecraft:air");
            obj.addProperty("count", 0);
        } else {
            obj.addProperty("item", itemId(stack));
            obj.addProperty("count", stack.getCount());
        }
        return obj;
    }

    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "minecraft:air";
        }
        return Registries.ITEM.getId(stack.getItem()).toString();
    }

    private static void ensureNotBridging() throws ToolException {
        if (Services.isBridging()) {
            throw new ToolException("自动搭路接管中，无法执行该操作");
        }
    }

    // ---------------------------------------------------------------- terrain helpers

    private static boolean isStandable(ClientWorld world, int bx, int y, int bz) {
        ClientPathWorldView view = new ClientPathWorldView(world);
        if (!view.isChunkLoaded(bx >> 4, bz >> 4)) {
            return false;
        }
        return y - 1 >= view.getBottomY()
                && view.isWalkableOn(bx, y - 1, bz)
                && view.isPassable(bx, y, bz)
                && view.isPassable(bx, y + 1, bz);
    }

    private static BlockPos findNearestStandable(ClientWorld world, int bx, int bz, int hintY) {
        ClientPathWorldView view = new ClientPathWorldView(world);
        if (!view.isChunkLoaded(bx >> 4, bz >> 4)) {
            return null;
        }
        int bottom = view.getBottomY();
        int top = bottom + view.getHeight() - 1;
        BlockPos best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int supportY = bottom; supportY <= top; supportY++) {
            if (!view.isWalkableOn(bx, supportY, bz)) {
                continue;
            }
            int feetY = supportY + 1;
            if (!view.isPassable(bx, feetY, bz) || !view.isPassable(bx, feetY + 1, bz)) {
                continue;
            }
            int dist = Math.abs(feetY - hintY);
            if (dist < bestDist) {
                bestDist = dist;
                best = new BlockPos(bx, feetY, bz);
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- arg helpers

    private static boolean hasNumber(JsonObject args, String key) {
        JsonElement el = args.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber();
    }

    private static double requireDouble(JsonObject args, String key) throws ToolException {
        if (!hasNumber(args, key)) {
            throw new ToolException("缺少数字参数：" + key);
        }
        double value = args.get(key).getAsDouble();
        if (!Double.isFinite(value)) {
            throw new ToolException("参数不是有限数字：" + key);
        }
        return value;
    }

    private static double optionalDouble(JsonObject args, String key, double fallback) throws ToolException {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return fallback;
        }
        return requireDouble(args, key);
    }

    private static int requireInt(JsonObject args, String key) throws ToolException {
        if (!hasNumber(args, key)) {
            throw new ToolException("缺少整数参数：" + key);
        }
        return (int) Math.round(args.get(key).getAsDouble());
    }

    private static int optionalInt(JsonObject args, String key, int fallback) throws ToolException {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return fallback;
        }
        return requireInt(args, key);
    }

    private static boolean optionalBool(JsonObject args, String key, boolean fallback) throws ToolException {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return fallback;
        }
        JsonElement el = args.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new ToolException("参数必须是布尔值：" + key);
        }
        return el.getAsBoolean();
    }

    private static String requireString(JsonObject args, String key) throws ToolException {
        if (args == null || !args.has(key) || !args.get(key).isJsonPrimitive()
                || !args.get(key).getAsJsonPrimitive().isString()) {
            throw new ToolException("缺少字符串参数：" + key);
        }
        return args.get(key).getAsString();
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
