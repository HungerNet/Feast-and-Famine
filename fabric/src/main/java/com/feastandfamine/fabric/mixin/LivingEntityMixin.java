package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Damage (after the time in which a mob cannot be hurt, before armour) and loot. */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    @ModifyVariable(method = "actuallyHurt", at = @At("HEAD"), argsOnly = true)
    private float feastandfamine$hurt(float amount, @Local(argsOnly = true) DamageSource source) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        return hardship == null ? amount : hardship.hurt((LivingEntity) (Object) this, source, amount);
    }

    @Inject(method = "dropAllDeathLoot", at = @At("HEAD"), cancellable = true)
    private void feastandfamine$noLoot(ServerLevel level, DamageSource source, CallbackInfo ci) {
        if (FabricHardship.worthless((LivingEntity) (Object) this)) ci.cancel();
    }

    @Inject(method = "dropAllDeathLoot", at = @At("TAIL"))
    private void feastandfamine$loot(ServerLevel level, DamageSource source, CallbackInfo ci) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        if (hardship != null) hardship.died((LivingEntity) (Object) this);
    }
}
