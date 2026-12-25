package com.autobridge.control;

import com.autobridge.config.ControlBridgeConfig;
import com.autobridge.core.KeyBindings;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.autobridge.api.Services;
import com.autobridge.util.Log;

/**
 * 本地 AI/MCP 控制桥：只监听 127.0.0.1，Bearer token 鉴权。
 *
 * <p>把 HTTP 请求转到客户端主线程执行 {@link ControlTools}，并把地址与 token 写到
 * {@code ~/.autobridge/bridge.json} 供 MCP 服务自动发现。</p>
 */
public final class ControlBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("AutoBridge Control");
    private static final int MAX_PORT_TRIES = 10;
    private static final int TIMEOUT_SECONDS = 8;

    private static HttpServer server;
    private static ExecutorService executor;
    private static String token;
    private static String url;
    private static int boundPort;
    private static volatile boolean running;
    private static volatile boolean paused;

    private ControlBridge() {
    }

    public static synchronized void start() {
        if (running || !ControlBridgeConfig.enabled) {
            return;
        }
        HttpServer created = null;
        int port = 0;
        IOException lastError = null;
        for (int i = 0; i < MAX_PORT_TRIES; i++) {
            int candidate = ControlBridgeConfig.port + i;
            if (candidate > 65535) {
                break;
            }
            try {
                created = HttpServer.create(new InetSocketAddress("127.0.0.1", candidate), 0);
                port = candidate;
                break;
            } catch (IOException e) {
                lastError = e;
            }
        }
        if (created == null) {
            LOGGER.warn("[AutoBridge Control] failed to bind 127.0.0.1:{}..{}: {}",
                    ControlBridgeConfig.port, ControlBridgeConfig.port + MAX_PORT_TRIES - 1, lastError);
            return;
        }

        server = created;
        boundPort = port;
        token = generateToken();
        url = "http://127.0.0.1:" + port;
        executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "AutoBridge-Control");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.createContext("/call", ControlBridge::handleCall);
        server.createContext("/status", ControlBridge::handleStatus);
        server.start();
        running = true;
        paused = false;
        writeDiscoveryFile();
        LOGGER.info("[AutoBridge Control] bridge listening on {} (discovery: {})", url, discoveryPath());
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        boolean wasRunning = running;
        running = false;
        paused = false;
        url = null;
        token = null;
        boundPort = 0;
        if (wasRunning) {
            try {
                Files.deleteIfExists(discoveryPath());
            } catch (IOException e) {
                LOGGER.warn("[AutoBridge Control] failed to remove discovery file: {}", e.toString());
            }
            LOGGER.info("[AutoBridge Control] bridge stopped");
        }
    }

    public static synchronized void applyConfig() {
        if (ControlBridgeConfig.enabled) {
            start();
        } else {
            stop();
        }
    }

    public static boolean isEnabled() {
        return ControlBridgeConfig.enabled;
    }

    public static boolean isRunning() {
        return running;
    }

    public static boolean isPaused() {
        return paused;
    }

    public static String getUrl() {
        return url;
    }

    /** 供 {@code api.ControlStatusHolder} 使用的实例实现，避免界面层直接依赖本类。 */
    public static final com.autobridge.api.ControlStatus STATUS_ADAPTER = new com.autobridge.api.ControlStatus() {
        @Override
        public boolean isEnabled() {
            return ControlBridge.isEnabled();
        }

        @Override
        public boolean isRunning() {
            return ControlBridge.isRunning();
        }

        @Override
        public boolean isPaused() {
            return ControlBridge.isPaused();
        }

        @Override
        public String getUrl() {
            return ControlBridge.getUrl();
        }

        @Override
        public void applyConfig() {
            ControlBridge.applyConfig();
        }
    };

    public static int getPort() {
        return boundPort;
    }

    /** 游戏内按 K 暂停/恢复 AI 控制（暂停时清掉直接移动与寻路）。 */
    public static void tickStart(MinecraftClient client) {
        if (!running || client.player == null || client.world == null || client.currentScreen != null) {
            return;
        }
        boolean toggle = false;
        if (KeyBindings.toggleAi != null) {
            while (KeyBindings.toggleAi.wasPressed()) {
                toggle = true;
            }
        }
        if (!toggle) {
            return;
        }
        paused = !paused;
        if (paused) {
            AiControl.clearIntent(client);
            // 暂停不再直接 stop 掉任务：保留任务/账本状态并冻结执行；停止仍由 stop_* 工具单独触发。
            Services.pathing().setPaused(true);
            notifyPlayer(client, "AI 控制已暂停（按 K 恢复）");
        } else {
            Services.pathing().setPaused(false);
            notifyPlayer(client, "AI 控制已恢复");
        }
    }

    private static void handleCall(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 405, error("只支持 POST /call"));
                return;
            }
            if (!authorized(exchange)) {
                respond(exchange, 401, error("unauthorized"));
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject request;
            try {
                JsonElement parsed = JsonParser.parseString(body);
                if (!parsed.isJsonObject()) {
                    throw new IllegalArgumentException("body must be a JSON object");
                }
                request = parsed.getAsJsonObject();
            } catch (RuntimeException e) {
                respond(exchange, 400, error("无效 JSON：" + e.getMessage()));
                return;
            }
            JsonElement nameEl = request.get("name");
            if (nameEl == null || !nameEl.isJsonPrimitive() || !nameEl.getAsJsonPrimitive().isString()) {
                respond(exchange, 400, error("缺少字符串字段 name"));
                return;
            }
            String name = nameEl.getAsString();
            JsonObject args = new JsonObject();
            JsonElement argsEl = request.get("arguments");
            if (argsEl != null && argsEl.isJsonObject()) {
                args = argsEl.getAsJsonObject();
            }
            Log.debug("[Control] call {} {}", name, args);

            JsonObject response;
            try {
                JsonObject result = runOnClient(name, args);
                response = new JsonObject();
                response.addProperty("ok", true);
                response.add("result", result);
            } catch (ControlTools.ToolException e) {
                response = error(e.getMessage());
            } catch (Exception e) {
                LOGGER.warn("[AutoBridge Control] tool {} failed: {}", name, e.toString());
                response = error("内部错误：" + e.getMessage());
            }
            respond(exchange, 200, response);
        } catch (Throwable t) {
            LOGGER.warn("[AutoBridge Control] request failed: {}", t.toString());
            try {
                respond(exchange, 500, error("内部错误：" + t.getMessage()));
            } catch (IOException ignored) {
            }
        } finally {
            exchange.close();
        }
    }

    private static void handleStatus(HttpExchange exchange) throws IOException {
        try {
            if (!authorized(exchange)) {
                respond(exchange, 401, error("unauthorized"));
                return;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("running", running);
            out.addProperty("paused", paused);
            if (url != null) {
                out.addProperty("url", url);
            }
            respond(exchange, 200, out);
        } finally {
            exchange.close();
        }
    }

    private static JsonObject runOnClient(String name, JsonObject args) throws Exception {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            throw new ControlTools.ToolException("游戏尚未初始化");
        }
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        client.execute(() -> {
            try {
                future.complete(ControlTools.call(client, name, args));
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new ControlTools.ToolException("等待游戏主线程超时（游戏可能暂停/窗口失去焦点）");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ControlTools.ToolException te) {
                throw te;
            }
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new RuntimeException(cause);
        }
    }

    private static boolean authorized(HttpExchange exchange) {
        String expected = token;
        if (expected == null) {
            return false;
        }
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        String provided = header.substring("Bearer ".length()).trim();
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject error(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", false);
        obj.addProperty("error", message == null ? "unknown error" : message);
        return obj;
    }

    private static void respond(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String generateToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static Path discoveryPath() {
        String override = System.getenv("AUTOBRIDGE_DISCOVERY");
        if (override != null && !override.isBlank()) {
            return Paths.get(override.trim());
        }
        return Paths.get(System.getProperty("user.home"), ".autobridge", "bridge.json");
    }

    private static void writeDiscoveryFile() {
        try {
            Path path = discoveryPath();
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            JsonObject obj = new JsonObject();
            obj.addProperty("url", url);
            obj.addProperty("token", token);
            obj.addProperty("port", boundPort);
            MinecraftClient client = MinecraftClient.getInstance();
            String playerName = client != null && client.player != null ? client.player.getName().getString() : "";
            obj.addProperty("player", playerName);
            Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
            Files.writeString(tmp, obj.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.warn("[AutoBridge Control] failed to write discovery file: {}", e.toString());
        }
    }

    private static void notifyPlayer(MinecraftClient client, String message) {
        if (client != null && client.player != null) {
            client.player.sendMessage(Text.literal(message), true);
        }
    }
}
