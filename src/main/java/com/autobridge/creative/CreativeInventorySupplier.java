package com.autobridge.creative;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 创造模式物品写入工具。
 *
 * <p>只使用原版创造物品栏同款 {@code CreativeInventoryActionC2SPacket}（
 * {@code clickCreativeStack}）把物品放进玩家背包槽位，不直接改服务端数据；
 * 同时同步更新客户端本地背包，避免同一 tick 内的施工选择逻辑还看不到新物品。</p>
 */
public final class CreativeInventorySupplier {

    public record Result(boolean ok, int grantedStacks, String message) {
    }

    private record SlotWrite(int invIndex, ItemStack stack) {
    }

    private CreativeInventorySupplier() {
    }

    /** 创造模式槽位号：主背包 9..35 对应背包索引 9..35，快捷栏 0..8 对应槽位 36..44。 */
    public static int packetSlotForInvIndex(int invIndex) {
        return invIndex < 9 ? 36 + invIndex : invIndex;
    }

    public static Result grantMissing(MinecraftClient client, ClientPlayerEntity player,
                                      Map<Item, Integer> missing) {
        if (client == null || player == null || client.interactionManager == null) {
            return new Result(false, 0, "客户端未就绪");
        }
        if (!player.isCreative()) {
            return new Result(false, 0, "当前不是创造模式");
        }
        if (missing == null || missing.isEmpty()) {
            return new Result(true, 0, "无需补充材料");
        }
        // 先在背包副本上做完整预检，避免放不下时只写入一半材料污染背包。
        List<ItemStack> simulated = new ArrayList<>(36);
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().main.get(i);
            simulated.add(stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
        List<SlotWrite> writes = new ArrayList<>();
        List<String> noRoom = new ArrayList<>();
        List<String> grantedNames = new ArrayList<>();
        int grantedKinds = 0;
        for (Map.Entry<Item, Integer> entry : missing.entrySet()) {
            Item item = entry.getKey();
            int need = entry.getValue() == null ? 0 : entry.getValue();
            if (item == null || need <= 0) {
                continue;
            }
            int maxCount = Math.max(1, new ItemStack(item).getMaxCount());
            int originalNeed = need;
            int remaining = need;
            for (int invIndex = 0; invIndex < 36 && remaining > 0; invIndex++) {
                ItemStack stack = simulated.get(invIndex);
                if (!stack.isEmpty() && stack.getItem() == item && stack.getCount() < maxCount) {
                    int add = Math.min(remaining, maxCount - stack.getCount());
                    ItemStack updated = new ItemStack(item, stack.getCount() + add);
                    simulated.set(invIndex, updated);
                    writes.add(new SlotWrite(invIndex, updated.copy()));
                    remaining -= add;
                }
            }
            for (int invIndex = 0; invIndex < 36 && remaining > 0; invIndex++) {
                ItemStack stack = simulated.get(invIndex);
                if (stack.isEmpty()) {
                    int add = Math.min(remaining, maxCount);
                    ItemStack updated = new ItemStack(item, add);
                    simulated.set(invIndex, updated);
                    writes.add(new SlotWrite(invIndex, updated.copy()));
                    remaining -= add;
                }
            }
            if (remaining > 0) {
                noRoom.add(item.getName().getString());
            } else {
                grantedKinds++;
                grantedNames.add(item.getName().getString() + "×" + (originalNeed - remaining));
            }
        }
        if (!noRoom.isEmpty()) {
            return new Result(false, 0,
                    "背包没有足够空位放入：" + shorten(String.join("、", noRoom), 32));
        }
        for (SlotWrite write : writes) {
            int packetSlot = packetSlotForInvIndex(write.invIndex());
            client.interactionManager.clickCreativeStack(write.stack().copy(), packetSlot);
            player.getInventory().main.set(write.invIndex(), write.stack().copy());
        }
        return new Result(true, grantedKinds,
                grantedNames.isEmpty() ? "无需补充材料"
                        : "已拿取 " + shorten(String.join("、", grantedNames), 40));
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
