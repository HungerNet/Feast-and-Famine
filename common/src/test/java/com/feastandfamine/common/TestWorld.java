package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.PhaseChange;
import com.feastandfamine.common.engine.StateChange;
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
        final List<PhaseChange> phases = new ArrayList<>();
        final List<TransitionWarning> warnings = new ArrayList<>();
        final List<Evaluation> evaluations = new ArrayList<>();
        final List<WorldState> cancelled = new ArrayList<>();
        int configApplied;

        @Override public void onStateEntered(StateChange c) { states.add(c); events.add(c); }
        @Override public void onPhaseEntered(PhaseChange c) { phases.add(c); events.add(c); }
        @Override public void onTransitionWarning(TransitionWarning w) { warnings.add(w); events.add(w); }
        @Override public void onEvaluation(Evaluation e) { evaluations.add(e); events.add(e); }
        @Override public void onPendingCancelled(WorldState target, String actor) { cancelled.add(target); events.add("cancel:" + target.id()); }
        @Override public void onConfigApplied() { configApplied++; }
    }

    /** A small balance state for engine tests: one second between evaluations, three phases. */
    static final String QUICK_BALANCE = """
            name: "Balance"
            color: "&a"
            evaluation: 1s
            phases:
              - id: settled
              - id: stable
                name: "Stable Times"
              - id: crossroads
                repeat: true
            """;

    static final String QUICK_BALANCE_MESSAGES = """
            arrival: "{prefix}Balance returns."
            join: "{prefix}You join in {state}, {phase}. {phase_message}"
            phases:
              settled: ["{prefix}Settled one.", "{prefix}Settled two."]
              stable: "{prefix}Things are stable."
              crossroads: { chat: "{prefix}At the crossroads.", actionbar: "crossroads" }
            warning:
              messages: ["{prefix}Something is changing.", "{prefix}The air shifts."]
              sound: { id: "minecraft:block.bell.resonate" }
            """;

    /** Settings for engine tests: a fixed two-second warning, autosave every five seconds. */
    static final String QUICK_SETTINGS = """
            transition-warnings: { enabled: true, delay: 2s }
            persistence: { autosave-seconds: 5 }
            """;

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

    /** The quick test balance (and its messages) plus quick settings. */
    TestWorld quick() throws IOException {
        return write(ConfigLoader.SETTINGS, QUICK_SETTINGS)
                .write(ConfigLoader.stateFile(WorldState.BALANCE), QUICK_BALANCE)
                .write(ConfigLoader.messagesFile(WorldState.BALANCE), QUICK_BALANCE_MESSAGES);
    }

    /** Sets the chances of every phase of the quick balance. */
    TestWorld quickChances(String chances) throws IOException {
        return write(ConfigLoader.stateFile(WorldState.BALANCE), QUICK_BALANCE
                .replace("  - id: settled\n", "  - id: settled\n    chances: " + chances + "\n")
                .replace("    name: \"Stable Times\"\n", "    name: \"Stable Times\"\n    chances: " + chances + "\n")
                .replace("    repeat: true\n", "    repeat: true\n    chances: " + chances + "\n"));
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
