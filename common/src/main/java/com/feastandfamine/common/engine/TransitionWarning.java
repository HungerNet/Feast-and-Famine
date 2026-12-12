package com.feastandfamine.common.engine;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.state.WorldState;

import java.time.Instant;

/**
 * A change has been decided and saved; it happens after {@code delayTicks}. Sent only for real
 * changes, so a warning never lies.
 *
 * <p>{@code target} is the decided destination. It is for logs and admins only: player-facing
 * output and webhooks must not reveal it (the message itself may hint at it only when the server
 * owner wrote destination-specific warnings).
 */
public record TransitionWarning(String eventId, WorldState state, int phaseIndex, WorldState target, long delayTicks,
                                Cause cause, String actor, MessageVariant message, Instant at) {}
