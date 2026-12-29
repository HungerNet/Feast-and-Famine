package com.feastandfamine.common.runtime;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.GameplayModifiers;
import com.feastandfamine.common.gameplay.WorldEffects;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.link.LinkPublisher;
import com.feastandfamine.common.link.LinkSnapshot;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Feast and Famine running on a server: the engine with its webhooks, player settings, display and
 * effects. Each loader creates one when the server starts and forwards ticks, joins and the
 * stop to it. Everything here runs on the engine's thread (see {@link WorldEngine}).
 */
public final class FafRuntime {

    /** What a loader provides. */
    public interface Platform extends WebhookPayloads.ServerInfo {
        /** {@code fabric}, {@code paper} or {@code folia}. */
        String name();
        WorldDisplay<?> display(WorldEngine engine, PlayerSettings players);
        WorldEffects<?> effects(WorldEngine engine);
        HardshipPlatform hardship();
    }

    private final Platform platform;
    private final Logger logger;
    private final WorldEngine engine;
    private final WebhookPublisher webhooks;
    private final PlayerSettings players;
    private final WorldDisplay<?> display;
    private final WorldEffects<?> effects;
    private final Hardship hardship;
    private final LinkPublisher link;
    private final FafCommandHandler.Context context;
    private long tickErrors;

    /**
     * @param configDir the configuration folder ({@code settings.yaml}, {@code balancing.yaml}, ...)
     * @param stateDir  where {@code state.json} and {@code players.json} live, inside the world
     */
    public FafRuntime(Path configDir, Path stateDir, Platform platform, Logger logger) {
        this.platform = platform;
        this.logger = logger;
        engine = new WorldEngine(configDir, new StateStore(stateDir), logger, Clock.systemUTC());
        webhooks = new WebhookPublisher(engine, platform, logger);
        players = new PlayerSettings(stateDir, () -> engine.config().settings().playerDefaults(), logger);
        display = platform.display(engine, players);
        effects = platform.effects(engine);
        hardship = new Hardship(engine, stateDir, display, webhooks, platform.hardship(), logger, () -> ThreadLocalRandom.current().nextLong());
        link = new LinkPublisher(engine, () -> new LinkSnapshot.Server(platform.name(), platform.minecraftVersion(), platform.modVersion(),
                hardship.view().surge(), hardship.championsHere()), logger);
        context = new FafCommandHandler.Context(engine, webhooks, players, hardship, link, platform.modVersion());
        engine.addListener(new EngineListener() {
            @Override
            public void onConfigApplied() {
                GameplayModifiers.set(engine.currentEffects());
            }
        });
        engine.addListener(webhooks);
        engine.addListener(display);
        engine.addListener(effects);
        engine.addListener(hardship);
        engine.addListener(link);
    }

    public void start() {
        players.load();
        engine.start();
        hardship.start();
        link.start();
        logger.info("Enabled (" + platform.name() + ", Minecraft " + platform.minecraftVersion() + ", Feast and Famine "
                + platform.modVersion() + "); world state: " + engine.displayName(engine.currentState())
                + engine.currentTier().map(t -> " / " + t.name()).orElse("")
                + (engine.evaluationsActive() ? "" : engine.usingFallbackConfig()
                        ? " (configuration not loaded: the world holds still)" : " (evaluations off in settings.yaml)"));
    }

    /** One server tick. Never takes the server down: logs the first failure and then once a minute. */
    public void tick() {
        try {
            engine.tick();
            GameplayModifiers.set(engine.currentEffects());
            display.tick();
            effects.tick();
            hardship.tick();
            link.tick();
        } catch (RuntimeException e) {
            if (tickErrors++ % 1_200 == 0) logger.error("Tick failed: " + e);
        }
    }

    public void playerJoined(UUID player) {
        try {
            display.joined(player);
        } catch (RuntimeException e) {
            logger.error("Join notification failed: " + e);
        }
    }

    /** Applies a changed {@code /faf settings} choice right away. */
    public void playerSettingChanged() {
        display.playerSettingChanged();
    }

    /** Saves the world state and stops. Call before the worlds close. */
    public void stop() {
        logger.info("Saving world state");
        hardship.stop();
        engine.stop();
        display.close();
        webhooks.close(2_000);
        link.close(1_000);
        GameplayModifiers.set(null);
    }

    public WorldEngine engine() { return engine; }
    public Hardship hardship() { return hardship; }
    public FafCommandHandler.Context commandContext() { return context; }
    public boolean debug() { return engine.config().debug(); }
}
