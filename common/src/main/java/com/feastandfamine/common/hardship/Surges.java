package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Surge;
import com.feastandfamine.common.state.WorldState;

import java.util.random.RandomGenerator;

/** When Blight Surges begin and end, in active server time. Knows nothing of the world. Engine thread. */
final class Surges {

    enum Change { NONE, STARTED, ENDED }

    /** The active tick at which the running surge ends, or -1. */
    long endsAt = -1;
    long restsUntil;
    long number;
    long lengthTicks;

    boolean running() { return endsAt >= 0; }

    /**
     * Once a second.
     *
     * @param now     active ticks since the world began
     * @param age     active ticks since the state began
     * @param pending a change of state has been announced
     */
    Change second(Surge s, boolean enabled, WorldState state, long now, long age, boolean pending, RandomGenerator random) {
        boolean possible = enabled && s.enabled() && s.states().contains(state);
        if (running()) return !possible || now >= endsAt ? end(s, now) : Change.NONE;
        if (!possible || pending || now < restsUntil || age < s.quietSeconds() * 20) return Change.NONE;
        // Independent draws every second add up to exactly the chance per minute.
        double perSecond = 1 - Math.pow(1 - s.chancePerMinute(), 1 / 60.0);
        return random.nextDouble() < perSecond ? start(s, now, random) : Change.NONE;
    }

    Change start(Surge s, long now, RandomGenerator random) {
        lengthTicks = s.duration().sampleTicks(random, 20);
        endsAt = now + lengthTicks;
        number++;
        return Change.STARTED;
    }

    Change end(Surge s, long now) {
        endsAt = -1;
        restsUntil = now + Math.round(s.cooldownSeconds() * 20);
        return Change.ENDED;
    }
}
