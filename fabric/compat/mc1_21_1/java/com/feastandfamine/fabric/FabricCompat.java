package com.feastandfamine.fabric;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;

import java.util.Optional;

/**
 * Minecraft 1.21.1 implementation of the version seam (selected by the version build script).
 * Integer permission levels, {@code ResourceLocation}, {@code Registry#getHolder} and
 * {@code FoodData#tick(Player)}.
 */
public final class FabricCompat {

    /** Owner of the natural-regeneration heal call in {@code FoodData#tick(Player)}. */
    public static final String HEAL_TARGET = "Lnet/minecraft/world/entity/player/Player;heal(F)V";

    private FabricCompat() {}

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
