package com.feastandfamine.common.scheduler;

import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.state.WorldState;

import java.util.Map;
import java.util.SplittableRandom;

/**
 * Pure scheduler logic: when a roll is due, and what a roll decides. No I/O, no clock.
 *
 * <p>A roll's outcome is a pure function of (seed, roll index, current state, rolls in state,
 * generated data). Re-running roll <i>n</i> after a crash (before its result was saved)
 * therefore yields the same outcome: a roll can be replayed but never decided twice differently.
 */
public final class RollScheduler {

    private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;

    /** What roll {@code rollIndex} decided. {@code to} is null when the state stays. */
    public record RollOutcome(long rollIndex, WorldState from, WorldState to, double draw,
                              GeneratedConfig.Step step, long rollsInStateBefore) {
        public boolean changed() {
            return to != null && to != from;
        }
    }

    private RollScheduler() {}

    /** The uniform draw in [0, 1) for roll {@code rollIndex}; identical on every JVM. */
    public static double draw(long seed, long rollIndex) {
        return new SplittableRandom(seed + rollIndex * GOLDEN_GAMMA).nextDouble();
    }

    /**
     * Decides roll {@code rollIndex} from the generated data: the step in effect for
     * {@code rollsInState}, walked in canonical state order; the first target whose cumulative
     * probability exceeds the draw wins, otherwise the state stays.
     */
    public static RollOutcome decide(GeneratedConfig generated, WorldState state, long rollsInState,
                                     long seed, long rollIndex) {
        double u = draw(seed, rollIndex);
        GeneratedConfig.Step step = generated.stepFor(state, rollsInState);
        WorldState target = null;
        if (step != null) {
            double cumulative = 0.0;
            for (Map.Entry<WorldState, Double> entry : step.transitions().entrySet()) {
                cumulative += entry.getValue();
                if (u < cumulative) {
                    target = entry.getKey();
                    break;
                }
            }
        }
        // Defence in depth: GeneratedConfig already rejects illegal targets.
        if (target != null && !state.canTransitionTo(target, generated.famineStageCount())) target = null;
        return new RollOutcome(rollIndex, state, target, u, step, rollsInState);
    }

    /**
     * Whether a roll is due. The timer advances one tick at a time, so it only exceeds the
     * interval after a reload shortened it; the roll then fires once and the timer restarts at
     * zero (see the engine), which means a shortened interval never fires a burst of rolls.
     */
    public static boolean isDue(long ticksSinceLastRoll, long intervalTicks) {
        return intervalTicks > 0 && ticksSinceLastRoll >= intervalTicks;
    }
}
