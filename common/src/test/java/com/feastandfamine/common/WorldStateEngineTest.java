package com.feastandfamine.common;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Transition;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.scheduler.RollScheduler;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorldStateEngineTest {

    @TempDir Path root;
    Path configDir;
    Path worldDir;
    final Clock clock = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);
    final List<Transition> transitions = new ArrayList<>();
    final List<RollScheduler.RollOutcome> rolls = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        configDir = root.resolve("config/FeastAndFamine");
        worldDir = root.resolve("world/feastandfamine");
        Files.createDirectories(configDir);
    }

    void generated(long intervalSeconds, String initial, String states) throws Exception {
        generated(intervalSeconds, initial, 3, states);
    }

    void generated(long intervalSeconds, String initial, int famineStageCount, String states) throws Exception {
        Files.writeString(configDir.resolve(GeneratedConfig.FILE_NAME), """
                {"schema_version": 2, "scheduler": {"roll_interval_seconds": %d, "initial_state": "%s", "famine_stage_count": %d}, "states": {%s}}
                """.formatted(intervalSeconds, initial, famineStageCount, states));
    }

    static String all(String state, String transitions) {
        return "\"" + state + "\": {\"progression\": [{\"from_roll\": 0, \"transitions\": {" + transitions + "}}]}";
    }

    WorldStateEngine engine() {
        WorldStateEngine e = new WorldStateEngine(configDir, new StateStore(worldDir), Logger.NOOP, clock);
        e.addListener(new EngineListener() {
            @Override public void onTransition(Transition t) { transitions.add(t); }
            @Override public void onRoll(RollScheduler.RollOutcome o) { rolls.add(o); }
        });
        return e;
    }

    static void tick(WorldStateEngine e, int n) {
        for (int i = 0; i < n; i++) e.tick();
    }

    @Test
    void freshStartUsesTheGeneratedInitialStateAndPersistsImmediately() throws Exception {
        generated(1, "famine_1", all("famine_1", "\"balance\": 0.1"));
        WorldStateEngine e = engine();
        e.start();
        assertEquals(WorldState.FAMINE_1, e.currentState());
        assertTrue(Files.exists(worldDir.resolve(StateStore.FILE_NAME)));
        assertTrue(Files.exists(configDir.resolve(FafConfig.FILE_NAME)), "settings.yaml is seeded");
        assertTrue(Files.exists(configDir.resolve(FafConfig.STATES_FILE_NAME)), "states.yaml is seeded");
        assertTrue(Files.exists(configDir.resolve(FafConfig.WEBHOOKS_FILE_NAME)), "webhooks.yaml is seeded");
        assertTrue(e.schedulerActive());
    }

    @Test
    void rollsHappenExactlyOncePerInterval() throws Exception {
        generated(1, "balance", all("balance", "\"famine_1\": 1.0"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 19);
        assertEquals(WorldState.BALANCE, e.currentState());
        assertTrue(rolls.isEmpty());
        assertEquals(1, e.ticksUntilNextRoll());
        e.tick();
        assertEquals(WorldState.FAMINE_1, e.currentState());
        assertEquals(1, rolls.size());
        assertEquals(1, e.snapshot().rollIndex);
        assertEquals(0, e.snapshot().ticksSinceLastRoll);
        assertEquals(Transition.Cause.ROLL, transitions.get(0).cause());
        assertNull(transitions.get(0).actor());
        // Famine I has no data in this file: it stays, and every interval still produces exactly one roll.
        tick(e, 200);
        assertEquals(11, rolls.size());
        assertEquals(WorldState.FAMINE_1, e.currentState());
        assertEquals(10, e.snapshot().rollsInState);
    }

    @Test
    void restartResumesTheTimerWithoutSkippingOrRepeating() throws Exception {
        generated(1, "balance", all("balance", "\"famine_1\": 1.0"));
        WorldStateEngine first = engine();
        first.start();
        tick(first, 13);
        first.stop();

        WorldStateEngine second = engine();
        second.start();
        assertEquals(13, second.snapshot().ticksSinceLastRoll);
        assertEquals(0, second.snapshot().rollIndex);
        tick(second, 6);
        assertTrue(rolls.isEmpty(), "no roll before 20 active ticks in total");
        second.tick();
        assertEquals(1, rolls.size());
        assertEquals(WorldState.FAMINE_1, second.currentState());
        second.stop();

        WorldStateEngine third = engine();
        third.start();
        assertEquals(1, third.snapshot().rollIndex, "the processed roll is not processed again");
        assertEquals(WorldState.FAMINE_1, third.currentState());
        assertEquals(0, third.snapshot().ticksSinceLastRoll);
    }

    @Test
    void aCrashBetweenRollAndSaveReplaysTheSameOutcome() throws Exception {
        generated(1, "balance", all("balance", "\"plenty\": 0.33, \"famine_1\": 0.33"));
        for (int attempt = 0; attempt < 25; attempt++) {
            Files.deleteIfExists(worldDir.resolve(StateStore.FILE_NAME));
            Files.deleteIfExists(worldDir.resolve(StateStore.FILE_NAME + ".bak"));
            WorldStateEngine before = engine();
            before.start();
            tick(before, 19);
            before.stop();
            byte[] preRoll = Files.readAllBytes(worldDir.resolve(StateStore.FILE_NAME));

            WorldStateEngine a = engine();
            a.start();
            a.tick(); // roll 0 is processed and saved
            PersistedState afterA = a.snapshot();

            // Simulate the process dying before that save reached disk.
            Files.write(worldDir.resolve(StateStore.FILE_NAME), preRoll);
            WorldStateEngine b = engine();
            b.start();
            b.tick(); // roll 0 replays
            PersistedState afterB = b.snapshot();

            assertEquals(afterA.state, afterB.state);
            assertEquals(afterA.rollIndex, afterB.rollIndex);
            assertEquals(1, afterB.rollIndex);
            assertEquals(afterA.rollsInState, afterB.rollsInState);
        }
    }

    @Test
    void autosaveBoundsWhatACrashCanLose() throws Exception {
        Files.writeString(configDir.resolve(FafConfig.FILE_NAME), "persistence: { autosave-seconds: 5 }\n");
        generated(3600, "balance", all("balance", "\"famine_1\": 1.0"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 150); // autosave at 100 ticks; no stop(): the server "crashes"

        WorldStateEngine after = engine();
        after.start();
        assertEquals(100, after.snapshot().ticksSinceLastRoll);
        assertEquals(100, after.snapshot().totalActiveTicks);
    }

    @Test
    void commandsOnlyAllowValidTransitions() throws Exception {
        generated(3600, "balance", all("balance", "\"famine_1\": 0.1"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 40);

        WorldStateEngine.Result bad = e.setState(WorldState.FAMINE_3, "Admin");
        assertFalse(bad.ok());
        assertTrue(bad.message().contains("cannot move to Famine III"), bad.message());
        assertFalse(e.setState(WorldState.BALANCE, "Admin").ok(), "already in Balance");
        assertEquals(WorldState.BALANCE, e.currentState());

        WorldStateEngine.Result ok = e.setState(WorldState.FAMINE_1, "Admin");
        assertTrue(ok.ok());
        assertEquals(WorldState.FAMINE_1, e.currentState());
        Transition t = transitions.get(0);
        assertEquals(Transition.Cause.COMMAND, t.cause());
        assertEquals("Admin", t.actor());
        assertEquals(WorldState.BALANCE, t.from());
        assertEquals(40, e.snapshot().ticksSinceLastRoll, "manual transitions keep the roll timer");
        assertEquals(0, e.snapshot().rollsInState);
        assertEquals(WorldState.BALANCE, e.snapshot().previousState);
        assertEquals("command", e.snapshot().lastTransitionCause);
    }

    @Test
    void advanceWalksTheEscalationPathAndStopsAtBlight() throws Exception {
        generated(3600, "plenty", all("plenty", "\"balance\": 0.1"));
        WorldStateEngine e = engine();
        e.start();
        List<WorldState> path = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            assertTrue(e.advance("Admin").ok());
            path.add(e.currentState());
        }
        assertEquals(List.of(WorldState.BALANCE, WorldState.FAMINE_1, WorldState.FAMINE_2, WorldState.FAMINE_3, WorldState.BLIGHT), path);
        assertFalse(e.advance("Admin").ok());
        assertTrue(e.setState(WorldState.BALANCE, "Admin").ok(), "Blight returns to Balance");
        for (Transition t : transitions) assertTrue(t.from().canTransitionTo(t.to(), e.famineStageCount()));
    }

    @Test
    void configuredFourStagesAdvanceThroughFamineFour() throws Exception {
        generated(3600, "balance", 4, all("balance", "\"famine_1\": 0.1"));
        WorldStateEngine e = engine();
        e.start();

        assertTrue(e.setState(WorldState.FAMINE_1, "Admin").ok());
        assertTrue(e.advance("Admin").ok());
        assertTrue(e.advance("Admin").ok());
        assertTrue(e.advance("Admin").ok());
        assertEquals(WorldState.FAMINE_4, e.currentState());
        assertTrue(e.advance("Admin").ok());
        assertEquals(WorldState.BLIGHT, e.currentState());
    }

    @Test
    void withoutGeneratedConfigTheSchedulerIsInactive() {
        WorldStateEngine e = engine();
        e.start();
        assertFalse(e.schedulerActive());
        assertEquals(WorldState.BALANCE, e.currentState());
        tick(e, 1_000);
        assertEquals(0, e.snapshot().ticksSinceLastRoll, "the timer does not run without balancing data");
        assertEquals(1_000, e.snapshot().totalActiveTicks);
        assertEquals(-1, e.ticksUntilNextRoll());
        assertTrue(e.rollNow("Admin").isEmpty());
        assertTrue(e.advance("Admin").ok(), "manual commands still work");
    }

    @Test
    void schedulerCanBeDisabledInConfig() throws Exception {
        Files.writeString(configDir.resolve(FafConfig.FILE_NAME), "scheduler: { enabled: false }\n");
        generated(1, "balance", all("balance", "\"famine_1\": 1.0"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 100);
        assertTrue(rolls.isEmpty());
        assertFalse(e.schedulerActive());
    }

    @Test
    void reloadIsAllOrNothing() throws Exception {
        Files.writeString(configDir.resolve(FafConfig.STATES_FILE_NAME), "states: { famine_1: { display-name: Drought } }\n");
        generated(60, "balance", all("balance", "\"famine_1\": 0.1"));
        WorldStateEngine e = engine();
        int[] applied = {0};
        e.addListener(new EngineListener() {
            @Override public void onConfigApplied() { applied[0]++; }
        });
        e.start();
        assertEquals("Drought", e.displayName(WorldState.FAMINE_1));
        assertEquals(1, applied[0]);

        Files.writeString(configDir.resolve(FafConfig.STATES_FILE_NAME), "states: { famine_1: { display-name: Dearth, effects: { nutrition-multiplier: -5 } } }\n");
        assertFalse(e.reload().ok());
        assertEquals("Drought", e.displayName(WorldState.FAMINE_1), "invalid states.yaml keeps the previous values");

        Files.writeString(configDir.resolve(FafConfig.STATES_FILE_NAME), "states: { famine_1: { display-name: Dearth } }\n");
        generated(60, "balance", all("balance", "\"famine_3\": 0.1"));
        assertFalse(e.reload().ok(), "an invalid generated_config.json fails the whole reload");
        assertEquals("Drought", e.displayName(WorldState.FAMINE_1));
        assertEquals(1_200, e.generated().rollIntervalTicks());

        generated(30, "balance", all("balance", "\"famine_1\": 0.1"));
        assertTrue(e.reload().ok());
        assertEquals("Dearth", e.displayName(WorldState.FAMINE_1));
        assertEquals(600, e.generated().rollIntervalTicks());
        assertEquals(2, applied[0]);

        Files.delete(configDir.resolve(GeneratedConfig.FILE_NAME));
        WorldStateEngine.ReloadResult kept = e.reload();
        assertTrue(kept.ok());
        assertNotNull(e.generated(), "a missing generated_config.json keeps the loaded balancing data");
    }

    @Test
    void shortenedIntervalAfterReloadNeverFiresABurst() throws Exception {
        generated(100, "balance", all("balance", "\"famine_1\": 0.0"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 1_000);
        assertTrue(rolls.isEmpty());

        generated(1, "balance", all("balance", "\"famine_1\": 0.0"));
        assertTrue(e.reload().ok());
        e.tick();
        assertEquals(1, rolls.size(), "the overdue roll fires once");
        tick(e, 19);
        assertEquals(1, rolls.size());
        e.tick();
        assertEquals(2, rolls.size());
        assertEquals(2, e.snapshot().rollIndex);
    }

    @Test
    void debugRollUsesTheNormalRollPath() throws Exception {
        generated(3600, "balance", all("balance", "\"famine_1\": 1.0"));
        WorldStateEngine e = engine();
        e.start();
        tick(e, 500);
        RollScheduler.RollOutcome o = e.rollNow("Admin").orElseThrow();
        assertEquals(0, o.rollIndex());
        assertEquals(WorldState.FAMINE_1, e.currentState());
        assertEquals(1, e.snapshot().rollIndex);
        assertEquals(0, e.snapshot().ticksSinceLastRoll, "the roll timer restarts");
        assertEquals("Admin", transitions.get(0).actor());
    }

    @Test
    void effectsFollowTheCurrentState() throws Exception {
        FafConfig.seed(configDir, Logger.NOOP);
        generated(3600, "balance", all("balance", "\"famine_1\": 0.1"));
        WorldStateEngine e = engine();
        e.start();
        assertEquals(1.0, e.currentEffects().exhaustionMultiplier());
        e.advance("Admin");
        assertEquals(1.2, e.currentEffects().exhaustionMultiplier());
        assertEquals(0.8, e.currentEffects().saturationMultiplier());
    }
}
