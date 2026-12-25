package com.autobridge.mixin;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取告示牌编辑界面正在编辑的 SignBlockEntity，用于只关闭 Builder 自己触发的告示牌界面。 */
@Mixin(AbstractSignEditScreen.class)
public interface AbstractSignEditScreenAccessor {

    @Accessor("blockEntity")
    SignBlockEntity autobridge$getSignBlockEntity();
}
