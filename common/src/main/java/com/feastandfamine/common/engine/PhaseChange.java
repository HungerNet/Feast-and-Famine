package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * The world entered a phase, or (with {@code repeat}) stayed in its final phase at an evaluation
 * and that phase asks to be announced again.
 *
 * @param fromPhase the previous phase index, or -1 when the state was just entered ({@code arrival})
 * @param message   the message picked for this change, or null when the phase is silent or has none
 */
public record PhaseChange(String eventId, WorldState state, int fromPhase, int toPhase, boolean arrival,
                          boolean repeat, boolean silent, Cause cause, String actor, MessageVariant message,
                          Instant at) {}
