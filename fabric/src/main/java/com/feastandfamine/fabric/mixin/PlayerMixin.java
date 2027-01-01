package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.Eater;
import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Players have their own version of what {@link LivingEntityMixin} changes. */
@Mixin(Player.class)
public abstract class PlayerMixin {

    @Inject(method = "<init>", at = @At("RETURN"))
    private void feastandfamine$eater(CallbackInfo ci) {
        Player player = (Player) (Object) this;
        ((Eater) player.getFoodData()).feastandfamine$eater(player.getUUID());
    }

    @ModifyVariable(method = "actuallyHurt", at = @At("HEAD"), argsOnly = true)
    private float feastandfamine$hurt(float amount, @Local(argsOnly = true) DamageSource source) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        return hardship == null ? amount : hardship.hurt((LivingEntity) (Object) this, source, amount);
    }
}
