package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** An enchanting table does nothing for a locked weapon, not even after a grindstone. */
@Mixin(ItemStack.class)
public abstract class ItemStackMixin {

    @Inject(method = "isEnchantable", at = @At("HEAD"), cancellable = true)
    private void feastandfamine$locked(CallbackInfoReturnable<Boolean> cir) {
        if (FabricHardship.locked((ItemStack) (Object) this)) cir.setReturnValue(false);
    }
}
