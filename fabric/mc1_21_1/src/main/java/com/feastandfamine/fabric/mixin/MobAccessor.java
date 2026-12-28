package com.feastandfamine.fabric.mixin;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Later versions have {@code Mob#getDropChances}. */
@Mixin(Mob.class)
public interface MobAccessor {

    @Invoker("getEquipmentDropChance")
    float feastandfamine$dropChance(EquipmentSlot slot);
}
