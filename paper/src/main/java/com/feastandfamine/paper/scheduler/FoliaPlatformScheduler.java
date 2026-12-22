package com.feastandfamine.paper.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Folia: regionized multithreading. Never touches {@code BukkitScheduler} (it throws on
 * Folia). Uses only the Paper threaded-regions API, which is present in the Paper API
 * jar the plugin is compiled against, so the same jar runs on Paper and Folia.
 */
final class FoliaPlatformScheduler implements PlatformScheduler {

    private final Plugin plugin;

    FoliaPlatformScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String platformName() {
        return "folia";
    }

    @Override
    public void runGlobal(Runnable task) {
        if (Bukkit.isGlobalTickThread()) task.run();
        else if (plugin.isEnabled()) Bukkit.getGlobalRegionScheduler().execute(plugin, task);
    }

    @Override
    public void everyTick(Runnable task) {
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, scheduled -> task.run(), 1L, 1L);
    }

    @Override
    public void runFor(Entity entity, Runnable task) {
        if (Bukkit.isOwnedByCurrentRegion(entity)) task.run();
        else runForNextTick(entity, task);
    }

    @Override
    public void runForNextTick(Entity entity, Runnable task) {
        if (plugin.isEnabled()) entity.getScheduler().execute(plugin, task, null, 1L); // not while the server stops
    }
}
