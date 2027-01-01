package com.feastandfamine.common.gameplay;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Players whom a state's hunger penalties do not touch for a while, because of what they fought or ate. Safe on any thread. */
public final class Relief {

    private static final ConcurrentHashMap<UUID, Long> UNTIL = new ConcurrentHashMap<>();

    private Relief() {}

    /**
     * Adds {@code seconds} to what a player has left, but never beyond {@code most} by this.
     *
     * @return the seconds they have now
     */
    public static double grant(UUID player, double seconds, double most) {
        long now = System.nanoTime();
        UNTIL.values().removeIf(u -> u - now <= 0);
        long until = UNTIL.merge(player, now + nanos(Math.min(seconds, most)),
                (had, one) -> Math.max(had, Math.min(had + nanos(seconds), now + nanos(most))));
        return (until - now) / 1e9;
    }

    public static boolean active(UUID player) {
        Long until = player == null ? null : UNTIL.get(player);
        return until != null && until - System.nanoTime() > 0;
    }

    public static void clear() { UNTIL.clear(); }

    private static long nanos(double seconds) { return (long) (seconds * 1e9); }
}
