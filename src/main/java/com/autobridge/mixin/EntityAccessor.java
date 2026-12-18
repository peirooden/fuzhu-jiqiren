package com.autobridge.mixin;

import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读写 Entity 的朝向字段（Yarn 里是 private，用于 Camera.update 期间临时换成自由视角）。 */
@Mixin(Entity.class)
public interface EntityAccessor {

    @Accessor("prevYaw")
    float autobridge$getPrevYaw();

    @Accessor("prevYaw")
    void autobridge$setPrevYaw(float value);

    @Accessor("yaw")
    float autobridge$getYaw();

    @Accessor("yaw")
    void autobridge$setYaw(float value);

    @Accessor("prevPitch")
    float autobridge$getPrevPitch();

    @Accessor("prevPitch")
    void autobridge$setPrevPitch(float value);

    @Accessor("pitch")
    float autobridge$getPitch();

    @Accessor("pitch")
    void autobridge$setPitch(float value);
}
