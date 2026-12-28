package com.feastandfamine.common;

import com.feastandfamine.common.balance.BalanceSolver;
import com.feastandfamine.common.balance.BalanceTargets;
import com.feastandfamine.common.balance.WorldForecast;
import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

/** The balancing maths: against the Python generator it replaced, and against the mod's own loop. */
class BalanceSolverTest {

    /**
     * balancing-golden.json holds 30 target sets and what the Python generator of 1.0-dev.8 made of them: the
     * shipped targets, edge cases and random ones.
     */
    @TestFactory
    List<DynamicTest> solvesLikeTheGeneratorItReplaced() {
        JsonArray cases = JsonParser.parseReader(new InputStreamReader(
                BalanceSolverTest.class.getResourceAsStream("/balancing-golden.json"), StandardCharsets.UTF_8)).getAsJsonArray();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonElement e : cases) {
            JsonObject c = e.getAsJsonObject();
            tests.add(DynamicTest.dynamicTest(c.get("name").getAsString(), () -> compare(c)));
        }
        assertEquals(30, tests.size());
        return tests;
    }

    private static void compare(JsonObject c) {
        Timing warning = c.get("warning").isJsonNull() ? null : timing(c.getAsJsonArray("warning"));
        Map<WorldState, BalanceTargets.StateTarget> states = new EnumMap<>(WorldState.class);
        for (WorldState s : WorldState.values()) {
            JsonObject t = c.getAsJsonObject("states").getAsJsonObject(s.id());
            states.put(s, new BalanceTargets.StateTarget(t.get("duration").getAsDouble(), timing(t.getAsJsonArray("evaluation")),
                    t.get("memory").getAsDouble()));
        }
        double[] weights = doubles(c.getAsJsonArray("worsenWeight"));
        BalanceTargets targets = new BalanceTargets(states, c.get("balanceToPlenty").getAsDouble(), c.get("blightsPerDay").getAsDouble(),
                Map.of(WorldState.FAMINE_1, weights[0], WorldState.FAMINE_2, weights[1], WorldState.FAMINE_3, weights[2]),
                doubles(c.getAsJsonArray("tierTime")));

        BalanceSolver.Solution solution = BalanceSolver.solve(targets, warning);
        assertEquals(c.get("notes").getAsInt(), solution.notes().size(), solution.notes().toString());
        for (WorldState s : WorldState.values()) {
            JsonObject want = c.getAsJsonObject("expected").getAsJsonObject(s.id());
            Balancing got = solution.balancing().get(s);
            assertEquals(want.get("start").getAsDouble(), got.start(), 1e-9, s + " start");
            assertEquals(want.get("rise").getAsDouble(), got.rise(), 1e-9, s + " rise");
            assertEquals(want.get("max").getAsDouble(), got.max(), 1e-9, s + " max");
            for (Map.Entry<String, JsonElement> to : want.getAsJsonObject("to").entrySet()) {
                assertEquals(to.getValue().getAsDouble(), got.to().get(WorldState.parse(to.getKey()).orElseThrow()), 1e-9, s + " to " + to.getKey());
            }
            if (s.hasTiers()) {
                double[] ages = doubles(want.getAsJsonArray("tiers"));
                assertEquals(ages[0], got.tiers().tier2Seconds(), 1e-9, s + " tier_2");
                assertEquals(ages[1], got.tiers().tier3Seconds(), 1e-9, s + " tier_3");
            } else {
                assertNull(got.tiers());
            }
        }

        JsonObject world = c.getAsJsonObject("world");
        WorldForecast forecast = WorldForecast.of(solution.balancing(), warning);
        assertEquals(world.get("blightsPerDay").getAsDouble(), forecast.blightsPerDay(), 1e-9);
        assertEquals(world.get("reachesBlight").getAsDouble(), forecast.famineToBlight(), 1e-9);
        assertEquals(world.get("tierChanges").getAsDouble(), forecast.tierChangesPerDay(), 1e-6);
        for (WorldState s : WorldState.values()) {
            assertEquals(world.getAsJsonObject("time").get(s.id()).getAsDouble(), forecast.states().get(s).timeShare(), 1e-9, s + " time");
            assertEquals(world.getAsJsonObject("durations").get(s.id()).getAsDouble(), forecast.states().get(s).visitSeconds(), 1e-6, s + " visit");
            if (s.hasTiers()) {
                assertArrayEquals(doubles(world.getAsJsonObject("tierTime").getAsJsonArray(s.id())), forecast.states().get(s).tierShares(), 1e-6);
            }
        }
    }

    private static Timing timing(JsonArray a) {
        return new Timing(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
    }

    private static double[] doubles(JsonArray a) {
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsDouble();
        return out;
    }

    static String shipped() throws Exception {
        try (var in = ConfigLoader.class.getResourceAsStream("/autogen/balancing.yaml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static FafConfig parse(String balancing) throws ConfigException {
        return ConfigLoader.parse(Map.of(ConfigLoader.BALANCING, balancing));
    }

    /** The exact averages agree with a simulation of the engine's own rule. */
    @Test
    void theForecastMatchesTheWorldsOwnRule() throws Exception {
        FafConfig config = parse(shipped());
        WorldForecast forecast = config.forecast();
        SplittableRandom random = new SplittableRandom(7);
        for (WorldState s : WorldState.values()) {
            Balancing b = config.balancing(s);
            int visits = 20_000;
            double total = 0;
            double[] tiers = new double[3];
            for (int i = 0; i < visits; i++) {
                double age = 0;
                for (int held = 0; ; held++) {
                    age += b.evaluation().sampleSeconds(random);
                    if (random.nextDouble() < b.chance(held)) break;
                }
                age += config.settings().warningDelay().sampleSeconds(random);
                total += age;
                if (b.tiers() != null) {
                    double t2 = b.tiers().tier2Seconds(), t3 = b.tiers().tier3Seconds();
                    tiers[0] += Math.min(age, t2);
                    tiers[1] += Math.max(0, Math.min(age, t3) - t2);
                    tiers[2] += Math.max(0, age - t3);
                }
            }
            assertEquals(1, total / visits / forecast.states().get(s).visitSeconds(), 0.02, s.id());
            if (b.tiers() != null) {
                for (int i = 0; i < 3; i++) {
                    assertEquals(tiers[i] / total, forecast.states().get(s).tierShares()[i], 0.01, s + " tier " + (i + 1));
                    assertEquals(1 / 3.0, forecast.states().get(s).tierShares()[i], 0.01, "even thirds by default");
                }
            }
        }
    }

    @Test
    void theShippedTargetsAreMet() throws Exception {
        FafConfig config = parse(shipped());
        assertTrue(config.balancingFromTargets());
        WorldForecast f = config.forecast();
        assertEquals(0.5, f.blightsPerDay(), 0.01);
        assertEquals(3 * 3_600, f.states().get(WorldState.BALANCE).visitSeconds(), 200);
        assertEquals(0.4, config.balancing(WorldState.BALANCE).to().get(WorldState.PLENTY), 1e-9);
        double time = 0;
        for (var s : f.states().values()) time += s.timeShare();
        assertEquals(1, time, 1e-9);
    }

    @Test
    void exactChancesAreUsedAsWritten() throws Exception {
        FafConfig config = parse(TestWorld.quickBalancing("{ start: 12.3%, rise: 1.7%, max: 55% }", "{ plenty: 31%, famine_1: 69% }"));
        assertFalse(config.balancingFromTargets());
        assertEquals(0.123, config.balancing(WorldState.BALANCE).start(), 1e-12);
        WorldForecast f = config.forecast();
        assertTrue(f.endless().contains(WorldState.BLIGHT) && !f.endless().contains(WorldState.BALANCE), f.endless().toString());
        assertTrue(Double.isNaN(f.blightsPerDay()));
    }

    @Test
    void unreachableTargetsWarnAndUseTheClosest() throws Exception {
        FafConfig config = parse(shipped().replace("blights-per-day: 0.5", "blights-per-day: 40"));
        String warnings = String.join("\n", config.warnings());
        assertTrue(warnings.contains("balancing.yaml: blights-per-day 40 cannot be reached"), warnings);
        assertEquals(1, config.balancing(WorldState.FAMINE_3).to().get(WorldState.BLIGHT), 1e-9);
        FafConfig never = parse(shipped().replace("blights-per-day: 0.5", "blights-per-day: 0"));
        assertEquals(0, never.forecast().blightsPerDay(), 1e-9);
    }

    @Test
    void targetMistakesNameTheirKeys() throws Exception {
        String text = shipped().replace("balance-to-plenty: 40%", "balance-to-plenty: 0.4")
                .replace("average-duration: 45m,", "average-duration: 20s,")
                .replace("memory: 2 }", "memory: 0.5 }")
                .replace("average-duration: 3h, ", "change: { start: 5% }, ")
                .replace("tier-time: { tier_1: 1,", "tier-time: { tier_9: 1,")
                .replace("worsen-weight: { famine_1: 1,", "worsen-weight: { plenty: 1,")
                + "plenty: { evaluation: 20m }\n";
        ConfigException e = assertThrows(ConfigException.class, () -> parse(text));
        String p = String.join("\n", e.problems());
        for (String expected : List.of("balancing.yaml: balance-to-plenty must be a percentage", "states.famine_3.average-duration must be at least 1m",
                "states.blight.memory must be a number from 1", "states.balance.average-duration is required",
                "states.balance.change is worked out from the targets", "tier-time.tier_9 is not a tier",
                "worsen-weight.plenty is not a famine", "plenty belongs under states:")) {
            assertTrue(p.contains(expected), expected + "\n" + p);
        }
    }

    /** Players would feel a pause: solving runs on the server thread at /faf reload. */
    @Test
    void awkwardTargetsAreStillSolvedQuickly() throws Exception {
        parse(shipped());
        String slow = shipped().replaceAll("evaluation: \\{[^}]*}", "evaluation: 1s");
        long start = System.nanoTime();
        FafConfig config = parse(slow);
        config.forecast();
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms < 3_000, ms + " ms");
        assertTrue(String.join("\n", config.warnings()).contains("too many evaluations"), config.warnings().toString());
    }
}
