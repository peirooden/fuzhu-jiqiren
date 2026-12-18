package com.autobridge.map;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.CowEntity;
import net.minecraft.entity.passive.SheepEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import com.autobridge.api.Services;

/** 地图右键实体动作执行器：击杀、剪羊毛、挤奶等。 */
public final class MapActionExecutor {

    public static final MapActionExecutor INSTANCE = new MapActionExecutor();

    private enum Mode {NONE, ATTACK, SHEAR, MILK}

    private Mode mode = Mode.NONE;
    private Entity target;
    private Item requiredItem;
    private boolean engaged;
    private int approachCooldown;
    private int attempts;
    private int retryCooldown;

    private MapActionExecutor() {
    }

    public boolean isActive() {
        return mode != Mode.NONE && target != null;
    }

    public String label() {
        return switch (mode) {
            case ATTACK -> "击杀实体";
            case SHEAR -> "剪羊毛";
            case MILK -> "收集牛奶";
            default -> "";
        };
    }

    public static boolean hasHotbarItem(ClientPlayerEntity player, Item item) {
        if (player == null || item == null) {
            return false;
        }
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getStack(i).isOf(item)) {
                return true;
            }
        }
        return false;
    }

    public static int findHotbarSlot(ClientPlayerEntity player, Item item) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getStack(i).isOf(item)) {
                return i;
            }
        }
        return -1;
    }

    public boolean startKill(Entity entity) {
        if (!(entity instanceof LivingEntity)) {
            notify(entity, "无法锁定该目标");
            return false;
        }
        if (!prepare(entity, Mode.ATTACK, null, "开始击杀：" + entity.getName().getString())) {
            return false;
        }
        return true;
    }

    public boolean startShear(Entity entity) {
        if (!(entity instanceof SheepEntity)) {
            notify(entity, "目标不是羊");
            return false;
        }
        if (findHotbarSlot(MinecraftClient.getInstance().player, Items.SHEARS) < 0) {
            notify(entity, "快捷栏里需要剪刀");
            return false;
        }
        return prepare(entity, Mode.SHEAR, Items.SHEARS, "准备给羊剪毛");
    }

    public boolean startMilk(Entity entity) {
        if (!(entity instanceof CowEntity)) {
            notify(entity, "目标不是奶牛");
            return false;
        }
        if (findHotbarSlot(MinecraftClient.getInstance().player, Items.BUCKET) < 0) {
            notify(entity, "快捷栏里需要空铁桶");
            return false;
        }
        return prepare(entity, Mode.MILK, Items.BUCKET, "准备收集牛奶");
    }

    private boolean prepare(Entity entity, Mode newMode, Item item, String message) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || entity == null || entity == client.player
                || !entity.isAlive() || entity.isRemoved()) {
            notify(entity, "目标无效");
            return false;
        }
        this.target = entity;
        this.mode = newMode;
        this.requiredItem = item;
        this.engaged = false;
        this.approachCooldown = 0;
        this.attempts = 0;
        this.retryCooldown = 0;
        bar(client.player, message);
        return true;
    }

    public void cancel() {
        mode = Mode.NONE;
        target = null;
        requiredItem = null;
        engaged = false;
    }

    public void tick(MinecraftClient client) {
        if (mode == Mode.NONE || target == null) {
            return;
        }
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || client.interactionManager == null) {
            cancel();
            return;
        }
        if (target.isRemoved() || !target.isAlive() || target.getWorld() != client.world) {
            String done = mode == Mode.ATTACK ? "目标已死亡或被移除" : "目标已消失";
            bar(player, done);
            cancel();
            return;
        }
        if (player.isDead() || !player.isAlive()) {
            cancel();
            return;
        }

        double reach = Math.max(2.5D, player.getEntityInteractionRange() - 0.25D);
        double distSq = player.squaredDistanceTo(target);
        if (distSq > reach * reach) {
            engaged = false;
            if (Services.pathing().isBusy()) {
                approachCooldown = 0;
            } else if (approachCooldown > 0) {
                approachCooldown--;
            } else {
                approachCooldown = 10;
                if (!Services.pathing().startGoto(target.getBlockPos())
                        && approachCooldown > 0) {
                    approachCooldown = 20;
                }
            }
            return;
        }

        if (!engaged && Services.pathing().isBusy()) {
            Services.pathing().stop("接近实体目标");
        }
        engaged = true;
        faceTarget(player, target);

        if (mode == Mode.ATTACK) {
            if (player.getAttackCooldownProgress(0.0F) >= 0.92F) {
                client.interactionManager.attackEntity(player, target);
                player.swingHand(Hand.MAIN_HAND);
            }
            return;
        }

        if (retryCooldown > 0) {
            retryCooldown--;
            return;
        }
        int slot = findHotbarSlot(player, requiredItem);
        if (slot < 0) {
            bar(player, "快捷栏里缺少所需物品");
            cancel();
            return;
        }
        if (player.getInventory().selectedSlot != slot) {
            player.getInventory().selectedSlot = slot;
            if (player.networkHandler != null) {
                player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(slot));
            }
        }
        ActionResult result = client.interactionManager.interactEntity(player, target, Hand.MAIN_HAND);
        if (result.isAccepted() || result.shouldSwingHand()) {
            player.swingHand(Hand.MAIN_HAND);
        }
        if (result.isAccepted()) {
            if (result.shouldSwingHand()) {
                player.swingHand(Hand.MAIN_HAND);
            }
            bar(player, mode == Mode.SHEAR ? "已剪羊毛" : "已收集牛奶");
            cancel();
            return;
        }
        attempts++;
        retryCooldown = 8;
        if (attempts >= 6) {
            bar(player, "交互未生效（可能已交互、距离过远或物品不正确）");
            cancel();
        }
    }

    private static void faceTarget(ClientPlayerEntity player, Entity target) {
        double dx = target.getX() - player.getX();
        double dy = target.getEyeY() - player.getEyeY();
        double dz = target.getZ() - player.getZ();
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        player.setYaw(yaw);
        player.setPitch(pitch);
        player.setHeadYaw(yaw);
    }

    private static void notify(Entity entity, String message) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            bar(client.player, message);
        }
    }

    private static void bar(ClientPlayerEntity player, String message) {
        if (player != null) {
            player.sendMessage(Text.literal("[地图] " + message), true);
        }
    }
}
