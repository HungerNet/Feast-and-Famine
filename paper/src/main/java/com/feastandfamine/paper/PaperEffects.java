package com.feastandfamine.paper;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.WorldEffects;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Applies {@link WorldEffects} through the Bukkit API, on the thread that owns each player. */
final class PaperEffects extends WorldEffects<Player> {

    /** Vanilla's cap in {@code FoodData#addExhaustion}. */
    private static final float MAX_EXHAUSTION = 40f;

    private final PlatformScheduler scheduler;
    private final Logger logger;
    private final Map<String, Optional<PotionEffectType>> types = new ConcurrentHashMap<>();

    PaperEffects(PlatformScheduler scheduler, WorldEngine engine, Logger logger) {
        super(engine);
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @Override
    public void onConfigApplied() {
        types.clear();
    }

    @Override
    protected Collection<? extends Player> onlinePlayers() {
        return List.copyOf(Bukkit.getOnlinePlayers());
    }

    @Override
    protected UUID id(Player player) { return player.getUniqueId(); }

    @Override
    protected void apply(Player player, float drain, List<Effects.PotionEffect> effects, int durationTicks) {
        scheduler.runFor(player, () -> {
            GameMode mode = player.getGameMode();
            if (player.isDead() || (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE)) return;
            // Set directly: EntityExhaustionEvent, which FoodListener scales, is not fired.
            if (drain > 0f) player.setExhaustion(Math.min(MAX_EXHAUSTION, player.getExhaustion() + drain));
            for (Effects.PotionEffect p : effects) {
                type(p.effect()).ifPresent(type -> player.addPotionEffect(
                        new PotionEffect(type, durationTicks, p.amplifier(), true, p.showParticles(), p.showIcon())));
            }
        });
    }

    @Override
    protected void remove(Player player, List<Effects.PotionEffect> effects, int maxDurationTicks) {
        scheduler.runFor(player, () -> {
            for (Effects.PotionEffect p : effects) {
                PotionEffectType type = type(p.effect()).orElse(null);
                PotionEffect active = type == null ? null : player.getPotionEffect(type);
                if (active != null && active.isAmbient() && active.getAmplifier() == p.amplifier() && !active.isInfinite()
                        && active.getDuration() <= maxDurationTicks) {
                    player.removePotionEffect(type);
                }
            }
        });
    }

    private Optional<PotionEffectType> type(String id) {
        return types.computeIfAbsent(id, key -> {
            NamespacedKey name = NamespacedKey.fromString(key);
            PotionEffectType found = name == null ? null
                    : RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(name);
            if (found == null) logger.warn("states: '" + key + "' is not a known potion effect; it is ignored");
            return Optional.ofNullable(found);
        });
    }
}
