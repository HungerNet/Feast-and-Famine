package com.feastandfamine.common.config;

import java.util.List;

/** Gameplay effects of a state ({@code effects:} in {@code advanced/states/<state>.yaml}). */
public record Effects(double exhaustionMultiplier, double hungerDrainPerMinute, double nutritionMultiplier,
                      double saturationMultiplier, double regenerationMultiplier, List<PotionEffect> potionEffects) {

    public static final Effects NEUTRAL = new Effects(1.0, 0.0, 1.0, 1.0, 1.0, List.of());

    public record PotionEffect(String effect, int amplifier, boolean showParticles, boolean showIcon) {}
}
