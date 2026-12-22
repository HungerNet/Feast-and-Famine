package com.feastandfamine.paper.scheduler;

import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Thread-affinity abstraction for the Bukkit family (HungerBridge's pattern).
 *
 * <ul>
 *   <li><b>Paper / Purpur</b>: everything belongs to the single main thread
 *       ({@link BukkitPlatformScheduler}).</li>
 *   <li><b>Folia</b>: there is no main thread. The world state belongs to the <i>global region</i>,
 *       each player to the <i>region</i> that owns them, and {@code BukkitScheduler} throws
 *       {@link UnsupportedOperationException} ({@link FoliaPlatformScheduler}).</li>
 * </ul>
 */
public interface PlatformScheduler {

    /** Class that only exists on Folia (and its forks). */
    String FOLIA_MARKER_CLASS = "io.papermc.paper.threadedregions.RegionizedServer";

    static boolean isFoliaRuntime() {
        try {
            Class.forName(FOLIA_MARKER_CLASS, false, PlatformScheduler.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    static PlatformScheduler create(Plugin plugin) {
        return isFoliaRuntime() ? new FoliaPlatformScheduler(plugin) : new BukkitPlatformScheduler(plugin);
    }

    /** "paper" or "folia". */
    String platformName();

    /** Runs {@code task} on the thread that owns the world state (inline when already on it). */
    void runGlobal(Runnable task);

    /** Runs {@code task} on that thread every tick, starting with the next one. */
    void everyTick(Runnable task);

    /** Runs {@code task} on the thread that owns {@code entity} (inline when already on it); dropped if it is gone. */
    void runFor(Entity entity, Runnable task);

    /** Runs {@code task} on the thread that owns {@code entity}, one tick later; dropped if it is gone. */
    void runForNextTick(Entity entity, Runnable task);
}
