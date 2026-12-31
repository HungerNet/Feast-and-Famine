package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Players see images of an invisible Illusioner, also inside walls, and not where it is. So it stays visible. */
@Mixin(targets = "net/minecraft/world/entity/monster/illager/Illusioner$IllusionerMirrorSpellGoal")
public abstract class MirrorSpellMixin {

    @Inject(method = "canUse", at = @At("HEAD"), cancellable = true)
    private void feastandfamine$visible(CallbackInfoReturnable<Boolean> cir) {
        if (FabricHardship.noMirrors()) cir.setReturnValue(false);
    }
}
