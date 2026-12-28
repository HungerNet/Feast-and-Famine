package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Unique weapons keep their enchantments in an anvil. */
@Mixin(AnvilMenu.class)
public abstract class AnvilMenuMixin {

    @Inject(method = "createResult", at = @At("RETURN"))
    private void feastandfamine$keep(CallbackInfo ci) {
        FabricHardship.anvil((AbstractContainerMenu) (Object) this);
    }
}
