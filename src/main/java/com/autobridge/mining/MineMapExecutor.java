package com.autobridge.mining;

import com.autobridge.api.Services;
import com.autobridge.config.PathingConfig;
import com.autobridge.path.PathController;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 地图右键「寻路并自动挖矿」的过渡执行器（独立于地图界面，便于复用/控制桥调用）。
 *
 * <p>目标区域较远或区块未加载时，先用普通寻路前往目标位置；当玩家到达区域附近且
 * 中心区块已加载后，再把 {@link MineController} 的任务切到该位置为中心的区域挖掘：
 * 使用挖矿页当前选中的矿种/全部方块模式、水平半径和自动拾取设置。</p>
 */
public final class MineMapExecutor {

    public static final MineMapExecutor INSTANCE = new MineMapExecutor();

    private static final double START_DISTANCE = 20.0D;
    private static final double ARRIVED_FALLBACK_DISTANCE = 48.0D;
    private static final int MAX_WAIT_TICKS = 12000;

    private boolean active;
    private BlockPos center;
    private int radius;
    private MineFilter filter;
    private boolean collectDrops;
    private int waitTicks;
    private int retryTicks;

    private MineMapExecutor() {
    }

    public boolean isActive() {
        return active;
    }

    public BlockPos center() {
        return center;
    }

    /**
     * 从地图等入口发起“前往此位置并自动挖矿”。
     *
     * @return null 表示已开始/已进入待过渡状态；否则返回失败原因
     */
    public String startAt(BlockPos target) {
        MinecraftClient client = MinecraftClient.getInstance();
        ClientPlayerEntity player = client == null ? null : client.player;
        if (player == null || client.world == null || target == null) {
            return "当前没有玩家或世界";
        }
        if (Services.isBridging()) {
            return "搭路接管中，请先停止搭路";
        }
        MineFilter snapshot = MineConfig.buildFilter();
        if (MineConfig.mode == MineFilter.Mode.ORES
                && (snapshot.ores() == null || snapshot.ores().isEmpty())) {
            return "还没有选择矿种（请在挖矿页点选矿石或开启全部方块模式）";
        }
        this.center = target.toImmutable();
        this.radius = MineConfig.radius;
        this.filter = snapshot;
        this.collectDrops = MineConfig.collectDrops;
        this.waitTicks = 0;
        this.retryTicks = 0;
        this.active = false;

        // 目标点较远时先用普通 A* 寻路（GOTO）到达，接近后再切换为挖矿专用搜索
        if (isReadyNearby(client, player, START_DISTANCE)) {
            if (startMiningNow(client, player)) {
                return null;
            }
            String status = PathController.INSTANCE.getStatusText();
            return status == null || status.isEmpty() ? "无法开始区域挖矿" : status;
        }
        // 目标较远时先用寻路前往地图点：主世界默认走地表模式，靠近后切换为挖矿专用搜索
        boolean started = PathingConfig.surfaceNavigation
                && client.world.getRegistryKey() == World.OVERWORLD
                ? Services.pathing().startSurfaceGoto(center.getX(), center.getZ(), center.getY())
                : PathController.INSTANCE.startGoto(this.center);
        if (!started) {
            String status = PathController.INSTANCE.getStatusText();
            return status == null || status.isEmpty() ? "无法前往该位置" : status;
        }
        this.active = true;
        return null;
    }

    public void cancel() {
        this.active = false;
        this.waitTicks = 0;
        this.retryTicks = 0;
    }

    public void reset() {
        cancel();
        this.center = null;
        this.filter = null;
    }

    /** 每 tick 推进；由 AutoBridgeClient 注册到 START_CLIENT_TICK。 */
    public void tick(MinecraftClient client) {
        if (!active) {
            return;
        }
        ClientPlayerEntity player = client == null ? null : client.player;
        ClientWorld world = client == null ? null : client.world;
        if (player == null || world == null || center == null) {
            cancel();
            return;
        }
        PathController controller = PathController.INSTANCE;
        if (controller.isMining()) {
            active = false;
            return;
        }
        if (++waitTicks > MAX_WAIT_TICKS) {
            cancel();
            notify(player, "前往地图挖矿点超时，已取消");
            return;
        }
        if (isReadyNearby(client, player, START_DISTANCE)) {
            if (startMiningNow(client, player)) {
                return;
            }
            if (++retryTicks > 60) {
                String status = controller.getStatusText();
                cancel();
                notify(player, "无法开始区域挖矿" + (status == null || status.isEmpty() ? "" : "：" + status));
            }
            return;
        }
        if (!controller.isBusy()) {
            // 寻路已结束（到达/失败/被停止）：若已在可接受距离就开挖，否则放弃并提示
            if (isReadyNearby(client, player, ARRIVED_FALLBACK_DISTANCE) && startMiningNow(client, player)) {
                return;
            }
            String status = controller.getStatusText();
            cancel();
            notify(player, "未能到达挖矿区域" + (status == null || status.isEmpty() ? "" : "：" + status));
        }
    }

    private boolean isReadyNearby(MinecraftClient client, ClientPlayerEntity player, double distance) {
        if (client == null || client.world == null || center == null) {
            return false;
        }
        if (!client.world.getChunkManager().isChunkLoaded(center.getX() >> 4, center.getZ() >> 4)) {
            return false;
        }
        double dx = player.getX() - (center.getX() + 0.5D);
        double dz = player.getZ() - (center.getZ() + 0.5D);
        return dx * dx + dz * dz <= distance * distance;
    }

    private boolean startMiningNow(MinecraftClient client, ClientPlayerEntity player) {
        PathController controller = PathController.INSTANCE;
        boolean ok = controller.startMining(center, radius, filter, collectDrops);
        if (ok) {
            active = false;
            notify(player, "已到达目标区域，开始区域挖矿");
        }
        return ok;
    }

    private static void notify(ClientPlayerEntity player, String message) {
        if (player != null && message != null && !message.isEmpty()) {
            player.sendMessage(Text.literal("[挖矿] " + message), true);
        }
    }
}
