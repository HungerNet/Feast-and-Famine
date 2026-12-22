package com.feastandfamine.paper.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/** Paper / Purpur: a single main thread owns all state. */
final class BukkitPlatformScheduler implements PlatformScheduler {

    private final Plugin plugin;

    BukkitPlatformScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String platformName() {
        return "paper";
    }

    @Override
    public void runGlobal(Runnable task) {
        if (Bukkit.isPrimaryThread()) task.run();
        else if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public void everyTick(Runnable task) {
        Bukkit.getScheduler().runTaskTimer(plugin, task, 1L, 1L);
    }

    @Override
    public void runFor(Entity entity, Runnable task) {
        runGlobal(task);
    }

    @Override
    public void runForNextTick(Entity entity, Runnable task) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (entity.isValid()) task.run();
        });
    }
}
