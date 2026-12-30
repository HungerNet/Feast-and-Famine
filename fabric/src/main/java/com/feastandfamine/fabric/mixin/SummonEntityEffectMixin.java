package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.effects.SummonEntityEffect;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Those tridents call their own lightning, not also the one of Channeling, which burns. */
@Mixin(SummonEntityEffect.class)
public abstract class SummonEntityEffectMixin {

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true)
    private void feastandfamine$own(ServerLevel level, int enchantment, EnchantedItemInUse item, Entity entity, Vec3 at, CallbackInfo ci) {
        if (FabricHardship.callsLightning(item.itemStack())) ci.cancel();
    }
}
