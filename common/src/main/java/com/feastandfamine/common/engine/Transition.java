package com.feastandfamine.common.engine;

import com.feastandfamine.common.state.WorldState;

import java.time.Instant;
import java.util.UUID;

/**
 * One state change. {@code actor} is the player or "Server" that issued a command, or null for
 * a scheduled roll. {@code rollIndex} is the index of the roll that caused it (ROLL), or the
 * number of rolls processed so far (COMMAND).
 */
public record Transition(String eventId, WorldState from, WorldState to, Cause cause, String actor,
                         long rollIndex, long rollsInPreviousState, Instant at) {

    public enum Cause {
        ROLL("roll"), COMMAND("command");

        private final String id;

        Cause(String id) { this.id = id; }

        public String id() { return id; }
    }

    public static Transition of(WorldState from, WorldState to, Cause cause, String actor, long rollIndex,
                                long rollsInPreviousState, Instant at) {
        return new Transition(UUID.randomUUID().toString(), from, to, cause, actor, rollIndex, rollsInPreviousState, at);
    }
}
