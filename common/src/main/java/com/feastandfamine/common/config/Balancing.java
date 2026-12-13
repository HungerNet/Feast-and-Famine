package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * How one state moves ({@code balancing.yaml}): how often it reconsiders, how likely it is to
 * change at each evaluation, and where a change goes.
 *
 * <p>State memory is one formula for every state: at each evaluation the chance of change is
 * {@code min(max, start + rise * held)}, where {@code held} is the number of evaluations the state
 * has already held. A fresh state is steadier than an old one. Where a change goes ({@code to})
 * does not depend on age: an old famine is closer to turning, not closer to getting worse.
 *
 * @param evaluation time between evaluations
 * @param start      chance of change at the state's first evaluation (a probability)
 * @param rise       added to the chance each time the state holds
 * @param max        the chance never goes above this
 * @param to         share of changes that go to each destination (probabilities adding up to 1)
 */
public record Balancing(Timing evaluation, double start, double rise, double max, Map<WorldState, Double> to) {

    public Balancing {
        EnumMap<WorldState, Double> copy = new EnumMap<>(WorldState.class);
        copy.putAll(to);
        to = Collections.unmodifiableMap(copy); // EnumMap: canonical state order
    }

    /** Neutral balancing when the file is missing: the state never changes on its own. */
    static Balancing still(WorldState state) {
        Map<WorldState, Double> to = new EnumMap<>(WorldState.class);
        for (WorldState t : state.successors()) to.put(t, 1.0 / state.successors().size());
        return new Balancing(new Timing(1_200, 1_200, 1_200), 0, 0, 0, to);
    }

    /** Chance of change at an evaluation after the state has held {@code held} times. */
    public double chance(long held) {
        return Math.max(0, Math.min(max, start + rise * Math.max(0, held)));
    }

    /** True when the state can never change on its own. */
    public boolean never() {
        return max <= 0 || (start <= 0 && rise <= 0);
    }
}
