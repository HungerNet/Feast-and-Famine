package com.feastandfamine.common.persistence;

import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * Everything needed to resume exactly where the server stopped. Mutable; owned by the engine on
 * the server thread. {@link #copy()} gives a snapshot for saving or inspection.
 *
 * <p>Nothing here describes the future: no seed and no pre-selected outcome. Only <em>when</em>
 * the world will next reconsider is stored ({@link #waitTotalTicks}), plus a change that has
 * already been decided and announced ({@link #pending}).
 */
public final class PersistedState {

    public static final int FORMAT = 3;

    /** A change that has been decided and announced, waiting for its delay to pass. */
    public static final class Pending {
        public WorldState target;
        public long elapsedTicks;
        public long delayTicks;
        /** evaluation, admin-next or admin-roll. */
        public String cause;
        /** Who caused it (a command sender), or null for a natural evaluation. */
        public String actor;
        public String createdAt;
        public String eventId;

        public Pending copy() {
            Pending p = new Pending();
            p.target = target;
            p.elapsedTicks = elapsedTicks;
            p.delayTicks = delayTicks;
            p.cause = cause;
            p.actor = actor;
            p.createdAt = createdAt;
            p.eventId = eventId;
            return p;
        }

        public long remainingTicks() {
            return Math.max(0, delayTicks - elapsedTicks);
        }
    }

    public WorldState state = WorldState.BALANCE;
    /**
     * Evaluations the current state has held (0 when it has just begun). This is the state's
     * memory: the chance of change rises with it. (Balance and Plenty show their age, not this,
     * as their tier.)
     */
    public long evaluationsHeld;
    public WorldState previousState;
    /** Evaluations made since this world first ran Feast and Famine. */
    public long evaluationCount;
    /** Active server ticks since this world first ran Feast and Famine. */
    public long totalActiveTicks;
    /**
     * {@link #totalActiveTicks} when the current state began (its age is measured from here, and
     * Balance and Plenty derive their tier from that age). An admin who sets a tier moves it back,
     * possibly below 0.
     */
    public long stateEnteredTick;
    /** Active ticks since the current wait for the next evaluation began. */
    public long waitElapsedTicks;
    /** Length of the current wait in ticks; 0 means no wait has been drawn yet. */
    public long waitTotalTicks;
    public Pending pending;
    public String stateEnteredAt;
    public String lastEvaluationAt;
    /** What caused the last state change: initial, evaluation, admin-set, admin-next or admin-roll. */
    public String lastTransitionCause = "initial";
    public String updatedAt;

    public static PersistedState fresh(WorldState initial, Instant now) {
        PersistedState s = new PersistedState();
        s.state = initial;
        s.stateEnteredAt = now.toString();
        s.updatedAt = now.toString();
        return s;
    }

    public long stateAgeTicks() {
        return Math.max(0, totalActiveTicks - stateEnteredTick);
    }

    public PersistedState copy() {
        PersistedState c = new PersistedState();
        c.state = state;
        c.evaluationsHeld = evaluationsHeld;
        c.previousState = previousState;
        c.evaluationCount = evaluationCount;
        c.totalActiveTicks = totalActiveTicks;
        c.stateEnteredTick = stateEnteredTick;
        c.waitElapsedTicks = waitElapsedTicks;
        c.waitTotalTicks = waitTotalTicks;
        c.pending = pending == null ? null : pending.copy();
        c.stateEnteredAt = stateEnteredAt;
        c.lastEvaluationAt = lastEvaluationAt;
        c.lastTransitionCause = lastTransitionCause;
        c.updatedAt = updatedAt;
        return c;
    }
}
