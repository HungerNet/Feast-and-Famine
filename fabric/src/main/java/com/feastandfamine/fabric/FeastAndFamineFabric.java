package com.feastandfamine.fabric;

import com.feastandfamine.common.CommandConstants;
import com.feastandfamine.common.FafLogger;
import com.feastandfamine.common.Logger;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.WorldEffects;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.runtime.FafRuntime;
import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;

/**
 * Fabric entry point. Lifecycle hooks come from {@code MinecraftServerMixin} and
 * {@code PlayerListMixin}, so the mod depends on Fabric Loader only (like HungerBridge).
 *
 * <p>Files: the configuration folder {@code config/FeastAndFamine/} (settings.yaml, balancing.yaml,
 * states/, webhooks.yaml); with the world, {@code <world>/feastandfamine/state.json} and
 * {@code players.json} (each player's {@code /faf settings}).
 */
public final class FeastAndFamineFabric implements DedicatedServerModInitializer {

    /** The root mod; the Minecraft-specific runtime this class is in is nested inside it. */
    public static final String MOD_ID = "feastandfamine";

    /** Fabric's (vanilla) console layout has no logger column, so the logger name is written into the message. */
    private static final Logger LOG = new FafLogger(true, FeastAndFamineFabric::debug);

    private static volatile FafRuntime runtime;
    private static volatile FabricHardship hardship;

    @Override
    public void onInitializeServer() {
        LOG.info("Loaded; the world state starts with the server");
    }

    private static boolean debug() {
        FafRuntime r = runtime;
        return r != null && r.debug();
    }

    /** Called by the mixin on the first server tick. */
    public static void onServerStarted(MinecraftServer server) {
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve("FeastAndFamine");
        Path stateDir = server.getWorldPath(LevelResource.ROOT).resolve("feastandfamine").toAbsolutePath().normalize();
        String modVersion = FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");

        FabricHardship platform = new FabricHardship(server);
        runtime = new FafRuntime(configDir, stateDir, new FafRuntime.Platform() {
            @Override public String name() { return "fabric"; }
            @Override public String minecraftVersion() { return server.getServerVersion(); }
            @Override public String modVersion() { return modVersion; }
            @Override public int playersOnline() { return server.getPlayerList().getPlayerCount(); }
            @Override public WorldDisplay<?> display(WorldEngine engine, PlayerSettings players) {
                return new FabricDisplay(server, engine, players, LOG);
            }
            @Override public WorldEffects<?> effects(WorldEngine engine) {
                return new FabricEffects(server, engine, LOG);
            }
            @Override public HardshipPlatform hardship() { return platform; }
        }, LOG);
        runtime.start();
        platform.start(runtime.hardship());
        hardship = platform;
        onServerReload(server);
        runtime.engine().addListener(new EngineListener() {
            @Override
            public void onConfigApplied() {
                // Permission levels may have changed, and with them the commands each player sees.
                server.getPlayerList().getPlayers().forEach(server.getCommands()::sendCommands);
            }
        });
    }

    /** Called by the mixin at the end of every server tick. */
    public static void onServerTick() {
        FafRuntime r = runtime;
        if (r != null) r.tick();
        FabricHardship h = hardship;
        if (h != null) h.tick();
    }

    /** For the mixins; null while the server starts or stops. */
    public static FabricHardship hardship() {
        return hardship;
    }

    /** Called by the mixin after a player has joined. */
    public static void onPlayerJoin(ServerPlayer player) {
        FafRuntime r = runtime;
        if (r != null) r.playerJoined(player.getUUID());
    }

    /** Called by the mixin when the server stops: the state is saved before the worlds close. */
    public static void onServerStopping() {
        FafRuntime r = runtime;
        if (r == null) return;
        hardship = null;
        r.stop();
        runtime = null;
    }

    /** Called by the mixin once a /reload has replaced the commands (server thread). */
    public static void onServerReload(MinecraftServer server) {
        CommandDispatcher<CommandSourceStack> dispatcher = FabricCompat.dispatcher(server);
        if (runtime != null && dispatcher != null) registerCommands(dispatcher);
    }

    /** Registers {@code /feastandfamine} and {@code /faf}. */
    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (String name : new String[] {CommandConstants.ROOT, CommandConstants.ALIAS}) {
            FabricCommandRegistrar.register(dispatcher, () -> runtime, name);
        }
    }
}
