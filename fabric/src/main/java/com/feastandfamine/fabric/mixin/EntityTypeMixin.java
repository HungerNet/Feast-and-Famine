package com.feastandfamine.fabric.mixin;

import com.feastandfamine.common.hardship.Tags;
import com.feastandfamine.fabric.FabricCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Enemy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Mobs from spawn eggs (also in dispensers) are worth nothing extra. */
@Mixin(EntityType.class)
public abstract class EntityTypeMixin {

    @Inject(method = FabricCompat.SPAWN_EGG, at = @At("RETURN"))
    private void feastandfamine$artificial(CallbackInfoReturnable<Entity> cir) {
        if (cir.getReturnValue() instanceof Enemy) cir.getReturnValue().addTag(Tags.ARTIFICIAL);
    }
}
