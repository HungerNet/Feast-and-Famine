package com.feastandfamine.common.gameplay;

import com.feastandfamine.common.config.Effects;

/**
 * The active state's food effects, read on the hot path by Fabric's {@code FoodDataMixin} and
 * Paper's {@code FoodListener}. Updated every tick from the engine (a single reference write);
 * neutral until the server has started. The scaling functions are safe on any thread (Folia
 * reads them on region threads).
 */
public final class GameplayModifiers {

    private static volatile Effects current = Effects.NEUTRAL;
    /** Set while the mod itself adds passive hunger drain, which is not scaled again. Fabric's server thread only. */
    private static boolean bypassExhaustion;

    private GameplayModifiers() {}

    public static void set(Effects effects) {
        current = effects == null ? Effects.NEUTRAL : effects;
    }

    public static void runUnscaled(Runnable action) {
        bypassExhaustion = true;
        try {
            action.run();
        } finally {
            bypassExhaustion = false;
        }
    }

    public static float exhaustion(float value) {
        if (bypassExhaustion) return value;
        return (float) (value * current.exhaustionMultiplier());
    }

    public static int nutrition(int value) {
        return Math.max(0, (int) Math.round(value * current.nutritionMultiplier()));
    }

    public static float saturation(float value) {
        return Math.max(0f, (float) (value * current.saturationMultiplier()));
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
