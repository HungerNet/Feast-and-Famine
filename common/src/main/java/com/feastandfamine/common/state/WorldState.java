package com.feastandfamine.common.state;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The single, server-wide world state. The declaration order is the canonical order used
 * wherever states are iterated (for example when a roll walks its transition targets).
 *
 * <p>The transition graph is a game rule, not balancing data: it is fixed here and enforced
 * for rolls, generated data and commands alike.
 */
public enum WorldState {
    PLENTY("plenty", "Plenty", 0),
    BALANCE("balance", "Balance", 0),
    FAMINE_1("famine_1", "Famine I", 1),
    FAMINE_2("famine_2", "Famine II", 2),
    FAMINE_3("famine_3", "Famine III", 3),
    BLIGHT("blight", "Blight", 0);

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

    /** Fallback display name when states.yaml does not set one. */
    public String defaultName() { return defaultName; }

    /** 0 for Plenty, Balance, and Blight; 1-3 for Famine I-III. */
    public int famineStage() { return famineStage; }

    public int displayStage() { return this == BLIGHT ? 4 : famineStage; }

    public boolean isFamine() { return famineStage >= 1 && famineStage <= 3; }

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

    public boolean canTransitionTo(WorldState target) {
        return target != null && successors().contains(target);
    }

    /**
     * The next step along the escalation path (Plenty→Balance→Famine I→II→III→Blight), used by
     * {@code /faf state advance}. Empty for Blight, which can only return to Balance.
     */
    public Optional<WorldState> escalation() {
        return switch (this) {
            case PLENTY -> Optional.of(BALANCE);
            case BALANCE -> Optional.of(FAMINE_1);
            case FAMINE_1 -> Optional.of(FAMINE_2);
            case FAMINE_2 -> Optional.of(FAMINE_3);
            case FAMINE_3 -> Optional.of(BLIGHT);
            case BLIGHT -> Optional.empty();
        };
    }

    /** Parses an id ({@code famine_1}), enum name ({@code FAMINE_1}) or a common alias ({@code famine1}, {@code famine-1}). */
    public static Optional<WorldState> parse(String value) {
        if (value == null) return Optional.empty();
        String key = value.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (WorldState state : values()) {
            if (state.id.equals(key) || state.defaultName.toLowerCase(Locale.ROOT).replace(' ', '_').equals(key)) {
                return Optional.of(state);
            }
        }
        return switch (key) {
            case "famine1", "famine_i" -> Optional.of(FAMINE_1);
            case "famine2", "famine_ii" -> Optional.of(FAMINE_2);
            case "famine3", "famine_iii" -> Optional.of(FAMINE_3);
            default -> Optional.empty();
        };
    }
}
