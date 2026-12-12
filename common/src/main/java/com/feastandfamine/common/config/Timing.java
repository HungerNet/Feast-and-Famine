package com.feastandfamine.common.config;

import java.util.random.RandomGenerator;

/**
 * A waiting time between {@code min} and {@code max}, usually close to {@code typical}
 * (seconds of active server time). Used for the time between evaluations and for the delay
 * between a transition warning and the change.
 *
 * <p>Waits are drawn from a PERT distribution: a Beta distribution scaled to [min, max] whose
 * mode is {@code typical}. It is bounded (hard guarantees for admins), weighted toward the typical
 * value and smooth, so the world never runs on a visible metronome. Its mean is
 * {@code (min + 4 * typical + max) / 6}.
 */
public record Timing(double minSeconds, double typicalSeconds, double maxSeconds) {

    public static final long TICKS_PER_SECOND = 20L;
    public static final Timing NONE = new Timing(0, 0, 0);

    public Timing {
        if (!(minSeconds >= 0 && minSeconds <= typicalSeconds && typicalSeconds <= maxSeconds)) {
            throw new IllegalArgumentException("min <= typical <= max is required");
        }
    }

    public double meanSeconds() {
        return (minSeconds + 4 * typicalSeconds + maxSeconds) / 6.0;
    }

    /** One wait in seconds, within [min, max]. */
    public double sampleSeconds(RandomGenerator random) {
        double range = maxSeconds - minSeconds;
        if (range <= 0) return minSeconds;
        double alpha = 1 + 4 * (typicalSeconds - minSeconds) / range;
        double beta = 1 + 4 * (maxSeconds - typicalSeconds) / range;
        double x = gamma(alpha, random);
        double y = gamma(beta, random);
        double fraction = x / (x + y);
        return minSeconds + fraction * range;
    }

    /** One wait in ticks, never below {@code floorTicks}. */
    public long sampleTicks(RandomGenerator random, long floorTicks) {
        return Math.max(floorTicks, Math.round(sampleSeconds(random) * TICKS_PER_SECOND));
    }

    public long minTicks() { return Math.round(minSeconds * TICKS_PER_SECOND); }
    public long maxTicks() { return Math.round(maxSeconds * TICKS_PER_SECOND); }

    public String describe() {
        if (maxSeconds == minSeconds) return Units.describeSeconds(minSeconds);
        return Units.describeSeconds(minSeconds) + " to " + Units.describeSeconds(maxSeconds)
                + ", usually about " + Units.describeSeconds(typicalSeconds);
    }

    /** Marsaglia and Tsang's method; PERT shapes are always at least 1. */
    private static double gamma(double shape, RandomGenerator random) {
        double d = shape - 1.0 / 3.0;
        double c = 1.0 / Math.sqrt(9.0 * d);
        while (true) {
            double x, v;
            do {
                x = random.nextGaussian();
                v = 1.0 + c * x;
            } while (v <= 0);
            v = v * v * v;
            double u = random.nextDouble();
            if (u < 1 - 0.0331 * x * x * x * x) return d * v;
            if (Math.log(u) < 0.5 * x * x + d * (1 - v + Math.log(v))) return d * v;
        }
    }
}
