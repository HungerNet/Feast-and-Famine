package com.feastandfamine.common;

import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.engine.Cause;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.Evaluator;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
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

    /** One evaluation of the quick balancing: one second of active time. */
    static final int EVAL = 20;
    /** The quick settings' warning delay: two seconds. */
    static final int DELAY = 40;
    /** The quick balancing's tier ages ({@link TestWorld#QUICK_TIERS}): 3 and 6 seconds. */
    static final int TIER2 = 60;
    static final int TIER3 = 120;

    @TempDir Path root;

    // --- age and tiers -------------------------------------------------------------------------

    @Test
    void tiersFollowAgeNotEvaluationsAndTier3IsSticky() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        assertFalse(engine.usingFallbackConfig());
        assertTrue(engine.config().warnings().stream().noneMatch(m -> m.contains("tiers")), engine.config().warnings().toString());
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals("tier_1", engine.currentTier().orElseThrow().id());
        assertEquals("Settled", engine.currentTier().orElseThrow().name());

        ticks(engine, EVAL * 2);
        assertEquals(2, r.evaluations.size());
        assertEquals(1, engine.currentTierNumber(), "holding at an evaluation does not change the tier");
        assertTrue(r.tiers.isEmpty(), "so evaluations are never announced by a tier");

        ticks(engine, TIER2 - 1 - EVAL * 2);
        assertEquals(1, engine.currentTierNumber());
        ticks(engine, 1);
        assertEquals(2, engine.currentTierNumber(), "tier_2 begins at its age");
        TierChange first = r.tiers.get(0);
        assertEquals(WorldState.BALANCE, first.state());
        assertEquals(1, first.fromTier());
        assertEquals(2, first.toTier());
        assertEquals(Cause.AGE, first.cause());
        assertFalse(first.cause().isAdmin());
        assertNull(first.actor());
        assertEquals("{prefix}Restless now.", first.message().chat());

        ticks(engine, TIER3 - TIER2);
        assertEquals("tier_3", engine.currentTier().orElseThrow().id());
        ticks(engine, EVAL * 10);
        assertEquals(3, engine.currentTierNumber(), "tier_3 is sticky");
        assertEquals(2, r.tiers.size(), "tier_3 does not repeat itself");
        assertTrue(r.states.isEmpty());
        assertEquals(TIER3 + EVAL * 10, engine.stateAgeTicks());
        assertEquals((TIER3 + EVAL * 10) / EVAL, engine.evaluationsHeld(), "memory still counts every evaluation held");
    }

    @Test
    void aTierThatBeginsWhileAChangeIsPendingIsNotAnnounced() throws Exception {
        // tier_2 at 2s: after the evaluation that decides the change (1s), before the change (3s).
        TestWorld w = new TestWorld(root).quick();
        w.write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 100% }", "{ famine_1: 100% }")
                .replaceFirst("tier_2: 3s", "tier_2: 2s"));
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL);
        assertTrue(engine.pending().isPresent());
        ticks(engine, EVAL);
        assertEquals(2, engine.currentTierNumber(), "the tier still follows the age");
        ticks(engine, DELAY);
        assertEquals(WorldState.FAMINE_1, engine.currentState());
        assertTrue(r.tiers.isEmpty(), "the warning was speaking and the state ended: no tier message");
    }

    @Test
    void statesWithoutTiersStillRememberTheirAge() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        assertTrue(engine.setState(WorldState.FAMINE_1, null, "Admin").ok());
        assertTrue(engine.currentTier().isEmpty());
        ticks(engine, TIER3 + EVAL);
        assertEquals((TIER3 + EVAL) / EVAL, engine.evaluationsHeld());
        assertTrue(r.tiers.isEmpty(), "a famine has no tiers");
        assertEquals(-1, engine.nextTierAgeTicks());
    }

    @Test
    void theChanceOfChangeRisesWithAge() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 10%, rise: 5%, max: 30% }", "{ plenty: 50%, famine_1: 50% }");
        WorldEngine engine = w.started(1);
        Balancing b = engine.currentBalancing();
        assertEquals(0.10, b.chance(0), 1e-12);
        assertEquals(0.20, b.chance(2), 1e-12);
        assertEquals(0.30, b.chance(4), 1e-12);
        assertEquals(0.30, b.chance(400), 1e-12, "capped at max");
        assertEquals(0.10, engine.currentChance(), 1e-12);
    }

    // --- changes -------------------------------------------------------------------------------

    @Test
    void aDecidedChangeIsSavedThenWarnedThenApplied() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 100% }", "{ famine_1: 100% }");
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
        assertEquals(1, engine.currentTierNumber(), "a change does not age the state");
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
        assertEquals(0, engine.evaluationsHeld(), "a new state starts young");
        assertTrue(engine.pending().isEmpty());
        assertEquals(0, engine.stateAgeTicks());

        StateChange change = r.states.get(0);
        assertEquals(WorldState.BALANCE, change.from());
        assertEquals(WorldState.FAMINE_1, change.to());
        assertEquals(EVAL + DELAY, change.previousStateAgeTicks());
        assertNotNull(change.arrival());
        assertNull(change.tierMessage(), "a famine has no tier message");
        // Order: warning, evaluation, state entered.
        assertInstanceOf(TransitionWarning.class, r.events.get(0));
        assertInstanceOf(Evaluation.class, r.events.get(1));
        assertInstanceOf(StateChange.class, r.events.get(2));
        assertEquals(WorldState.BALANCE, engine.snapshot().previousState);
        assertEquals("evaluation", engine.snapshot().lastTransitionCause);
    }

    @Test
    void enteringATieredStateCarriesItsTier1Message() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        engine.setState(WorldState.FAMINE_1, null, "Admin");
        engine.setState(WorldState.BALANCE, null, "Admin");
        StateChange back = r.states.get(1);
        assertEquals("{prefix}Balance returns.", back.arrival().chat());
        assertTrue(back.tierMessage().chat().startsWith("{prefix}Settled"), back.tierMessage().chat());
        assertTrue(r.tiers.isEmpty(), "entering a state is not a tier change");
    }

    @Test
    void aPendingChangeSurvivesARestart() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 100% }", "{ famine_1: 100% }");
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
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 100% }", "{ plenty: 100% }")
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
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 100% }", "{ plenty: 100% }")
                .write(ConfigLoader.SETTINGS, "world: { evaluations: false }\n");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, EVAL * 10);
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals(3, engine.currentTierNumber(), "a tier is a name for the age, and age still grows");
        assertTrue(r.evaluations.isEmpty());
        assertFalse(engine.evaluationsActive());
        assertEquals(EVAL * 10, engine.stateAgeTicks(), "age still grows");
    }

    /** The chance decides whether the world changes; the split decides where. */
    @Test
    void outcomesFollowTheChanceAndTheSplit() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 50% }", "{ plenty: 40%, famine_1: 60% }")
                .write(ConfigLoader.SETTINGS, "transition-warnings: { enabled: false }\n");
        WorldEngine engine = w.started(99);
        Map<WorldState, Integer> outcomes = new EnumMap<>(WorldState.class);
        int holds = 0, n = 4_000;
        for (int i = 0; i < n; i++) {
            if (engine.currentState() != WorldState.BALANCE || engine.evaluationsHeld() != 0) {
                engine.setState(WorldState.FAMINE_1, null, "test");
                engine.setState(WorldState.BALANCE, null, "test");
            }
            Evaluation e = engine.evaluateNow("test").evaluation();
            if (e.holds()) holds++;
            else outcomes.merge(e.target(), 1, Integer::sum);
        }
        assertEquals(0.5, holds / (double) n, 0.03);
        assertEquals(0.2, outcomes.getOrDefault(WorldState.PLENTY, 0) / (double) n, 0.03);
        assertEquals(0.3, outcomes.getOrDefault(WorldState.FAMINE_1, 0) / (double) n, 0.03);
    }

    @Test
    void evaluatorChecksTheChanceThenWalksTheSplit() {
        Map<WorldState, Double> to = new EnumMap<>(WorldState.class);
        to.put(WorldState.PLENTY, 0.25);
        to.put(WorldState.FAMINE_1, 0.75);
        Balancing b = new Balancing(new Timing(60, 60, 60), 0.2, 0.1, 0.4, to, null);
        assertEquals(WorldState.PLENTY, Evaluator.choose(WorldState.BALANCE, b, 0, 0.04));
        assertEquals(WorldState.FAMINE_1, Evaluator.choose(WorldState.BALANCE, b, 0, 0.06));
        assertNull(Evaluator.choose(WorldState.BALANCE, b, 0, 0.2));
        assertEquals(WorldState.FAMINE_1, Evaluator.choose(WorldState.BALANCE, b, 1, 0.29), "older: a higher chance");
        assertNull(Evaluator.choose(WorldState.BALANCE, b, 50, 0.41), "never above max");

        assertEquals(WorldState.PLENTY, Evaluator.destination(WorldState.BALANCE, b, 0.24));
        assertEquals(WorldState.FAMINE_1, Evaluator.destination(WorldState.BALANCE, b, 0.26));
        Balancing none = new Balancing(new Timing(60, 60, 60), 0.2, 0, 0.2, new EnumMap<>(WorldState.class), null);
        Set<WorldState> seen = EnumSet.noneOf(WorldState.class);
        for (double u = 0; u < 1; u += 0.1) seen.add(Evaluator.destination(WorldState.BALANCE, none, u));
        assertEquals(EnumSet.of(WorldState.PLENTY, WorldState.FAMINE_1), seen, "no split: every successor equally");
    }

    // --- admin operations ----------------------------------------------------------------------

    @Test
    void setStateChangesNowAndAcceptsATier() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, 7);

        WorldEngine.Result ok = engine.setState(WorldState.PLENTY, "tier_2", "Admin");
        assertTrue(ok.ok(), ok.message());
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(2, engine.currentTierNumber());
        assertEquals(TIER2, engine.stateAgeTicks(), "a tier makes the state as old as that tier begins");
        assertEquals(TIER2 / EVAL, engine.evaluationsHeld(), "and gives it the memory of a visit that old");
        assertTrue(r.warnings.isEmpty(), "set is immediate, without a warning");
        assertEquals(Cause.ADMIN_SET, r.states.get(0).cause());
        assertEquals("Admin", r.states.get(0).actor());
        assertEquals(7, r.states.get(0).previousStateAgeTicks());

        assertTrue(engine.setState(WorldState.PLENTY, "3", "Admin").ok(), "tier by number");
        assertEquals(3, engine.currentTierNumber());
        assertEquals(TIER3, engine.stateAgeTicks());
        String bountiful = engine.config().state(WorldState.PLENTY).tier(1).orElseThrow().name();
        assertTrue(engine.setState(WorldState.PLENTY, bountiful.toUpperCase(), "Admin").ok(), "tier by display name");
        assertEquals(1, engine.currentTierNumber());
        assertEquals(0, engine.stateAgeTicks(), "tier_1: brand new");
        assertEquals(0, engine.evaluationsHeld());

        WorldEngine.Result same = engine.setState(WorldState.PLENTY, null, "Admin");
        assertFalse(same.ok());
        assertTrue(same.message().contains("/faf state set plenty <tier>"), same.message());
        WorldEngine.Result bad = engine.setState(WorldState.PLENTY, "tier_4", "Admin");
        assertFalse(bad.ok());
        assertTrue(bad.message().contains("tier_1"), bad.message());
        WorldEngine.Result famine = engine.setState(WorldState.FAMINE_2, "tier_2", "Admin");
        assertFalse(famine.ok());
        assertTrue(famine.message().contains("has no tiers"), famine.message());

        WorldEngine.Result off = engine.setState(WorldState.BLIGHT, null, "Admin");
        assertTrue(off.ok());
        assertTrue(String.join(" ", off.notes()).contains("admin override"), off.notes().toString());
    }

    @Test
    void movingWithinAStateMakesItAsOldAsTheTier() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, 13);
        WorldEngine.Result moved = engine.setState(WorldState.BALANCE, "tier_3", "Admin");
        assertTrue(moved.ok());
        assertTrue(moved.message().startsWith("Balance moved to Crossroads (tier_3)"), moved.message());
        assertEquals(3, engine.currentTierNumber());
        assertEquals(TIER3, engine.stateAgeTicks());
        assertEquals(TIER3 / EVAL, engine.evaluationsHeld());
        assertTrue(r.states.isEmpty(), "the same visit goes on");
        assertEquals(Cause.ADMIN_SET, r.tiers.get(0).cause());
        assertEquals("{prefix}At the crossroads.", r.tiers.get(0).message().chat());
        ticks(engine, TIER3);
        assertEquals(1, r.tiers.size(), "no second announcement as the age grows on");

        // Back to tier_2: the tier begins again at its age, and is announced again when tier_3 comes.
        assertTrue(engine.setState(WorldState.BALANCE, "tier_2", "Admin").ok());
        assertEquals(TIER2, engine.stateAgeTicks());
        ticks(engine, TIER3 - TIER2);
        assertEquals(3, r.tiers.size());
        assertEquals(Cause.AGE, r.tiers.get(2).cause());
    }

    @Test
    void nextSetRollAndClear() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 0% }", "{ plenty: 100% }");
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);

        assertFalse(engine.setPending(WorldState.BALANCE, "Admin").ok(), "the next state must differ");
        WorldEngine.Result set = engine.setPending(WorldState.FAMINE_2, "Admin");
        assertTrue(set.ok(), set.message());
        assertTrue(String.join(" ", set.notes()).contains("admin override"));
        assertEquals(Cause.ADMIN_NEXT, r.warnings.get(0).cause());
        assertEquals(WorldState.FAMINE_2, engine.pending().orElseThrow().target);

        assertFalse(engine.rollPending("Admin").ok(), "a roll does not replace a decided change");
        assertFalse(engine.evaluateNow("Admin").ok());

        WorldEngine.Result replaced = engine.setPending(WorldState.FAMINE_1, "Admin");
        assertTrue(String.join(" ", replaced.notes()).contains("Replaced the pending change"));
        assertEquals(2, r.warnings.size());

        assertTrue(engine.clearPending("Admin").ok());
        assertEquals(List.of(WorldState.FAMINE_1), r.cancelled);
        assertTrue(engine.pending().isEmpty());
        assertFalse(engine.clearPending("Admin").ok());
        assertTrue(engine.ticksUntilEvaluation() > 0, "evaluations resume");

        // The roll uses the destination split: only plenty has a share.
        WorldEngine.Result roll = engine.rollPending("Admin");
        assertTrue(roll.ok(), roll.message());
        assertEquals(WorldState.PLENTY, engine.pending().orElseThrow().target);
        assertEquals(Cause.ADMIN_ROLL, r.warnings.get(2).cause());
        ticks(engine, DELAY);
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(1, engine.currentTierNumber(), "a rolled state begins at tier_1");
        assertEquals("admin-roll", engine.snapshot().lastTransitionCause);
    }

    @Test
    void setStateCancelsAPendingChange() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        engine.setPending(WorldState.FAMINE_1, "Admin");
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
        assertTrue(r.evaluation().holds());
        assertEquals("Admin", r.evaluation().actor());
        assertEquals(1, engine.evaluationsHeld());
        assertEquals(1, engine.currentTierNumber(), "holding does not change the tier");
        assertEquals(1, engine.snapshot().evaluationCount);
    }

    // --- config and persistence ----------------------------------------------------------------

    @Test
    void reloadKeepsTheAgeAndKeepsTheWaitInsideTheNewWindow() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, TIER2);
        assertEquals(2, engine.currentTierNumber());

        w.write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }")
                .replaceFirst("evaluation: 1s", "evaluation: { min: 10s, typical: 20s, max: 30s }"));
        WorldEngine.ReloadResult ok = engine.reload();
        assertTrue(ok.ok(), ok.messages().toString());
        assertEquals(2, engine.currentTierNumber());
        assertEquals(TIER2, engine.stateAgeTicks());
        long until = engine.ticksUntilEvaluation();
        assertTrue(until >= 200 && until <= 600, "wait " + until);
        assertEquals(2, r.configApplied);

        w.write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 5% }", "{ blight: 100% }"));
        WorldEngine.ReloadResult bad = engine.reload();
        assertFalse(bad.ok());
        assertTrue(String.join("\n", bad.messages()).contains("balancing.yaml"), bad.messages().toString());
        assertEquals(new Timing(10, 20, 30), engine.currentEvaluationTiming(), "a failed reload changes nothing");
    }

    @Test
    void renamingATierChangesOnlyWhatPlayersSee() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine engine = w.started(1);
        engine.setState(WorldState.BALANCE, "tier_3", "Admin");
        w.write(ConfigLoader.stateFile(WorldState.BALANCE), TestWorld.QUICK_BALANCE.replace("\"Crossroads\"", "\"Old\""));
        assertTrue(engine.reload().ok());
        assertEquals("Old", engine.currentTier().orElseThrow().name());
        assertEquals(TIER3, engine.stateAgeTicks());
        assertEquals(TIER3 / EVAL, engine.evaluationsHeld());
    }

    @Test
    void aReloadThatMovesTheTierAgesMovesTheTierSilently() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, TIER2 - 10);
        assertEquals(1, engine.currentTierNumber());

        w.write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }")
                .replaceFirst("tier_2: 3s, tier_3: 6s", "tier_2: 1s, tier_3: 2s"));
        assertTrue(engine.reload().ok());
        assertEquals(3, engine.currentTierNumber(), "the tier follows the new ages");
        ticks(engine, TIER3);
        assertTrue(r.tiers.isEmpty(), "no announcement: the state did not just grow older");

        w.write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }")
                .replaceFirst("tier_2: 3s, tier_3: 6s", "tier_2: 1h, tier_3: 2h"));
        assertTrue(engine.reload().ok());
        assertEquals(1, engine.currentTierNumber(), "back to tier_1, also silently");
        assertTrue(r.tiers.isEmpty());
        assertEquals(20L * 3_600, engine.nextTierAgeTicks(), "admins can see when the next tier begins");
    }

    @Test
    void aBrokenConfigurationHoldsTheWorldStill() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 100% }", "{ plenty: 100% }")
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
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 50% }", "{ plenty: 100% }");
        WorldEngine engine = w.started(1);
        ticks(engine, 5);
        engine.stop();
        JsonObject saved = JsonParser.parseString(Files.readString(w.store().file())).getAsJsonObject();
        assertTrue(saved.get("pending").isJsonNull(), "nothing is decided before an evaluation");
        for (String key : saved.keySet()) {
            assertFalse(key.contains("seed") || key.contains("rng") || key.contains("next") || key.contains("outcome"), key);
        }
        assertEquals(3, saved.get("format").getAsInt());
        assertEquals(0, saved.get("evaluations_held").getAsInt());
        assertFalse(saved.has("tier"), "the tier is derived from the age, not stored");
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
        assertEquals(1, second.evaluationsHeld(), "the wait drawn before the restart is kept");
    }

    @Test
    void aRestartNeitherRepeatsNorSkipsATier() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r1 = new TestWorld.Recorder();
        WorldEngine first = w.started(1, r1);
        ticks(first, TIER2);
        assertEquals(1, r1.tiers.size());
        first.stop();

        TestWorld.Recorder r2 = new TestWorld.Recorder();
        WorldEngine second = w.started(1, r2);
        assertEquals(2, second.currentTierNumber());
        ticks(second, TIER3 - TIER2 - 1);
        assertTrue(r2.tiers.isEmpty(), "tier_2 is not announced again after the restart");
        second.stop();

        TestWorld.Recorder r3 = new TestWorld.Recorder();
        WorldEngine third = w.started(1, r3);
        ticks(third, 1);
        assertEquals(1, r3.tiers.size(), "tier_3 begins on its tick, even right after a restart");
        assertEquals(3, r3.tiers.get(0).toTier());
    }

    @Test
    void anAdminTierInAYoungWorldIsSavedAndResumed() throws Exception {
        TestWorld w = new TestWorld(root).quick()
                .write(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }")
                        .replaceFirst("tier_2: 3s, tier_3: 6s", "tier_2: 1h, tier_3: 2h"));
        WorldEngine first = w.started(1);
        ticks(first, 5);
        assertTrue(first.setState(WorldState.BALANCE, "tier_3", "Admin").ok());
        assertEquals(20L * 7_200, first.stateAgeTicks(), "older than the world itself: fine");
        first.stop();
        WorldEngine second = w.started(1);
        assertEquals(20L * 7_200, second.stateAgeTicks());
        assertEquals(3, second.currentTierNumber());
    }

    @Test
    void messagesVaryWithoutRepeatingBackToBack() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(3, r);
        MessageVariant last = null;
        for (int i = 0; i < 30; i++) {
            engine.setState(WorldState.FAMINE_1, null, "test");
            engine.setState(WorldState.BALANCE, null, "test");
            MessageVariant v = r.states.get(r.states.size() - 1).tierMessage();
            assertNotNull(v);
            assertNotEquals(last, v, "the same line is never shown twice in a row");
            last = v;
        }
        assertNotNull(engine.pickJoin());
    }

    /** A new world whose settings.yaml cannot be read yet. */
    private TestWorld brokenAtFirstStart() throws Exception {
        return new TestWorld(root).quick().write(ConfigLoader.SETTINGS, "world: { initial-state: drought }\n");
    }

    private static final String STARTS_IN_PLENTY = TestWorld.QUICK_SETTINGS + "world: { initial-state: plenty }\n";

    @Test
    void aNewWorldBeginsInItsInitialStateOnceABrokenConfigurationIsFixed() throws Exception {
        TestWorld w = brokenAtFirstStart();
        TestWorld.Recorder r = new TestWorld.Recorder();
        WorldEngine engine = w.started(1, r);
        ticks(engine, 20 * 30);
        assertFalse(Files.exists(w.store().file()), "the world has not begun, so there is nothing to save");

        assertFalse(engine.reload().ok());
        assertEquals(WorldState.BALANCE, engine.currentState());

        w.write(ConfigLoader.SETTINGS, STARTS_IN_PLENTY);
        assertTrue(engine.reload().ok());
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(0, engine.stateAgeTicks());
        assertEquals(1, engine.currentTierNumber());
        assertEquals("initial", engine.snapshot().lastTransitionCause);
        assertTrue(r.states.isEmpty(), "a beginning is not a change: nothing is announced");
        assertTrue(Files.exists(w.store().file()));

        ticks(engine, 10);
        assertTrue(engine.reload().ok());
        assertEquals(10, engine.stateAgeTicks(), "later reloads leave the world alone");
    }

    @Test
    void aNewWorldBeginsInItsInitialStateWhenItIsFixedBeforeARestart() throws Exception {
        TestWorld w = brokenAtFirstStart();
        WorldEngine first = w.started(1);
        ticks(first, 20 * 30);
        first.stop();
        w.write(ConfigLoader.SETTINGS, STARTS_IN_PLENTY);
        assertEquals(WorldState.PLENTY, w.started(1).currentState());
    }

    @Test
    void whatAnAdminDidBeforeTheConfigurationWasFixedIsKept() throws Exception {
        TestWorld w = brokenAtFirstStart();
        WorldEngine engine = w.started(1);
        assertTrue(engine.setState(WorldState.FAMINE_2, null, "Admin").ok());
        assertTrue(Files.exists(w.store().file()));
        w.write(ConfigLoader.SETTINGS, STARTS_IN_PLENTY);
        assertTrue(engine.reload().ok());
        assertEquals(WorldState.FAMINE_2, engine.currentState());

        // The same for a change that is only decided, not made yet, and for a tier.
        for (String action : List.of("pending", "tier")) {
            TestWorld other = new TestWorld(root.resolve(action)).quick()
                    .write(ConfigLoader.SETTINGS, "world: { initial-state: drought }\n");
            WorldEngine e = other.started(1);
            assertTrue((action.equals("tier") ? e.setState(WorldState.BALANCE, "tier_2", "Admin")
                    : e.setPending(WorldState.FAMINE_1, "Admin")).ok());
            other.write(ConfigLoader.SETTINGS, STARTS_IN_PLENTY);
            assertTrue(e.reload().ok());
            assertEquals(WorldState.BALANCE, e.currentState(), action);
            assertEquals(action.equals("pending"), e.pending().isPresent());
        }
    }

    @Test
    void aSavedWorldIsNotRestartedByAConfigurationThatWasBroken() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine first = w.started(1);
        first.setState(WorldState.FAMINE_3, null, "Admin");
        first.stop();
        w.write(ConfigLoader.SETTINGS, "world: { initial-state: drought }\n");
        WorldEngine second = w.started(1);
        assertTrue(second.usingFallbackConfig());
        w.write(ConfigLoader.SETTINGS, STARTS_IN_PLENTY);
        assertTrue(second.reload().ok());
        assertEquals(WorldState.FAMINE_3, second.currentState());
    }

    @Test
    void freshWorldsStartInTheConfiguredState() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.SETTINGS, "world: { initial-state: plenty }\n");
        WorldEngine engine = w.started(1);
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(1, engine.currentTierNumber());
        assertEquals("initial", engine.snapshot().lastTransitionCause);
    }
}
