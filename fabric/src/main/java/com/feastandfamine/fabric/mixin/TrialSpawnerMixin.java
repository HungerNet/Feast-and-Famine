package com.feastandfamine.fabric.mixin;

import com.feastandfamine.common.hardship.Tags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Mobs from here are worth nothing extra. */
@Mixin(TrialSpawner.class)
public abstract class TrialSpawnerMixin {

    @ModifyArg(method = "spawnMob", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;tryAddFreshEntityWithPassengers(Lnet/minecraft/world/entity/Entity;)Z"))
    private Entity feastandfamine$artificial(Entity entity) {
        entity.addTag(Tags.ARTIFICIAL);
        return entity;
    }
}
