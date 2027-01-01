package com.feastandfamine.common.gameplay;

import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.WorldEngine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Periodic effects of the current state (every {@code effects.apply-interval-seconds}), on every
 * loader: passive hunger drain and potion effects, for every survival or adventure player in every
 * dimension. Food multipliers are applied continuously through {@link GameplayModifiers}.
 *
 * <p>Potion effects are applied as ambient effects lasting slightly longer than the interval; on
 * a state change the previous state's effects that the new state does not have are removed.
 *
 * <p>Runs on the engine's thread. On Folia the platform hands each call to the player's region.
 *
 * @param <P> the platform's player type
 */
public abstract class WorldEffects<P> implements EngineListener {

    private static final int OVERLAP_TICKS = 60;
    private static final String HUNGER = "minecraft:hunger";

    private final WorldEngine engine;
    private long tick;

    protected WorldEffects(WorldEngine engine) {
        this.engine = engine;
    }

    protected abstract Collection<? extends P> onlinePlayers();
    protected abstract UUID id(P player);

    /**
     * Adds {@code drain} food exhaustion (unscaled) and the potion effects, if the player is alive
     * and in survival or adventure mode.
     */
    protected abstract void apply(P player, float drain, List<Effects.PotionEffect> effects, int durationTicks);

    /**
     * Removes the given effects, but only where they are ones this mod applied: ambient, of the
     * same level, and with no more than {@code maxDurationTicks} left.
     */
    protected abstract void remove(P player, List<Effects.PotionEffect> effects, int maxDurationTicks);

    @Override
    public final void onStateEntered(StateChange change) {
        Set<String> kept = new HashSet<>();
        for (Effects.PotionEffect p : engine.config().state(change.to()).effects().potionEffects()) kept.add(p.effect());
        List<Effects.PotionEffect> ended = new ArrayList<>();
        for (Effects.PotionEffect p : engine.config().state(change.from()).effects().potionEffects()) {
            if (!kept.contains(p.effect())) ended.add(p);
        }
        if (!ended.isEmpty()) {
            for (P player : onlinePlayers()) remove(player, ended, durationTicks());
        }
        tick = 0; // apply the new state's effects on the next tick
    }

    public final void tick() {
        int interval = engine.config().settings().effectApplyIntervalSeconds();
        if (tick++ % (interval * 20L) != 0) return;
        Effects effects = engine.currentEffects();
        float drain = (float) (effects.hungerDrainPerMinute() * interval / 60.0);
        if (drain <= 0f && effects.potionEffects().isEmpty()) return;
        List<Effects.PotionEffect> hunger = effects.potionEffects().stream().filter(p -> p.effect().equals(HUNGER)).toList();
        List<Effects.PotionEffect> others = effects.potionEffects().stream().filter(p -> !p.effect().equals(HUNGER)).toList();
        for (P player : onlinePlayers()) {
            if (!Relief.active(id(player))) {
                apply(player, drain, effects.potionEffects(), durationTicks());
                continue;
            }
            if (!hunger.isEmpty()) remove(player, hunger, durationTicks());
            if (!others.isEmpty()) apply(player, 0, others, durationTicks());
        }
    }

    private int durationTicks() {
        return engine.config().settings().effectApplyIntervalSeconds() * 20 + OVERLAP_TICKS;
    }
}
