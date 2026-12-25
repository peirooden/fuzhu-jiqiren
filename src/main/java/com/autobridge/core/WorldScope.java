package com.autobridge.core;

import cn.net.rms.abridgemap.core.model.WorldIdentity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.util.WorldSavePath;

import java.nio.file.Path;

/**
 * 当前客户端所在存档/服务器的稳定作用域标识。
 *
 * <p>单人存档复用 {@link WorldIdentity#singleplayerSave(Path)} 的 UUID 身份（位于存档目录内，
 * 重命名存档不变、新建同名存档会得到新身份）；多人服务器使用服务器地址。作用域字符串固定为
 * {@code serverId/worldId} 两段，可直接映射到配置目录做按存档隔离的数据存储，避免把 A 存档的
 * 标记或缓存带到 B 存档。</p>
 */
public final class WorldScope {

    private static Path cachedSaveRoot;
    private static String cachedLocalKey = "";
    private static String cachedRemoteAddress = "";
    private static String cachedRemoteKey = "";

    private WorldScope() {
    }

    /** 当前世界作用域键；未进入世界时返回空串。 */
    public static String currentKey(MinecraftClient client) {
        if (client == null || client.world == null) {
            return "";
        }
        try {
            if (client.isInSingleplayer() && client.getServer() != null) {
                Path saveRoot = client.getServer().getSavePath(WorldSavePath.ROOT).normalize();
                if (!saveRoot.equals(cachedSaveRoot)) {
                    WorldIdentity identity = WorldIdentity.singleplayerSave(saveRoot);
                    cachedSaveRoot = saveRoot;
                    cachedLocalKey = identity.serverId() + "/" + identity.worldId();
                }
                return cachedLocalKey;
            }
            String address = resolveAddress(client);
            if (!address.equals(cachedRemoteAddress)) {
                WorldIdentity identity = WorldIdentity.multiplayer(address);
                cachedRemoteAddress = address;
                cachedRemoteKey = identity.serverId() + "/" + identity.worldId();
            }
            return cachedRemoteKey;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String resolveAddress(MinecraftClient client) {
        ServerInfo server = client.getCurrentServerEntry();
        if (server != null && server.address != null && !server.address.isBlank()) {
            return server.address;
        }
        if (client.getNetworkHandler() != null && client.getNetworkHandler().getConnection() != null) {
            return client.getNetworkHandler().getConnection().getAddress().toString();
        }
        return "unknown";
    }

    /**
     * 把作用域键解析为 base/serverId/worldId/child 路径；键为空或格式不安全时返回 {@code null}。
     */
    public static Path resolveWorldFile(Path base, String worldKey, String child) {
        if (base == null || worldKey == null || worldKey.isEmpty() || child == null || child.isEmpty()) {
            return null;
        }
        String[] parts = worldKey.split("/", 2);
        if (parts.length != 2 || !isSafeSegment(parts[0]) || !isSafeSegment(parts[1])) {
            return null;
        }
        return base.resolve(parts[0]).resolve(parts[1]).resolve(child);
    }

    private static boolean isSafeSegment(String segment) {
        if (segment == null || segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
