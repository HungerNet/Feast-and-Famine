package com.feastandfamine.common.engine;

import com.feastandfamine.common.state.WorldState;

/**
 * Notified on the server thread after the engine has changed and saved its state. Exceptions
 * are caught and logged by the engine.
 *
 * <p>When a state is entered, {@link #onStateEntered} is followed by {@link #onPhaseEntered}
 * for the phase it starts in (with {@link PhaseChange#arrival()} set).
 */
public interface EngineListener {

    default void onStateEntered(StateChange change) {}

    default void onPhaseEntered(PhaseChange change) {}

    /** A change was decided and will happen after the warning delay. */
    default void onTransitionWarning(TransitionWarning warning) {}

    /** An admin cancelled a pending change (or replaced it with an immediate one). */
    default void onPendingCancelled(WorldState target, String actor) {}

    /** An evaluation was made (whether or not it changed anything). */
    default void onEvaluation(Evaluation evaluation) {}

    /** The configuration folder was (re)loaded successfully. */
    default void onConfigApplied() {}
}
