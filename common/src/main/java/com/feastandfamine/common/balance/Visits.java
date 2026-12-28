package com.feastandfamine.common.balance;

import com.feastandfamine.common.config.Balancing;

/**
 * Closed forms for one visit. With {@code R_n} the chance that a visit holds its first n
 * evaluations, the mean number of evaluations is the sum of all {@code R_n}; once the chance stops
 * rising the rest of the sum is geometric.
 */
final class Visits {

    /** From evaluation {@code after} on, the chance of change no longer moves and is {@code chance}. */
    record Settled(int after, double chance) {}

    private Visits() {}

    static Settled settles(Balancing b) {
        if (b.rise() <= 0) return new Settled(0, b.chance(0));
        int n = (int) Math.max(0, Math.min(1_000_000, Math.ceil((b.max() - b.start()) / b.rise() - 1e-12)));
        return new Settled(n, b.chance(n));
    }

    /** Mean evaluations of a visit; infinite when the state never changes. */
    static double meanEvaluations(Balancing b) {
        return b.never() ? Double.POSITIVE_INFINITY : meanEvaluations(b.start(), b.rise(), b.max());
    }

    static double meanEvaluations(double start, double rise, double max) {
        int settle = rise <= 0 ? 0 : (int) Math.max(0, Math.min(1_000_000, Math.ceil((max - start) / rise - 1e-12)));
        double last = chance(start, rise, max, settle);
        if (last <= 0) return Double.POSITIVE_INFINITY;
        double holds = 1, total = 0;
        for (int n = 0; n < settle; n++) {
            total += holds;
            holds *= 1 - chance(start, rise, max, n);
        }
        return total + holds / last;
    }

    private static double chance(double start, double rise, double max, int held) {
        return Math.max(0, Math.min(max, start + rise * held));
    }
}
