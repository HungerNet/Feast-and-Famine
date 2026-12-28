package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Damping;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Makes repeated kills in one place worth less extra loot, so a mob farm is no shortcut. Counts per
 * player and 32-block area. Safe on any thread.
 */
final class FarmDamping {

    private record Area(UUID player, String world, int x, int z) {}
    private record Kills(long since, int count) {}

    private final ConcurrentHashMap<Area, Kills> areas = new ConcurrentHashMap<>();
    private final LongSupplier millis;

    FarmDamping(LongSupplier millis) {
        this.millis = millis;
    }

    /** Counts a kill and returns what it is worth, from 1 (fully) to 0. */
    double kill(Damping damping, UUID player, String world, double x, double z) {
        if (!damping.enabled()) return 1;
        long now = millis.getAsLong(), window = (long) (damping.windowSeconds() * 1_000);
        Area area = new Area(player, world, (int) Math.floor(x) >> 5, (int) Math.floor(z) >> 5);
        int count = areas.compute(area, (a, k) -> k == null || now - k.since() >= window
                ? new Kills(now, 1) : new Kills(k.since(), k.count() + 1)).count();
        if (count <= damping.full()) return 1;
        if (count >= damping.none()) return 0;
        return (damping.none() - count) / (double) (damping.none() - damping.full());
    }

    /** Forgets areas whose window is over. */
    void prune(Damping damping) {
        long now = millis.getAsLong(), window = (long) (damping.windowSeconds() * 1_000);
        areas.values().removeIf(k -> now - k.since() >= window);
    }
}
