package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pure evaluation logic. The draw is supplied by the caller at the moment of the evaluation, so
 * nothing about an outcome exists before the evaluation happens.
 */
public final class Evaluator {

    private Evaluator() {}

    /**
     * The state to change to for draw {@code u} in [0, 1), or null to stay. The phase's chances
     * are walked in canonical state order; the first whose running total exceeds {@code u} wins,
     * and whatever is left over means stay.
     */
    public static WorldState choose(WorldState from, Phase phase, double u) {
        double cumulative = 0.0;
        for (Map.Entry<WorldState, Double> entry : phase.chances().entrySet()) {
            cumulative += entry.getValue();
            if (u < cumulative) {
                // Defence in depth: ConfigLoader already rejects targets off the graph.
                return from.canTransitionTo(entry.getKey()) ? entry.getKey() : null;
            }
        }
        return null;
    }

    /**
     * A destination given that the world changes ({@code /faf state next roll}): weighted by the
     * phase's chances. When the phase has no chances at all, every state this one can naturally
     * change to is equally likely.
     */
    public static WorldState chooseGivenChange(WorldState from, Phase phase, double u) {
        double total = 0;
        for (Map.Entry<WorldState, Double> e : phase.chances().entrySet()) {
            if (from.canTransitionTo(e.getKey())) total += e.getValue();
        }
        if (total <= 0) {
            List<WorldState> successors = new ArrayList<>(from.successors());
            return successors.get(Math.min(successors.size() - 1, (int) (u * successors.size())));
        }
        double cumulative = 0;
        WorldState last = null;
        for (Map.Entry<WorldState, Double> e : phase.chances().entrySet()) {
            if (!from.canTransitionTo(e.getKey()) || e.getValue() <= 0) continue;
            cumulative += e.getValue() / total;
            last = e.getKey();
            if (u < cumulative) return e.getKey();
        }
        return last;
    }
}
