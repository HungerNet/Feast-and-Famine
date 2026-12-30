package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.DataSlot;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What an anvil makes of unique weapons. */
@Mixin(AnvilMenu.class)
public abstract class AnvilMenuMixin {

    @Shadow private String itemName;
    @Shadow @Final private DataSlot cost;

    @Inject(method = "createResult", at = @At("RETURN"))
    private void feastandfamine$weapons(CallbackInfo ci) {
        int levels = FabricHardship.anvil((AbstractContainerMenu) (Object) this, itemName);
        if (levels > 0) cost.set(levels);
    }
}
