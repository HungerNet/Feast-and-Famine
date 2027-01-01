package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Locked weapons and special food. */
@Mixin(ItemStack.class)
public abstract class ItemStackMixin {

    @Inject(method = "finishUsingItem", at = @At("HEAD"))
    private void feastandfamine$eats(Level level, LivingEntity user, CallbackInfoReturnable<ItemStack> cir) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        if (hardship != null && user instanceof ServerPlayer player) hardship.eats(player, (ItemStack) (Object) this);
    }

    /** An enchanting table does nothing for a locked weapon, not even after a grindstone. */
    @Inject(method = "isEnchantable", at = @At("HEAD"), cancellable = true)
    private void feastandfamine$locked(CallbackInfoReturnable<Boolean> cir) {
        if (FabricHardship.locked((ItemStack) (Object) this)) cir.setReturnValue(false);
    }
}
