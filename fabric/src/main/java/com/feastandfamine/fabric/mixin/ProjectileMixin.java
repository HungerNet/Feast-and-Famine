package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Some tridents call lightning where they land. */
@Mixin(Projectile.class)
public abstract class ProjectileMixin {

    @Inject(method = "onHit", at = @At("TAIL"))
    private void feastandfamine$landed(HitResult hit, CallbackInfo ci) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        if (hardship != null) hardship.landed((Projectile) (Object) this, hit);
    }
}
