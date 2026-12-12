package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.StateMessages;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {

    @TempDir Path root;

    static String all(List<String> lines) {
        return String.join("\n", lines);
    }

    static ConfigException fails(Map<String, String> files) {
        return assertThrows(ConfigException.class, () -> ConfigLoader.parse(files));
    }

    /** A minimal valid state file with the given phases block. */
    static String state(String phases) {
        return "evaluation: 20m\nphases:\n" + phases;
    }

    // --- the shipped templates -----------------------------------------------------------------

    @Test
    void shippedTemplatesLoadWithoutProblemsOrWarnings() throws Exception {
        TestWorld w = new TestWorld(root);
        for (String file : ConfigLoader.files()) assertTrue(Files.exists(w.config.resolve(file)), file + " was not seeded");

        FafConfig config = ConfigLoader.load(w.config);
        // The template ships with webhooks disabled; nothing should need the owner's attention.
        assertEquals(List.of(), config.warnings(), all(config.warnings()));
        assertEquals(WorldState.BALANCE, config.settings().initialState());
        assertTrue(config.settings().evaluationsEnabled());
        assertTrue(config.settings().warningsEnabled());
        assertFalse(config.webhooks().enabled());
        assertTrue(config.prefix().contains("Feast"), config.prefix());

        for (WorldState s : WorldState.values()) {
            StateDefinition def = config.state(s);
            assertTrue(def.phases().size() >= 3, s + " has " + def.phases().size() + " phases");
            assertTrue(def.phases().get(def.lastPhaseIndex()).leaveChance() > 0, s + ": the final phase must be able to leave");
            assertTrue(def.evaluation().maxSeconds() > def.evaluation().minSeconds(), s + ": waits should vary");
            StateMessages m = config.messages(s);
            assertFalse(m.arrival().isEmpty(), s + " arrival");
            assertFalse(m.join().isEmpty(), s + " join");
            assertFalse(m.warnings().isEmpty(), s + " warning messages");
            for (var phase : def.phases()) {
                if (!phase.silent()) assertTrue(m.phase(phase.id()).size() >= 2, s + "/" + phase.id() + " needs variety");
            }
        }
    }

    /** Players are never shown chances or counters, and famine never promises its own outcome. */
    @Test
    void shippedMessagesKeepTheWorldUncertain() throws Exception {
        TestWorld w = new TestWorld(root);
        FafConfig config = ConfigLoader.load(w.config);
        for (WorldState s : WorldState.values()) {
            StateMessages m = config.messages(s);
            List<MessageVariant> everything = new java.util.ArrayList<>();
            everything.addAll(m.arrival());
            everything.addAll(m.join());
            everything.addAll(m.warnings());
            m.phases().values().forEach(everything::addAll);
            for (MessageVariant v : everything) {
                String text = (v.chat() + " " + v.actionbar() + " " + v.title() + " " + v.subtitle()).toLowerCase();
                // Prose may say "thunder rolls"; what must never appear is a number of the machine.
                assertFalse(text.matches(".*\\d+(\\.\\d+)?\\s*%.*"), s + ": " + text);
                assertFalse(text.matches(".*\\b(probability|evaluations?|roll #?\\d+|rolls? left|next roll)\\b.*"), s + ": " + text);
                if (s.isFamine()) {
                    assertFalse(text.matches(".*\\b(inevitabl\\w*|doomed|certain(ly)?|will (surely )?(fall|worsen|collapse))\\b.*"),
                            s + " promises its outcome: " + text);
                }
            }
            for (String w2 : List.of("{state}", "{phase}")) {
                assertTrue(m.join().stream().anyMatch(v -> (v.chat() + v.actionbar()).contains(w2)), s + " join shows " + w2);
            }
        }
    }

    // --- settings ------------------------------------------------------------------------------

    @Test
    void settingsParseAndWarnAboutUnknownKeys() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.SETTINGS, """
                world: { initial-state: famine_2, evaluations: false }
                transition-warnings: { enabled: false, delay: { min: 10s, typical: 20s, max: 1m } }
                permissions: { state-set: 4, flying: 1 }
                bossbar: { progress: full }
                player-defaults: { actionbar: false }
                colour: blue
                """));
        assertEquals(WorldState.FAMINE_2, c.settings().initialState());
        assertFalse(c.settings().evaluationsEnabled());
        assertFalse(c.settings().warningsEnabled());
        assertEquals(new Timing(10, 20, 60), c.settings().warningDelay());
        assertEquals(4, c.settings().permissionLevel("state-set"));
        assertEquals(2, c.settings().permissionLevel("state-next"));
        assertFalse(c.settings().bossbar().showsPhase());
        assertFalse(c.settings().playerDefaults().actionbar());
        assertTrue(c.settings().playerDefaults().joinMessages());
        String warnings = all(c.warnings());
        assertTrue(warnings.contains("colour is not a known setting"), warnings);
        assertTrue(warnings.contains("permissions.flying"), warnings);
    }

    @Test
    void settingsErrorsNameTheirFileAndPath() {
        ConfigException e = fails(Map.of(ConfigLoader.SETTINGS, """
                world: { initial-state: drought }
                transition-warnings: { delay: { min: 1m, typical: 30s, max: 2m } }
                persistence: { autosave-seconds: 1 }
                """));
        String p = all(e.problems());
        assertTrue(p.contains("settings.yaml: world.initial-state is not a state"), p);
        assertTrue(p.contains("transition-warnings.delay must have min <= typical <= max"), p);
        assertTrue(p.contains("persistence.autosave-seconds"), p);
    }

    // --- states --------------------------------------------------------------------------------

    @Test
    void phasesAreFirstClassAndUnlimited() throws Exception {
        StringBuilder phases = new StringBuilder();
        for (int i = 0; i < 12; i++) phases.append("  - id: p").append(i).append("\n    chances: { famine_1: 1% }\n");
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.stateFile(WorldState.BALANCE), state(phases.toString())
                + "  - id: last-word\n    name: \"Last Word\"\n    chances: { plenty: 10%, famine_1: 12.5% }\n"
                + "    evaluation: { min: 1m, typical: 2m, max: 4m }\n    silent: true\n    repeat: true\n"));
        StateDefinition b = c.state(WorldState.BALANCE);
        assertEquals(13, b.phases().size());
        assertEquals(12, b.lastPhaseIndex());
        assertEquals("P3", b.phase(3).name(), "names default to the id in title case");
        assertEquals(new Timing(1_200, 1_200, 1_200), b.evaluationTiming(0));
        assertEquals(new Timing(60, 120, 240), b.evaluationTiming(12), "a phase may override the timing");
        assertEquals(0.225, b.phase(12).leaveChance(), 1e-12);
        assertTrue(b.phase(12).silent());
        assertTrue(b.phase(12).repeat());
        assertEquals(b.phase(12), b.phase(99), "an out-of-range index is the final phase");

        assertEquals(Optional.of(12), b.findPhase("last-word"));
        assertEquals(Optional.of(12), b.findPhase("Last Word"));
        assertEquals(Optional.of(12), b.findPhase("LAST_WORD"));
        assertEquals(Optional.of(12), b.findPhase("12"));
        assertEquals(Optional.of(0), b.findPhase("0"));
        assertEquals(Optional.empty(), b.findPhase("13"));
        assertEquals(Optional.empty(), b.findPhase("nowhere"));
    }

    @Test
    void stateErrorsAreSpecific() {
        Map<String, String> files = new HashMap<>();
        files.put(ConfigLoader.stateFile(WorldState.BALANCE), state("""
                  - id: settled
                    chances: { blight: 5% }
                  - id: settled
                  - id: Bad Id
                  - id: crowded
                    chances: { plenty: 60%, famine_1: 50% }
                  - id: bare
                    chances: { plenty: 5 }
                  - id: timed
                    evaluation: { min: 0s, typical: 1m, max: 2m }
                """));
        files.put(ConfigLoader.stateFile(WorldState.PLENTY), "phases:\n  - id: only\n");
        files.put(ConfigLoader.stateFile(WorldState.FAMINE_1), "evaluation: 10m\n");
        files.put(ConfigLoader.stateFile(WorldState.FAMINE_2), "evaluation: 10\nphases: []\n");
        String p = all(fails(files).problems());
        assertTrue(p.contains("states/balance.yaml: phases[0].chances.blight is not allowed: Balance cannot change to Blight "
                + "(it can change to"), p);
        assertTrue(p.contains("phases[1].id is used by another phase of this state: settled"), p);
        assertTrue(p.contains("phases[2].id must be 1-32 lowercase letters"), p);
        assertTrue(p.contains("phases[3].chances add up to 110%"), p);
        assertTrue(p.contains("phases[4].chances.plenty must be a percentage"), p);
        assertTrue(p.contains("phases[5].evaluation.min must be at least 1s"), p);
        assertTrue(p.contains("states/plenty.yaml: evaluation is required"), p);
        assertTrue(p.contains("states/famine_1.yaml: phases is required"), p);
        assertTrue(p.contains("states/famine_2.yaml: evaluation"), p);
        assertTrue(p.contains("states/famine_2.yaml: phases must contain at least one phase"), p);
    }

    @Test
    void stuckStatesAreWarnedAbout() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(
                ConfigLoader.stateFile(WorldState.BALANCE), state("  - id: a\n  - id: b\n"),
                ConfigLoader.stateFile(WorldState.PLENTY), state("  - id: a\n    chances: { balance: 5% }\n  - id: b\n")));
        String w = all(c.warnings());
        assertTrue(w.contains("states/balance.yaml: no phase has a chance to change"), w);
        assertTrue(w.contains("states/plenty.yaml: the final phase (b) has no chance to change"), w);
    }

    // --- messages ------------------------------------------------------------------------------

    @Test
    void messagesSupportVariantsChannelsAndPerDestinationWarnings() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(
                ConfigLoader.stateFile(WorldState.BALANCE), state("  - id: one\n    chances: { famine_1: 5% }\n  - id: quiet\n    silent: true\n"),
                ConfigLoader.messagesFile(WorldState.BALANCE), """
                        arrival:
                          - { chat: "{prefix}Back.", title: "&aBalance", subtitle: "calm", sound: { id: "minecraft:block.note_block.chime", pitch: 1.5 } }
                          - "{prefix}Back again."
                        join: "{prefix}Hello"
                        phases:
                          one: ["a", "b", { actionbar: "c" }]
                        warning:
                          messages: "{prefix}Change."
                          sound: { id: "minecraft:block.bell.resonate" }
                          toward:
                            famine_1: "{prefix}Lean times ahead."
                        """));
        StateMessages m = c.messages(WorldState.BALANCE);
        assertEquals(2, m.arrival().size());
        assertEquals("&aBalance", m.arrival().get(0).title());
        assertEquals(1.5f, m.arrival().get(0).sound().pitch());
        assertEquals("{prefix}Back again.", m.arrival().get(1).chat());
        assertEquals(3, m.phase("one").size());
        assertEquals("c", m.phase("one").get(2).actionbar());
        assertEquals(List.of(), m.phase("quiet"));
        assertEquals("{prefix}Lean times ahead.", m.warningsFor(WorldState.FAMINE_1).get(0).chat());
        assertEquals("{prefix}Change.", m.warningsFor(WorldState.PLENTY).get(0).chat(), "other destinations use the general warnings");
        assertEquals("minecraft:block.bell.resonate", m.warningSound().id());
        assertFalse(all(c.warnings()).contains("phases.quiet has no messages"), "a silent phase needs no messages");
    }

    @Test
    void messageErrorsAreSpecific() {
        ConfigException e = fails(Map.of(
                ConfigLoader.stateFile(WorldState.BALANCE), state("  - id: one\n    chances: { famine_1: 5% }\n"),
                ConfigLoader.messagesFile(WorldState.BALANCE), """
                        phases:
                          two: "nope"
                          one: { chat: "x", shout: "y" }
                        warning:
                          toward: { drought: "z" }
                        arrival: [ 5 ]
                        """));
        String p = all(e.problems());
        assertTrue(p.contains("messages/balance.yaml: phases.two is not a phase of Balance (phases: one)"), p);
        assertTrue(p.contains("phases.one.shout is not a message channel"), p);
        assertTrue(p.contains("warning.toward.drought is not a state"), p);
        assertTrue(p.contains("arrival[0] must be text or a mapping"), p);
    }

    @Test
    void unquotedBracesGiveAHelpfulYamlError() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.messagesFile(WorldState.PLENTY), "arrival: {prefix} Plenty!\n");
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(all(e.problems()).contains("messages/plenty.yaml: is not valid YAML (text that starts with { or & must be in \"quotes\")"),
                all(e.problems()));
    }

    // --- folder handling -----------------------------------------------------------------------

    @Test
    void missingFilesAndLegacyFilesAreWarnings() throws Exception {
        TestWorld w = new TestWorld(root);
        Files.delete(w.config.resolve(ConfigLoader.messagesFile(WorldState.BLIGHT)));
        Files.writeString(w.config.resolve("config.yaml"), "states: {}\n");
        FafConfig c = ConfigLoader.load(w.config);
        String warnings = all(c.warnings());
        assertTrue(warnings.contains("messages/blight.yaml is missing"), warnings);
        assertTrue(warnings.contains("config.yaml is from Feast and Famine 1.x"), warnings);
        assertEquals(List.of(), c.messages(WorldState.BLIGHT).arrival());
    }

    @Test
    void seedingNeverOverwrites() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.SETTINGS, "debug: true\n");
        Files.delete(w.config.resolve(ConfigLoader.WEBHOOKS));
        assertEquals(List.of(ConfigLoader.WEBHOOKS), ConfigLoader.seed(w.config, null));
        assertEquals("debug: true\n", Files.readString(w.config.resolve(ConfigLoader.SETTINGS)));
    }

    @Test
    void webhookEndpointsNeedAUrlAndARealToken() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.WEBHOOKS, """
                enabled: true
                server-id: smp
                endpoints:
                  - { url: "http://127.0.0.1:8000/webhook", token: "CHANGE_ME" }
                  - { url: "not a url", token: "x" }
                  - { url: "https://bot.example/webhook", token: "secret", events: [FAF_STATE_CHANGED] }
                """));
        assertEquals(1, c.webhooks().endpoints().size());
        assertTrue(c.webhooks().endpoints().get(0).accepts("faf_state_changed"));
        assertFalse(c.webhooks().endpoints().get(0).accepts("faf_phase_changed"));
        String w = all(c.warnings());
        assertTrue(w.contains("endpoints[0].token is not set"), w);
        assertTrue(w.contains("endpoints[1].url is not an http(s) URL"), w);
    }

    @Test
    void defaultsAreNeutral() {
        FafConfig c = ConfigLoader.defaults();
        for (WorldState s : WorldState.values()) {
            assertEquals(0, c.state(s).phase(0).leaveChance(), 1e-12);
            assertEquals(1.0, c.state(s).effects().exhaustionMultiplier());
        }
    }
}
