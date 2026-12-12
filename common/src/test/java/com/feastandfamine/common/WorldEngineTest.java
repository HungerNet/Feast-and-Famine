package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.engine.Cause;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.Evaluator;
import com.feastandfamine.common.engine.PhaseChange;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.feastandfamine.common.TestWorld.ticks;
import static org.junit.jupiter.api.Assertions.*;

class WorldEngineTest {

    /** One evaluation of the quick balance: one second of active time. */
    static final int EVAL = 20;
    /** The quick settings' warning delay: two seconds. */
    static final int DELAY = 40;

    @TempDir Path root;

    // --- phases --------------------------------------------------------------------------------

    @Test
    void phasesAdvanceOnlyOnEvaluationsThatStayAndTheFinalPhaseIsSticky() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        assertFalse(engine.usingFallbackConfig());
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals("settled", engine.currentPhase().id());

        ticks(engine, EVAL - 1);
        assertEquals(0, engine.currentPhaseIndex(), "time alone does not advance a phase");
        ticks(engine, 1);
        assertEquals("stable", engine.currentPhase().id());
        assertEquals(1, r.evaluations.size());
        assertTrue(r.evaluations.get(0).stays());
        PhaseChange first = r.phases.get(0);
        assertEquals(0, first.fromPhase());
        assertEquals(1, first.toPhase());
        assertFalse(first.arrival());
        assertEquals(Cause.EVALUATION, first.cause());
        assertEquals("{prefix}Things are stable.", first.message().chat());

