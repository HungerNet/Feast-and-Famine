package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * The world entered a new state (always at its phase {@code phaseIndex}, normally 0).
 *
 * @param previousStateAgeTicks how long the previous state lasted, in active ticks
 * @param arrival               the arrival message picked for this change, or null when the
 *                              state has none
 */
public record StateChange(String eventId, WorldState from, WorldState to, int phaseIndex, Cause cause, String actor,
                          long previousStateAgeTicks, MessageVariant arrival, Instant at) {}
