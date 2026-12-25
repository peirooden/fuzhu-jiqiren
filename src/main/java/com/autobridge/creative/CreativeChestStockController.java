package com.autobridge.creative;

import com.autobridge.core.BridgeAim;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.supply.SupplyConfig;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 创造模式“把蓝图材料放入附近标记箱”的独立执行控制器。
 *
 * <p>流程与 {@link com.autobridge.supply.SupplyController} 对偶：寻路到当前维度已标记的补给箱 →
 * 右键打开 → 统计箱内已有目标材料并从需求中扣除 → 用创造物品包把一批材料放进玩家空槽位，
 * 再原版 Shift 点击移入箱子 → 必要时前往下一个标记箱，直到整张蓝图所需材料已放入标记箱或箱子用尽。
 * 控制器不依赖建筑施工细节，只接收 {@code Map<Item, Integer>} 需求与箱子列表。</p>
 */
public final class CreativeChestStockController {

    public enum Phase {
        IDLE, PATHING, OPENING_CHEST, CHEST_SCREEN, DONE
    }

    public record ChestTarget(BlockPos pos) {
    }

    private record DepositMove(Item item, int count) {
    }

    private static final int SCREEN_OPEN_TIMEOUT_TICKS = 100;
    private static final int SCREEN_FLOW_TIMEOUT_TICKS = 600;
    private static final float AIM_TOLERANCE = 3.0F;

    private Phase phase = Phase.IDLE;
    private boolean finished;
    private String finishMessage = "";
    private String statusText = "";

    private final List<SupplyConfig.SupplyChest> chests = new ArrayList<>();
    private final Map<Item, Integer> remaining = new LinkedHashMap<>();
    private final Map<Item, Integer> initialDemand = new LinkedHashMap<>();
    private int chestIndex;
    private SupplyConfig.SupplyChest currentChest;
    private int chestsOpened;
    private int chestsFailed;
    private int depositedStacks;
    private int depositedItems;

    private int openTicks;
    private int screenFlowTicks;
    private int waitTicks;
    private boolean chestPrepared;
    private final Deque<DepositMove> moves = new ArrayDeque<>();
    private DepositMove pendingMove;
    private int pendingSourceScreenSlot = -1;

    // ---------------------------------------------------------------- lifecycle

