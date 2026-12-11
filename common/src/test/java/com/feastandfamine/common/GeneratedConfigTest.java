package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GeneratedConfigTest {

    static String config(String states) {
        return """
                {"schema_version": 2,
                 "generator": {"name": "config_generator.py", "version": "t", "generated_at": "now"},
                 "scheduler": {"roll_interval_seconds": 60, "initial_state": "balance", "famine_stage_count": 3},
                 "states": {%s}}
                """.formatted(states);
    }

    @Test
    void documentedExampleIsValid() throws Exception {
        GeneratedConfig g = GeneratedConfig.load(Path.of("..", "docs", "generated_config.example.json"));
        assertEquals(1800, g.rollIntervalSeconds());
        assertEquals(36_000, g.rollIntervalTicks());
        assertEquals(WorldState.BALANCE, g.initialState());
        assertEquals(6, g.progression().size());
        assertTrue(g.warnings().isEmpty(), g.warnings().toString());
        assertEquals(64, g.sha256().length());
    }

        @Test
        void configuredTwoStageGraphMakesFamineTwoTerminal() throws Exception {
                GeneratedConfig g = GeneratedConfig.parse("""
                                {"schema_version": 2,
                                 "scheduler": {"roll_interval_seconds": 300, "initial_state": "balance", "famine_stage_count": 2},
                                 "states": {
                                   "balance": {"progression": [{"from_roll": 0, "transitions": {"famine_1": 0.1}}]},
                                   "famine_2": {"progression": [{"from_roll": 0, "transitions": {"blight": 0.2}}]}
                                 }}
                                """);

                assertEquals(2, g.famineStageCount());
                assertEquals(List.of(WorldState.PLENTY, WorldState.BALANCE, WorldState.FAMINE_1,
                                WorldState.FAMINE_2, WorldState.BLIGHT), g.activeStates());
                assertEquals(0.2, g.stepFor(WorldState.FAMINE_2, 0).transitions().get(WorldState.BLIGHT));
        }

        @Test
        void optimizerOutputIsValidWhenProvided() throws Exception {
                String generatedConfig = System.getProperty("faf.generatedConfig");
                Assumptions.assumeTrue(generatedConfig != null && !generatedConfig.isBlank());

                GeneratedConfig g = GeneratedConfig.load(Path.of(generatedConfig));
                assertEquals(6, g.progression().size());
                assertTrue(g.warnings().isEmpty(), g.warnings().toString());
        }

    @Test
    void stepLookupUsesTheLatestStepReached() throws Exception {
        GeneratedConfig g = GeneratedConfig.parse(config("""
                "balance": {"progression": [
                  {"from_roll": 0, "transitions": {"famine_1": 0.1}},
                  {"from_roll": 3, "transitions": {"famine_1": 0.2, "plenty": 0.1}},
                  {"from_roll": 10, "transitions": {"famine_1": 0.5}}]}
                """));
        assertEquals(0, g.stepFor(WorldState.BALANCE, 0).fromRoll());
        assertEquals(0, g.stepFor(WorldState.BALANCE, 2).fromRoll());
        assertEquals(3, g.stepFor(WorldState.BALANCE, 3).fromRoll());
        assertEquals(3, g.stepFor(WorldState.BALANCE, 9).fromRoll());
        assertEquals(10, g.stepFor(WorldState.BALANCE, 1_000).fromRoll());
        assertNull(g.stepFor(WorldState.PLENTY, 0));
        // values are taken verbatim, in canonical state order
        assertEquals(List.of(WorldState.PLENTY, WorldState.FAMINE_1), List.copyOf(g.stepFor(WorldState.BALANCE, 3).transitions().keySet()));
        assertEquals(Map.of(WorldState.PLENTY, 0.1, WorldState.FAMINE_1, 0.2), g.stepFor(WorldState.BALANCE, 3).transitions());
        assertEquals(5, g.warnings().size(), "missing states are reported");
    }

    @Test
    void rejectsTransitionsOutsideTheValidGraph() {
        ConfigException e = assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"famine_3": 0.1}}]},
                "plenty": {"progression": [{"from_roll": 0, "transitions": {"famine_1": 0.1}}]}
                """)));
        assertEquals(2, e.problems().size(), e.problems().toString());
        assertTrue(e.getMessage().contains("balance cannot transition to famine_3"));
        assertTrue(e.getMessage().contains("plenty cannot transition to famine_1"));
    }

    @Test
    void rejectsInvalidProbabilities() {
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"plenty": 0.6, "famine_1": 0.5}}]}""")));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"plenty": -0.1}}]}""")));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"plenty": "0.1"}}]}""")));
        // exactly 1 is allowed (forced transition)
        assertDoesNotThrow(() -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"plenty": 0.3, "famine_1": 0.7}}]}""")));
    }

    @Test
    void rejectsBadStructure() {
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse("not json"));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse("[]"));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("").replace("\"schema_version\": 2", "\"schema_version\": 1")));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("").replace("60", "0")));
        String inactiveInitialState = config("")
                .replace("\"initial_state\": \"balance\"", "\"initial_state\": \"famine_3\"")
                .replace("\"famine_stage_count\": 3", "\"famine_stage_count\": 2");
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(inactiveInitialState));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("\"drought\": {\"progression\": []}")));
        // steps must start at 0 and increase
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 2, "transitions": {}}]}""")));
        assertThrows(ConfigException.class, () -> GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {}}, {"from_roll": 0, "transitions": {}}]}""")));
    }

    @Test
    void ignoresUnknownKeysForForwardCompatibility() throws Exception {
        GeneratedConfig g = GeneratedConfig.parse(config("""
                "balance": {"progression": [{"from_roll": 0, "transitions": {"plenty": 0.1}, "weight_debug": 3}], "notes": "x"}
                """).replace("\"states\"", "\"future_section\": {\"a\": 1}, \"states\""));
        assertEquals(0.1, g.stepFor(WorldState.BALANCE, 0).transitions().get(WorldState.PLENTY));
    }
}
