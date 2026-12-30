package com.feastandfamine.paper;

import com.feastandfamine.common.CommandConstants;
import com.feastandfamine.common.FafLogger;
import com.feastandfamine.common.Logger;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.WorldEffects;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.runtime.FafRuntime;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Paper / Purpur / Folia entry point. The platform (and threading model) is detected at
 * runtime; see {@link PlatformScheduler}.
 *
 * <p>Files: the configuration folder is {@code plugins/FeastAndFamine/}; with the world,
 * {@code <world>/feastandfamine/state.json} and {@code players.json}, exactly as on Fabric.
 */
public final class FeastAndFaminePlugin extends JavaPlugin {

    private FafRuntime runtime;

    @Override
    public void onEnable() {
        // Paper's console layout prints [logger] for plugin loggers itself.
        Logger logger = new FafLogger(false, () -> runtime != null && runtime.debug());
        PlatformScheduler scheduler = PlatformScheduler.create(this);

        PaperHardship hardship = new PaperHardship(this, scheduler, logger);
        runtime = new FafRuntime(getDataFolder().toPath(), stateDir(), new Platform(scheduler, logger, hardship), logger);
        hardship.start(runtime.hardship());
        runtime.start();

        PluginCommand command = getCommand(CommandConstants.ROOT);
        if (command != null) {
            FafCommand executor = new FafCommand(runtime, scheduler);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
        getServer().getPluginManager().registerEvents(new FoodListener(scheduler), this);
        HardshipListener events = new HardshipListener(runtime.hardship(), hardship);
        getServer().getPluginManager().registerEvents(events, this);
        if (!hardship.folia()) getServer().getWorlds().forEach(w -> w.getEntities().forEach(events::loaded)); // on Folia none are loaded yet
        getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onJoin(PlayerJoinEvent event) {
                UUID player = event.getPlayer().getUniqueId();
                scheduler.runGlobal(() -> runtime.playerJoined(player));
            }
        }, this);
        scheduler.everyTick(() -> {
            // Plugins keep ticking while an empty server is paused; the world does not move on then.
            if (!getServer().isPaused()) runtime.tick();
        });
    }

    @Override
    public void onDisable() {
        if (runtime != null) runtime.stop();
        runtime = null;
    }

    /**
     * Inside the main world, where the Fabric mod keeps it, so a world can move between loaders.
     * Built from the level name: {@code World#getWorldFolder} may point at a dimension's own folder.
     */
    private static Path stateDir() {
        return Bukkit.getWorldContainer().toPath().resolve(Bukkit.getWorlds().get(0).getName())
                .resolve("feastandfamine").toAbsolutePath().normalize();
    }

    private final class Platform implements FafRuntime.Platform {

        private final PlatformScheduler scheduler;
        private final Logger logger;
        private final PaperHardship hardship;

        Platform(PlatformScheduler scheduler, Logger logger, PaperHardship hardship) {
            this.hardship = hardship;
            this.scheduler = scheduler;
            this.logger = logger;
        }

        @Override public String name() { return scheduler.platformName(); }
        @Override public String minecraftVersion() { return Bukkit.getMinecraftVersion(); }
        @Override public String modVersion() { return getPluginMeta().getVersion(); }
        @Override public int playersOnline() { return Bukkit.getOnlinePlayers().size(); }
        @Override public WorldDisplay<?> display(WorldEngine engine, PlayerSettings players) {
            return new PaperDisplay(scheduler, engine, players, logger);
        }
        @Override public WorldEffects<?> effects(WorldEngine engine) {
            return new PaperEffects(scheduler, engine, logger);
        }
        @Override public HardshipPlatform hardship() { return hardship; }
    }
}
