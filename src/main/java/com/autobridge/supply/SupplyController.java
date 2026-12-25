package com.autobridge.supply;

import com.autobridge.core.BridgeAim;
import com.autobridge.core.BridgeValidator;
import com.autobridge.core.SmoothAim;
import com.autobridge.core.VanillaInteraction;
import com.autobridge.core.BlockBreaker;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.CraftingScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.recipe.Ingredient;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 自动补给执行控制器（独立模块）。
 *
 * <p>流程：寻路到标记补给箱 → 右键打开 → 读取容器槽位 → 用 {@link RecipePlanner}
 * 对照补给清单算“拿什么/合什么”（只用服务器同步的合成表）→ Shift 点击整组取物 →
 * 关箱 → 2×2 在背包合成 / 3×3 用附近已有工作台或自动放置背包里的工作台（用完按
 * 背包空位决定拆回还是留下）→ 下一个箱子或结束。所有交互走原版槽位点击/按键。</p>
 */
public final class SupplyController {

    public enum Phase {
        IDLE, PATHING, OPENING_CHEST, CHEST_SCREEN, CRAFT_PREP, OPEN_TABLE, PLACE_TABLE,
        CRAFT_SCREEN, BREAK_TABLE, DONE
    }

    public record ChestTarget(BlockPos pos) {
    }

    private record ClickOp(int syncId, int slot, int button, SlotActionType action) {
    }

    private enum CraftKind {NONE, SMALL, BIG}

    private enum CraftStage {WAIT, FILL_BUILD, FILL_VERIFY, RESULT_BUILD, RESULT_VERIFY}

    private static final int SCREEN_OPEN_TIMEOUT_TICKS = 100;
    private static final int PLACE_TIMEOUT_TICKS = 100;
    private static final int SCREEN_FLOW_TIMEOUT_TICKS = 600;
    private static final float EAT_AIM_TOLERANCE = 3.0F;

    private Phase phase = Phase.IDLE;
    private boolean finished;
    private String finishMessage = "";
    private String statusText = "";

    private final List<SupplyConfig.SupplyChest> chests = new ArrayList<>();
    private final List<SupplyConfig.SupplyItem> wishes = new ArrayList<>();
    private final Map<Item, Integer> baselineStock = new HashMap<>();
    private int chestIndex;
    private SupplyConfig.SupplyChest currentChest;
    private int chestsOpened;
    private int chestsFailed;
    private int craftExecutions;

    private final Set<Item> unmetItems = new LinkedHashSet<>();
    private final Set<Item> unmetNotified = new LinkedHashSet<>();

    // ---------------------------------------------------------------- screen click queue

    private final Deque<ClickOp> clickQueue = new ArrayDeque<>();
    private int clickDelay;
    private int settleTicks;
    private int screenWait;

    // ---------------------------------------------------------------- chest screen

    private boolean chestPrepared;
    private List<RecipePlanner.CraftStep> pendingCrafts = new ArrayList<>();
    private int craftIndex;
    private int activeStepIndex = -1;
    private int stepRemaining;
    private int openTicks;
    private int screenFlowTicks;

    // ---------------------------------------------------------------- crafting screen

    private CraftKind craftKind = CraftKind.NONE;
    private CraftStage craftStage = CraftStage.WAIT;
    private int craftGridSize = 2;
    private List<CraftingRecipeIndex.Cell> expectedCells = new ArrayList<>();
    private int verifyRetries;
    private int craftTicks;

    // ---------------------------------------------------------------- table

    private BlockPos tablePos;
    private BlockPos placedTablePos;
    private BlockPos tableCell;
    private BridgeAim.Aim tablePlacementAim;
    private int tableSwapMain = -1;
    private int tableSwapHotbar = -1;
    private int tableSavedSelected;
    private int tableSwapDelay;
    private int tableRestoreDelay;
    private int placeTicks;
    private final BlockBreaker breaker = new BlockBreaker();
    private int breakSavedSlot = -1;
    private int pickupTicks;

    // ---------------------------------------------------------------- lifecycle

    public boolean start(MinecraftClient client, ClientPlayerEntity player, List<SupplyConfig.SupplyItem> wishList,
                         List<SupplyConfig.SupplyChest> chestList) {
        reset(client);
        if (client == null || player == null || client.world == null) {
            statusText = "无玩家或世界";
            return false;
        }
        chests.clear();
        wishes.clear();
        unmetItems.clear();
        unmetNotified.clear();
        String dimension = player.getWorld().getRegistryKey().getValue().toString();
        for (SupplyConfig.SupplyChest c : chestList) {
            if (c != null && c.pos() != null && c.dimension().equals(dimension)) {
                chests.add(c);
            }
        }
        for (SupplyConfig.SupplyItem w : wishList) {
            if (w != null && w.item() != null && w.count() > 0) {
                wishes.add(w);
            }
        }
        if (chests.isEmpty()) {
            statusText = "没有标记的补给箱（请先在功能模块里添加）";
            return false;
        }
        if (wishes.isEmpty()) {
            statusText = "补给清单为空（请先从箱子库存或合成表添加物品）";
            return false;
        }
        baselineStock.clear();
        baselineStock.putAll(playerInventoryCounts(player));
        sortChestsByDistance(player.getBlockPos());
        chestIndex = 0;
        currentChest = chests.get(0);
        phase = Phase.PATHING;
        finished = false;
        finishMessage = "";
        chestsOpened = 0;
        chestsFailed = 0;
        craftExecutions = 0;
        activeStepIndex = -1;
        pendingCrafts = new ArrayList<>();
        clickQueue.clear();
        breaker.reset();
        placedTablePos = null;
        statusText = "前往补给箱 (" + currentChest.pos().getX() + ", "
                + currentChest.pos().getY() + ", " + currentChest.pos().getZ() + ")";
        return true;
    }

