package com.feastandfamine.common.engine;

import com.feastandfamine.common.state.WorldState;

/**
 * Notified on the server thread after the engine has changed and saved its state. Exceptions
 * are caught and logged by the engine.
 */
public interface EngineListener {

    /** The world entered a new state (fresh: Balance and Plenty begin in tier_1). */
    default void onStateEntered(StateChange change) {}

    /** Balance or Plenty moved to another age tier. Never sent for the other states. */
    default void onTierChanged(TierChange change) {}

    /** A change was decided and will happen after the warning delay. */
    default void onTransitionWarning(TransitionWarning warning) {}

    /** An admin cancelled a pending change (or replaced it with an immediate one). */
    default void onPendingCancelled(WorldState target, String actor) {}

    /** An evaluation was made (whether or not it changed anything). */
    default void onEvaluation(Evaluation evaluation) {}

    /** The configuration folder was (re)loaded successfully. */
    default void onConfigApplied() {}
}