        ticks(engine, EVAL);
        assertEquals("crossroads", engine.currentPhase().id());
        ticks(engine, EVAL * 3);
        assertEquals("crossroads", engine.currentPhase().id(), "the final phase is sticky");
        assertEquals(5, r.evaluations.size());
        // The final phase has repeat: true, so each further evaluation repeats its message.
        List<PhaseChange> repeats = r.phases.stream().filter(PhaseChange::repeat).toList();
        assertEquals(3, repeats.size());
        assertTrue(repeats.stream().allMatch(p -> p.fromPhase() == 2 && p.toPhase() == 2));
        assertTrue(r.states.isEmpty());
        assertEquals(EVAL * 5, engine.stateAgeTicks(), "staying keeps the state's age growing");
        assertEquals(5, engine.snapshot().evaluationsInState);
    }

    @Test
    void aFinalPhaseWithoutRepeatStaysQuiet() throws Exception {
        TestWorld w = new TestWorld(root).quick()
                .write(ConfigLoader.stateFile(WorldState.BALANCE), TestWorld.QUICK_BALANCE.replace("    repeat: true\n", ""));
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL * 6);
        assertEquals(2, r.phases.size(), "only the two real phase changes");
    }

    @Test
    void silentPhasesSendNoMessage() throws Exception {
        TestWorld w = new TestWorld(root).quick()
                .write(ConfigLoader.stateFile(WorldState.BALANCE), TestWorld.QUICK_BALANCE.replace("name: \"Stable Times\"\n",
                        "name: \"Stable Times\"\n    silent: true\n"));
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL);
        assertEquals("stable", engine.currentPhase().id());
        assertTrue(r.phases.get(0).silent());
        assertNull(r.phases.get(0).message());
        assertNull(engine.pickCurrentPhaseMessage());
    }

    @Test
    void phaseTimingOverridesTheStateTiming() throws Exception {
        TestWorld w = new TestWorld(root).quick()
                .write(ConfigLoader.stateFile(WorldState.BALANCE), TestWorld.QUICK_BALANCE.replace("name: \"Stable Times\"\n",
                        "name: \"Stable Times\"\n    evaluation: 5s\n"));
        WorldEngine engine = w.started(1);
        ticks(engine, EVAL);
        assertEquals(1, engine.currentPhaseIndex());
        ticks(engine, EVAL);
        assertEquals(1, engine.currentPhaseIndex(), "the stable phase waits five seconds");
        ticks(engine, 100 - EVAL);
        assertEquals(2, engine.currentPhaseIndex());
    }

    // --- changes -------------------------------------------------------------------------------

    @Test
    void aDecidedChangeIsSavedThenWarnedThenApplied() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ famine_1: 100% }");
        TestWorld.Recorder r = new TestWorld.Recorder();
        AtomicReference<String> savedAtWarning = new AtomicReference<>();
        EngineListener checkDisk = new EngineListener() {
            @Override public void onTransitionWarning(TransitionWarning warning) {
                try {
                    savedAtWarning.set(Files.readString(w.store().file()));
                } catch (Exception e) {
                    savedAtWarning.set("unreadable: " + e);
                }
            }
        };
        WorldEngine engine = w.started(1, r, checkDisk);
        ticks(engine, EVAL);

        // decided and announced, not yet applied
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals(0, engine.currentPhaseIndex(), "a change does not advance the phase");
        assertEquals(1, r.warnings.size());
        TransitionWarning warning = r.warnings.get(0);
        assertEquals(WorldState.FAMINE_1, warning.target());
        assertEquals(DELAY, warning.delayTicks());
        assertEquals(Cause.EVALUATION, warning.cause());
        assertNotNull(warning.message());
        assertTrue(warning.message().chat().contains("Something is changing") || warning.message().chat().contains("The air shifts"));
        assertEquals("minecraft:block.bell.resonate", warning.message().sound().id(), "the default warning sound is applied");

        JsonObject onDisk = JsonParser.parseString(savedAtWarning.get()).getAsJsonObject();
        assertEquals("famine_1", onDisk.getAsJsonObject("pending").get("state").getAsString(),
                "the change is on disk before anyone is warned");

        assertEquals(-1, engine.ticksUntilEvaluation(), "no evaluations while a change is pending");
        ticks(engine, DELAY - 1);
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals(1, r.evaluations.size());
        ticks(engine, 1);
        assertEquals(WorldState.FAMINE_1, engine.currentState());
        assertEquals(0, engine.currentPhaseIndex(), "a new state starts at its first phase");
        assertTrue(engine.pending().isEmpty());
        assertEquals(0, engine.stateAgeTicks());

        StateChange change = r.states.get(0);
        assertEquals(WorldState.BALANCE, change.from());
        assertEquals(WorldState.FAMINE_1, change.to());
        assertEquals(EVAL + DELAY, change.previousStateAgeTicks());
        assertNotNull(change.arrival());
        PhaseChange arrival = r.phases.get(r.phases.size() - 1);
        assertTrue(arrival.arrival());
        assertEquals(-1, arrival.fromPhase());
        assertEquals(WorldState.FAMINE_1, arrival.state());
        // Order: warning, (evaluation), state entered, arrival phase.
        assertInstanceOf(TransitionWarning.class, r.events.get(0));
        assertInstanceOf(StateChange.class, r.events.get(r.events.size() - 2));
        assertEquals(WorldState.BALANCE, engine.snapshot().previousState);
        assertEquals("evaluation", engine.snapshot().lastTransitionCause);
    }

    @Test
    void aPendingChangeSurvivesARestart() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ famine_1: 100% }");
        WorldEngine first = w.started(1);
        ticks(first, EVAL + 10);
        assertTrue(first.pending().isPresent());
        first.stop();

        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine second = w.started(2, r);
        PersistedState.Pending p = second.pending().orElseThrow();
        assertEquals(WorldState.FAMINE_1, p.target);
        assertEquals(10, p.elapsedTicks, "the delay already served is kept");
        assertTrue(r.warnings.isEmpty(), "the warning is not repeated on restart");
        ticks(second, DELAY - 10);
        assertEquals(WorldState.FAMINE_1, second.currentState());
    }

    @Test
    void withoutWarningsAChangeIsImmediate() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 100% }")
                .write(ConfigLoader.SETTINGS, "transition-warnings: { enabled: false }\n");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL);
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertTrue(r.warnings.isEmpty());
        assertEquals(1, r.states.size());
    }

    @Test
    void evaluationsCanBeTurnedOff() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 100% }")
                .write(ConfigLoader.SETTINGS, "world: { evaluations: false }\n");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL * 10);
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals(0, engine.currentPhaseIndex());
        assertTrue(r.evaluations.isEmpty());
        assertFalse(engine.evaluationsActive());
        assertEquals(EVAL * 10, engine.stateAgeTicks(), "age still grows");
    }

    /** Each state's chances decide where the world goes; the share follows the configured odds. */
    @Test
    void outcomesFollowTheChances() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 20%, famine_1: 30% }")
                .write(ConfigLoader.SETTINGS, "transition-warnings: { enabled: false }\n");
        WorldEngine engine = w.started(99);
        Map<WorldState, Integer> outcomes = new EnumMap<>(WorldState.class);
        int stays = 0, n = 4_000;
        for (int i = 0; i < n; i++) {
            if (engine.currentState() != WorldState.BALANCE) engine.setState(WorldState.BALANCE, null, "test");
            Evaluation e = engine.evaluateNow("test").evaluation();
            if (e.stays()) stays++;
            else outcomes.merge(e.target(), 1, Integer::sum);
        }
        assertEquals(0.5, stays / (double) n, 0.03);
        assertEquals(0.2, outcomes.getOrDefault(WorldState.PLENTY, 0) / (double) n, 0.03);
        assertEquals(0.3, outcomes.getOrDefault(WorldState.FAMINE_1, 0) / (double) n, 0.03);
    }

    @Test
    void evaluatorWalksTheChancesInOrder() {
        Map<WorldState, Double> chances = new EnumMap<>(WorldState.class);
        chances.put(WorldState.PLENTY, 0.1);
        chances.put(WorldState.FAMINE_1, 0.2);
        Phase phase = new Phase("p", "P", chances, null, false, false);
        assertEquals(WorldState.PLENTY, Evaluator.choose(WorldState.BALANCE, phase, 0.05));
        assertEquals(WorldState.FAMINE_1, Evaluator.choose(WorldState.BALANCE, phase, 0.25));
        assertNull(Evaluator.choose(WorldState.BALANCE, phase, 0.31));
        assertNull(Evaluator.choose(WorldState.BALANCE, phase, 0.99));

        // Given that it changes: in proportion, and an even split when no chance is set.
        assertEquals(WorldState.PLENTY, Evaluator.chooseGivenChange(WorldState.BALANCE, phase, 0.33));
        assertEquals(WorldState.FAMINE_1, Evaluator.chooseGivenChange(WorldState.BALANCE, phase, 0.34));
        Phase none = new Phase("q", "Q", new EnumMap<>(WorldState.class), null, false, false);
        Set<WorldState> seen = EnumSet.noneOf(WorldState.class);
        for (double u = 0; u < 1; u += 0.1) seen.add(Evaluator.chooseGivenChange(WorldState.BALANCE, none, u));
        assertEquals(EnumSet.of(WorldState.PLENTY, WorldState.FAMINE_1), seen);
    }

    // --- admin operations ----------------------------------------------------------------------

    @Test
    void setStateChangesNowAndAcceptsAPhase() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, 7);

        WorldEngine.Result ok = engine.setState(WorldState.FAMINE_1, "strained", "Admin");
        assertTrue(ok.ok(), ok.message());
        assertEquals(WorldState.FAMINE_1, engine.currentState());
        assertEquals("strained", engine.currentPhase().id());
        assertTrue(r.warnings.isEmpty(), "set is immediate, without a warning");
        assertEquals(Cause.ADMIN_SET, r.states.get(0).cause());
        assertEquals("Admin", r.states.get(0).actor());
        assertEquals(7, r.states.get(0).previousStateAgeTicks());

        assertTrue(engine.setState(WorldState.FAMINE_1, "0", "Admin").ok(), "phase by index");
        assertEquals(0, engine.currentPhaseIndex());
        assertTrue(engine.setState(WorldState.FAMINE_1, "Precarious", "Admin").ok(), "phase by display name");
        assertEquals("precarious", engine.currentPhase().id());

        WorldEngine.Result same = engine.setState(WorldState.FAMINE_1, null, "Admin");
        assertFalse(same.ok());
        assertTrue(same.message().contains("/faf state set famine_1 <phase>"), same.message());
        WorldEngine.Result bad = engine.setState(WorldState.FAMINE_1, "nowhere", "Admin");
        assertFalse(bad.ok());
        assertTrue(bad.message().contains("0 lean"), bad.message());

        WorldEngine.Result off = engine.setState(WorldState.BLIGHT, null, "Admin");
        assertTrue(off.ok());
        assertTrue(String.join(" ", off.notes()).contains("admin override"), off.notes().toString());
    }

    @Test
    void movingWithinAStateKeepsItsAge() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, 13);
        assertTrue(engine.setState(WorldState.BALANCE, "crossroads", "Admin").ok());
        assertEquals(2, engine.currentPhaseIndex());
        assertEquals(13, engine.stateAgeTicks());
        assertEquals(0, engine.phaseAgeTicks());
        assertTrue(r.states.isEmpty());
        assertEquals(Cause.ADMIN_SET, r.phases.get(0).cause());
    }

    @Test
    void nextSetRollAndClear() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 1% }");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);

        assertFalse(engine.setPending(WorldState.BALANCE, null, "Admin").ok(), "the next state must differ");
        WorldEngine.Result set = engine.setPending(WorldState.FAMINE_2, "gaunt", "Admin");
        assertTrue(set.ok(), set.message());
        assertTrue(String.join(" ", set.notes()).contains("admin override"));
        assertEquals(Cause.ADMIN_NEXT, r.warnings.get(0).cause());
        PersistedState.Pending p = engine.pending().orElseThrow();
        assertEquals(WorldState.FAMINE_2, p.target);
        assertEquals("gaunt", p.phaseId);

        assertFalse(engine.rollPending("Admin").ok(), "a roll does not replace a decided change");
        assertFalse(engine.evaluateNow("Admin").ok());

        WorldEngine.Result replaced = engine.setPending(WorldState.FAMINE_1, null, "Admin");
        assertTrue(String.join(" ", replaced.notes()).contains("Replaced the pending change"));
        assertEquals(2, r.warnings.size());

        assertTrue(engine.clearPending("Admin").ok());
        assertEquals(List.of(WorldState.FAMINE_1), r.cancelled);
        assertTrue(engine.pending().isEmpty());
        assertFalse(engine.clearPending("Admin").ok());
        assertTrue(engine.ticksUntilEvaluation() > 0, "evaluations resume");

        // The roll uses the phase's chances given a change: only plenty has one.
        WorldEngine.Result roll = engine.rollPending("Admin");
        assertTrue(roll.ok(), roll.message());
        assertEquals(WorldState.PLENTY, engine.pending().orElseThrow().target);
        assertEquals(Cause.ADMIN_ROLL, r.warnings.get(2).cause());
        ticks(engine, DELAY);
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(0, engine.currentPhaseIndex(), "a rolled state begins at its first phase");
        assertEquals("admin-roll", engine.snapshot().lastTransitionCause);
    }

    @Test
    void setStateCancelsAPendingChange() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        engine.setPending(WorldState.FAMINE_1, null, "Admin");
        WorldEngine.Result set = engine.setState(WorldState.PLENTY, null, "Admin");
        assertTrue(String.join(" ", set.notes()).contains("was cancelled"));
        assertEquals(List.of(WorldState.FAMINE_1), r.cancelled);
        ticks(engine, DELAY * 2);
        assertEquals(WorldState.PLENTY, engine.currentState());
    }

    @Test
    void evaluateNowIsARealEvaluation() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine engine = w.started(1);
        WorldEngine.Result r = engine.evaluateNow("Admin");
        assertTrue(r.ok());
        assertTrue(r.evaluation().stays());
        assertEquals("Admin", r.evaluation().actor());
        assertEquals(1, engine.currentPhaseIndex());
        assertEquals(1, engine.snapshot().evaluationCount);
    }

    // --- config and persistence ----------------------------------------------------------------

    @Test
    void reloadFindsThePhaseByIdAndKeepsTheWaitInsideTheNewWindow() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL);
        assertEquals("stable", engine.currentPhase().id());

        w.write(ConfigLoader.stateFile(WorldState.BALANCE), """
                name: "Balance"
                evaluation: { min: 10s, typical: 20s, max: 30s }
                phases:
                  - id: stable
                  - id: settled
                  - id: crossroads
                """);
        WorldEngine.ReloadResult ok = engine.reload();
        assertTrue(ok.ok(), ok.messages().toString());
        assertEquals("stable", engine.currentPhase().id());
        assertEquals(0, engine.currentPhaseIndex());
        long until = engine.ticksUntilEvaluation();
        assertTrue(until >= 200 && until <= 600, "wait " + until);
        assertEquals(2, r.configApplied);

        w.write(ConfigLoader.stateFile(WorldState.BALANCE), "evaluation: 1s\nphases:\n  - id: stable\n    chances: { blight: 5% }\n");
        WorldEngine.ReloadResult bad = engine.reload();
        assertFalse(bad.ok());
        assertTrue(String.join("\n", bad.messages()).contains("states/balance.yaml"), bad.messages().toString());
        assertEquals(3, engine.currentDefinition().phases().size(), "a failed reload changes nothing");
    }

    @Test
    void aRemovedPhaseResolvesToTheNearestIndex() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine engine = w.started(1);
        engine.setState(WorldState.BALANCE, "crossroads", "Admin");
        w.write(ConfigLoader.stateFile(WorldState.BALANCE), "evaluation: 1s\nphases:\n  - id: settled\n  - id: stable\n")
                .write(ConfigLoader.messagesFile(WorldState.BALANCE), "warning: { messages: \"x\" }\n");
        assertTrue(engine.reload().ok());
        assertEquals("stable", engine.currentPhase().id());
    }

    @Test
    void aBrokenConfigurationHoldsTheWorldStill() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 100% }")
                .write(ConfigLoader.SETTINGS, "world: { initial-state: drought }\n");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        assertTrue(engine.usingFallbackConfig());
        assertFalse(engine.evaluationsActive());
        ticks(engine, EVAL * 5);
        assertTrue(r.evaluations.isEmpty());

        w.write(ConfigLoader.SETTINGS, TestWorld.QUICK_SETTINGS);
        assertTrue(engine.reload().ok());
        assertFalse(engine.usingFallbackConfig());
        assertTrue(engine.evaluationsActive());
        ticks(engine, EVAL);
        assertEquals(1, r.evaluations.size());
    }

    @Test
    void theFutureIsNeverStored() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChances("{ plenty: 50% }");
        WorldEngine engine = w.started(1);
        ticks(engine, 5);
        engine.stop();
        JsonObject saved = JsonParser.parseString(Files.readString(w.store().file())).getAsJsonObject();
        assertTrue(saved.get("pending").isJsonNull(), "nothing is decided before an evaluation");
        for (String key : saved.keySet()) {
            assertFalse(key.contains("seed") || key.contains("rng") || key.contains("next") || key.contains("outcome"), key);
        }
        assertEquals(2, saved.get("format").getAsInt());
        assertEquals("settled", saved.getAsJsonObject("phase").get("id").getAsString());
    }

    @Test
    void ageIsActiveTimeAndSurvivesRestarts() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine first = w.started(1);
        ticks(first, 15);
        first.stop();
        WorldEngine second = w.started(1);
        assertEquals(15, second.stateAgeTicks());
        ticks(second, 10);
        assertEquals(25, second.stateAgeTicks());
        assertEquals(1, second.currentPhaseIndex(), "the wait drawn before the restart is kept");
    }

    @Test
    void messagesVaryWithoutRepeatingBackToBack() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine engine = w.started(3);
        MessageVariant last = null;
        int distinct = 0;
        for (int i = 0; i < 30; i++) {
            MessageVariant v = engine.pickCurrentPhaseMessage();
            assertNotNull(v);
            assertNotEquals(last, v, "the same line is never shown twice in a row");
            if (last == null || !last.equals(v)) distinct++;
            last = v;
        }
        assertEquals(30, distinct);
        assertNotNull(engine.pickJoin());
    }

    @Test
    void freshWorldsStartInTheConfiguredState() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.SETTINGS, "world: { initial-state: plenty }\n");
        WorldEngine engine = w.started(1);
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(0, engine.currentPhaseIndex());
        assertEquals("initial", engine.snapshot().lastTransitionCause);
    }
}
