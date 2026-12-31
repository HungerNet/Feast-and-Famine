package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;

/** A configuration folder seeded from the shipped templates, with files the test overrides. */
final class TestWorld {

    /** Everything an engine told its listeners, in order. */
    static final class Recorder implements EngineListener {
        final List<Object> events = new CopyOnWriteArrayList<>();
        final List<StateChange> states = new ArrayList<>();
        final List<TierChange> tiers = new ArrayList<>();
        final List<TransitionWarning> warnings = new ArrayList<>();
        final List<Evaluation> evaluations = new ArrayList<>();
        final List<WorldState> cancelled = new ArrayList<>();
        int configApplied;

        @Override public void onStateEntered(StateChange c) { states.add(c); events.add(c); }
        @Override public void onTierChanged(TierChange c) { tiers.add(c); events.add(c); }
        @Override public void onTransitionWarning(TransitionWarning w) { warnings.add(w); events.add(w); }
        @Override public void onEvaluation(Evaluation e) { evaluations.add(e); events.add(e); }
        @Override public void onPendingCancelled(WorldState target, String actor) { cancelled.add(target); events.add("cancel:" + target.id()); }
        @Override public void onConfigApplied() { configApplied++; }
    }

    /** A Balance for engine tests: three tiers with messages. */
    static final String QUICK_BALANCE = """
            name: "Balance"
            color: "&a"
            tiers:
              tier_1: { name: "Settled", messages: ["{prefix}Settled one.", "{prefix}Settled two."] }
              tier_2: { name: "Restless", color: "&7", messages: "{prefix}Restless now." }
              tier_3: { name: "Crossroads", color: "&e", messages: { chat: "{prefix}At the crossroads.", actionbar: "crossroads" } }
            arrival: "{prefix}Balance returns."
            join: "{prefix}You join in {state}, {tier}."
            warning:
              messages: ["{prefix}Something is changing.", "{prefix}The air shifts."]
              sound: { id: "minecraft:block.bell.resonate" }
            """;

    /** Settings for engine tests: a fixed two-second warning, autosave every five seconds. */
    static final String QUICK_SETTINGS = """
            transition-warnings: { enabled: true, delay: 2s }
            persistence: { autosave-seconds: 5 }
            """;

    /** The quick balancing's tier ages: tier_2 after 3 seconds, tier_3 after 6 (not on an evaluation). */
    static final String QUICK_TIERS = "{ tier_2: 3s, tier_3: 6s }";

    /**
     * One second between evaluations everywhere; Balance changes with {@code change}, toward
     * {@code to}. Balance and Plenty grow older at {@link #QUICK_TIERS}.
     */
    static String quickBalancing(String change, String to) {
        StringBuilder b = new StringBuilder();
        b.append("balance:\n  evaluation: 1s\n  change: ").append(change).append("\n  to: ").append(to)
                .append("\n  tiers: ").append(QUICK_TIERS).append('\n');
        for (WorldState s : WorldState.values()) {
            if (s == WorldState.BALANCE) continue;
            b.append(s.id()).append(":\n  evaluation: 1s\n  change: { start: 0% }\n");
            if (s.successors().size() > 1) b.append("  to: { balance: 50%, ").append(worse(s).id()).append(": 50% }\n");
            if (s.hasTiers()) b.append("  tiers: ").append(QUICK_TIERS).append('\n');
        }
        return b.toString();
    }

    private static WorldState worse(WorldState s) {
        for (WorldState t : s.successors()) if (t != WorldState.BALANCE) return t;
        throw new IllegalArgumentException(s.id());
    }

    final Path root;
    final Path config;
    final Path world;

    TestWorld(Path root) throws IOException {
        this.root = root;
        this.config = root.resolve("config");
        this.world = root.resolve("world");
        ConfigLoader.seed(config, null);
    }

    TestWorld write(String file, String yaml) throws IOException {
        Path target = config.resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
        return this;
    }

    /** The quick settings with {@code more} and this section of webhooks. */
    TestWorld webhooks(String more, String yaml) throws IOException {
        return write(ConfigLoader.SETTINGS, QUICK_SETTINGS + more + "webhooks:\n" + yaml.indent(2));
    }

    /** The quick Balance and settings; Balance never changes on its own. */
    TestWorld quick() throws IOException {
        return write(ConfigLoader.SETTINGS, QUICK_SETTINGS)
                .write(ConfigLoader.stateFile(WorldState.BALANCE), QUICK_BALANCE)
                .write(ConfigLoader.BALANCING, quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }"));
    }

    /** Sets how Balance changes. */
    TestWorld quickChange(String change, String to) throws IOException {
        return write(ConfigLoader.BALANCING, quickBalancing(change, to));
    }

    StateStore store() {
        return new StateStore(world);
    }

    WorldEngine engine(long seed) {
        return new WorldEngine(config, store(), Logger.NOOP, Clock.systemUTC(), new SplittableRandom(seed));
    }

    WorldEngine started(long seed, EngineListener... listeners) {
        WorldEngine engine = engine(seed);
        for (EngineListener l : listeners) engine.addListener(l);
        engine.start();
        return engine;
    }

    static void ticks(WorldEngine engine, int count) {
        for (int i = 0; i < count; i++) engine.tick();
    }
}
