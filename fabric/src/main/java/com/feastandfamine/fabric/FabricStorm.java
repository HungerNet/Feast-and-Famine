package com.feastandfamine.fabric;

import com.feastandfamine.common.hardship.Stormcaller;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The weather around one thrown trident on Fabric. Server thread only. */
record FabricStorm(FabricHardship platform, ServerLevel level, ServerPlayer thrower, Entity trident) implements Stormcaller.Storm {

    @Override public boolean raining() { return level.isRaining(); }
    @Override public boolean thundering() { return level.isThundering(); }
    @Override public boolean underSky(double x, double y, double z) { return level.canSeeSky(BlockPos.containing(x, y, z)); }

    @Override
    public List<Stormcaller.Creature> near(double x, double y, double z, double range) {
        List<Stormcaller.Creature> out = new ArrayList<>();
        AABB box = new AABB(x - range, y - range, z - range, x + range, y + range, z + range);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive)) {
            if (e instanceof ArmorStand || e.getUUID().equals(thrower.getUUID())) continue;
            if (e instanceof ServerPlayer p && (!FabricHardship.playing(p) || !thrower.canHarmPlayer(p))) continue;
            out.add(new Living(e));
        }
        return out;
    }

    @Override
    public boolean clear(double x, double y, double z, double toX, double toY, double toZ) {
        return FabricBody.clear(level, new Vec3(x, y, z), new Vec3(toX, toY, toZ), thrower);
    }

    @Override
    public void bolt(double x, double y, double z) {
        var type = FabricCompat.find(BuiltInRegistries.ENTITY_TYPE, "minecraft:lightning_bolt").orElseThrow();
        if (!(FabricCompat.create(type, level) instanceof LightningBolt bolt)) return;
        FabricCompat.moveTo(bolt, x, y, z, 0);
        bolt.setVisualOnly(true); // neither fire nor damage
        level.addFreshEntity(bolt);
    }

    @Override
    public void spark(double x, double y, double z, double toX, double toY, double toZ) {
        int steps = 16;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK, x + (toX - x) * t, y + (toY - y) * t, z + (toZ - z) * t, 2, 0.08, 0.08, 0.08, 0.02);
        }
    }

    @Override public void later(int ticks, double x, double y, double z, Runnable task) { platform.later(ticks, task); }

    private final class Living implements Stormcaller.Creature {
        private final LivingEntity entity;

        Living(LivingEntity entity) { this.entity = entity; }

        @Override public UUID id() { return entity.getUUID(); }
        @Override public double x() { return entity.getX(); }
        @Override public double y() { return entity.getY(); }
        @Override public double z() { return entity.getZ(); }
        @Override public double height() { return entity.getBbHeight(); }
        @Override public boolean enemy() { return entity instanceof Enemy || entity instanceof ServerPlayer; }
        @Override public boolean underSky() { return level.canSeeSky(entity.blockPosition()); }

        @Override
        public void strike(double damage, boolean again) {
            if (again) FabricCompat.endHurtPause(entity);
            entity.hurt(new DamageSource(level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(DamageTypes.LIGHTNING_BOLT), trident, thrower),
                    (float) damage);
        }

        /** Only Minecraft's own lightning charges a creeper; its damage and fire are left out. */
        @Override
        public void charge() {
            if (!(entity instanceof Creeper)
                    || !(FabricCompat.create(FabricCompat.find(BuiltInRegistries.ENTITY_TYPE, "minecraft:lightning_bolt").orElseThrow(), level) instanceof LightningBolt bolt)) return;
            boolean before = FabricCompat.invulnerable(entity);
            int fire = entity.getRemainingFireTicks();
            FabricCompat.setInvulnerable(entity, true);
            entity.thunderHit(level, bolt);
            FabricCompat.setInvulnerable(entity, before);
            entity.setRemainingFireTicks(fire);
        }
    }
}
