package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What one state is ({@code states/<state>.yaml}): its name and colour, its gameplay effects, its
 * boss bar, everything it says to players, and (Balance and Plenty only) its three age tiers.
 * How it moves between states is in {@link Balancing}.
 *
 * <p>Message lists hold variants; one is picked at random each time (never the same one twice in
 * a row).
 *
 * @param tiers          exactly three for Balance and Plenty, none for the other states
 * @param arrival        said when the world enters this state
 * @param join           said to a player who joins while this state lasts
 * @param bossbarText    boss bar text
 * @param bossbarPending boss bar text while a decided change is pending (empty: use {@code bossbarText})
 * @param warnings       transition warnings: a change has been decided and comes soon
 * @param warningSound   played with a warning that has no sound of its own
 * @param warningsToward optional destination-specific warnings, used instead of {@code warnings}
 */
public record StateDefinition(WorldState state, String name, String color, Effects effects,
                              String bossbarColor, String bossbarOverlay, String bossbarText, String bossbarPending,
                              List<Tier> tiers, List<MessageVariant> arrival, List<MessageVariant> join,
                              List<MessageVariant> warnings, Sound warningSound,
                              Map<WorldState, List<MessageVariant>> warningsToward) {

    public static final String DEFAULT_BOSSBAR_TEXT = "{state}";
    public static final String DEFAULT_TIERED_BOSSBAR_TEXT = "{state} &8· {tier}";

    public StateDefinition {
        tiers = List.copyOf(tiers);
        if (state.hasTiers() ? tiers.size() != Tier.COUNT : !tiers.isEmpty()) {
            throw new IllegalArgumentException(state.defaultName() + " must have " + (state.hasTiers() ? "3 tiers" : "no tiers"));
        }
        arrival = List.copyOf(arrival);
        join = List.copyOf(join);
        warnings = List.copyOf(warnings);
        EnumMap<WorldState, List<MessageVariant>> toward = new EnumMap<>(WorldState.class);
        toward.putAll(warningsToward);
        warningsToward = Collections.unmodifiableMap(toward);
    }

    /** Neutral definition used when the file is missing: default names, no messages, no effects. */
    static StateDefinition fallback(WorldState state) {
        return new StateDefinition(state, state.defaultName(), "&f", Effects.NEUTRAL, "white", "progress",
                state.hasTiers() ? DEFAULT_TIERED_BOSSBAR_TEXT : DEFAULT_BOSSBAR_TEXT, "",
                fallbackTiers(state, "&f"), List.of(), List.of(), List.of(), Sound.NONE, Map.of());
    }

    static List<Tier> fallbackTiers(WorldState state, String color) {
        if (!state.hasTiers()) return List.of();
        List<Tier> tiers = new ArrayList<>();
        for (int n = 1; n <= Tier.COUNT; n++) tiers.add(Tier.fallback(n, color));
        return tiers;
    }

    public String coloredName() {
        return color + name;
    }

    public boolean hasTiers() {
        return !tiers.isEmpty();
    }

    /** Tier {@code number} (1-3), or empty for a state without tiers. */
    public Optional<Tier> tier(int number) {
        if (tiers.isEmpty()) return Optional.empty();
        return Optional.of(tiers.get(Math.max(1, Math.min(Tier.COUNT, number)) - 1));
    }

    /** The tier a state is in after holding {@code held} evaluations, or empty for a state without tiers. */
    public Optional<Tier> tierForHeld(long held) {
        return tier(Tier.numberForHeld(held));
    }

    /** The warnings to choose from for a change toward {@code destination}. */
    public List<MessageVariant> warningsFor(WorldState destination) {
        List<MessageVariant> specific = warningsToward.get(destination);
        return specific != null && !specific.isEmpty() ? specific : warnings;
    }
}
