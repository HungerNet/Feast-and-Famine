package com.feastandfamine.common.share;

import com.feastandfamine.api.FeastAndFamineApi;
import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.function.Supplier;

/**
 * Keeps the {@link WorldSnapshot} that other mods read ({@link FeastAndFamineApi}). It is built on the
 * server thread when something has changed; the age and whether the server is paused are filled in
 * when somebody asks, which may be from any thread and while an empty server does not tick.
 */
public final class SnapshotFeed implements EngineListener {

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private final WorldEngine engine;
    private final Supplier<WorldSnapshot.Server> server;
    private final Logger logger;
    private volatile String latest;
    private boolean changed = true;
    private boolean surge;
    private List<String> scourges = List.of();
    private int ticks;

    public SnapshotFeed(WorldEngine engine, Supplier<WorldSnapshot.Server> server, Logger logger) {
        this.engine = engine;
        this.server = server;
        this.logger = logger;
    }

    /** Call once the engine has started. */
    public void start() {
        FeastAndFamineApi.provide(this::snapshot);
        changed = true;
    }

    public void close() {
        FeastAndFamineApi.provide(null);
        latest = null;
    }

    public void tick() {
        if (++ticks % 20 == 0) {
            WorldSnapshot.Server now = server.get();
            if (now.surge() != surge || !now.scourges().equals(scourges)) changed = true;
        }
        if (changed) build();
    }

    @Override public void onStateEntered(StateChange change) { changed(); }
    @Override public void onTierChanged(TierChange change) { changed(); }
    @Override public void onTransitionWarning(TransitionWarning warning) { changed(); }
    @Override public void onPendingCancelled(WorldState target, String actor) { changed(); }
    @Override public void onConfigApplied() { changed(); }

    private void changed() {
        changed = true;
        // From the console of a paused server: the next tick may be hours away.
        if (engine.standsStill()) build();
    }

    private void build() {
        changed = false;
        // Built-in values are not what the owner configured.
        if (!engine.isStarted() || engine.usingFallbackConfig()) return;
        WorldSnapshot.Server now = server.get();
        surge = now.surge();
        scourges = now.scourges();
        latest = GSON.toJson(WorldSnapshot.build(engine, now));
        FeastAndFamineApi.changed(e -> logger.warn("Another mod failed on a change of the world: " + e));
    }

    String snapshot() {
        String last = latest;
        if (last == null) return null;
        JsonObject o = GSON.fromJson(last, JsonObject.class);
        JsonObject world = o.getAsJsonObject("world");
        world.addProperty("age_seconds", engine.stateAgeTicks() / Timing.TICKS_PER_SECOND);
        world.addProperty("paused", engine.standsStill());
        return GSON.toJson(o);
    }
}
