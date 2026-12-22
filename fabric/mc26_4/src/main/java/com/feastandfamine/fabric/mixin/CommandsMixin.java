package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FeastAndFamineFabric;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Registers {@code /faf} with the vanilla commands, at server start and on every {@code /reload}.
 * From 26.4 {@link Commands} copies the tree it was built with and keeps no dispatcher, so this is
 * the only moment to add a command.
 */
@Mixin(Commands.class)
abstract class CommandsMixin {

    @Inject(method = "registerVanillaCommands", at = @At("TAIL"))
    private static void feastandfamine$register(CommandDispatcher<CommandSourceStack> dispatcher, Commands.CommandSelection selection,
                                                CommandBuildContext context, CallbackInfo ci) {
        FeastAndFamineFabric.registerCommands(dispatcher);
    }
}
