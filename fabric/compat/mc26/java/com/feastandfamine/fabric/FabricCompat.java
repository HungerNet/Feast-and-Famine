package com.feastandfamine.fabric;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;

import java.util.Optional;
import java.util.UUID;

/**
 * Minecraft 26.x implementation of the version seam (selected by the version build script).
 * 26.1 added a UUID to {@code ServerBossEvent}; permissions use {@code PermissionSet} and ids
 * are {@code Identifier} (as in 1.21.11).
 */
public final class FabricCompat {

    /** Owner of the natural-regeneration heal call in {@code FoodData#tick(ServerPlayer)}. */
    public static final String HEAL_TARGET = "Lnet/minecraft/server/level/ServerPlayer;heal(F)V";

    private FabricCompat() {}

    static boolean hasPermissionLevel(CommandSourceStack source, int level) {
        Permission permission = switch (level) {
            case 0 -> null;
            case 1 -> Permissions.COMMANDS_MODERATOR;
            case 2 -> Permissions.COMMANDS_GAMEMASTER;
            case 3 -> Permissions.COMMANDS_ADMIN;
            default -> Permissions.COMMANDS_OWNER;
        };
        return permission == null || source.permissions().hasPermission(permission);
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
