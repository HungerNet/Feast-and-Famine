package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.ItemSpec;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** What a loader does for {@link Hardship}. */
public interface HardshipPlatform {

    enum Kind { MOB, ITEM, ENCHANTMENT, EFFECT, BLOCK }

    /** Where a player is, seen from the engine's thread. {@code playing}: alive, in survival or adventure mode. */
    record Spot(UUID id, String name, String world, double x, double y, double z, float yaw, float pitch, boolean playing) {}

    /** Every online player. Engine thread. */
    List<Spot> players();

    /** Runs on the engine's thread; at once when already on it. */
    void runGlobal(Runnable task);

    /** Whether this Minecraft version (with its data packs) has {@code id}. */
    boolean known(Kind kind, String id);

    /**
     * Puts items into a player's inventory, on the thread that owns them. {@code undelivered} receives,
     * on the engine's thread, the positions in {@code items} that did not fit (all of them if they are gone).
     */
    void give(UUID player, List<ItemSpec> items, Consumer<List<Integer>> undelivered);

    /** Fills up a player's hunger bar by this much, whatever the state does to food. */
    void feed(UUID player, int food, double saturation);

    /**
     * Places a mob between {@code min} and {@code max} blocks from a player (null: at the world's spawn),
     * as if it had spawned naturally. {@code result} receives the body, or null if there was no
     * room, on the thread that owns the mob.
     */
    void place(UUID player, String mob, MobProfile profile, double min, double max, Consumer<MobBody> result);

    /** Once a second: creepers go for whoever holds a trident that {@link Hardship#lures} them. */
    void lure();

    /** The world spawn, as {x, y, z}, and its dimension. */
    record Place(String world, double x, double y, double z) {}
    Place spawn();

    /** The total time of the main world, in ticks since its first sunrise. */
    long time();

    /** Sets it. {@code now}: players must see it at once; otherwise it may be left alone while it is less than a second off. */
    void time(long total, boolean now);

    /** Average milliseconds per server tick; 0 when unknown. */
    double tickMillis();
}
