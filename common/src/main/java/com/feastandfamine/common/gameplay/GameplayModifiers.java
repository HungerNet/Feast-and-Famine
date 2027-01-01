package com.feastandfamine.common.gameplay;

import com.feastandfamine.common.config.Effects;

import java.util.UUID;

/**
 * The active state's food effects, read on the hot path by Fabric's {@code FoodDataMixin} and
 * Paper's {@code FoodListener}. Updated every tick from the engine (a single reference write);
 * neutral until the server has started. The scaling functions are safe on any thread (Folia
 * reads them on region threads).
 */
public final class GameplayModifiers {

    private static volatile Effects current = Effects.NEUTRAL;
    /** Set while the mod itself changes hunger, which is not scaled again. Fabric's server thread only. */
    private static boolean bypass;

    private GameplayModifiers() {}

    public static void set(Effects effects) {
        current = effects == null ? Effects.NEUTRAL : effects;
    }

    public static void runUnscaled(Runnable action) {
        bypass = true;
        try {
            action.run();
        } finally {
            bypass = false;
        }
    }

    /** @param player who it is, or null if that is not known; with {@link Relief} no penalty is left */
    public static float exhaustion(UUID player, float value) {
        if (bypass) return value;
        double m = current.exhaustionMultiplier();
        return (float) (value * (m > 1 && Relief.active(player) ? 1 : m));
    }

    public static int nutrition(UUID player, int value) {
        return bypass ? value : Math.max(0, (int) Math.round(value * food(player, current.nutritionMultiplier())));
    }

    public static float saturation(UUID player, float value) {
        return bypass ? value : Math.max(0f, (float) (value * food(player, current.saturationMultiplier())));
    }

    private static double food(UUID player, double multiplier) {
        return multiplier < 1 && Relief.active(player) ? 1 : multiplier;
    }

    public static float regeneration(float value) {
        return Math.max(0f, (float) (value * current.regenerationMultiplier()));
    }

    /**
     * The hunger that natural healing costs. Healing that is turned off
     * ({@code regeneration-multiplier: 0}) costs nothing: otherwise a hurt player with a full food
     * bar would starve for health they never receive.
     */
    public static float regenerationCost(float value) {
        return current.regenerationMultiplier() <= 0 ? 0f : value;
    }
}
