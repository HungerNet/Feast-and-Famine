package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Everything one state says to players ({@code messages/<state>.yaml}). Lists hold variants;
 * one is picked at random each time (never the same one twice in a row).
 *
 * @param arrival        shown when the world enters this state
 * @param join           shown to a player who joins while this state is active
 * @param bossbarText    boss bar text
 * @param bossbarPending boss bar text while a transition is pending (empty: use {@code bossbarText})
 * @param phases         phase id to the messages shown when the world enters that phase
 * @param warnings       transition warnings: a change has been decided and comes soon
 * @param warningSound   played with a warning that has no sound of its own
 * @param warningsToward optional destination-specific warnings; when the destination has an
 *                       entry here it is used instead of {@code warnings}
 */
public record StateMessages(List<MessageVariant> arrival, List<MessageVariant> join, String bossbarText,
                            String bossbarPending, Map<String, List<MessageVariant>> phases,
                            List<MessageVariant> warnings, Sound warningSound,
                            Map<WorldState, List<MessageVariant>> warningsToward) {

    public StateMessages {
        arrival = List.copyOf(arrival);
        join = List.copyOf(join);
        phases = Map.copyOf(phases);
        warnings = List.copyOf(warnings);
        EnumMap<WorldState, List<MessageVariant>> toward = new EnumMap<>(WorldState.class);
        toward.putAll(warningsToward);
        warningsToward = Collections.unmodifiableMap(toward);
    }

    static StateMessages empty() {
        return new StateMessages(List.of(), List.of(), "{state} &8· &7{phase}", "", Map.of(), List.of(), Sound.NONE, Map.of());
    }

    public List<MessageVariant> phase(String phaseId) {
        return phases.getOrDefault(phaseId, List.of());
    }

    /** The warnings to choose from for a change toward {@code destination}. */
    public List<MessageVariant> warningsFor(WorldState destination) {
        List<MessageVariant> specific = warningsToward.get(destination);
        return specific != null && !specific.isEmpty() ? specific : warnings;
    }
}
