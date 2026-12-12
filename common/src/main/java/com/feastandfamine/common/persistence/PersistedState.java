package com.feastandfamine.common.persistence;

import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * Everything needed to resume exactly where the server stopped. Mutable; owned by the engine on
 * the server thread. {@link #copy()} gives a snapshot for saving or inspection.
 *
 * <p>Nothing here describes the future: no seed and no pre-selected outcome. Only <em>when</em>
 * the world will next reconsider is stored ({@link #waitTotalTicks}), plus a transition that has
 * already been decided and announced ({@link #pending}).
 */
public final class PersistedState {

    public static final int FORMAT = 2;

    /** A transition that has been decided and announced, waiting for its delay to pass. */
    public static final class Pending {
        public WorldState target;
        /** Phase the target starts in: id first, index as the fallback. */
        public String phaseId;
        public int phaseIndex;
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
            p.phaseId = phaseId;
            p.phaseIndex = phaseIndex;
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
    /** Current phase: resolved by id after a reload, with the index as the fallback. */
    public String phaseId;
    public int phaseIndex;
    public WorldState previousState;
    /** Evaluations made since this world first ran Feast and Famine. */
    public long evaluationCount;
    /** Evaluations survived in the current state (analytics; the phase is what matters). */
    public long evaluationsInState;
    /** Active server ticks since this world first ran Feast and Famine. */
    public long totalActiveTicks;
    /** {@link #totalActiveTicks} when the current state began (its age is measured from here). */
    public long stateEnteredTick;
    /** {@link #totalActiveTicks} when the current phase began. */
    public long phaseEnteredTick;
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

    public static PersistedState fresh(WorldState initial, String phaseId, Instant now) {
        PersistedState s = new PersistedState();
        s.state = initial;
        s.phaseId = phaseId;
        s.phaseIndex = 0;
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
        c.phaseId = phaseId;
        c.phaseIndex = phaseIndex;
        c.previousState = previousState;
        c.evaluationCount = evaluationCount;
        c.evaluationsInState = evaluationsInState;
        c.totalActiveTicks = totalActiveTicks;
        c.stateEnteredTick = stateEnteredTick;
        c.phaseEnteredTick = phaseEnteredTick;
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
