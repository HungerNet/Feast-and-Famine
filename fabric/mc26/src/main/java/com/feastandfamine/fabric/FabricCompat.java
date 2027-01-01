package com.feastandfamine.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.serialization.MapCodec;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.PlayerTeam;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Minecraft 26.1.2 - 26.3 implementation of the version seam.
 * 26.1 added a UUID to {@code ServerBossEvent}; permissions use {@code PermissionSet} and ids
 * are {@code Identifier} (as in 1.21.11). From 26.4, see
 * {@code fabric/mc26_4}.
 */
public final class FabricCompat {

    /** Owner of the natural-regeneration heal call in {@code FoodData#tick(ServerPlayer)}. */
    public static final String HEAL_TARGET = "Lnet/minecraft/server/level/ServerPlayer;heal(F)V";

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

    // --- hardship ------------------------------------------------------------------------------------

    /** {@code EntityType#spawn} for spawn eggs. */
    public static final String SPAWN_EGG = "spawn(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/EntitySpawnReason;ZZ)Lnet/minecraft/world/entity/Entity;";

    static <T> Optional<T> find(Registry<T> registry, String id) {
        Identifier key = Identifier.tryParse(id);
        return key == null ? Optional.empty() : registry.getOptional(key);
    }

    /** Null if the id is malformed. */
    static <T> ResourceKey<T> key(ResourceKey<? extends Registry<T>> registry, String id) {
        Identifier key = Identifier.tryParse(id);
        return key == null ? null : ResourceKey.create(registry, key);
    }

    static String text(StringTag tag) {
        return tag.value();
    }

    // 26.3 has other names for these than 26.1 and 26.2, and this runtime is for all of them.
    private static final Method IS_INVULNERABLE = method("isPermanentlyInvulnerable", "isInvulnerable");
    private static final Method SET_INVULNERABLE = method("setPermanentlyInvulnerable", "setInvulnerable", boolean.class);
    private static final Field HURT_PAUSE = hurtPause();

    private static Method method(String name, String before, Class<?>... parameters) {
        try {
            return Entity.class.getMethod(name, parameters);
        } catch (NoSuchMethodException e) {
            try {
                return Entity.class.getMethod(before, parameters);
            } catch (NoSuchMethodException none) {
                throw new IllegalStateException(none);
            }
        }
    }

    private static Field hurtPause() {
        try {
            return LivingEntity.class.getField("damageCooldownTime");
        } catch (NoSuchFieldException e) {
            try {
                return Entity.class.getField("invulnerableTime");
            } catch (NoSuchFieldException none) {
                throw new IllegalStateException(none);
            }
        }
    }

    static boolean invulnerable(Entity entity) {
        try {
            return (boolean) IS_INVULNERABLE.invoke(entity);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setInvulnerable(Entity entity, boolean on) {
        try {
            SET_INVULNERABLE.invoke(entity, on);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The next hit counts in full, however recent the last one was. */
    static void endHurtPause(LivingEntity entity) {
        try {
            HURT_PAUSE.setInt(entity, 0);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static AttributeModifier reach(double blocks) {
        return new AttributeModifier(Identifier.fromNamespaceAndPath("feastandfamine", "reach"), blocks, AttributeModifier.Operation.ADD_VALUE);
    }

    static String dimension(Level level) {
        return level.dimension().identifier().toString();
    }

    static Set<String> tags(Entity entity) {
        return entity.entityTags();
    }

    static Entity create(EntityType<?> type, ServerLevel level) {
        return type.create(level, EntitySpawnReason.MOB_SUMMONED);
    }

    static void moveTo(Entity entity, double x, double y, double z, float yaw) {
        entity.snapTo(x, y, z, yaw, 0);
    }

    /** What is random about a mob that spawns naturally. */
    static void finalizeSpawn(Mob mob, ServerLevel level) {
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), EntitySpawnReason.NATURAL, null);
    }

    static Projectile arrow(ServerLevel level, LivingEntity shooter) {
        Arrow arrow = new Arrow(level, shooter, new ItemStack(Items.ARROW), null);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
        return arrow;
    }

    static float dropChance(Mob mob, EquipmentSlot slot) {
        return mob.getDropChances().byEquipment(slot);
    }

    static ServerLevel spawnLevel(MinecraftServer server) {
        ServerLevel level = server.getLevel(server.overworld().getRespawnData().dimension());
        return level == null ? server.overworld() : level;
    }

    static BlockPos spawnPos(MinecraftServer server) {
        return server.overworld().getRespawnData().pos();
    }

    static long time(MinecraftServer server) {
        return server.overworld().getDefaultClockTime();
    }

    /** Players are told at once. */
    static void time(MinecraftServer server, long total) {
        server.overworld().dimensionType().defaultClock().ifPresent(clock -> server.clockManager().setTotalTicks(clock, total));
    }

    /**
     * 26.1.2 takes a {@code ChatFormatting}, 26.2 and later an {@code Optional<TeamColor>}, a class that
     * 26.1.2 does not have. Outlines stay white if a version should have neither.
     */
    static void teamColor(PlayerTeam team, String color) {
        String name = color.toUpperCase(Locale.ROOT);
        try {
            for (Method m : PlayerTeam.class.getMethods()) {
                if (!m.getName().equals("setColor") || m.getParameterCount() != 1) continue;
                if (m.getParameterTypes()[0] == ChatFormatting.class) m.invoke(team, ChatFormatting.valueOf(name));
                else m.invoke(team, Optional.of(Class.forName("net.minecraft.world.scores.TeamColor").getField(name).get(null)));
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // white
        }
    }
}
