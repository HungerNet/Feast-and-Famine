package com.feastandfamine.fabric;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.GameplayModifiers;
import com.feastandfamine.common.gameplay.WorldEffects;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Applies {@link WorldEffects} to Minecraft's players. Server thread only. */
final class FabricEffects extends WorldEffects<ServerPlayer> {

    private final MinecraftServer server;
    private final Logger logger;
    private final Map<String, Optional<Holder<MobEffect>>> effectCache = new HashMap<>();

    FabricEffects(MinecraftServer server, WorldEngine engine, Logger logger) {
        super(engine);
        this.server = server;
        this.logger = logger;
    }

    @Override
    public void onConfigApplied() {
        effectCache.clear();
    }

    @Override
    protected Collection<ServerPlayer> onlinePlayers() {
        return new ArrayList<>(server.getPlayerList().getPlayers());
    }

    @Override
    protected UUID id(ServerPlayer player) { return player.getUUID(); }

    @Override
    protected void apply(ServerPlayer player, float drain, List<Effects.PotionEffect> effects, int durationTicks) {
        if (!player.isAlive() || player.isSpectator() || player.isCreative()) return;
        if (drain > 0f) GameplayModifiers.runUnscaled(() -> player.causeFoodExhaustion(drain));
        for (Effects.PotionEffect p : effects) {
            resolve(p.effect()).ifPresent(holder -> player.addEffect(
                    new MobEffectInstance(holder, durationTicks, p.amplifier(), true, p.showParticles(), p.showIcon())));
        }
    }

    @Override
    protected void remove(ServerPlayer player, List<Effects.PotionEffect> effects, int maxDurationTicks) {
        for (Effects.PotionEffect p : effects) {
            Holder<MobEffect> holder = resolve(p.effect()).orElse(null);
            MobEffectInstance active = holder == null ? null : player.getEffect(holder);
            if (active != null && active.isAmbient() && active.getAmplifier() == p.amplifier() && !active.isInfiniteDuration()
                    && active.getDuration() <= maxDurationTicks) {
                player.removeEffect(holder);
            }
        }
    }

    private Optional<Holder<MobEffect>> resolve(String id) {
        return effectCache.computeIfAbsent(id, key -> {
            Optional<Holder<MobEffect>> found = FabricCompat.mobEffect(key);
            if (found.isEmpty()) logger.warn("states: '" + key + "' is not a known potion effect; it is ignored");
            return found;
        });
    }
}
