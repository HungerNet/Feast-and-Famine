package com.feastandfamine.common.hardship;

import com.feastandfamine.common.hardship.HardshipPlatform.Spot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Where players were a moment ago, and who is really playing. Reading is safe on any thread. */
final class Players {

    /** Seconds without looking around or fighting after which a player no longer counts as playing. */
    static final int IDLE_AFTER = 300;

    private static final class Activity {
        float yaw, pitch;
        long lastSeen;
    }

    private final Map<UUID, Activity> activity = new HashMap<>();
    private final Set<UUID> fought = ConcurrentHashMap.newKeySet();
    private volatile List<Spot> spots = List.of();
    private volatile List<Spot> active = List.of();
    private long second;

    /** Once a second, on the engine's thread. */
    void second(List<Spot> now) {
        second++;
        activity.keySet().retainAll(now.stream().map(Spot::id).toList());
        for (Spot p : now) {
            Activity a = activity.computeIfAbsent(p.id(), id -> new Activity());
            // Looking around takes a person; water or a minecart only moves the body.
            if (a.lastSeen == 0 || a.yaw != p.yaw() || a.pitch != p.pitch() || fought.remove(p.id())) a.lastSeen = second;
            a.yaw = p.yaw();
            a.pitch = p.pitch();
        }
        spots = List.copyOf(now);
        active = now.stream().filter(p -> p.playing() && second - activity.get(p.id()).lastSeen < IDLE_AFTER).toList();
    }

    void fought(UUID player) { fought.add(player); }

    List<Spot> active() { return active; }

    /** The closest player who is alive and can be attacked, or null. */
    Spot nearest(String world, double x, double y, double z, double range) {
        Spot best = null;
        double bestDistance = range;
        for (Spot p : spots) {
            if (!p.playing() || !p.world().equals(world)) continue;
            double d = distance(p, x, y, z);
            if (d <= bestDistance) {
                best = p;
                bestDistance = d;
            }
        }
        return best;
    }

    /** Everyone within {@code range}, spectators included. */
    Set<UUID> within(String world, double x, double y, double z, double range) {
        Set<UUID> out = new java.util.HashSet<>();
        for (Spot p : spots) if (p.world().equals(world) && distance(p, x, y, z) <= range) out.add(p.id());
        return out;
    }

    private static double distance(Spot p, double x, double y, double z) {
        return Math.sqrt((p.x() - x) * (p.x() - x) + (p.y() - y) * (p.y() - y) + (p.z() - z) * (p.z() - z));
    }
}
