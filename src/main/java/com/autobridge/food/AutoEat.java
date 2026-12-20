package com.autobridge.food;

import com.autobridge.core.VanillaInteraction;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FoodComponent;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;

/**
 * 自动进食控制器（独立模块，每 tick 由 PathController 调用）。
 *
 * <p>饥饿值 ≤ 阈值且条件安全时：从快捷栏/背包选择最优食物（默认屏蔽带负面效果的食物），
 * 必要时用原版槽位交换把背包食物换到快捷栏，按住原版使用键进食；进食期间返回 true
 * 让寻路暂停，吃完恢复原选中槽并继续原任务。</p>
 */
public final class AutoEat {

    public static final AutoEat INSTANCE = new AutoEat();

    private enum State {
        IDLE, SWAP_IN, EATING, SWAP_BACK
    }

    private static final int EAT_TIMEOUT_TICKS = 90;

    private State state = State.IDLE;
    private int savedSelectedSlot;
    private int targetHotbarSlot;
    private int swapMainSlot = -1;
    private int swapHotbarSlot = -1;
    private int timer;
    private int eatTicks;
    private int startFoodLevel;
    private int startStackCount;

    private AutoEat() {
    }

    public boolean isBusy() {
        return state != State.IDLE;
    }

    public void reset(MinecraftClient client) {
        if (state != State.IDLE) {
            VanillaInteraction.releaseNow(client);
        }
        state = State.IDLE;
        timer = 0;
        eatTicks = 0;
        swapMainSlot = -1;
        swapHotbarSlot = -1;
    }

    /**
     * 每 tick 调用。返回 true 表示正在进食/处理中，调用方应暂停寻路和移动。
     *
     * @param allowStart 当前是否允许开始进食（无界面、在地面等）
     */
    public boolean tick(MinecraftClient client, ClientPlayerEntity player, boolean allowStart) {
        if (client == null || player == null || player.getWorld() == null) {
            state = State.IDLE;
            return false;
        }
        if (!player.isAlive() || player.isSpectator()) {
            reset(client);
            return false;
        }
        PlayerInventory inv = player.getInventory();

        switch (state) {
            case IDLE -> {
                if (!EatConfig.enabled || !allowStart) {
                    return false;
                }
                if (player.isUsingItem()) {
                    return false;
                }
                if (player.getHungerManager().getFoodLevel() > EatConfig.threshold) {
                    return false;
                }
                int hotbarSlot = findFoodSlot(inv, 0, 9);
                if (hotbarSlot >= 0) {
                    savedSelectedSlot = inv.selectedSlot;
                    targetHotbarSlot = hotbarSlot;
                    inv.selectedSlot = hotbarSlot;
                    state = State.EATING;
                    eatTicks = 0;
                    startFoodLevel = player.getHungerManager().getFoodLevel();
                    startStackCount = player.getMainHandStack().getCount();
                    timer = 1;
                    return true;
                }
                if (!EatConfig.allowInventorySwap) {
                    return false;
                }
                int mainSlot = findFoodSlot(inv, 9, 36);
                if (mainSlot < 0) {
                    return false;
                }
                savedSelectedSlot = inv.selectedSlot;
                targetHotbarSlot = inv.selectedSlot;
                swapMainSlot = mainSlot;
                swapHotbarSlot = inv.selectedSlot;
                clickSwap(client, player, swapMainSlot, swapHotbarSlot);
                state = State.SWAP_IN;
                timer = 2;
                return true;
            }
            case SWAP_IN -> {
                if (--timer > 0) {
                    return true;
                }
                ItemStack food = inv.main.get(swapHotbarSlot);
                if (!isUsableFood(food)) {
                    finishSwapBack(client, player, false);
                    return false;
                }
                inv.selectedSlot = swapHotbarSlot;
                targetHotbarSlot = swapHotbarSlot;
                state = State.EATING;
                eatTicks = 0;
                startFoodLevel = player.getHungerManager().getFoodLevel();
                startStackCount = player.getMainHandStack().getCount();
                timer = 1;
                VanillaInteraction.wantUse();
                return true;
            }
            case EATING -> {
                if (timer > 0) {
                    timer--;
                    VanillaInteraction.wantUse();
                    return true;
                }
                eatTicks++;
                int foodLevel = player.getHungerManager().getFoodLevel();
                ItemStack hand = player.getMainHandStack();
                boolean done = foodLevel > startFoodLevel
                        || hand.getCount() < startStackCount
                        || (!player.isUsingItem() && eatTicks > 6)
                        || eatTicks > EAT_TIMEOUT_TICKS;
                if (!done) {
                    VanillaInteraction.wantUse();
                    return true;
                }
                VanillaInteraction.releaseNow(client);
                if (swapMainSlot >= 0) {
                    finishSwapBack(client, player, true);
                } else {
                    inv.selectedSlot = savedSelectedSlot;
                    state = State.IDLE;
                }
                return true;
            }
            case SWAP_BACK -> {
                if (--timer > 0) {
                    return true;
                }
                inv.selectedSlot = savedSelectedSlot;
                swapMainSlot = -1;
                swapHotbarSlot = -1;
                state = State.IDLE;
                return false;
            }
        }
        return false;
    }

    private void finishSwapBack(MinecraftClient client, ClientPlayerEntity player, boolean clickBack) {
        if (clickBack && swapMainSlot >= 0 && swapHotbarSlot >= 0) {
            clickSwap(client, player, swapMainSlot, swapHotbarSlot);
            state = State.SWAP_BACK;
            timer = 2;
        } else {
            player.getInventory().selectedSlot = savedSelectedSlot;
            swapMainSlot = -1;
            swapHotbarSlot = -1;
            state = State.IDLE;
        }
    }

    private static void clickSwap(MinecraftClient client, ClientPlayerEntity player, int mainSlot, int hotbarSlot) {
        if (client.interactionManager == null) {
            return;
        }
        int handlerSlot = mainSlot;
        client.interactionManager.clickSlot(player.currentScreenHandler.syncId, handlerSlot, hotbarSlot,
                SlotActionType.SWAP, player);
    }

    private static int findFoodSlot(PlayerInventory inv, int from, int to) {
        int bestSlot = -1;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = from; i < to; i++) {
            ItemStack stack = inv.main.get(i);
            if (!isUsableFood(stack)) {
                continue;
            }
            FoodComponent food = stack.get(DataComponentTypes.FOOD);
            if (food == null) {
                continue;
            }
            double score = food.nutrition() * 2.0D + food.saturation();
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static boolean isUsableFood(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        FoodComponent food = stack.get(DataComponentTypes.FOOD);
        if (food == null) {
            return false;
        }
        if (stack.isOf(Items.CHORUS_FRUIT) || stack.isOf(Items.SUSPICIOUS_STEW)) {
            return EatConfig.allowHarmful;
        }
        if (!EatConfig.allowHarmful) {
            for (FoodComponent.StatusEffectEntry entry : food.effects()) {
                if (entry.probability() > 0.0F
                        && entry.effect().getEffectType().value().getCategory() == StatusEffectCategory.HARMFUL) {
                    return false;
                }
            }
        }
        return true;
    }
}
