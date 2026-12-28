package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FabricHardship;
import com.feastandfamine.fabric.FeastAndFamineFabric;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/** Golden apples in Plenty, from leaves that are broken or decay. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateMixin {

    @ModifyReturnValue(method = "getDrops", at = @At("RETURN"))
    private List<ItemStack> feastandfamine$gild(List<ItemStack> drops) {
        FabricHardship hardship = FeastAndFamineFabric.hardship();
        return hardship == null ? drops : hardship.blockDrops((BlockState) (Object) this, drops);
    }
}
