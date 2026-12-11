package com.feastandfamine.common.persistence;

import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * Everything needed to resume exactly where the server stopped. Mutable; owned by the engine
 * on the server thread. {@link #copy()} gives a snapshot for saving or inspection.
 */
public final class PersistedState {

    public static final int FORMAT = 1;

    /** The current world state. */
    public WorldState state = WorldState.BALANCE;
    /** The state before the last transition, or null. */
    public WorldState previousState;
    /** Seed of the per-roll random draws (fixed for the lifetime of the world). */
    public long rngSeed;
    /** Number of rolls processed so far; also the index of the next roll. */
    public long rollIndex;
    /** Completed rolls since the current state was entered (selects the progression step). */
    public long rollsInState;
    /** Active server ticks since the last roll (the roll timer). */
    public long ticksSinceLastRoll;
    /** Active server ticks since this world first ran Feast and Famine. */
    public long totalActiveTicks;
    /** {@link #totalActiveTicks} when the current state was entered. */
    public long stateEnteredTick;
    /** Wall-clock time the current state was entered (ISO-8601). */
    public String stateEnteredAt;
    /** Wall-clock time of the last processed roll (ISO-8601), or null. */
    public String lastRollAt;
    /** What caused the last transition: initial, roll or command. */
    public String lastTransitionCause = "initial";
    /** Wall-clock time of the last save (ISO-8601). */
    public String updatedAt;

    public static PersistedState fresh(WorldState initial, long seed, Instant now) {
        PersistedState s = new PersistedState();
        s.state = initial;
        s.rngSeed = seed;
        s.stateEnteredAt = now.toString();
        s.updatedAt = now.toString();
        return s;
    }

    public int famineStage() {
        return state.famineStage();
    }

    public PersistedState copy() {
        PersistedState c = new PersistedState();
        c.state = state;
        c.previousState = previousState;
        c.rngSeed = rngSeed;
        c.rollIndex = rollIndex;
        c.rollsInState = rollsInState;
        c.ticksSinceLastRoll = ticksSinceLastRoll;
        c.totalActiveTicks = totalActiveTicks;
        c.stateEnteredTick = stateEnteredTick;
        c.stateEnteredAt = stateEnteredAt;
        c.lastRollAt = lastRollAt;
        c.lastTransitionCause = lastTransitionCause;
        c.updatedAt = updatedAt;
        return c;
    }
}
