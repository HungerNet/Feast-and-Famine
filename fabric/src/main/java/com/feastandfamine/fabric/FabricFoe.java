package com.feastandfamine.fabric;

import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.MobBody;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

record FabricFoe(ServerPlayer player) implements Foe {

    @Override public UUID id() { return player.getUUID(); }
    @Override public String name() { return player.getName().getString(); }
    @Override public double x() { return player.getX(); }
    @Override public double y() { return player.getY(); }
    @Override public double z() { return player.getZ(); }
    @Override public double yaw() { return player.getYRot(); }
    @Override public boolean inWater() { return player.isInWater(); }
    @Override public int food() { return player.getFoodData().getFoodLevel(); }
    @Override public void ignite(int seconds) { player.igniteForSeconds(seconds); }

    @Override
    public void hurt(double amount, MobBody by) {
        player.hurt(player.damageSources().mobAttack(((FabricBody) by).handle()), (float) amount);
    }

    @Override
    public void push(double x, double y, double z) {
        player.setDeltaMovement(x, y, z);
        player.connection.send(new ClientboundSetEntityMotionPacket(player));
    }

    @Override
    public void effect(String id, int level, int ticks) {
        FabricCompat.mobEffect(id).ifPresent(e -> player.addEffect(new MobEffectInstance(e, ticks, Math.max(0, level - 1))));
    }

    @Override
    public boolean teleport(double x, double y, double z) {
        Vec3 to = FabricBody.standing(player, x, y, z);
        if (to == null) return false;
        player.teleportTo(to.x, to.y, to.z);
        return true;
    }
}
