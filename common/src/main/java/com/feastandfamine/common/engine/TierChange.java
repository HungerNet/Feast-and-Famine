package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * Balance or Plenty moved to another age tier: because it reached the age at which that tier
 * begins (cause {@code age}, always one tier older), or because an admin set the tier.
 *
 * @param fromTier the previous tier number (1-3)
 * @param toTier   the new tier number (1-3)
 * @param message  a line from the new tier's messages, or null when it has none
 */
public record TierChange(String eventId, WorldState state, int fromTier, int toTier, Cause cause, String actor,
                         MessageVariant message, Instant at) {}
