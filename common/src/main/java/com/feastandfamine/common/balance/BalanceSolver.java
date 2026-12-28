package com.feastandfamine.common.balance;

import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleUnaryOperator;

/**
 * Turns {@link BalanceTargets} into the chances the world runs on.
 *
 * <ol>
 *   <li>A visit should make {@code E = (average - mean warning) / mean wait} evaluations.</li>
 *   <li>Memory m sets the ramp: the chance starts at s, rises by {@code (m - 1) * s / E} per
 *       evaluation held and stops at {@code m * s} (at most 95%). s is found by bisection.</li>
 *   <li>Rise and max are rounded to 0.1%, then s is solved again for them and rounded.</li>
 *   <li>Every famine stage worsens with a common share (times its weight), found by bisection so
 *       that Blight comes as often as asked.</li>
 *   <li>Balance and Plenty get the ages that give each tier its share of the time.</li>
 * </ol>
 *
 * A target that cannot be met uses the closest possible value and says so in {@code notes}.
 */
public final class BalanceSolver {

    private static final double MAX_CHANCE = 0.95;
    /** The grain of every chance: 0.1%. */
    private static final double STEP = 0.001;
    private static final List<WorldState> FAMINES = List.of(WorldState.FAMINE_1, WorldState.FAMINE_2, WorldState.FAMINE_3);

    public record Solution(Map<WorldState, Balancing> balancing, List<String> notes) {}

    private BalanceSolver() {}

    /** @param warning the delay between a warning and the change, or null when warnings are off */
    public static Solution solve(BalanceTargets targets, Timing warning) {
        List<String> notes = new ArrayList<>();
        Map<WorldState, Balancing> base = new EnumMap<>(WorldState.class);
        for (WorldState s : WorldState.values()) {
            Balancing b = ramp(s, targets.states().get(s), warning, notes);
            base.put(s, s.hasTiers() ? with(b, b.to(), tierAges(s, b, warning, targets.tierTime(), notes)) : b);
        }
        DoubleUnaryOperator blights = w -> WorldForecast.of(split(base, targets, w, false), warning, false).blightsPerDay();

        double goal = targets.blightsPerDay();
        double[] values = new double[201];
        for (int i = 0; i < values.length; i++) values[i] = blights.applyAsDouble(i / 200.0);
        double worsen = -1;
        for (int i = 1; i < values.length && worsen < 0; i++) {
            if ((values[i - 1] - goal) * (values[i] - goal) > 0) continue;
            double low = (i - 1) / 200.0, high = i / 200.0;
            for (int n = 0; n < 60; n++) {
                double mid = (low + high) / 2;
                if ((blights.applyAsDouble(low) - goal) * (blights.applyAsDouble(mid) - goal) <= 0) high = mid;
                else low = mid;
            }
            worsen = (low + high) / 2;
        }
        if (worsen < 0) {
            int best = 0;
            for (int i = 0; i < values.length; i++) if (values[i] > values[best]) best = i;
            worsen = best / 200.0;
            notes.add("blights-per-day " + number(goal) + " cannot be reached with these durations; the most is "
                    + number(values[best]) + ", which is used");
        }
        return new Solution(split(base, targets, worsen, true), List.copyOf(notes));
    }

    private static Balancing ramp(WorldState state, BalanceTargets.StateTarget target, Timing warning, List<String> notes) {
        double wait = Math.max(1, target.evaluation().meanSeconds());
        double warn = warning == null ? 0 : warning.meanSeconds();
        double goal = (target.averageSeconds() - warn) / wait;
        if (goal < 1 / MAX_CHANCE) {
            notes.add("states." + state.id() + ".average-duration " + Units.describeSeconds(target.averageSeconds())
                    + " is shorter than one wait (" + Units.describeSeconds(wait) + ") plus the warning; the state changes at "
                    + "almost every evaluation instead");
            goal = 1 / MAX_CHANCE;
        }
        double memory = target.memory(), evaluations = goal;
        double s = startFor(goal, x -> Visits.meanEvaluations(x, (memory - 1) * x / Math.max(1, evaluations),
                Math.min(MAX_CHANCE, memory * x)), MAX_CHANCE / memory);
        double rise = memory <= 1 ? 0 : Math.max(STEP, round((memory - 1) * s / Math.max(1, goal)));
        double max = Math.min(MAX_CHANCE, Math.max(STEP, round(Math.min(MAX_CHANCE, memory * s))));
        s = startFor(goal, x -> Visits.meanEvaluations(x, rise, max), max);
        double below = clamp(Math.floor(s / STEP) * STEP, max), above = clamp(Math.ceil(s / STEP) * STEP, max);
        double start = Math.abs(Visits.meanEvaluations(above, rise, max) - goal)
                < Math.abs(Visits.meanEvaluations(below, rise, max) - goal) ? above : below;
        return new Balancing(target.evaluation(), tidy(start), tidy(rise), tidy(memory <= 1 ? start : max), Map.of(), null);
    }

