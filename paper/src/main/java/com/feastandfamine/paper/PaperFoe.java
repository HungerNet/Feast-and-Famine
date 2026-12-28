package com.feastandfamine.paper;

import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.MobBody;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.UUID;

record PaperFoe(Player player) implements Foe {

    @Override public UUID id() { return player.getUniqueId(); }
    @Override public String name() { return player.getName(); }
    @Override public double x() { return player.getX(); }
    @Override public double y() { return player.getY(); }
    @Override public double z() { return player.getZ(); }
    @Override public double yaw() { return player.getYaw(); }
    @Override public boolean inWater() { return player.isInWater(); }
    @Override public int food() { return player.getFoodLevel(); }
    @Override public void hurt(double amount, MobBody by) { player.damage(amount, ((PaperBody) by).handle()); }
    @Override public void ignite(int seconds) { player.setFireTicks(Math.max(player.getFireTicks(), seconds * 20)); }
    @Override public void push(double x, double y, double z) { player.setVelocity(new Vector(x, y, z)); }

    @Override
    public void effect(String id, int level, int ticks) {
        NamespacedKey key = NamespacedKey.fromString(id);
        PotionEffectType type = key == null ? null : PaperHardship.effect(key);
        if (type != null) player.addPotionEffect(new PotionEffect(type, ticks, Math.max(0, level - 1)));
    }

    @Override
    public boolean teleport(double x, double y, double z) {
        Location to = PaperBody.standing(player, x, y, z);
        if (to == null) return false;
        player.teleportAsync(to);
        return true;
    }
}
