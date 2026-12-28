package com.feastandfamine.common.balance;

import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What a {@code balancing.yaml} means in the long run: how long each state lasts, how the world's
 * time divides between the states, and how often Blight comes. Exact averages, not a simulation and not
 * a prediction: nothing here knows what the world will do next.
 *
 * @param states          each state's averages
 * @param endless         states that never change on their own; when there are any, the world-wide
 *                        figures are meaningless and are NaN
 * @param blightsPerDay   Blights per 24 hours of active time
 * @param famineToBlight  share of famines that end in Blight
 * @param tierChangesPerDay announced tier changes per 24 hours of active time
 */
public record WorldForecast(Map<WorldState, StateForecast> states, List<WorldState> endless, double blightsPerDay,
                            double famineToBlight, double tierChangesPerDay) {

    static final double DAY = 86_400;

    /**
     * @param visitSeconds average length of a visit, the warning before its end included
     * @param timeShare    share of the world's time spent in the state
     * @param visitsPerDay visits per 24 hours of active time
     * @param tierShares   share of the state's time in tier_1, tier_2 and tier_3; null without tiers
     */
    public record StateForecast(double visitSeconds, double timeShare, double visitsPerDay, double[] tierShares) {}

    /** @param warning the delay between a warning and the change, or null when warnings are off */
    public static WorldForecast of(Map<WorldState, Balancing> balancing, Timing warning) {
        return of(balancing, warning, true);
    }

    static WorldForecast of(Map<WorldState, Balancing> balancing, Timing warning, boolean tiers) {
        double warn = warning == null ? 0 : warning.meanSeconds();
        Map<WorldState, Double> visit = new EnumMap<>(WorldState.class);
        List<WorldState> endless = new ArrayList<>();
        for (WorldState s : WorldState.values()) {
            double evaluations = Visits.meanEvaluations(balancing.get(s));
            if (Double.isInfinite(evaluations)) endless.add(s);
            visit.put(s, evaluations * Math.max(1, balancing.get(s).evaluation().meanSeconds()) + warn);
        }
        Map<WorldState, Double> visits = endless.isEmpty() ? visitShares(balancing) : Map.of();
        double cycle = 0;
        for (Map.Entry<WorldState, Double> e : visits.entrySet()) cycle += e.getValue() * visit.get(e.getKey());

        Map<WorldState, StateForecast> states = new EnumMap<>(WorldState.class);
        double tierChanges = 0;
        for (WorldState s : WorldState.values()) {
            double share = visits.getOrDefault(s, Double.NaN);
            double perDay = share * DAY / cycle;
            double[] tierShares = null;
            Balancing b = balancing.get(s);
            if (tiers && b.tiers() != null && !endless.contains(s)) {
                double t2 = b.tiers().tier2Seconds(), t3 = b.tiers().tier3Seconds();
                VisitLength length = VisitLength.of(b, warning);
                VisitLength quiet = VisitLength.of(b, null);
                if (length != null && quiet != null) {
                    double mean = length.mean(), first = length.expectedMin(t2), second = length.expectedMin(t3);
                    tierShares = new double[] {first / mean, (second - first) / mean, (mean - second) / mean};
                    // A tier that begins during the warning before a change is shown, not announced.
                    tierChanges += perDay * (quiet.survives(t2) + quiet.survives(t3));
                }
            }
            states.put(s, new StateForecast(visit.get(s), share * visit.get(s) / cycle, perDay, tierShares));
        }
        double toBlight = 1;
        for (WorldState f : List.of(WorldState.FAMINE_1, WorldState.FAMINE_2, WorldState.FAMINE_3)) {
            toBlight *= leaves(balancing.get(f), worse(f));
        }
        return new WorldForecast(states, List.copyOf(endless), states.get(WorldState.BLIGHT).visitsPerDay(),
                toBlight, endless.isEmpty() ? tierChanges : Double.NaN);
    }

    static WorldState worse(WorldState famine) {
        return switch (famine) {
            case FAMINE_1 -> WorldState.FAMINE_2;
            case FAMINE_2 -> WorldState.FAMINE_3;
            case FAMINE_3 -> WorldState.BLIGHT;
            default -> throw new IllegalArgumentException(famine.id());
        };
    }

    private static double leaves(Balancing b, WorldState target) {
        double total = 0;
        for (double share : b.to().values()) total += share;
        return total <= 0 ? 0 : b.to().getOrDefault(target, 0.0) / total;
    }

    /**
     * The share of all visits that go to each state. The graph always returns to Balance, so one trip
     * from Balance to Balance says everything: count the visits a trip makes.
     */
    private static Map<WorldState, Double> visitShares(Map<WorldState, Balancing> balancing) {
        Map<WorldState, Double> trip = new EnumMap<>(WorldState.class);
        double plenty = leaves(balancing.get(WorldState.BALANCE), WorldState.PLENTY);
        double famine1 = leaves(balancing.get(WorldState.BALANCE), WorldState.FAMINE_1);
        double famine2 = famine1 * leaves(balancing.get(WorldState.FAMINE_1), WorldState.FAMINE_2);
        double famine3 = famine2 * leaves(balancing.get(WorldState.FAMINE_2), WorldState.FAMINE_3);
        double blight = famine3 * leaves(balancing.get(WorldState.FAMINE_3), WorldState.BLIGHT);
        trip.put(WorldState.BALANCE, 1.0);
        trip.put(WorldState.PLENTY, plenty);
        trip.put(WorldState.FAMINE_1, famine1);
        trip.put(WorldState.FAMINE_2, famine2);
        trip.put(WorldState.FAMINE_3, famine3);
        trip.put(WorldState.BLIGHT, blight);
        double total = 0;
        for (double v : trip.values()) total += v;
        for (Map.Entry<WorldState, Double> e : trip.entrySet()) e.setValue(e.getValue() / total);
        return trip;
    }
}
