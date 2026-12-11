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
    FAMINE_4("famine_4", "Famine IV", 4),
    FAMINE_5("famine_5", "Famine V", 5),
    FAMINE_6("famine_6", "Famine VI", 6),
    FAMINE_7("famine_7", "Famine VII", 7),
    FAMINE_8("famine_8", "Famine VIII", 8),
    FAMINE_9("famine_9", "Famine IX", 9),
    FAMINE_10("famine_10", "Famine X", 10),
    FAMINE_11("famine_11", "Famine XI", 11),
    FAMINE_12("famine_12", "Famine XII", 12),
    BLIGHT("blight", "Blight", 0);

    public static final int MAX_FAMINE_STAGES = 12;
    public static final int DEFAULT_FAMINE_STAGES = 3;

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

    /** 0 for Plenty, Balance, and Blight; 1-12 for Famine I-XII. */
    public int famineStage() { return famineStage; }

    /** Display severity stage: Blight follows the configured final famine tier. */
    public int displayStage(int famineStageCount) {
        validateStageCount(famineStageCount);
        return this == BLIGHT ? famineStageCount + 1 : famineStage;
    }

    public boolean isFamine() { return famineStage >= 1 && famineStage <= MAX_FAMINE_STAGES; }

    /** States this state may move to directly for the configured number of famine stages. */
    public Set<WorldState> successors() {
        return successors(DEFAULT_FAMINE_STAGES);
    }

    public boolean canTransitionTo(WorldState target) {
        return target != null && successors().contains(target);
    }

    public Set<WorldState> successors(int famineStageCount) {
        validateStageCount(famineStageCount);
        if (this == PLENTY) return Collections.unmodifiableSet(EnumSet.of(BALANCE));
        if (this == BALANCE) return Collections.unmodifiableSet(EnumSet.of(PLENTY, FAMINE_1));
        if (this == BLIGHT) return Collections.unmodifiableSet(EnumSet.of(BALANCE));
        if (!isFamine() || famineStage > famineStageCount) return Set.of();
        WorldState next = famineStage == famineStageCount ? BLIGHT : famineStage(famineStage + 1);
        return Collections.unmodifiableSet(EnumSet.of(BALANCE, next));
    }

    public boolean canTransitionTo(WorldState target, int famineStageCount) {
        return target != null && successors(famineStageCount).contains(target);
    }

    /**
     * The next step along the escalation path (Plenty→Balance→Famine I→II→III→Blight), used by
     * {@code /faf state advance}. Empty for Blight, which can only return to Balance.
     */
    public Optional<WorldState> escalation() {
        return escalation(DEFAULT_FAMINE_STAGES);
    }

    public Optional<WorldState> escalation(int famineStageCount) {
        validateStageCount(famineStageCount);
        if (this == PLENTY) return Optional.of(BALANCE);
        if (this == BALANCE) return Optional.of(FAMINE_1);
        if (!isFamine() || famineStage > famineStageCount) return Optional.empty();
        return Optional.of(famineStage == famineStageCount ? BLIGHT : famineStage(famineStage + 1));
    }

    public static WorldState famineStage(int stage) {
        if (stage < 1 || stage > MAX_FAMINE_STAGES) throw new IllegalArgumentException("Invalid famine stage: " + stage);
        return values()[BALANCE.ordinal() + stage];
    }

    private static void validateStageCount(int famineStageCount) {
        if (famineStageCount < 1 || famineStageCount > MAX_FAMINE_STAGES) {
            throw new IllegalArgumentException("famine_stage_count must be between 1 and " + MAX_FAMINE_STAGES);
        }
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
