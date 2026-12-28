package com.feastandfamine.common.balance;

import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.Timing;

/**
 * How long one visit to a state lasts, as a distribution: {@code mass[k]} is the chance that it
 * lasts {@code k * step} seconds, warning included.
 *
 * <p>A visit is the sum of N waits plus the warning, where N (the evaluation that changes the
 * state) depends only on the chances. Waits are put on a lattice of 1/40 of the mean wait and
 * convolved, which is exact up to that grain. Tiers begin at fixed ages, so how much of a visit each
 * tier gets follows from this distribution and not from the mean alone.
 */
final class VisitLength {

    /** Lattice points per mean wait. */
    private static final int GRAIN = 40;
    /** Stop once a visit this unlikely is still running. */
    private static final double TAIL = 1e-12;
    /** Drop lattice points with less mass than this. */
    private static final double TRIM = 1e-18;
    /** A state this reluctant to change is not worth modelling point by point. */
    private static final int MAX_EVALUATIONS = 2_000;

    private final double step;
    private final double[] mass;

    private VisitLength(double step, double[] mass) {
        this.step = step;
        this.mass = mass;
    }

    /** Masses on consecutive lattice points, starting at {@code offset}. */
    private record Lattice(int offset, double[] mass) {}

    /** The distribution of a visit, or null when the state never ends or hardly ever does. */
    static VisitLength of(Balancing b, Timing warning) {
        Visits.Settled settled = Visits.settles(b);
        if (b.never() || settled.chance() <= 0) return null;
        double still = 1;
        int evaluations = 0;
        while (still > TAIL) {
            still *= 1 - b.chance(evaluations);
            if (++evaluations > MAX_EVALUATIONS) return null;
        }
        Timing wait = b.evaluation();
        double step = Math.max(1e-3, Math.max(1, wait.meanSeconds()) / GRAIN);
        Lattice one = lattice(new Timing(Math.max(1, wait.minSeconds()), Math.max(1, wait.typicalSeconds()),
                Math.max(1, wait.maxSeconds())), step);
        Lattice sum = new Lattice(0, new double[] {1});
        double[] ends = new double[(one.offset() + one.mass().length) * evaluations + 1];
        still = 1;
        for (int n = 0; n < evaluations; n++) {
            sum = convolve(sum, one);
            double p = still * b.chance(n);
            for (int i = 0; p > 0 && i < sum.mass().length; i++) ends[sum.offset() + i] += p * sum.mass()[i];
            still *= 1 - b.chance(n);
        }
        Lattice all = new Lattice(0, ends);
        if (warning != null && warning.maxSeconds() > 0) all = convolve(all, lattice(warning, step));
        double total = 0;
        for (double m : all.mass()) total += m;
        double[] mass = new double[all.offset() + all.mass().length];
        for (int i = 0; i < all.mass().length; i++) mass[all.offset() + i] = all.mass()[i] / total;
        return new VisitLength(step, mass);
    }

    double mean() {
        double sum = 0;
        for (int k = 0; k < mass.length; k++) sum += mass[k] * k;
        return sum * step;
    }

    /** E[min(T, t)]: the time a visit spends before age {@code t}. */
    double expectedMin(double t) {
        double sum = 0;
        for (int k = 0; k < mass.length; k++) sum += mass[k] * Math.min(k * step, t);
        return sum;
    }

    /** The share of visits still running at age {@code t}. */
    double survives(double t) {
        double sum = 0;
        for (int k = 0; k < mass.length; k++) if (k * step > t) sum += mass[k];
        return sum;
    }

    /** The age {@code t} at which {@code expectedMin(t)} reaches {@code goal}. */
    double ageFor(double goal) {
        double low = 0, high = mass.length * step;
        for (int i = 0; i < 60; i++) {
            double mid = (low + high) / 2;
            if (expectedMin(mid) < goal) low = mid;
            else high = mid;
        }
        return (low + high) / 2;
    }

    /** The PERT timing with the mass of each half-open cell around {@code k * step}. */
    private static Lattice lattice(Timing t, double step) {
        double min = t.minSeconds(), max = t.maxSeconds(), range = max - min;
        if (range <= 0) return new Lattice((int) Math.rint(min / step), new double[] {1});
        double a = 1 + 4 * (t.typicalSeconds() - min) / range;
        double b = 1 + 4 * (max - t.typicalSeconds()) / range;
        int first = (int) Math.floor(min / step + 0.5), last = (int) Math.floor(max / step + 0.5);
        double[] masses = new double[last - first + 1];
        double total = 0;
        for (int k = first; k <= last; k++) {
            double lo = Math.max(min, (k - 0.5) * step), hi = Math.min(max, (k + 0.5) * step);
            if (hi <= lo) continue;
            int n = 16; // Simpson's rule on the Beta density
            double h = (hi - lo) / n, s = 0;
            for (int i = 0; i <= n; i++) {
                int weight = i == 0 || i == n ? 1 : i % 2 == 1 ? 4 : 2;
                s += weight * density((lo + i * h - min) / range, a, b);
            }
            total += masses[k - first] = s * h / 3;
        }
        for (int i = 0; i < masses.length; i++) masses[i] /= total;
        return new Lattice(first, masses);
    }

    private static double density(double x, double a, double b) {
        if (x <= 0) return a == 1 ? 1 : 0;
        if (x >= 1) return b == 1 ? 1 : 0;
        return Math.pow(x, a - 1) * Math.pow(1 - x, b - 1);
    }

    private static Lattice convolve(Lattice a, Lattice b) {
        double[] out = new double[a.mass().length + b.mass().length - 1];
        for (int i = 0; i < a.mass().length; i++) {
            double x = a.mass()[i];
            if (x == 0) continue;
            for (int j = 0; j < b.mass().length; j++) out[i + j] += x * b.mass()[j];
        }
        int start = 0, end = out.length;
        while (start < end - 1 && out[start] < TRIM) start++;
        while (end > start + 1 && out[end - 1] < TRIM) end--;
        return new Lattice(a.offset() + b.offset() + start, java.util.Arrays.copyOfRange(out, start, end));
    }
}
