package com.feastandfamine.fabric;

import com.feastandfamine.fabric.mixin.MobAccessor;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.PlayerTeam;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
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

    /** Everything to the end of the command, for what a word cannot have. */
    static ArgumentType<String> lineArgument() {
        return StringArgumentType.greedyString();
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

    // --- hardship ------------------------------------------------------------------------------------

    /** {@code EntityType#spawn} for spawn eggs. */
    public static final String SPAWN_EGG = "spawn(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/MobSpawnType;ZZ)Lnet/minecraft/world/entity/Entity;";

    static <T> Optional<T> find(Registry<T> registry, String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? Optional.empty() : registry.getOptional(key);
    }

    /** Null if the id is malformed. */
    static <T> ResourceKey<T> key(ResourceKey<? extends Registry<T>> registry, String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? null : ResourceKey.create(registry, key);
    }

    static String text(StringTag tag) {
        return tag.getAsString();
    }

    static boolean invulnerable(Entity entity) {
        return entity.isInvulnerable();
    }

    static void setInvulnerable(Entity entity, boolean on) {
        entity.setInvulnerable(on);
    }

    /** The next hit counts in full, however recent the last one was. */
    static void endHurtPause(Entity entity) {
        entity.invulnerableTime = 0;
    }

    static AttributeModifier reach(double blocks) {
        return new AttributeModifier(ResourceLocation.fromNamespaceAndPath("feastandfamine", "reach"), blocks, AttributeModifier.Operation.ADD_VALUE);
    }

    static String dimension(Level level) {
        return level.dimension().location().toString();
    }

    static Set<String> tags(Entity entity) {
        return entity.getTags();
    }

    static Entity create(EntityType<?> type, ServerLevel level) {
        return type.create(level);
    }

    static void moveTo(Entity entity, double x, double y, double z, float yaw) {
        entity.moveTo(x, y, z, yaw, 0);
    }

    /** What is random about a mob that spawns naturally. */
    static void finalizeSpawn(Mob mob, ServerLevel level) {
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.NATURAL, null);
    }

    static Projectile arrow(ServerLevel level, LivingEntity shooter) {
        Arrow arrow = new Arrow(level, shooter, new ItemStack(Items.ARROW), null);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
        return arrow;
    }

    static float dropChance(Mob mob, EquipmentSlot slot) {
        return ((MobAccessor) mob).feastandfamine$dropChance(slot);
    }

    static ServerLevel spawnLevel(MinecraftServer server) {
        return server.overworld();
    }

    static BlockPos spawnPos(MinecraftServer server) {
        return server.overworld().getSharedSpawnPos();
    }

    static long time(MinecraftServer server) {
        return server.overworld().getDayTime();
    }

    static void time(MinecraftServer server, long total) {
        server.overworld().setDayTime(total);
        server.forceTimeSynchronization();
    }

    static void teamColor(PlayerTeam team, String color) {
        team.setColor(ChatFormatting.valueOf(color.toUpperCase(Locale.ROOT)));
    }
}
