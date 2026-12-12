package com.feastandfamine.fabric;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.WorldEngine;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Periodic effects of the current state (every {@code effects.apply-interval-seconds}):
 * passive hunger drain and potion effects, for every survival/adventure player in every
 * dimension. Food multipliers are applied continuously by {@code FoodDataMixin}.
 *
 * <p>Potion effects are applied as ambient effects lasting slightly longer than the interval;
 * on a state change the previous state's effects that the new state does not have are removed.
 */
final class EffectApplier implements EngineListener {

    private static final int OVERLAP_TICKS = 60;

    private final MinecraftServer server;
    private final WorldEngine engine;
    private final Logger logger;
    private final Map<String, Optional<Holder<MobEffect>>> effectCache = new HashMap<>();
    private long tick;

    EffectApplier(MinecraftServer server, WorldEngine engine, Logger logger) {
        this.server = server;
        this.engine = engine;
        this.logger = logger;
    }

    @Override
    public void onConfigApplied() {
        effectCache.clear();
    }

    @Override
    public void onStateEntered(StateChange t) {
        List<Effects.PotionEffect> before = engine.config().state(t.from()).effects().potionEffects();
        Set<String> after = new HashSet<>();
        for (Effects.PotionEffect p : engine.config().state(t.to()).effects().potionEffects()) after.add(p.effect());
        for (Effects.PotionEffect p : before) {
            if (after.contains(p.effect())) continue;
            Optional<Holder<MobEffect>> holder = resolve(p.effect());
            if (holder.isEmpty()) continue;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                MobEffectInstance active = player.getEffect(holder.get());
                // Only remove what this mod applied (ambient, same level, short duration).
                if (active != null && active.isAmbient() && active.getAmplifier() == p.amplifier()
                        && active.getDuration() <= durationTicks()) {
                    player.removeEffect(holder.get());
                }
            }
        }
        tick = 0; // apply the new state's effects on the next tick
    }

    void tick() {
        if (tick++ % ((long) engine.config().settings().effectApplyIntervalSeconds() * 20L) != 0) return;
        Effects effects = engine.currentEffects();
        int interval = engine.config().settings().effectApplyIntervalSeconds();
        float drain = (float) (effects.hungerDrainPerMinute() * interval / 60.0);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isAlive() || player.isSpectator() || player.isCreative()) continue;
            if (drain > 0f) GameplayModifiers.runUnscaled(() -> player.causeFoodExhaustion(drain));
            for (Effects.PotionEffect p : effects.potionEffects()) {
                resolve(p.effect()).ifPresent(holder -> player.addEffect(
                        new MobEffectInstance(holder, durationTicks(), p.amplifier(), true, p.showParticles(), p.showIcon())));
            }
        }
    }

    private int durationTicks() {
        return engine.config().settings().effectApplyIntervalSeconds() * 20 + OVERLAP_TICKS;
    }

    private Optional<Holder<MobEffect>> resolve(String id) {
        return effectCache.computeIfAbsent(id, key -> {
            Optional<Holder<MobEffect>> found = FabricCompat.mobEffect(key);
            if (found.isEmpty()) logger.warn("states: '" + key + "' is not a known potion effect; it is ignored");
            return found;
        });
    }
}
