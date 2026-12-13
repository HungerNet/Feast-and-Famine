package com.feastandfamine.fabric;

import com.feastandfamine.common.CommandConstants;
import com.feastandfamine.common.FafLogger;
import com.feastandfamine.common.Logger;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.time.Clock;

/**
 * Fabric entry point. Lifecycle hooks come from {@code MinecraftServerMixin} and
 * {@code PlayerListMixin}, so the mod depends on Fabric Loader only (like HungerBridge).
 *
 * <p>Files: the configuration folder {@code config/FeastAndFamine/} (settings.yaml, balancing.yaml,
 * states/, webhooks.yaml); with the world, {@code <world>/feastandfamine/state.json} and
 * {@code players.json} (each player's {@code /faf settings}).
 */
public final class FeastAndFamineFabric implements DedicatedServerModInitializer {

    public static final String MOD_ID = "feastandfamine";

    private static volatile boolean debug;
    private static final Logger LOG = new FafLogger(() -> debug);

    private static MinecraftServer mcServer;
    private static WorldEngine engine;
    private static WebhookPublisher webhooks;
    private static PlayerSettings players;
    private static PlayerDisplay display;
    private static EffectApplier effects;
    private static volatile FafCommandHandler.Context context;
    private static long tickErrors;

    @Override
    public void onInitializeServer() {
        LOG.info("Loaded; the world state starts with the server");
    }

    /** Called by the mixin on the first server tick. */
    public static void onServerStarted(MinecraftServer server) {
        mcServer = server;
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve("FeastAndFamine");
        Path stateDir = server.getWorldPath(LevelResource.ROOT).resolve("feastandfamine").toAbsolutePath().normalize();
        String modVersion = FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");

        engine = new WorldEngine(configDir, new StateStore(stateDir), LOG, Clock.systemUTC());
        webhooks = new WebhookPublisher(engine, new WebhookPayloads.ServerInfo() {
            @Override public String minecraftVersion() { return server.getServerVersion(); }
            @Override public String modVersion() { return modVersion; }
            @Override public int playersOnline() { return server.getPlayerList().getPlayerCount(); }
        }, LOG);
        WorldEngine e = engine;
        players = new PlayerSettings(stateDir, () -> e.config().settings().playerDefaults(), LOG);
        players.load();
        display = new PlayerDisplay(server, engine, players, LOG);
        effects = new EffectApplier(server, engine, LOG);
        engine.addListener(new EngineListener() {
            @Override
            public void onConfigApplied() {
                debug = engine.config().debug();
                GameplayModifiers.set(engine.currentEffects());
            }
        });
        engine.addListener(webhooks);
        engine.addListener(display);
        engine.addListener(effects);
        engine.start();
        GameplayModifiers.set(engine.currentEffects());

        context = new FafCommandHandler.Context(engine, webhooks, players, modVersion);
        registerCommands(server);
        LOG.info("Enabled (fabric, Minecraft " + server.getServerVersion() + ", Feast and Famine " + modVersion
                + "); world state: " + engine.displayName(engine.currentState())
                + engine.currentTier().map(t -> " / " + t.name()).orElse("")
                + (engine.evaluationsActive() ? "" : engine.usingFallbackConfig()
                        ? " (configuration not loaded: the world holds still)" : " (evaluations off in settings.yaml)"));
    }

    /** Called by the mixin at the end of every server tick. */
    public static void onServerTick() {
        WorldEngine running = engine;
        if (running == null) return;
        try {
            running.tick();
            GameplayModifiers.set(running.currentEffects());
            display.tick();
            effects.tick();
        } catch (RuntimeException ex) {
            // Never take the server down; log the first failure and then once a minute.
            if (tickErrors++ % 1_200 == 0) LOG.error("Tick failed: " + ex);
        }
    }

    /** Called by the mixin after a player has joined. */
    public static void onPlayerJoin(ServerPlayer player) {
        PlayerDisplay d = display;
        if (d == null) return;
        try {
            d.onJoin(player);
        } catch (RuntimeException ex) {
            LOG.error("Join notification failed: " + ex);
        }
    }

    /** Called by the mixin when the server stops: the state is saved before the worlds close. */
    public static void onServerStopping() {
        if (engine == null) return;
        LOG.info("Saving world state");
        engine.stop();
        display.close();
        webhooks.close(2_000);
        GameplayModifiers.set(null);
        context = null;
        engine = null;
        webhooks = null;
        display = null;
        players = null;
        effects = null;
        mcServer = null;
    }

    /** Called by the mixin after /reload rebuilt the command dispatcher. */
    public static void onServerReload(MinecraftServer server) {
        if (engine == null || server == null) return;
        try {
            registerCommands(server);
        } catch (RuntimeException e) {
            LOG.warn("Could not re-register /faf after /reload: " + e.getMessage());
        }
    }

    private static void registerCommands(MinecraftServer server) {
        var dispatcher = server.getCommands().getDispatcher();
        Runnable settingChanged = () -> {
            PlayerDisplay d = display;
            if (d != null) d.onPlayerSettingChanged();
        };
        FabricCommandRegistrar.register(dispatcher, () -> context, settingChanged, CommandConstants.ROOT);
        FabricCommandRegistrar.register(dispatcher, () -> context, settingChanged, CommandConstants.ALIAS);
    }

    public static MinecraftServer getServer() {
        return mcServer;
    }
}
