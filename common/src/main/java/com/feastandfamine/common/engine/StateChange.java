package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * The world entered a new state. It always begins fresh (Balance and Plenty in tier_1).
 *
 * @param previousStateAgeTicks how long the previous state lasted, in active ticks
 * @param arrival               the arrival message picked for this change, or null
 * @param tierMessage           Balance and Plenty: a line from tier_1's messages, said after the
 *                              arrival, or null
 */
public record StateChange(String eventId, WorldState from, WorldState to, Cause cause, String actor,
                          long previousStateAgeTicks, MessageVariant arrival, MessageVariant tierMessage, Instant at) {}
