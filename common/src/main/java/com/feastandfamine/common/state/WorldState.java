package com.feastandfamine.common.state;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The single, server-wide world state. The declaration order is the canonical order used
 * wherever states are iterated (for example when an evaluation walks its destinations).
 *
 * <p>The transition graph is a game rule, not balancing data: it is fixed here, and every
 * evaluation (and every destination in {@code balancing.yaml}) follows it. Admin commands may override
 * it on purpose.
 */
public enum WorldState {
    PLENTY("plenty", "Plenty", 0),
    BALANCE("balance", "Balance", 0),
    FAMINE_1("famine_1", "Famine I", 1),
    FAMINE_2("famine_2", "Famine II", 2),
    FAMINE_3("famine_3", "Famine III", 3),
    BLIGHT("blight", "Blight", 4);

    private final String id;
    private final String defaultName;
    private final int famineStage;

    WorldState(String id, String defaultName, int famineStage) {
        this.id = id;
        this.defaultName = defaultName;
        this.famineStage = famineStage;
    }

    /** Stable identifier used in files, commands and webhooks. */
    public String id() { return id; }

    /** Fallback display name when {@code advanced/states/<state>.yaml} does not set one. */
    public String defaultName() { return defaultName; }

    /** 0 for Plenty and Balance, 1-3 for Famine I-III, 4 for Blight. */
    public int famineStage() { return famineStage; }

    public boolean isFamine() { return famineStage >= 1 && famineStage <= 3; }

    /**
     * Balance and Plenty show their age as exactly three tiers (a game rule, not configuration).
     * Famine I-III progress by severity instead, and Blight stands alone: they have no tiers.
     */
    public boolean hasTiers() { return this == PLENTY || this == BALANCE; }

    /** States this state may move to directly. */
    public Set<WorldState> successors() {
        return switch (this) {
            case BALANCE -> Collections.unmodifiableSet(EnumSet.of(PLENTY, FAMINE_1));
            case PLENTY -> Collections.unmodifiableSet(EnumSet.of(BALANCE));
            case FAMINE_1 -> Collections.unmodifiableSet(EnumSet.of(BALANCE, FAMINE_2));
            case FAMINE_2 -> Collections.unmodifiableSet(EnumSet.of(BALANCE, FAMINE_3));
            case FAMINE_3 -> Collections.unmodifiableSet(EnumSet.of(BALANCE, BLIGHT));
            case BLIGHT -> Collections.unmodifiableSet(EnumSet.of(BALANCE));
        };
    }

    /** Every state id, in canonical order. */
    public static List<String> ids() {
        return Arrays.stream(values()).map(WorldState::id).toList();
    }

    public boolean canTransitionTo(WorldState target) {
        return target != null && successors().contains(target);
    }

    /** Parses an id ({@code famine_1}), enum name ({@code FAMINE_1}) or a common alias ({@code famine1}, {@code famine-1}). */
    public static Optional<WorldState> parse(String value) {
        if (value == null) return Optional.empty();
        String key = value.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (WorldState state : values()) {
            if (state.id.equals(key)) return Optional.of(state);
        }
        return switch (key) {
            case "famine1", "famine_i" -> Optional.of(FAMINE_1);
            case "famine2", "famine_ii" -> Optional.of(FAMINE_2);
            case "famine3", "famine_iii" -> Optional.of(FAMINE_3);
            default -> Optional.empty();
        };
    }
}
