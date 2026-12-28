package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Recognises the mod's mobs when their chunk is loaded. */
@Mixin(PersistentEntitySectionManager.class)
public abstract class EntityManagerMixin {

    @Inject(method = "addEntity(Lnet/minecraft/world/level/entity/EntityAccess;Z)Z", at = @At("RETURN"))
    private void feastandfamine$loaded(EntityAccess entity, boolean fromDisk, CallbackInfoReturnable<Boolean> cir) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        if (fromDisk && cir.getReturnValue() && hardship != null && entity instanceof Entity e) hardship.loaded(e);
    }
}
