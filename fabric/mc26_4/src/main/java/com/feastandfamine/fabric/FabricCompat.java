package com.feastandfamine.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.serialization.MapCodec;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Minecraft 26.4.x implementation of the version seam. As 26.1, but the server copies its command
 * tree when it is built (so {@code CommandsMixin} registers {@code /faf}), argument types and
 * suggestions are Minecraft's own instead of Brigadier's, and natural healing is
 * {@code LivingEntity#healNaturally}.
 */
public final class FabricCompat {

    /** Owner of the natural-regeneration heal call in {@code FoodData#tick(ServerPlayer)}. */
    public static final String HEAL_TARGET = "Lnet/minecraft/server/level/ServerPlayer;healNaturally(F)V";

    private FabricCompat() {}

    /** 26.4 keeps no dispatcher: {@code CommandsMixin} registers {@code /faf} while the commands are built. */
    static CommandDispatcher<CommandSourceStack> dispatcher(MinecraftServer server) {
        return null;
    }

    static ArgumentType<String> wordArgument() {
        return StringArgument.word();
    }

    static String getWord(CommandContext<?> context, String name) {
        return StringArgument.getString(context, name);
    }

    static SuggestionProvider<CommandSourceStack> suggestions(Function<CommandContext<?>, List<String>> options) {
        return SuggestionProviders.serverOnly((server, context, builder) -> SuggestionContext.suggest(options.apply(context), builder));
    }

    /**
     * Hides a command from sources below the operator level that {@code level} gives at that
     * moment. This must be a vanilla {@code PermissionProviderCheck}: from 26.4 Minecraft rejects
     * any other predicate in its command tree.
     */
    static <T extends ArgumentBuilder<CommandSourceStack, T>> T require(T command, IntSupplier level) {
        return command.requires(Commands.<CommandSourceStack>hasPermission(new PermissionCheck() {
            @Override
            public boolean check(PermissionSet permissions) {
                Permission permission = permission(level.getAsInt());
                return permission == null || permissions.hasPermission(permission);
            }

            /** Only used to write Minecraft's data reports. */
            @Override
            public MapCodec<? extends PermissionCheck> codec() {
                return PermissionCheck.AlwaysPass.MAP_CODEC;
            }
        }));
    }

    static boolean hasPermissionLevel(CommandSourceStack source, int level) {
        Permission permission = permission(level);
        return permission == null || source.permissions().hasPermission(permission);
    }

    private static Permission permission(int level) {
        if (level <= 0) return null;
        return switch (level) {
            case 1 -> Permissions.COMMANDS_MODERATOR;
            case 2 -> Permissions.COMMANDS_GAMEMASTER;
            case 3 -> Permissions.COMMANDS_ADMIN;
            default -> Permissions.COMMANDS_OWNER;
        };
    }

    static ServerBossEvent newBossEvent(Component name, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay) {
        return new ServerBossEvent(UUID.randomUUID(), name, color, overlay);
    }

    static Optional<Holder<MobEffect>> mobEffect(String id) {
        Identifier key = Identifier.tryParse(id);
        if (key == null) return Optional.empty();
        return BuiltInRegistries.MOB_EFFECT.get(key).map(reference -> (Holder<MobEffect>) reference);
    }

    /** Any sound id (also resource-pack sounds the server does not know); null if the id is malformed. */
    static Holder<SoundEvent> sound(String id) {
        Identifier key = Identifier.tryParse(id);
        return key == null ? null : Holder.direct(SoundEvent.createVariableRangeEvent(key));
    }
}
