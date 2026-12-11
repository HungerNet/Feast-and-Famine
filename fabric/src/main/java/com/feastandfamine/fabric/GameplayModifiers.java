package com.feastandfamine.fabric;

import com.feastandfamine.common.config.FafConfig;

/**
 * The active state's food effects, read by {@code FoodDataMixin} on the hot path. Updated by the
 * mod every tick from the engine (a single reference write); neutral until the mod has started.
 */
public final class GameplayModifiers {

    private static volatile FafConfig.Effects current = FafConfig.Effects.NEUTRAL;
    /** Set while the mod itself adds passive hunger drain, which is not scaled again. Server thread only. */
    private static boolean bypassExhaustion;

    private GameplayModifiers() {}

    static void set(FafConfig.Effects effects) {
        current = effects == null ? FafConfig.Effects.NEUTRAL : effects;
    }

    static void runUnscaled(Runnable action) {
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
}
