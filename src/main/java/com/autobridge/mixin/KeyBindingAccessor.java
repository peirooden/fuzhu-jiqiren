package com.autobridge.mixin;

import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取 KeyBinding 当前绑定的按键（Yarn 里 boundKey 是 private）。 */
@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {

    @Accessor("boundKey")
    InputUtil.Key autobridge$getBoundKey();

    @Accessor("timesPressed")
    int autobridge$getTimesPressed();

    @Accessor("timesPressed")
    void autobridge$setTimesPressed(int value);
}