    public void reset(MinecraftClient client) {
        if (client != null && client.player != null && client.currentScreen instanceof HandledScreen<?>) {
            Phase p = phase;
            if (p == Phase.CHEST_SCREEN || p == Phase.CRAFT_SCREEN || p == Phase.OPENING_CHEST
                    || p == Phase.OPEN_TABLE || p == Phase.BREAK_TABLE) {
                try {
                    client.player.closeHandledScreen();
                } catch (RuntimeException ignored) {
                }
            }
        }
        phase = Phase.IDLE;
        finished = false;
        finishMessage = "";
        statusText = "";
        chests.clear();
        wishes.clear();
        currentChest = null;
        chestIndex = 0;
        chestsOpened = 0;
        chestsFailed = 0;
        craftExecutions = 0;
        unmetItems.clear();
        unmetNotified.clear();
        baselineStock.clear();
        clickQueue.clear();
        clickDelay = 0;
        settleTicks = 0;
        screenWait = 0;
        chestPrepared = false;
        pendingCrafts = new ArrayList<>();
        craftIndex = 0;
        activeStepIndex = -1;
        stepRemaining = 0;
        openTicks = 0;
        screenFlowTicks = 0;
        craftKind = CraftKind.NONE;
        craftStage = CraftStage.WAIT;
        expectedCells = new ArrayList<>();
        verifyRetries = 0;
        craftTicks = 0;
        tablePos = null;
        placedTablePos = null;
        tableCell = null;
        tablePlacementAim = null;
        tableSwapMain = -1;
        tableSwapHotbar = -1;
        tableSwapDelay = 0;
        tableRestoreDelay = 0;
        placeTicks = 0;
        breaker.reset();
        breakSavedSlot = -1;
        pickupTicks = 0;
        SmoothAim.releasePrecise();
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.DONE && !finished;
    }

    public boolean isFinished() {
        return finished;
    }

    public String finishMessage() {
        return finishMessage == null ? "" : finishMessage;
    }

    public String statusText() {
        return statusText == null ? "" : statusText;
    }

    public String displayName() {
        String base = "自动补给";
        if (!chests.isEmpty() && currentChest != null) {
            base += "（" + Math.min(chestIndex + 1, chests.size()) + "/" + chests.size() + " 箱）";
        }
        return base;
    }

    public boolean needsPathing() {
        return phase == Phase.PATHING && isActive();
    }

    public boolean isLocalBusy() {
        return isActive() && (phase == Phase.OPENING_CHEST || phase == Phase.CHEST_SCREEN
                || phase == Phase.CRAFT_PREP || phase == Phase.OPEN_TABLE || phase == Phase.PLACE_TABLE
                || phase == Phase.CRAFT_SCREEN || phase == Phase.BREAK_TABLE);
    }

    public boolean expectsScreen() {
        return phase == Phase.OPENING_CHEST || phase == Phase.CHEST_SCREEN || phase == Phase.OPEN_TABLE
                || phase == Phase.CRAFT_SCREEN;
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
        statusText = "无法到达箱子 (" + currentChest.pos().getX() + ", " + currentChest.pos().getY()
                + ", " + currentChest.pos().getZ() + ")，跳过";
        advanceChestIndex();
    }

    public void onArrived(MinecraftClient client, ClientPlayerEntity player) {
        if (phase != Phase.PATHING) {
            return;
        }
        if (currentChest == null) {
            return;
        }
        phase = Phase.OPENING_CHEST;
        openTicks = 0;
        screenFlowTicks = 0;
        statusText = "打开补给箱...";
    }

    private void sortChestsByDistance(BlockPos origin) {
        chests.sort(Comparator.comparingDouble(c -> c.pos().getSquaredDistance(origin)));
    }

    // ---------------------------------------------------------------- local tick (no screen)

    /** 无界面时的本地阶段：开箱瞄准、合成前准备、放置/打开工作台、拆工作台。 */
    public void tickLocal(MinecraftClient client, ClientPlayerEntity player) {
        if (!isActive() || client.world == null) {
            return;
        }
        screenFlowTicks++;
        if (screenFlowTicks > SCREEN_FLOW_TIMEOUT_TICKS * 2) {
            finishWithError("自动补给超时（本地操作阶段）");
            return;
        }
        switch (phase) {
            case OPENING_CHEST -> tickOpeningChest(client, player);
            case CHEST_SCREEN -> finishWithError("补给箱界面意外关闭");
            case CRAFT_PREP -> tickCraftPrep(client, player);
            case OPEN_TABLE -> tickOpenTable(client, player);
            case PLACE_TABLE -> tickPlaceTable(client, player);
            case CRAFT_SCREEN -> finishWithError("合成界面意外关闭");
            case BREAK_TABLE -> tickBreakTable(client, player);
            default -> {
            }
        }
    }

