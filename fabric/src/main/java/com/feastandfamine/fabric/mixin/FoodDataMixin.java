package com.feastandfamine.fabric.mixin;

import com.feastandfamine.common.gameplay.GameplayModifiers;
import com.feastandfamine.fabric.FabricCompat;
import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Gameplay effects of the current world state, read from {@link GameplayModifiers}:
 * exhaustion ({@code addExhaustion}), nutrition and saturation from eating ({@code add}, used
 * by both {@code eat} overloads) and natural regeneration (the {@code heal} calls in {@code tick}).
 * The heal call's owner differs per Minecraft version, so its target is a compat constant.
 */
@Mixin(FoodData.class)
public abstract class FoodDataMixin {

    @ModifyVariable(method = "addExhaustion", at = @At("HEAD"), argsOnly = true)
    private float feastandfamine$exhaustion(float exhaustion) {
        return GameplayModifiers.exhaustion(exhaustion);
    }

    @ModifyVariable(method = "add", at = @At("HEAD"), argsOnly = true)
    private int feastandfamine$nutrition(int nutrition) {
        return GameplayModifiers.nutrition(nutrition);
    }

    @ModifyVariable(method = "add", at = @At("HEAD"), argsOnly = true)
    private float feastandfamine$saturation(float saturation) {
        return GameplayModifiers.saturation(saturation);
    }

    @ModifyArg(method = "tick", at = @At(value = "INVOKE", target = FabricCompat.HEAL_TARGET))
    private float feastandfamine$regeneration(float amount) {
        return GameplayModifiers.regeneration(amount);
    }

    /** What healing costs in hunger; nothing when a state turns natural healing off. */
    @ModifyArg(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/food/FoodData;addExhaustion(F)V"))
    private float feastandfamine$regenerationCost(float exhaustion) {
        return GameplayModifiers.regenerationCost(exhaustion);
    }
}
