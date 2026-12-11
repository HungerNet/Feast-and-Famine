package com.feastandfamine.common.engine;

import com.feastandfamine.common.scheduler.RollScheduler;

/**
 * Notified on the server thread after the engine has changed and saved its state.
 * Exceptions are caught and logged by the engine.
 */
public interface EngineListener {

    /** The state changed (by roll or command). */
    default void onTransition(Transition transition) {}

    /** A roll was processed (whether or not it changed the state). */
    default void onRoll(RollScheduler.RollOutcome outcome) {}

    /** Runtime YAML and/or generated_config.json were (re)loaded successfully. */
    default void onConfigApplied() {}
}
