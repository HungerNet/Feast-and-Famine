package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * How one state moves ({@code balancing.yaml}): how often it reconsiders, how likely it is to
 * change at each evaluation, where a change goes, and (Balance and Plenty) at what ages it shows
 * itself older.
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
 * @param tiers      Balance and Plenty: the ages at which tier_2 and tier_3 begin; null for the
 *                   other states
 */
public record Balancing(Timing evaluation, double start, double rise, double max, Map<WorldState, Double> to,
                        TierAges tiers) {

    /**
     * The ages (seconds of active time in the state) at which Balance or Plenty enters tier_2 and
     * tier_3. A tier is a name for the state's age: it says nothing about evaluations, and it
     * changes nothing about how the world moves.
     */
    public record TierAges(double tier2Seconds, double tier3Seconds) {

        public TierAges {
            if (!(tier2Seconds > 0 && tier3Seconds > tier2Seconds)) {
                throw new IllegalArgumentException("0 < tier_2 < tier_3 is required");
            }
        }

        /**
         * Used when {@code balancing.yaml} gives no ages: one and two average waits, which is
         * about how round 3 (one tier per evaluation held) felt.
         */
        public static TierAges fallback(Timing evaluation) {
            double wait = Math.max(1, evaluation.meanSeconds());
            return new TierAges(wait, 2 * wait);
        }

        /** The tier (1-3) of a state that has lasted {@code ageTicks}. */
        public int tierAt(long ageTicks) {
            if (ageTicks >= startTicks(3)) return 3;
            if (ageTicks >= startTicks(2)) return 2;
            return 1;
        }

        /** The age in ticks at which tier {@code number} begins (0 for tier_1). */
        public long startTicks(int number) {
            return switch (number) {
                case 1 -> 0L;
                case 2 -> Math.round(tier2Seconds * Timing.TICKS_PER_SECOND);
                default -> Math.round(tier3Seconds * Timing.TICKS_PER_SECOND);
            };
        }
    }

    public Balancing {
        EnumMap<WorldState, Double> copy = new EnumMap<>(WorldState.class);
        copy.putAll(to);
        to = Collections.unmodifiableMap(copy); // EnumMap: canonical state order
    }

    /** Neutral balancing when the file is missing: the state never changes on its own. */
    static Balancing still(WorldState state) {
        Map<WorldState, Double> to = new EnumMap<>(WorldState.class);
        for (WorldState t : state.successors()) to.put(t, 1.0 / state.successors().size());
        Timing evaluation = new Timing(1_200, 1_200, 1_200);
        return new Balancing(evaluation, 0, 0, 0, to, state.hasTiers() ? TierAges.fallback(evaluation) : null);
    }

    /** Chance of change at an evaluation after the state has held {@code held} times. */
    public double chance(long held) {
        return Math.max(0, Math.min(max, start + rise * Math.max(0, held)));
    }

    /** True when the state can never change on its own. */
    public boolean never() {
        return max <= 0 || (start <= 0 && rise <= 0);
    }

    /** The tier (1-3) of a state that has lasted {@code ageTicks}; 1 for a state without tiers. */
    public int tierAt(long ageTicks) {
        return tiers == null ? 1 : tiers.tierAt(ageTicks);
    }

    /**
     * The evaluations a visit of this age has typically held: completed average waits. Used when
     * an admin sets a tier, so the state's memory matches the age it is given.
     */
    public long typicalHeld(long ageTicks) {
        double wait = Math.max(1, evaluation.meanSeconds()) * Timing.TICKS_PER_SECOND;
        return (long) Math.floor(ageTicks / wait);
    }
}
