package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * How one state behaves ({@code states/<state>.yaml}): its name, gameplay effects, evaluation
 * timing, transition-warning delay and its ordered phases.
 *
 * @param evaluation    time between evaluations (a phase may override it)
 * @param warningDelay  delay between a transition warning and the change, or null to use
 *                      {@code settings.yaml}'s default
 */
public record StateDefinition(WorldState state, String name, String color, Timing evaluation, Timing warningDelay,
                              List<Phase> phases, Effects effects, String bossbarColor, String bossbarOverlay) {

    public StateDefinition {
        phases = List.copyOf(phases);
        if (phases.isEmpty()) throw new IllegalArgumentException("a state needs at least one phase");
    }

    /** Neutral definition used when the file is missing: one phase that never changes on its own. */
    static StateDefinition fallback(WorldState state) {
        return new StateDefinition(state, state.defaultName(), "&f", new Timing(1_200, 1_200, 1_200), null,
                List.of(new Phase("steady", "Steady", java.util.Map.of(), null, true, false)),
                Effects.NEUTRAL, "white", "progress");
    }

    public String coloredName() {
        return color + name;
    }

    public int lastPhaseIndex() {
        return phases.size() - 1;
    }

    public Phase phase(int index) {
        return phases.get(Math.max(0, Math.min(index, lastPhaseIndex())));
    }

    /** Timing of evaluations in the given phase: the phase override, else the state's. */
    public Timing evaluationTiming(int phaseIndex) {
        Timing override = phase(phaseIndex).evaluation();
        return override != null ? override : evaluation;
    }

    /** Index of the phase with this id, if any. */
    public Optional<Integer> indexOfId(String id) {
        if (id == null) return Optional.empty();
        for (int i = 0; i < phases.size(); i++) {
            if (phases.get(i).id().equals(id)) return Optional.of(i);
        }
        return Optional.empty();
    }

    /**
     * Resolves a phase reference typed by an admin: a 0-based index ({@code 2}), a phase id
     * ({@code crossroads}) or a display name ({@code "Crossroads"}), case-insensitively.
     */
    public Optional<Integer> findPhase(String reference) {
        if (reference == null || reference.isBlank()) return Optional.empty();
        String ref = reference.trim();
        if (ref.chars().allMatch(Character::isDigit)) {
            try {
                int index = Integer.parseInt(ref);
                return index <= lastPhaseIndex() ? Optional.of(index) : Optional.empty();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        String key = normalize(ref);
        for (int i = 0; i < phases.size(); i++) {
            if (normalize(phases.get(i).id()).equals(key) || normalize(phases.get(i).name()).equals(key)) return Optional.of(i);
        }
        return Optional.empty();
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_').replace("'", "");
    }
}
