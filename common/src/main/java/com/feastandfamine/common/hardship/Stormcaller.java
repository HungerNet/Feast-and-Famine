package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Lightning;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Lightning wherever a thrown trident lands, in rain and thunderstorms and under the open sky. In a
 * thunderstorm it goes on from there: with Channeling II as sparks to two more, with III as real
 * bolts from one to the next. It never burns anything and never hurts who threw it.
 *
 * <p>Each strike runs on the thread that owns the place; only the cooldowns are shared.
 */
public final class Stormcaller {

    /** From this level of Channeling on, whoever is struck passes it on. */
    public static final int CHAINS_ON = 3;
    /** How many the lightning goes on to directly from where the trident landed. */
    static final int BRANCHES = 2;
    static final double SPARK_RANGE = 6, CHAIN_RANGE = 8;
    /** How many a chain reaches in all. */
    static final int CHAIN_LENGTH = 5;
    static final double DAMAGE = 5;
    /** A bolt hurts what is this close to it, as Minecraft's does. */
    static final double SPLASH = 3;
    /** Just longer than the time in which nobody can be hurt again. */
    static final int STEP_TICKS = 11;

    /** Something alive. */
    public interface Creature {
        UUID id();
        double x();
        double y();
        double z();
        double height();
        /** A hostile mob, or a player who can be hurt: what the lightning goes on to. */
        boolean enemy();
        boolean underSky();
        /** @param again also if it has only just been hurt */
        void strike(double damage, boolean again);
        /** Creepers become charged. */
        void charge();
    }

    /** The place of one throw, seen by the player who threw. */
    public interface Storm {
        boolean raining();
        boolean thundering();
        boolean underSky(double x, double y, double z);
        /** Everything alive in the cube of {@code range} blocks around it, without who threw it and players they cannot hurt. */
        List<Creature> near(double x, double y, double z, double range);
        /** Whether no block is in between. */
        boolean clear(double x, double y, double z, double toX, double toY, double toZ);
        /** Shows a bolt. It does nothing by itself. */
        void bolt(double x, double y, double z);
        void spark(double x, double y, double z, double toX, double toY, double toZ);
        /** Runs {@code task} on the thread that owns this place. */
        void later(int ticks, double x, double y, double z, Runnable task);
    }

    private record Point(double x, double y, double z) {}

    private final LongSupplier millis;
    private final Map<UUID, Long> last = new ConcurrentHashMap<>();

    public Stormcaller(LongSupplier millis) {
        this.millis = millis;
    }

    /**
     * A trident has landed.
     *
     * @param level  of Channeling
     * @param struck who it hit, or null for a block
     * @return whether lightning came
     */
    public boolean landed(Storm storm, UUID thrower, Lightning lightning, int level, double x, double y, double z, UUID struck) {
        if (level <= 0 || !storm.raining() && !storm.thundering() || !storm.underSky(x, y, z)) return false;
        long now = millis.getAsLong(), wait = Math.round(lightning.cooldownSeconds() * 1000);
        last.values().removeIf(t -> now - t >= wait);
        if (last.putIfAbsent(thrower, now) != null) return false;

        storm.bolt(x, y, z);
        for (Creature c : storm.near(x, y, z, SPLASH)) {
            c.charge();
            c.strike(DAMAGE, true);
        }
        if (level < 2 || !storm.thundering()) return true;
        Set<UUID> hit = ConcurrentHashMap.newKeySet();
        if (struck != null) hit.add(struck);
        Point from = new Point(x, y, z);
        if (level < CHAINS_ON) {
            for (Creature c : next(storm, from, SPARK_RANGE, BRANCHES, hit)) {
                storm.spark(x, y + 1, z, c.x(), c.y() + c.height() / 2, c.z());
                c.strike(DAMAGE - 1, false);
            }
        } else {
            storm.later(STEP_TICKS, x, y, z, () -> step(storm, from, BRANCHES, DAMAGE - 1, hit, new AtomicInteger(CHAIN_LENGTH)));
        }
        return true;
    }

    /** From one place to the next, and on from there half a second later. */
    private static void step(Storm storm, Point from, int branches, double damage, Set<UUID> hit, AtomicInteger left) {
        for (Creature c : next(storm, from, CHAIN_RANGE, Math.min(branches, left.get()), hit)) {
            left.decrementAndGet();
            Point at = new Point(c.x(), c.y(), c.z());
            storm.spark(from.x(), from.y() + 1, from.z(), at.x(), at.y() + c.height() / 2, at.z());
            storm.bolt(at.x(), at.y(), at.z());
            for (Creature near : storm.near(at.x(), at.y(), at.z(), SPLASH)) {
                if (!near.enemy()) continue;
                near.charge();
                near.strike(damage, false);
            }
            storm.later(STEP_TICKS, at.x(), at.y(), at.z(), () -> step(storm, at, 1, Math.max(1, damage - 1), hit, left));
        }
    }

    /** The nearest it can go on to. They are not chosen again. */
    private static List<Creature> next(Storm storm, Point p, double range, int count, Set<UUID> hit) {
        List<Creature> found = new ArrayList<>(storm.near(p.x(), p.y(), p.z(), range));
        found.removeIf(c -> !c.enemy() || hit.contains(c.id()) || distance(p, c) > range || !c.underSky()
                || !storm.clear(p.x(), p.y() + 1, p.z(), c.x(), c.y() + c.height() / 2, c.z()));
        found.sort(Comparator.comparingDouble(c -> distance(p, c)));
        List<Creature> out = List.copyOf(found.subList(0, Math.min(Math.max(0, count), found.size())));
        out.forEach(c -> hit.add(c.id()));
        return out;
    }

    private static double distance(Point p, Creature c) {
        double dx = c.x() - p.x(), dy = c.y() - p.y(), dz = c.z() - p.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
