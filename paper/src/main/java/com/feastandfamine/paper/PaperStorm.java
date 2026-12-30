package com.feastandfamine.paper;

import com.feastandfamine.common.hardship.Stormcaller;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The weather around one thrown trident on Paper. */
record PaperStorm(Plugin plugin, World world, Player thrower, Trident trident) implements Stormcaller.Storm {

    @Override public boolean raining() { return world.hasStorm(); }
    @Override public boolean thundering() { return world.isThundering(); }
    @Override public boolean underSky(double x, double y, double z) { return sky(new Location(world, x, y, z)); }

    static boolean sky(Location at) { return at.getBlock().getLightFromSky() == 15; }

    @Override
    public List<Stormcaller.Creature> near(double x, double y, double z, double range) {
        List<Stormcaller.Creature> out = new ArrayList<>();
        for (Entity e : world.getNearbyEntities(new Location(world, x, y, z), range, range, range)) {
            if (!(e instanceof LivingEntity living) || e instanceof ArmorStand || living.isDead() || e.getUniqueId().equals(thrower.getUniqueId())
                    || !Bukkit.isOwnedByCurrentRegion(e)) continue;
            if (e instanceof Player p && (!world.getPVP() || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) continue;
            out.add(new Living(living));
        }
        return out;
    }

    @Override
    public boolean clear(double x, double y, double z, double toX, double toY, double toZ) {
        Vector way = new Vector(toX - x, toY - y, toZ - z);
        double length = way.length();
        return length < 0.01 || world.rayTraceBlocks(new Location(world, x, y, z), way, length, FluidCollisionMode.NEVER, true) == null;
    }

    @Override public void bolt(double x, double y, double z) { world.strikeLightningEffect(new Location(world, x, y, z)); }

    @Override
    public void spark(double x, double y, double z, double toX, double toY, double toZ) {
        int steps = 16;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            world.spawnParticle(Particle.ELECTRIC_SPARK, x + (toX - x) * t, y + (toY - y) * t, z + (toZ - z) * t, 2, 0.08, 0.08, 0.08, 0.02);
        }
    }

    @Override
    public void later(int ticks, double x, double y, double z, Runnable task) {
        Bukkit.getRegionScheduler().runDelayed(plugin, new Location(world, x, y, z), t -> task.run(), ticks);
    }

    private final class Living implements Stormcaller.Creature {
        private final LivingEntity entity;

        Living(LivingEntity entity) { this.entity = entity; }

        @Override public UUID id() { return entity.getUniqueId(); }
        @Override public double x() { return entity.getX(); }
        @Override public double y() { return entity.getY(); }
        @Override public double z() { return entity.getZ(); }
        @Override public double height() { return entity.getHeight(); }
        @Override public boolean enemy() { return entity instanceof Enemy || entity instanceof Player; }
        @Override public boolean underSky() { return sky(entity.getLocation()); }

        @Override
        public void strike(double damage, boolean again) {
            if (again) entity.setNoDamageTicks(0);
            entity.damage(damage, DamageSource.builder(DamageType.LIGHTNING_BOLT).withCausingEntity(thrower).withDirectEntity(trident).build());
        }

        @Override
        public void charge() {
            if (entity instanceof Creeper c) c.setPowered(true);
        }
    }
}
