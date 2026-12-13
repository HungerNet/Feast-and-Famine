package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.Balancing;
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
     * The state to change to for draw {@code u} in [0, 1), or null to hold. The world changes when
     * {@code u} is below the chance of change for {@code held}; where it goes is then read from the
     * same draw, scaled into the destination shares (canonical state order).
     */
    public static WorldState choose(WorldState from, Balancing balancing, long held, double u) {
        double chance = balancing.chance(held);
        if (!(u < chance)) return null;
        return destination(from, balancing, u / chance);
    }

    /**
     * A destination given that the world changes ({@code /faf state next roll}), weighted by the
     * state's destination shares. Without usable shares, every state this one can naturally
     * change to is equally likely.
     */
    public static WorldState destination(WorldState from, Balancing balancing, double u) {
        double total = 0;
        for (Map.Entry<WorldState, Double> e : balancing.to().entrySet()) {
            if (from.canTransitionTo(e.getKey())) total += e.getValue();
        }
        if (total <= 0) {
            List<WorldState> successors = new ArrayList<>(from.successors());
            return successors.get(Math.min(successors.size() - 1, (int) (u * successors.size())));
        }
        double cumulative = 0;
        WorldState last = null;
        for (Map.Entry<WorldState, Double> e : balancing.to().entrySet()) {
            // Defence in depth: ConfigLoader already rejects destinations off the graph.
            if (!from.canTransitionTo(e.getKey()) || e.getValue() <= 0) continue;
            cumulative += e.getValue() / total;
            last = e.getKey();
            if (u < cumulative) return e.getKey();
        }
        return last;
    }
}
