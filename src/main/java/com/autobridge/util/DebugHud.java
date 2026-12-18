package com.autobridge.util;

import com.autobridge.config.BridgeConfig;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.CameraSplit;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import com.autobridge.api.Services;
import com.autobridge.core.BridgeController;

/** 调试 HUD：状态 / 自由视角 vs 实体瞄准 / 潜行 / 探出δ / 拒绝原因 / 计数。 */
public final class DebugHud {

    private static final int WHITE = 0xFFFFFF;
    private static final int GREEN = 0x55FF55;
    private static final int RED = 0xFF5555;
    private static final int YELLOW = 0xFFFF55;
    private static final int GRAY = 0xAAAAAA;
    private static final int AQUA = 0x55FFFF;

    private DebugHud() {
    }

    public static void render(DrawContext context) {
        if (!BridgeConfig.debugHud) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.options.hudHidden) {
            return;
        }

        ClientPlayerEntity player = client.player;
        var controller = (BridgeController) Services.bridging();

        int x = 6;
        int y = 6;
        int step = 10;

        String mode = BridgeConfig.autoMode ? "AUTO" : "已关闭";
        boolean bridging = controller.isBridging();
        context.drawTextWithShadow(client.textRenderer,
                "AutoBridge Special  " + mode + "  " + (bridging ? "搭路中" : "待机")
                        + (BridgeConfig.spinMode != BridgeConfig.SpinMode.OFF
                                ? "  大陀螺(" + BridgeConfig.spinMode.displayName() + ")" : ""),
                x, y, bridging ? GREEN : GRAY);
        y += step;

        context.drawTextWithShadow(client.textRenderer,
                "状态: " + controller.getStateText(), x, y, bridging ? GREEN : YELLOW);
        y += step;

        context.drawTextWithShadow(client.textRenderer,
                String.format("画面(自由): %.1f/%.1f   实体(瞄准): %.1f/%.1f",
                        CameraSplit.getFreeYaw(), CameraSplit.getFreePitch(),
                        player.getYaw(), player.getPitch()),
                x, y, AQUA);
        y += step;

        context.drawTextWithShadow(client.textRenderer,
                "方向: " + controller.getDirectionText()
                        + String.format("   探出δ=%.3f   边缘阈值=%.2f", controller.getOverhangDelta(), BridgeConfig.edgeMargin)
                        + "   潜行: " + (player.isSneaking() ? "是" : "否")
                        + (controller.isForcedSneak() ? "(模组)" : ""),
                x, y, WHITE);
        y += step;

        context.drawTextWithShadow(client.textRenderer,
                "瞄准: " + controller.getAimText(), x, y, WHITE);
        y += step;

        var result = controller.getLastResult();
        if (result != null && !result.ok()) {
            context.drawTextWithShadow(client.textRenderer,
                    "拒绝: " + result.reason(), x, y, RED);
        } else {
            context.drawTextWithShadow(client.textRenderer,
                    "拒绝: " + controller.getRejectText(), x, y, GRAY);
        }
        y += step;

        context.drawTextWithShadow(client.textRenderer,
                "踩方块: " + (player.isOnGround() ? "是" : "否")
                        + "   手上=" + BridgeValidator.heldDescription(player),
                x, y, WHITE);
        y += step;

        int confirmed = controller.getConfirmedPlaceCount();
        double avg = controller.getAverageBlocksPerSecond();
        context.drawTextWithShadow(client.textRenderer,
                "放成: " + confirmed + " 次   平均 " + String.format("%.2f", avg) + " 块/秒",
                x, y, confirmed > 0 ? GREEN : GRAY);
    }
}