    public boolean start(MinecraftClient client, ClientPlayerEntity player,
                         Map<Item, Integer> demand, List<SupplyConfig.SupplyChest> chestList) {
        reset(client);
        if (client == null || player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        if (!player.isCreative()) {
            statusText = "创造模式放料需要先切换到创造模式";
            return false;
        }
        String dimension = player.getWorld().getRegistryKey().getValue().toString();
        for (SupplyConfig.SupplyChest chest : chestList == null ? List.<SupplyConfig.SupplyChest>of() : chestList) {
            if (chest != null && chest.pos() != null && chest.dimension().equals(dimension)) {
                chests.add(chest);
            }
        }
        if (demand != null) {
            for (Map.Entry<Item, Integer> entry : demand.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    remaining.put(entry.getKey(), entry.getValue());
                    initialDemand.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (remaining.isEmpty()) {
            statusText = "蓝图没有需要放入标记箱的材料";
            return false;
        }
        if (chests.isEmpty()) {
            statusText = "当前维度没有已标记的补给箱（请先在补给页标记箱子）";
            return false;
        }
        chests.sort(Comparator.comparingDouble(c -> c.pos().getSquaredDistance(player.getBlockPos())));
        chestIndex = 0;
        currentChest = chests.get(0);
        phase = Phase.PATHING;
        finished = false;
        finishMessage = "";
        chestsOpened = 0;
        chestsFailed = 0;
        depositedStacks = 0;
        depositedItems = 0;
        statusText = "前往标记箱 (" + currentChest.pos().getX() + ", "
                + currentChest.pos().getY() + ", " + currentChest.pos().getZ() + ") 放入材料";
        return true;
    }

    public void reset(MinecraftClient client) {
        if (client != null && client.player != null
                && (phase == Phase.OPENING_CHEST || phase == Phase.CHEST_SCREEN)) {
            try {
                if (client.currentScreen != null) {
                    client.player.closeHandledScreen();
                }
            } catch (RuntimeException ignored) {
            }
            if (client.currentScreen != null) {
                client.setScreen(null);
            }
        }
        phase = Phase.IDLE;
        finished = false;
        finishMessage = "";
        statusText = "";
        chests.clear();
        remaining.clear();
        initialDemand.clear();
        currentChest = null;
        chestIndex = 0;
        chestsOpened = 0;
        chestsFailed = 0;
        depositedStacks = 0;
        depositedItems = 0;
        openTicks = 0;
        screenFlowTicks = 0;
        waitTicks = 0;
        chestPrepared = false;
        moves.clear();
        pendingMove = null;
        pendingSourceScreenSlot = -1;
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.DONE && !finished;
    }

    public boolean isFinished() {
        return finished;
    }

    public String statusText() {
        return statusText == null ? "" : statusText;
    }

    public String finishMessage() {
        return finishMessage == null ? "" : finishMessage;
    }

    public boolean needsPathing() {
        return phase == Phase.PATHING && isActive();
    }

    public boolean isLocalBusy() {
        return isActive() && (phase == Phase.OPENING_CHEST || phase == Phase.CHEST_SCREEN);
    }

    public ChestTarget pathTarget() {
        if (phase != Phase.PATHING || currentChest == null) {
            return null;
        }
        return new ChestTarget(currentChest.pos());
    }

    public void onPathFailed() {
        if (phase != Phase.PATHING) {
            return;
        }
        chestsFailed++;
        statusText = "无法到达标记箱，跳过";
        advanceChest();
    }

    public void onArrived(MinecraftClient client, ClientPlayerEntity player) {
        if (phase != Phase.PATHING || currentChest == null) {
            return;
        }
        phase = Phase.OPENING_CHEST;
        openTicks = 0;
        screenFlowTicks = 0;
        statusText = "打开标记箱...";
    }

    // ---------------------------------------------------------------- local tick (no screen)

    public void tickLocal(MinecraftClient client, ClientPlayerEntity player) {
        if (!isActive() || client == null || client.world == null) {
            return;
        }
        screenFlowTicks++;
        if (screenFlowTicks > SCREEN_FLOW_TIMEOUT_TICKS * 2) {
            finishWithError("创造模式放入标记箱超时");
            return;
        }
        if (phase == Phase.OPENING_CHEST) {
            tickOpeningChest(client, player);
        } else if (phase == Phase.CHEST_SCREEN) {
            finishWithError("标记箱界面意外关闭");
        }
    }

    private void tickOpeningChest(MinecraftClient client, ClientPlayerEntity player) {
        if (currentChest == null) {
            advanceChest();
            return;
        }
        if (client.currentScreen != null) {
            return;
        }
        openTicks++;
        if (openTicks > SCREEN_OPEN_TIMEOUT_TICKS) {
            statusText = "无法打开标记箱，跳过";
            chestsFailed++;
            advanceChest();
            return;
        }
        BlockPos chestPos = currentChest.pos();
        if (!isContainerBlock(client.world, chestPos)) {
            statusText = "标记位置不是箱子/木桶，跳过";
            chestsFailed++;
            advanceChest();
            return;
        }
        double reach = player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, client.world, chestPos, reach);
        if (aimed == null) {
            if (openTicks > 40) {
                statusText = "看不到标记箱，跳过";
                chestsFailed++;
                advanceChest();
            }
            return;
        }
        aimUseAt(client, player, chestPos, aimed);
    }

    private static void aimUseAt(MinecraftClient client, ClientPlayerEntity player, BlockPos blockPos,
                                 BridgeAim.Aimed aimed) {
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(client);
        if (!SmoothAim.isAimed(AIM_TOLERANCE)) {
            return;
        }
        HitResult hit = client.crosshairTarget;
        if (hit instanceof BlockHitResult bhr && bhr.getBlockPos().equals(blockPos)) {
            VanillaInteraction.wantUse();
        }
    }

    // ---------------------------------------------------------------- screen tick

    public boolean tickScreen(MinecraftClient client, ClientPlayerEntity player, Screen screen) {
        if (!isActive() || screen == null) {
            return false;
        }
        if (phase == Phase.OPENING_CHEST) {
            if (screen instanceof HandledScreen<?> hs
                    && hs.getScreenHandler() instanceof GenericContainerScreenHandler) {
                phase = Phase.CHEST_SCREEN;
                screenFlowTicks = 0;
                waitTicks = 2;
                chestPrepared = false;
                moves.clear();
                pendingMove = null;
                pendingSourceScreenSlot = -1;
                statusText = "读取标记箱并向其中放入材料...";
                return true;
            }
            return false;
        }
        if (phase != Phase.CHEST_SCREEN) {
            return false;
        }
        if (!(screen instanceof HandledScreen<?> hs)
                || !(hs.getScreenHandler() instanceof GenericContainerScreenHandler handler)) {
            return false;
        }
        screenFlowTicks++;
        if (screenFlowTicks > SCREEN_FLOW_TIMEOUT_TICKS) {
            failScreenAndFinish(client, player, "标记箱放料超时");
            return true;
        }
        if (waitTicks > 0) {
            waitTicks--;
            return true;
        }
        if (!chestPrepared) {
            prepareChest(handler);
            chestPrepared = true;
            waitTicks = 1;
            if (moves.isEmpty()) {
                closeCurrentScreen(client, player);
                chestsOpened++;
                if (remaining.isEmpty()) {
                    finishSuccess();
                } else {
                    advanceChest();
                }
                return true;
            }
            statusText = "向标记箱放入材料（剩余 " + moves.size() + " 组）...";
            return true;
        }
        if (pendingMove != null) {
            if (client.interactionManager != null) {
                client.interactionManager.clickSlot(handler.syncId, pendingSourceScreenSlot, 0,
                        SlotActionType.QUICK_MOVE, player);
            }
            depositedStacks++;
            depositedItems += pendingMove.count();
            pendingMove = null;
            pendingSourceScreenSlot = -1;
            waitTicks = 2;
            return true;
        }
        if (!moves.isEmpty()) {
            if (client.interactionManager == null) {
                failScreenAndFinish(client, player, "客户端交互管理器不可用");
                return true;
            }
            int containerSlots = handler.slots.size() - 36;
            if (containerSlots <= 0) {
                failScreenAndFinish(client, player, "容器槽位异常");
                return true;
            }
            int invIndex = findEmptyInventoryIndex(player);
            if (invIndex < 0) {
                failScreenAndFinish(client, player, "背包没有空位用于中转材料");
                return true;
            }
            DepositMove move = moves.poll();
            int packetSlot = CreativeInventorySupplier.packetSlotForInvIndex(invIndex);
            client.interactionManager.clickCreativeStack(
                    new ItemStack(move.item(), move.count()), packetSlot);
            pendingMove = move;
            pendingSourceScreenSlot = chestScreenSlotForInvIndex(invIndex, containerSlots);
            waitTicks = 1;
            return true;
        }
        closeCurrentScreen(client, player);
        chestsOpened++;
        if (remaining.isEmpty()) {
            finishSuccess();
        } else {
            advanceChest();
        }
        return true;
    }

    private void prepareChest(GenericContainerScreenHandler handler) {
        int containerSlots = Math.max(0, handler.slots.size() - 36);
        moves.clear();
        if (containerSlots <= 0) {
            return;
        }
        Map<Item, Integer> chestCounts = new LinkedHashMap<>();
        for (int i = 0; i < containerSlots; i++) {
            ItemStack stack = handler.getSlot(i).getStack();
            if (!stack.isEmpty()) {
                chestCounts.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        // 箱内已有目标材料先抵扣需求，避免重复塞满。
        for (Item item : new ArrayList<>(remaining.keySet())) {
            int have = chestCounts.getOrDefault(item, 0);
            int need = remaining.getOrDefault(item, 0);
            if (have <= 0 || need <= 0) {
                continue;
            }
            int left = need - Math.min(have, need);
            if (left > 0) {
                remaining.put(item, left);
            } else {
                remaining.remove(item);
            }
        }
        if (remaining.isEmpty()) {
            return;
        }
        List<ItemStack> simulated = new ArrayList<>(containerSlots);
        for (int i = 0; i < containerSlots; i++) {
            ItemStack stack = handler.getSlot(i).getStack();
            simulated.add(stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
        for (Item item : new ArrayList<>(remaining.keySet())) {
            int need = remaining.getOrDefault(item, 0);
            if (need <= 0) {
                continue;
            }
            int maxCount = Math.max(1, new ItemStack(item).getMaxCount());
            // 先补满箱内同类未满堆叠。
            for (int i = 0; i < simulated.size() && need > 0; i++) {
                ItemStack stack = simulated.get(i);
                if (!stack.isEmpty() && stack.getItem() == item && stack.getCount() < maxCount) {
                    int add = Math.min(need, maxCount - stack.getCount());
                    simulated.set(i, new ItemStack(item, stack.getCount() + add));
                    moves.add(new DepositMove(item, add));
                    need -= add;
                }
            }
            // 再占用空槽位。
            for (int i = 0; i < simulated.size() && need > 0; i++) {
                if (simulated.get(i).isEmpty()) {
                    int add = Math.min(need, maxCount);
                    simulated.set(i, new ItemStack(item, add));
                    moves.add(new DepositMove(item, add));
                    need -= add;
                }
            }
            if (need > 0) {
                remaining.put(item, need);
            } else {
                remaining.remove(item);
            }
        }
    }

    private static int findEmptyInventoryIndex(ClientPlayerEntity player) {
        if (player == null) {
            return -1;
        }
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().main.get(i);
            if (stack == null || stack.isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    /** GenericContainerScreenHandler 的玩家槽位：容器槽后先是主背包 9..35，再是快捷栏 0..8。 */
    private static int chestScreenSlotForInvIndex(int invIndex, int containerSlots) {
        return invIndex < 9 ? containerSlots + 27 + invIndex : containerSlots + (invIndex - 9);
    }

    // ---------------------------------------------------------------- flow helpers

    private void advanceChest() {
        if (remaining.isEmpty()) {
            finishSuccess();
            return;
        }
        chestIndex++;
        if (chestIndex >= chests.size()) {
            finishWithRemaining();
            return;
        }
        currentChest = chests.get(chestIndex);
        phase = Phase.PATHING;
        chestPrepared = false;
        moves.clear();
        pendingMove = null;
        pendingSourceScreenSlot = -1;
        statusText = "前往标记箱 (" + currentChest.pos().getX() + ", "
                + currentChest.pos().getY() + ", " + currentChest.pos().getZ() + ") 放入材料";
    }

    private void finishSuccess() {
        if (depositedItems <= 0) {
            finish("标记箱已有足够蓝图材料（打开箱子 " + chestsOpened + " 个）");
            return;
        }
        finish("已向标记箱放入材料：" + depositedStacks + " 组 / " + depositedItems
                + " 件（打开箱子 " + chestsOpened + " 个）");
    }

    private void finishWithRemaining() {
        StringBuilder sb = new StringBuilder("标记箱放料完成：已放入 ")
                .append(depositedItems).append(" 件（打开箱子 ").append(chestsOpened)
                .append("/").append(chests.size()).append("，失败 ").append(chestsFailed).append("）");
        if (!remaining.isEmpty()) {
            sb.append("；箱子空间不足，仍缺 ");
            int shown = 0;
            for (Map.Entry<Item, Integer> entry : remaining.entrySet()) {
                if (shown >= 5) {
                    sb.append("等 ").append(remaining.size()).append(" 种");
                    break;
                }
                if (shown > 0) {
                    sb.append("、");
                }
                sb.append(new ItemStack(entry.getKey()).getName().getString())
                        .append("×").append(entry.getValue());
                shown++;
            }
        }
        finish(sb.toString());
    }

    private void failScreenAndFinish(MinecraftClient client, ClientPlayerEntity player, String reason) {
        closeCurrentScreen(client, player);
        finishWithError(reason);
    }

    private void finishWithError(String reason) {
        finish(reason == null || reason.isEmpty() ? "创造模式放入标记箱失败" : reason);
    }

    private void finish(String message) {
        finished = true;
        phase = Phase.DONE;
        finishMessage = message == null ? "" : message;
        statusText = finishMessage;
        moves.clear();
        pendingMove = null;
        pendingSourceScreenSlot = -1;
    }

    private static void closeCurrentScreen(MinecraftClient client, ClientPlayerEntity player) {
        try {
            if (client.currentScreen instanceof HandledScreen<?>) {
                player.closeHandledScreen();
            } else if (client.currentScreen != null) {
                client.setScreen(null);
            }
        } catch (RuntimeException ignored) {
            client.setScreen(null);
        }
        if (client.currentScreen != null) {
            client.setScreen(null);
        }
    }

    private static boolean isContainerBlock(ClientWorld world, BlockPos pos) {
        if (world == null || pos == null) {
            return false;
        }
        BlockState state = world.getBlockState(pos);
        return state.isOf(Blocks.CHEST) || state.isOf(Blocks.TRAPPED_CHEST) || state.isOf(Blocks.BARREL);
    }
}
