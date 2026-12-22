package com.feastandfamine.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Minecraft 1.21.1 implementation of the version seam.
 * Integer permission levels, {@code ResourceLocation}, {@code Registry#getHolder} and
 * {@code FoodData#tick(Player)}.
 */
public final class FabricCompat {

    /** Owner of the natural-regeneration heal call in {@code FoodData#tick(Player)}. */
    public static final String HEAL_TARGET = "Lnet/minecraft/world/entity/player/Player;heal(F)V";

    private FabricCompat() {}

    /** The dispatcher the server uses now, to register {@code /faf} in. */
    static CommandDispatcher<CommandSourceStack> dispatcher(MinecraftServer server) {
        return server.getCommands().getDispatcher();
    }

    static ArgumentType<String> wordArgument() {
        return StringArgumentType.word();
    }

    static String getWord(CommandContext<?> context, String name) {
        return StringArgumentType.getString(context, name);
    }

    static SuggestionProvider<CommandSourceStack> suggestions(Function<CommandContext<?>, List<String>> options) {
        return (context, builder) -> SharedSuggestionProvider.suggest(options.apply(context), builder);
    }

    /** Hides a command from sources below the operator level that {@code level} gives at that moment. */
    static <T extends ArgumentBuilder<CommandSourceStack, T>> T require(T command, IntSupplier level) {
        return command.requires(source -> hasPermissionLevel(source, level.getAsInt()));
    }

    static boolean hasPermissionLevel(CommandSourceStack source, int level) {
        return level <= 0 || source.hasPermission(level);
    }

    static ServerBossEvent newBossEvent(Component name, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay) {
        return new ServerBossEvent(name, color, overlay);
    }

    static Optional<Holder<MobEffect>> mobEffect(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) return Optional.empty();
        return BuiltInRegistries.MOB_EFFECT.getHolder(key).map(reference -> (Holder<MobEffect>) reference);
    }

    /** Any sound id (also resource-pack sounds the server does not know); null if the id is malformed. */
    static Holder<SoundEvent> sound(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? null : Holder.direct(SoundEvent.createVariableRangeEvent(key));
    }
}