    private void tickOpeningChest(MinecraftClient client, ClientPlayerEntity player) {
        if (currentChest == null) {
            advanceChestIndex();
            return;
        }
        if (client.currentScreen != null) {
            return;
        }
        openTicks++;
        if (openTicks > SCREEN_OPEN_TIMEOUT_TICKS) {
            statusText = "无法打开补给箱，跳过";
            chestsFailed++;
            advanceChestIndex();
            return;
        }
        BlockPos chestPos = currentChest.pos();
        if (!isContainerBlock(client.world, chestPos)) {
            statusText = "标记位置不是箱子/木桶，跳过";
            chestsFailed++;
            advanceChestIndex();
            return;
        }
        double reach = player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, client.world, chestPos, reach);
        if (aimed == null) {
            if (openTicks > 40) {
                statusText = "看不到补给箱，跳过";
                chestsFailed++;
                advanceChestIndex();
            }
            return;
        }
        aimUseAt(client, player, chestPos, aimed);
    }

    private void tickOpenTable(MinecraftClient client, ClientPlayerEntity player) {
        if (tableRestoreDelay > 0) {
            tableRestoreDelay--;
            return;
        }
        if (client.currentScreen != null) {
            return;
        }
        openTicks++;
        if (openTicks > SCREEN_OPEN_TIMEOUT_TICKS) {
            finishWithError("无法打开工作台");
            return;
        }
        BlockPos pos = placedTablePos != null ? placedTablePos : tablePos;
        if (pos == null || !client.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE)) {
            if (openTicks > 20) {
                finishWithError("工作台不见了");
            }
            return;
        }
        double reach = player.getBlockInteractionRange();
        BridgeAim.Aimed aimed = BridgeAim.aimAtBlockFace(player, client.world, pos, reach);
        if (aimed == null) {
            return;
        }
        aimUseAt(client, player, pos, aimed);
    }

    private static void aimUseAt(MinecraftClient client, ClientPlayerEntity player, BlockPos blockPos,
                                 BridgeAim.Aimed aimed) {
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(client);
        if (!SmoothAim.isAimed(EAT_AIM_TOLERANCE)) {
            return;
        }
        HitResult hit = client.crosshairTarget;
        if (hit instanceof BlockHitResult bhr && bhr.getBlockPos().equals(blockPos)) {
            VanillaInteraction.wantUse();
        }
    }

    private void tickCraftPrep(MinecraftClient client, ClientPlayerEntity player) {
        if (client.currentScreen != null) {
            return;
        }
        if (pendingCrafts == null || pendingCrafts.isEmpty() || craftIndex >= pendingCrafts.size()) {
            pendingCrafts = new ArrayList<>();
            if (placedTablePos != null) {
                phase = Phase.BREAK_TABLE;
                breaker.reset();
                breakSavedSlot = -1;
                pickupTicks = 0;
                screenFlowTicks = 0;
                statusText = "拆回工作台...";
            } else {
                finishOrNextChest(client, player);
            }
            return;
        }
        RecipePlanner.CraftStep step = pendingCrafts.get(craftIndex);
        if (step == null || step.times() <= 0) {
            craftIndex++;
            activeStepIndex = -1;
            return;
        }
        if (activeStepIndex != craftIndex) {
            activeStepIndex = craftIndex;
            stepRemaining = step.times();
            craftKind = CraftKind.NONE;
        }
        if (stepRemaining <= 0) {
            craftIndex++;
            activeStepIndex = -1;
            return;
        }
        CraftingRecipeIndex.CraftableRecipe recipe = step.recipe();
        if (recipe.fitsSmall()) {
            craftKind = CraftKind.SMALL;
            craftStage = CraftStage.WAIT;
            verifyRetries = 0;
            craftTicks = 0;
            clickQueue.clear();
            clickDelay = 0;
            settleTicks = 0;
            screenWait = 3;
            screenFlowTicks = 0;
            phase = Phase.CRAFT_SCREEN;
            statusText = "打开背包合成（2×2）...";
            client.setScreen(new InventoryScreen(player));
            return;
        }
        // 3x3: 先找附近可用的工作台；没有就放背包里的；再没有就试着用现有材料合一个工作台
        BlockPos nearby = findNearbyCraftingTable(client, player);
        if (nearby != null) {
            tablePos = nearby;
            openTicks = 0;
            tableRestoreDelay = 0;
            screenFlowTicks = 0;
            phase = Phase.OPEN_TABLE;
            statusText = "打开附近工作台...";
            return;
        }
        int tableSlot = findInventorySlot(player, Items.CRAFTING_TABLE, 0, 36);
        if (tableSlot >= 0) {
            preparePlacingTable(player, tableSlot);
            return;
        }
        if (tryPrependCraftingTable(client, player)) {
            return;
        }
        finishWithError("缺少工作台（背包没有工作台，材料也不够现场合成）");
    }

    private boolean tryPrependCraftingTable(MinecraftClient client, ClientPlayerEntity player) {
        CraftingRecipeIndex index = CraftingRecipeIndex.get(client.world);
        RecipePlanner planner = new RecipePlanner(index);
        List<SupplyConfig.SupplyItem> demand = List.of(new SupplyConfig.SupplyItem(Items.CRAFTING_TABLE, 1));
        RecipePlanner.Plan plan = planner.plan(playerInventoryCounts(player), new HashMap<>(), demand);
        if (!plan.isEmpty() && plan.unmet().isEmpty() && plan.chestTake().isEmpty() && !plan.crafts().isEmpty()) {
            List<RecipePlanner.CraftStep> newSteps = new ArrayList<>(plan.crafts());
            for (int i = craftIndex; i < pendingCrafts.size(); i++) {
                newSteps.add(pendingCrafts.get(i));
            }
            pendingCrafts = newSteps;
            craftIndex = 0;
            activeStepIndex = -1;
            stepRemaining = 0;
            statusText = "先用现有材料合成工作台...";
            return true;
        }
        return false;
    }

    private void preparePlacingTable(ClientPlayerEntity player, int invSlot) {
        var inv = player.getInventory();
        tableSavedSelected = inv.selectedSlot;
        tableSwapMain = -1;
        tableSwapHotbar = -1;
        tableSwapDelay = 0;
        tableRestoreDelay = 0;
        tableCell = null;
        tablePlacementAim = null;
        placeTicks = 0;
        if (invSlot < 9) {
            inv.selectedSlot = invSlot;
        } else {
            int targetHotbar = inv.selectedSlot;
            clickSwap(player, invSlot, targetHotbar);
            tableSwapMain = invSlot;
            tableSwapHotbar = targetHotbar;
            tableSwapDelay = 2;
        }
        phase = Phase.PLACE_TABLE;
        statusText = "放置工作台...";
    }

    private void tickPlaceTable(MinecraftClient client, ClientPlayerEntity player) {
        if (tableSwapDelay > 0) {
            tableSwapDelay--;
            return;
        }
        if (tableRestoreDelay > 0) {
            tableRestoreDelay--;
            if (tableRestoreDelay == 0) {
                tablePos = placedTablePos;
                openTicks = 0;
                screenFlowTicks = 0;
                phase = Phase.OPEN_TABLE;
                statusText = "打开工作台...";
            }
            return;
        }
        if (placedTablePos != null) {
            tableRestoreDelay = 2;
            return;
        }
        if (client.currentScreen != null) {
            return;
        }
        // 原版右键会在本 tick 末才把方块放下去；先检查世界，避免下一 tick 主手已被消耗而误判
        if (tableCell != null && client.world.getBlockState(tableCell).isOf(Blocks.CRAFTING_TABLE)) {
            finishTablePlacement(player);
            return;
        }
        if (player.getMainHandStack().getItem() != Items.CRAFTING_TABLE) {
            finishWithError("主手没有工作台物品（快捷栏切换失败）");
            return;
        }
        placeTicks++;
        if (placeTicks > PLACE_TIMEOUT_TICKS) {
            finishWithError("放置工作台超时");
            return;
        }
        double reach = player.getBlockInteractionRange();
        if (tableCell == null) {
            if (!chooseTableCell(client, player)) {
                finishWithError("找不到放置工作台的空位");
                return;
            }
        }
        BridgeAim.Aimed aimed = BridgeAim.aimAtFace(player, client.world, tablePlacementAim, reach);
        if (aimed == null) {
            return;
        }
        SmoothAim.setPreciseTarget(aimed.yaw(), aimed.pitch());
        VanillaInteraction.wantEntityAimCrosshair();
        VanillaInteraction.refreshCrosshair(client);
        if (SmoothAim.isAimed(EAT_AIM_TOLERANCE)) {
            HitResult hit = client.crosshairTarget;
            if (hit instanceof BlockHitResult bhr && bhr.getBlockPos().equals(tablePlacementAim.support())
                    && bhr.getSide() == tablePlacementAim.side()) {
                VanillaInteraction.wantUse();
            }
        }
        if (client.world.getBlockState(tableCell).isOf(Blocks.CRAFTING_TABLE)) {
            finishTablePlacement(player);
        }
    }

    private void finishTablePlacement(ClientPlayerEntity player) {
        placedTablePos = tableCell.toImmutable();
        SmoothAim.releasePrecise();
        var inv = player.getInventory();
        if (tableSwapMain >= 0 && tableSwapHotbar >= 0) {
            clickSwap(player, tableSwapMain, tableSwapHotbar);
            tableSwapMain = -1;
            tableSwapHotbar = -1;
        }
        inv.selectedSlot = tableSavedSelected;
        tableRestoreDelay = 2;
        statusText = "工作台已放置，准备打开...";
    }

    private boolean chooseTableCell(MinecraftClient client, ClientPlayerEntity player) {
        BlockPos base = player.getBlockPos();
        int[][] offsets = {
                {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
        };
        double reach = player.getBlockInteractionRange();
        for (int[] off : offsets) {
            BlockPos cell = base.add(off[0], 0, off[1]);
            if (currentChest != null && currentChest.pos().equals(cell)) {
                continue;
            }
            BlockState cellState = client.world.getBlockState(cell);
            if (!cellState.isAir()) {
                continue;
            }
            if (!client.world.getBlockState(cell.up()).isAir()) {
                continue;
            }
            BlockPos below = cell.down();
            BlockState belowState = client.world.getBlockState(below);
            if (!belowState.isSideSolidFullSquare(client.world, below, Direction.UP)) {
                continue;
            }
            if (belowState.isOf(Blocks.CHEST) || belowState.isOf(Blocks.TRAPPED_CHEST)
                    || belowState.isOf(Blocks.BARREL) || belowState.isOf(Blocks.CRAFTING_TABLE)) {
                continue;
            }
            BridgeAim.Aim aim = new BridgeAim.Aim(Direction.UP, below, cell);
            BridgeAim.Aimed aimed = BridgeAim.aimAtFace(player, client.world, aim, reach);
            if (aimed == null) {
                continue;
            }
            if (BridgeValidator.validate(client, aim, aimed.hit()).ok()) {
                tableCell = cell.toImmutable();
                tablePlacementAim = aim;
                return true;
            }
        }
        return false;
    }

    private BlockPos findNearbyCraftingTable(MinecraftClient client, ClientPlayerEntity player) {
        BlockPos origin = player.getBlockPos();
        double reach = player.getBlockInteractionRange();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -1; dy <= 2; dy++) {
                    BlockPos pos = origin.add(dx, dy, dz);
                    if (!client.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE)) {
                        continue;
                    }
                    double dist = pos.getSquaredDistance(origin);
                    if (dist >= bestDist) {
                        continue;
                    }
                    if (BridgeAim.aimAtBlockFace(player, client.world, pos, reach) != null) {
                        bestDist = dist;
                        best = pos.toImmutable();
                    }
                }
            }
        }
        return best;
    }

    private void tickBreakTable(MinecraftClient client, ClientPlayerEntity player) {
        if (placedTablePos == null) {
            finishOrNextChest(client, player);
            return;
        }
        BlockPos pos = placedTablePos;
        boolean stillTable = client.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE);
        if (stillTable) {
            if (!hasRoomForCraftingTable(player)) {
                statusText = "背包已满，工作台留在 (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")";
                leaveTable();
                finishOrNextChest(client, player);
                return;
            }
            if (breakSavedSlot < 0) {
                breakSavedSlot = player.getInventory().selectedSlot;
            }
            BlockBreaker.Result result = breaker.tick(client, player, pos);
            if (result == BlockBreaker.Result.BROKEN) {
                breaker.reset();
                pickupTicks = 0;
                statusText = "工作台已挖掉，等待拾取...";
            } else if (result == BlockBreaker.Result.TIMEOUT || result == BlockBreaker.Result.OUT_OF_REACH
                    || result == BlockBreaker.Result.NO_WORLD || result == BlockBreaker.Result.CANNOT_BREAK) {
                if (breakSavedSlot >= 0) {
                    player.getInventory().selectedSlot = breakSavedSlot;
                }
                statusText = "工作台未能拆回，留在 (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")";
                leaveTable();
                finishOrNextChest(client, player);
            }
        } else {
            pickupTicks++;
            if (pickupTicks < 35) {
                statusText = "等待拾取工作台...";
                return;
            }
            if (breakSavedSlot >= 0) {
                player.getInventory().selectedSlot = breakSavedSlot;
            }
            breaker.reset();
            leaveTable();
            finishOrNextChest(client, player);
        }
    }

    private void leaveTable() {
        if (breakSavedSlot >= 0) {
            // selected slot restoration done by caller where needed
            breakSavedSlot = -1;
        }
        placedTablePos = null;
        tableCell = null;
        tablePlacementAim = null;
        SmoothAim.releasePrecise();
    }

    private static boolean hasRoomForCraftingTable(ClientPlayerEntity player) {
        var inv = player.getInventory();
        for (ItemStack stack : inv.main) {
            if (stack.isEmpty()) {
                return true;
            }
            if (stack.getItem() == Items.CRAFTING_TABLE && stack.getCount() < stack.getMaxCount()) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- screen tick

    /**
     * 界面打开时由 PathController 调用。返回 true 表示本控制器接管当前界面；
     * false 表示这是玩家自己打开的其他界面，按普通外部界面处理。
     */
    public boolean tickScreen(MinecraftClient client, ClientPlayerEntity player, Screen screen) {
        if (!isActive() || screen == null) {
            return false;
        }
        if (phase == Phase.OPENING_CHEST) {
            if (screen instanceof HandledScreen<?> hs && hs.getScreenHandler() instanceof GenericContainerScreenHandler) {
                phase = Phase.CHEST_SCREEN;
                resetScreenQueues();
                screenWait = 3;
                chestPrepared = false;
                screenFlowTicks = 0;
                statusText = "读取补给箱内容...";
                return true;
            }
            return false;
        }
        if (phase == Phase.OPEN_TABLE) {
            if (screen instanceof CraftingScreen && screen instanceof HandledScreen<?> hs
                    && hs.getScreenHandler() instanceof CraftingScreenHandler) {
                craftKind = CraftKind.BIG;
                craftGridSize = 3;
                craftStage = CraftStage.WAIT;
                verifyRetries = 0;
                craftTicks = 0;
                resetScreenQueues();
                screenWait = 3;
                phase = Phase.CRAFT_SCREEN;
                screenFlowTicks = 0;
                statusText = "打开工作台合成（3×3）...";
                return true;
            }
            return false;
        }
        if (phase == Phase.CHEST_SCREEN) {
            if (!(screen instanceof HandledScreen<?> hs)
                    || !(hs.getScreenHandler() instanceof GenericContainerScreenHandler)) {
                return false;
            }
            screenFlowTicks++;
            if (screenFlowTicks > SCREEN_FLOW_TIMEOUT_TICKS) {
                failScreenAndFinish(client, player, "补给箱操作超时");
                return true;
            }
            if (drainClicks(client, player)) {
                return true;
            }
            if (screenWait > 0) {
                screenWait--;
                return true;
            }
            tickChestScreenLogic(client, player, hs);
            return true;
        }
        if (phase == Phase.CRAFT_SCREEN) {
            if (!(screen instanceof HandledScreen<?> hs)) {
                return false;
            }
            if (craftKind == CraftKind.SMALL && !(screen instanceof InventoryScreen)) {
                return false;
            }
            if (craftKind == CraftKind.BIG && !(screen instanceof CraftingScreen)) {
                return false;
            }
            screenFlowTicks++;
            if (screenFlowTicks > SCREEN_FLOW_TIMEOUT_TICKS) {
                failScreenAndFinish(client, player, "合成界面操作超时");
                return true;
            }
            if (drainClicks(client, player)) {
                return true;
            }
            if (screenWait > 0) {
                screenWait--;
                return true;
            }
            tickCraftScreenLogic(client, player, hs);
            return true;
        }
        return false;
    }

    private void resetScreenQueues() {
        clickQueue.clear();
        clickDelay = 0;
        settleTicks = 0;
        screenWait = 0;
    }

    /** 处理排队点击与间隔；返回 true 表示本 tick 只做了等待/点击。 */
    private boolean drainClicks(MinecraftClient client, ClientPlayerEntity player) {
        if (clickDelay > 0) {
            clickDelay--;
            return true;
        }
        if (!clickQueue.isEmpty()) {
            ClickOp op = clickQueue.poll();
            if (client.interactionManager != null) {
                client.interactionManager.clickSlot(op.syncId(), op.slot(), op.button(), op.action(), player);
            }
            clickDelay = 1;
            if (clickQueue.isEmpty()) {
                settleTicks = 2;
            }
            return true;
        }
        if (settleTicks > 0) {
            settleTicks--;
            return true;
        }
        return false;
    }

    private void queueClick(ScreenHandler handler, int slot, int button, SlotActionType action) {
        clickQueue.add(new ClickOp(handler.syncId, slot, button, action));
    }

    // ---------------------------------------------------------------- chest logic

    private void tickChestScreenLogic(MinecraftClient client, ClientPlayerEntity player, HandledScreen<?> screen) {
        ScreenHandler handler = screen.getScreenHandler();
        if (!(handler instanceof GenericContainerScreenHandler)) {
            failScreenAndFinish(client, player, "不是可读取的容器界面");
            return;
        }
        int containerSlots = handler.slots.size() - 36;
        if (containerSlots <= 0) {
            failScreenAndFinish(client, player, "容器槽位异常");
            return;
        }
        if (!chestPrepared) {
            Map<Item, Integer> chestStock = new HashMap<>();
            for (int i = 0; i < containerSlots; i++) {
                ItemStack stack = handler.getSlot(i).getStack();
                if (!stack.isEmpty()) {
                    chestStock.merge(stack.getItem(), stack.getCount(), Integer::sum);
                }
            }
            Map<Item, Integer> playerStock = playerInventoryCounts(player);
            CraftingRecipeIndex index = CraftingRecipeIndex.get(client.world);
            RecipePlanner planner = new RecipePlanner(index);
            List<SupplyConfig.SupplyItem> targets = RecipePlanner.additionalTargets(baselineStock, wishes);
            RecipePlanner.Plan plan = planner.plan(playerStock, chestStock, targets);
            if (needsBigGrid(plan) && findNearbyCraftingTable(client, player) == null) {
                // 3×3 配方需要工作台：把“至少 1 个工作台可用”一起纳入规划（绝对可用量 1，而不是额外要 1）；
                // 补给清单部分仍按“初始库存 + 要拿数量”计算。
                List<SupplyConfig.SupplyItem> demands = new ArrayList<>();
                demands.add(new SupplyConfig.SupplyItem(Items.CRAFTING_TABLE, 1));
                demands.addAll(targets);
                RecipePlanner.Plan withTable = planner.plan(playerStock, chestStock, demands);
                if (!withTable.isEmpty() || withTable.unmet().isEmpty()) {
                    plan = withTable;
                }
            }
            pendingCrafts = new ArrayList<>(plan.crafts());
            craftIndex = 0;
            activeStepIndex = -1;
            stepRemaining = 0;
            if (!plan.unmet().isEmpty()) {
                unmetItems.clear();
                unmetItems.addAll(plan.unmet());
            }
            chestPrepared = true;
            if (!plan.chestTake().isEmpty()) {
                Map<Item, Integer> remaining = new HashMap<>(plan.chestTake());
                List<String> takenNames = new ArrayList<>();
                for (int i = 0; i < containerSlots; i++) {
                    ItemStack stack = handler.getSlot(i).getStack();
                    if (stack.isEmpty()) {
                        continue;
                    }
                    int want = remaining.getOrDefault(stack.getItem(), 0);
                    if (want > 0) {
                        queueClick(handler, i, 0, SlotActionType.QUICK_MOVE);
                        remaining.put(stack.getItem(), want - stack.getCount());
                        takenNames.add(stack.getItem().getName().getString());
                    }
                }
                statusText = "从补给箱取物：" + shorten(String.join("、", takenNames), 28);
            } else {
                statusText = pendingCrafts.isEmpty() ? "箱内没有可用材料或目标物品" : "准备合成 " + pendingCrafts.size() + " 步";
            }
            return;
        }
        // 取物点击已排空且等待完毕 → 关箱进入合成/下一箱
        closeCurrentScreen(client, player);
        chestsOpened++;
        phase = Phase.CRAFT_PREP;
        activeStepIndex = -1;
        craftKind = CraftKind.NONE;
        screenFlowTicks = 0;
        statusText = pendingCrafts.isEmpty() ? "检查下一处..." : "开始合成（" + pendingCrafts.size() + " 步）...";
    }

    private static boolean needsBigGrid(RecipePlanner.Plan plan) {
        for (RecipePlanner.CraftStep step : plan.crafts()) {
            if (step != null && step.recipe() != null && !step.recipe().fitsSmall()) {
                return true;
            }
        }
        return false;
    }

    private void failScreenAndFinish(MinecraftClient client, ClientPlayerEntity player, String reason) {
        clickQueue.clear();
        closeCurrentScreen(client, player);
        finishWithError(reason);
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

    // ---------------------------------------------------------------- crafting screen logic

    private void tickCraftScreenLogic(MinecraftClient client, ClientPlayerEntity player, HandledScreen<?> screen) {
        ScreenHandler handler = screen.getScreenHandler();
        if (craftKind == CraftKind.SMALL && !(handler instanceof PlayerScreenHandler)) {
            failScreenAndFinish(client, player, "背包界面异常");
            return;
        }
        if (craftKind == CraftKind.BIG && !(handler instanceof CraftingScreenHandler)) {
            failScreenAndFinish(client, player, "工作台界面异常");
            return;
        }
        if (craftIndex >= pendingCrafts.size()) {
            closeCurrentScreen(client, player);
            phase = Phase.CRAFT_PREP;
            return;
        }
        RecipePlanner.CraftStep step = pendingCrafts.get(craftIndex);
        if (step == null || stepRemaining <= 0) {
            closeCurrentScreen(client, player);
            craftIndex++;
            activeStepIndex = -1;
            phase = Phase.CRAFT_PREP;
            return;
        }
        craftTicks++;
        if (craftTicks > 300) {
            failScreenAndFinish(client, player, "合成操作超时");
            return;
        }
        CraftingRecipeIndex.CraftableRecipe recipe = step.recipe();
        int gridSize = craftKind == CraftKind.SMALL ? 2 : 3;
        if (!recipe.fitsGrid(gridSize)) {
            closeCurrentScreen(client, player);
            craftIndex++;
            activeStepIndex = -1;
            phase = Phase.CRAFT_PREP;
            return;
        }
        int playerScanStart = craftKind == CraftKind.SMALL ? 9 : 10;
        int playerScanEnd = handler.slots.size();

        switch (craftStage) {
            case WAIT -> {
                if (!handler.getCursorStack().isEmpty()) {
                    failScreenAndFinish(client, player, "合成前光标上还有物品");
                    return;
                }
                expectedCells = recipe.cellsForGrid(gridSize);
                verifyRetries = 0;
                craftStage = CraftStage.FILL_BUILD;
            }
            case FILL_BUILD -> {
                List<ClickOp> ops = buildFillClicks(handler, recipe, gridSize, playerScanStart, playerScanEnd);
                if (ops == null) {
                    failScreenAndFinish(client, player, "缺少合成材料：" + missingIngredientName(handler, recipe, gridSize,
                            playerScanStart, playerScanEnd));
                    return;
                }
                for (ClickOp op : ops) {
                    clickQueue.add(op);
                }
                clickDelay = 0;
                settleTicks = 0;
                craftStage = CraftStage.FILL_VERIFY;
                if (!ops.isEmpty()) {
                    craftTicks = 0;
                    statusText = "放置合成材料...";
                }
            }
            case FILL_VERIFY -> {
                if (!verifyGridFilled(handler, recipe, gridSize)) {
                    verifyRetries++;
                    if (verifyRetries < 12) {
                        screenWait = 1;
                        return;
                    }
                    failScreenAndFinish(client, player, "合成材料放置未生效");
                    return;
                }
                ItemStack result = handler.getSlot(0).getStack();
                if (result.isEmpty() || result.getItem() != recipe.resultItem()) {
                    verifyRetries++;
                    if (verifyRetries < 12) {
                        screenWait = 1;
                        return;
                    }
                    failScreenAndFinish(client, player, "合成结果未出现");
                    return;
                }
                craftStage = CraftStage.RESULT_BUILD;
            }
            case RESULT_BUILD -> {
                ItemStack result = handler.getSlot(0).getStack();
                if (result.isEmpty()) {
                    failScreenAndFinish(client, player, "结果槽为空");
                    return;
                }
                int resultCount = result.getCount();
                int dest = findDepositSlot(handler, result, playerScanStart, playerScanEnd, resultCount);
                if (dest < 0) {
                    failScreenAndFinish(client, player, "背包已满，无法取出合成结果");
                    return;
                }
                queueClick(handler, 0, 0, SlotActionType.PICKUP);
                queueClick(handler, dest, 0, SlotActionType.PICKUP);
                craftStage = CraftStage.RESULT_VERIFY;
                verifyRetries = 0;
                statusText = "取出合成结果...";
            }
            case RESULT_VERIFY -> {
                if (!handler.getCursorStack().isEmpty()) {
                    verifyRetries++;
                    if (verifyRetries < 12) {
                        screenWait = 1;
                        return;
                    }
                    failScreenAndFinish(client, player, "合成结果未能放入背包");
                    return;
                }
                if (!gridEmpty(handler, gridSize)) {
                    verifyRetries++;
                    if (verifyRetries < 12) {
                        screenWait = 1;
                        return;
                    }
                    failScreenAndFinish(client, player, "合成消耗后合成格未清空");
                    return;
                }
                craftExecutions++;
                stepRemaining--;
                craftTicks = 0;
                if (stepRemaining > 0) {
                    craftStage = CraftStage.WAIT;
                    verifyRetries = 0;
                    statusText = "继续合成（剩余 " + stepRemaining + " 次）...";
                    return;
                }
                closeCurrentScreen(client, player);
                craftIndex++;
                activeStepIndex = -1;
                craftKind = CraftKind.NONE;
                phase = Phase.CRAFT_PREP;
                statusText = "合成完成一步...";
            }
        }
    }

    /** 生成一次合成所需的点击序列；材料不足返回 null。 */
    private List<ClickOp> buildFillClicks(ScreenHandler handler, CraftingRecipeIndex.CraftableRecipe recipe,
                                          int gridSize, int playerScanStart, int playerScanEnd) {
        List<CraftingRecipeIndex.Cell> cells = recipe.cellsForGrid(gridSize);
        int[] simCount = new int[playerScanEnd];
        Item[] simItem = new Item[playerScanEnd];
        for (int s = playerScanStart; s < playerScanEnd && s < handler.slots.size(); s++) {
            ItemStack stack = handler.getSlot(s).getStack();
            if (!stack.isEmpty()) {
                simItem[s] = stack.getItem();
                simCount[s] = stack.getCount();
            }
        }
        List<ClickOp> ops = new ArrayList<>();
        for (CraftingRecipeIndex.Cell cell : cells) {
            int gridSlot = 1 + cell.row() * gridSize + cell.col();
            Ingredient ing = cell.ingredient();
            int source = -1;
            for (int s = playerScanStart; s < playerScanEnd; s++) {
                if (simCount[s] > 0 && simItem[s] != null && ing.test(new ItemStack(simItem[s]))) {
                    source = s;
                    break;
                }
            }
            if (source < 0) {
                return null;
            }
            int before = simCount[source];
            simCount[source] = before - 1;
            if (before == 1) {
                ops.add(new ClickOp(handler.syncId, source, 0, SlotActionType.PICKUP));
                ops.add(new ClickOp(handler.syncId, gridSlot, 0, SlotActionType.PICKUP));
            } else {
                ops.add(new ClickOp(handler.syncId, source, 0, SlotActionType.PICKUP));
                ops.add(new ClickOp(handler.syncId, gridSlot, 1, SlotActionType.PICKUP));
                ops.add(new ClickOp(handler.syncId, source, 0, SlotActionType.PICKUP));
            }
        }
        return ops;
    }

    private boolean verifyGridFilled(ScreenHandler handler, CraftingRecipeIndex.CraftableRecipe recipe, int gridSize) {
        List<CraftingRecipeIndex.Cell> cells = recipe.cellsForGrid(gridSize);
        for (CraftingRecipeIndex.Cell cell : cells) {
            int gridSlot = 1 + cell.row() * gridSize + cell.col();
            if (gridSlot >= handler.slots.size() - 36 && craftKind == CraftKind.BIG) {
                // grid always before player inventory; basic boundary
            }
            ItemStack stack = handler.getSlot(gridSlot).getStack();
            if (stack.isEmpty() || stack.getCount() != 1 || !cell.ingredient().test(stack)) {
                return false;
            }
        }
        // 空余合成格必须为空
        int gridCells = gridSize * gridSize;
        for (int i = 0; i < gridCells; i++) {
            boolean expected = false;
            int col = i % gridSize;
            int row = i / gridSize;
            for (CraftingRecipeIndex.Cell cell : cells) {
                if (cell.col() == col && cell.row() == row) {
                    expected = true;
                    break;
                }
            }
            if (!expected) {
                ItemStack stack = handler.getSlot(1 + i).getStack();
                if (!stack.isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean gridEmpty(ScreenHandler handler, int gridSize) {
        int cells = gridSize * gridSize;
        for (int i = 0; i < cells; i++) {
            if (!handler.getSlot(1 + i).getStack().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static int findDepositSlot(ScreenHandler handler, ItemStack result, int scanStart, int scanEnd,
                                       int expectedCount) {
        Item resultItem = result.getItem();
        int need = Math.max(expectedCount, result.getCount());
        for (int s = scanStart; s < scanEnd && s < handler.slots.size(); s++) {
            ItemStack stack = handler.getSlot(s).getStack();
            if (!stack.isEmpty() && stack.getItem() == resultItem
                    && stack.getCount() + need <= Math.min(stack.getMaxCount(), resultItem.getMaxCount())) {
                return s;
            }
        }
        for (int s = scanStart; s < scanEnd && s < handler.slots.size(); s++) {
            if (handler.getSlot(s).getStack().isEmpty()) {
                return s;
            }
        }
        return -1;
    }

    private String missingIngredientName(ScreenHandler handler, CraftingRecipeIndex.CraftableRecipe recipe,
                                         int gridSize, int scanStart, int scanEnd) {
        List<CraftingRecipeIndex.Cell> cells = recipe.cellsForGrid(gridSize);
        for (CraftingRecipeIndex.Cell cell : cells) {
            boolean found = false;
            for (int s = scanStart; s < scanEnd && s < handler.slots.size(); s++) {
                ItemStack stack = handler.getSlot(s).getStack();
                if (!stack.isEmpty() && cell.ingredient().test(stack)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                List<Item> choices = CraftingRecipeIndex.get(MinecraftClient.getInstance().world).matchItems(cell.ingredient());
                if (!choices.isEmpty()) {
                    return choices.get(0).getName().getString();
                }
                return "未知材料";
            }
        }
        return "材料数量不足";
    }

    // ---------------------------------------------------------------- flow helpers

    private void finishOrNextChest(MinecraftClient client, ClientPlayerEntity player) {
        if (placedTablePos != null) {
            phase = Phase.BREAK_TABLE;
            breaker.reset();
            breakSavedSlot = -1;
            pickupTicks = 0;
            screenFlowTicks = 0;
            statusText = "拆回工作台...";
            return;
        }
        if (allTargetsSatisfied(player)) {
            finishSuccess(client, player);
            return;
        }
        advanceChestIndex();
    }

    private void advanceChestIndex() {
        chestIndex++;
        if (chestIndex >= chests.size()) {
            finishWithMissingSummary();
            return;
        }
        currentChest = chests.get(chestIndex);
        phase = Phase.PATHING;
        pendingCrafts = new ArrayList<>();
        craftIndex = 0;
        activeStepIndex = -1;
        stepRemaining = 0;
        chestPrepared = false;
        statusText = "前往补给箱 (" + currentChest.pos().getX() + ", "
                + currentChest.pos().getY() + ", " + currentChest.pos().getZ() + ")";
    }

    private void finishSuccess(MinecraftClient client, ClientPlayerEntity player) {
        StringBuilder msg = new StringBuilder("补给完成：打开箱子 ")
                .append(chestsOpened).append(" 个，合成 ").append(craftExecutions).append(" 次");
        List<String> missing = missingSummary(player);
        if (!missing.isEmpty()) {
            msg.append("；仍缺 ").append(shorten(String.join("、", missing), 40));
        }
        finish(msg.toString());
    }

    private void finishWithMissingSummary() {
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        StringBuilder msg = new StringBuilder("自动补给结束：箱子 ")
                .append(chestsOpened).append("/").append(chests.size()).append("，失败 ")
                .append(chestsFailed).append("，合成 ").append(craftExecutions).append(" 次");
        List<String> missing = missingSummary(player);
        if (!missing.isEmpty()) {
            msg.append("；未满足 ").append(shorten(String.join("、", missing), 48));
        }
        finish(msg.toString());
    }

    private void finishWithError(String reason) {
        finish(reason);
    }

    private void finish(String message) {
        clickQueue.clear();
        SmoothAim.releasePrecise();
        finishMessage = message == null ? "" : message;
        statusText = finishMessage;
        finished = true;
        phase = Phase.DONE;
    }

    private List<String> missingSummary(ClientPlayerEntity player) {
        List<String> out = new ArrayList<>();
        if (player == null) {
            return out;
        }
        Map<Item, Integer> counts = playerInventoryCounts(player);
        for (SupplyConfig.SupplyItem wish : wishes) {
            int required = baselineStock.getOrDefault(wish.item(), 0) + wish.count();
            int have = counts.getOrDefault(wish.item(), 0);
            if (have < required) {
                out.add(wish.item().getName().getString() + "×" + (required - have));
            }
        }
        return out;
    }

    private boolean allTargetsSatisfied(ClientPlayerEntity player) {
        Map<Item, Integer> counts = playerInventoryCounts(player);
        for (SupplyConfig.SupplyItem wish : wishes) {
            int required = baselineStock.getOrDefault(wish.item(), 0) + wish.count();
            if (counts.getOrDefault(wish.item(), 0) < required) {
                return false;
            }
        }
        return true;
    }

    private static Map<Item, Integer> playerInventoryCounts(ClientPlayerEntity player) {
        Map<Item, Integer> counts = new HashMap<>();
        for (ItemStack stack : player.getInventory().main) {
            if (!stack.isEmpty()) {
                counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        for (ItemStack stack : player.getInventory().offHand) {
            if (!stack.isEmpty()) {
                counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    private static int findInventorySlot(ClientPlayerEntity player, Item item, int from, int to) {
        var main = player.getInventory().main;
        for (int i = from; i < to && i < main.size(); i++) {
            ItemStack stack = main.get(i);
            if (!stack.isEmpty() && stack.getItem() == item) {
                return i;
            }
        }
        return -1;
    }

    private static void clickSwap(ClientPlayerEntity player, int mainSlot, int hotbarButton) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.interactionManager == null) {
            return;
        }
        client.interactionManager.clickSlot(player.currentScreenHandler.syncId, mainSlot, hotbarButton,
                SlotActionType.SWAP, player);
    }

    private static boolean isContainerBlock(ClientWorld world, BlockPos pos) {
        if (world == null || pos == null) {
            return false;
        }
        BlockState state = world.getBlockState(pos);
        return state.isOf(Blocks.CHEST) || state.isOf(Blocks.TRAPPED_CHEST) || state.isOf(Blocks.BARREL);
    }

    private static String shorten(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, Math.max(0, maxChars - 1)) + "…";
    }
}
