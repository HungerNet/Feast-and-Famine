package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * One phase of a state (from {@code states/<state>.yaml}). Phases are the visible face of a
 * state's age: a state starts in its first phase and moves to the next one each time an
 * evaluation keeps the world in that state. The final phase is kept until the state changes.
 *
 * @param id         stable identifier, used in messages files, commands and webhooks
 * @param name       display name shown to players
 * @param chances    chance per evaluation of changing to each target state (probabilities)
 * @param evaluation optional timing override for evaluations in this phase, or null
 * @param silent     no phase message is shown when the world enters this phase
 * @param repeat     a message is shown again each time an evaluation keeps the world in this
 *                   (final) phase
 */
public record Phase(String id, String name, Map<WorldState, Double> chances, Timing evaluation,
                    boolean silent, boolean repeat) {

    public Phase {
        EnumMap<WorldState, Double> copy = new EnumMap<>(WorldState.class);
        copy.putAll(chances);
        chances = Collections.unmodifiableMap(copy); // EnumMap: canonical state order
    }

    /** Total chance of leaving the state at an evaluation in this phase. */
    public double leaveChance() {
        double sum = 0;
        for (double p : chances.values()) sum += p;
        return sum;
    }
}