    /** The start chance in (0, high] at which {@code evaluations} (falling) equals {@code goal}. */
    private static double startFor(double goal, DoubleUnaryOperator evaluations, double high) {
        if (evaluations.applyAsDouble(high) >= goal) return high;
        double low = 1e-7;
        for (int i = 0; i < 200; i++) {
            double mid = Math.sqrt(low * high); // geometric: chances span orders of magnitude
            if (evaluations.applyAsDouble(mid) > goal) low = mid;
            else high = mid;
        }
        return high;
    }

    private static Balancing.TierAges tierAges(WorldState state, Balancing b, Timing warning, double[] weights, List<String> notes) {
        VisitLength visit = VisitLength.of(b, warning);
        if (visit == null) {
            notes.add("states." + state.id() + " lasts too many evaluations to balance its tiers; wait longer between evaluations");
            return Balancing.TierAges.fallback(b.evaluation());
        }
        double total = weights[0] + weights[1] + weights[2], mean = visit.mean();
        double t2 = roundAge(visit.ageFor(mean * (weights[0] / total)));
        double t3 = roundAge(visit.ageFor(mean * (weights[0] / total + weights[1] / total)));
        return new Balancing.TierAges(t2, t3 > t2 ? t3 : t2 + (t2 >= 600 ? 60 : 1));
    }

    /** To the minute, or to the second below ten minutes. */
    private static double roundAge(double seconds) {
        double grain = seconds >= 600 ? 60 : 1;
        return Math.max(grain, Math.rint(seconds / grain) * grain);
    }

    private static Map<WorldState, Balancing> split(Map<WorldState, Balancing> base, BalanceTargets targets, double worsen, boolean rounded) {
        Map<WorldState, Balancing> out = new EnumMap<>(WorldState.class);
        for (Map.Entry<WorldState, Balancing> e : base.entrySet()) {
            WorldState s = e.getKey();
            Map<WorldState, Double> to = new EnumMap<>(WorldState.class);
            if (s == WorldState.BALANCE) {
                double plenty = rounded ? round(targets.balanceToPlenty()) : targets.balanceToPlenty();
                to.put(WorldState.PLENTY, tidy(plenty));
                to.put(WorldState.FAMINE_1, tidy(1 - plenty));
            } else if (FAMINES.contains(s)) {
                double w = Math.min(1, worsen * targets.worsenWeight().getOrDefault(s, 1.0));
                if (rounded) w = round(w);
                to.put(WorldState.BALANCE, tidy(1 - w));
                to.put(WorldForecast.worse(s), tidy(w));
            } else {
                to.put(WorldState.BALANCE, 1.0);
            }
            out.put(s, with(e.getValue(), to, e.getValue().tiers()));
        }
        return out;
    }

    private static Balancing with(Balancing b, Map<WorldState, Double> to, Balancing.TierAges tiers) {
        return new Balancing(b.evaluation(), b.start(), b.rise(), b.max(), to, tiers);
    }

    private static double clamp(double chance, double max) {
        return Math.max(STEP, Math.min(max, chance));
    }

    private static double round(double chance) {
        return Math.rint(chance / STEP) * STEP;
    }

    /** Removes floating point dust, so 0.114 is 0.114. */
    private static double tidy(double chance) {
        return Math.rint(chance * 1e6) / 1e6;
    }

    private static String number(double value) {
        return String.format(java.util.Locale.ROOT, "%.3f", value).replaceAll("\\.?0+$", "");
    }
}
