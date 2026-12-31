package com.feastandfamine.common;

import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

    // --- the shipped templates -----------------------------------------------------------------

    @Test
    void shippedTemplatesLoadWithoutProblemsOrWarnings() throws Exception {
        TestWorld w = new TestWorld(root);
                FafConfig config = ConfigLoader.load(w.config);
        // The template ships with webhooks disabled; nothing should need the owner's attention.
        assertEquals(List.of(), config.warnings(), all(config.warnings()));
        assertEquals(WorldState.BALANCE, config.settings().initialState());
        assertTrue(config.settings().evaluationsEnabled());
        assertTrue(config.settings().warningsEnabled());
        assertFalse(config.webhooks().enabled());
        assertTrue(config.prefix().contains("Feast"), config.prefix());

        for (WorldState s : WorldState.values()) {
            Balancing b = config.balancing(s);
            assertTrue(b.start() > 0, s + " must be able to change");
            assertTrue(b.max() >= b.start(), s + ": max below start");
            assertTrue(b.evaluation().maxSeconds() > b.evaluation().minSeconds(), s + ": waits should vary");
            assertEquals(1.0, b.to().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-6, s + " split");

            assertEquals(s.hasTiers(), b.tiers() != null, s + " tier ages");
            if (b.tiers() != null) {
                // Tiers split a visit by age, well after the first evaluations (round 3 spent 78% in tier_3).
                assertTrue(b.tiers().tier2Seconds() > 1.25 * b.evaluation().meanSeconds(), s + ": tier_2 comes too soon");
                assertTrue(b.tiers().tier3Seconds() > 3 * b.evaluation().meanSeconds(), s + ": tier_3 comes too soon");
            }

            StateDefinition def = config.state(s);
            assertEquals(s.hasTiers() ? 3 : 0, def.tiers().size(), s + " tiers");
            assertFalse(def.arrival().isEmpty(), s + " arrival");
            assertFalse(def.join().isEmpty(), s + " join");
            assertFalse(def.warnings().isEmpty(), s + " warning messages");
            for (Tier t : def.tiers()) {
                if (t.number() > 1) assertTrue(t.messages().size() >= 2, s + "/" + t.id() + " needs variety");
            }
        }
        // Memory: every state grows more likely to change the longer it lasts.
        for (WorldState s : WorldState.values()) {
            Balancing b = config.balancing(s);
            assertTrue(b.rise() > 0 && b.max() > b.start(), s + " has no memory");
        }
    }

    /** Players are never shown chances or counters, and famine never promises its own outcome. */
    @Test
    void shippedMessagesKeepTheWorldUncertain() throws Exception {
        TestWorld w = new TestWorld(root);
        FafConfig config = ConfigLoader.load(w.config);
        for (WorldState s : WorldState.values()) {
            StateDefinition def = config.state(s);
            List<MessageVariant> everything = new ArrayList<>();
            everything.addAll(def.arrival());
            everything.addAll(def.join());
            everything.addAll(def.warnings());
            def.warningsToward().values().forEach(everything::addAll);
            def.tiers().forEach(t -> everything.addAll(t.messages()));
            for (MessageVariant v : everything) {
                String text = (v.chat() + " " + v.actionbar() + " " + v.title() + " " + v.subtitle()).toLowerCase();
                // Prose may say "thunder rolls"; what must never appear is a number of the machine.
                assertFalse(text.matches(".*\\d+(\\.\\d+)?\\s*%.*"), s + ": " + text);
                assertFalse(text.matches(".*\\b(probability|chance of|evaluations?|roll #?\\d+|rolls? left|next roll|tier_\\d)\\b.*"), s + ": " + text);
                if (s.isFamine()) {
                    assertFalse(text.matches(".*\\b(inevitabl\\w*|doomed|certain(ly)?|will (surely )?(fall|worsen|collapse|recover|end))\\b.*"),
                            s + " promises its outcome: " + text);
                }
            }
            assertTrue(def.join().stream().anyMatch(v -> (v.chat() + v.actionbar()).contains("{state}")), s + " join shows {state}");
            if (s.hasTiers()) {
                assertTrue(def.join().stream().anyMatch(v -> v.chat().contains("{tier")), s + " join shows the tier");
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
                display: { prefix: "[F] " }
                player-defaults: { actionbar: false }
                colour: blue
                """));
        assertEquals(WorldState.FAMINE_2, c.settings().initialState());
        assertFalse(c.settings().evaluationsEnabled());
        assertFalse(c.settings().warningsEnabled());
        assertEquals(new Timing(10, 20, 60), c.settings().warningDelay());
        assertEquals(4, c.settings().permissionLevel("state-set"));
        assertEquals(2, c.settings().permissionLevel("state-next"));
        assertFalse(c.settings().bossbar().showsProgression());
        assertEquals("[F] ", c.prefix());
        assertFalse(c.settings().playerDefaults().actionbar());
        assertTrue(c.settings().playerDefaults().joinMessages());
        String warnings = all(c.warnings());
        assertTrue(warnings.contains("colour is not a known setting"), warnings);
        assertTrue(warnings.contains("permissions.flying"), warnings);
    }

    @Test
    void theOldBossbarPhaseSettingStillWorks() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.SETTINGS, "bossbar: { progress: phase }\n"));
        assertTrue(c.settings().bossbar().showsProgression());
        assertTrue(all(c.warnings()).contains("bossbar.progress: phase is from 1.0-dev.4"), all(c.warnings()));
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

    // --- balancing -----------------------------------------------------------------------------

    @Test
    void balancingReadsTimingMemoryAndSplit() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.BALANCING, TestWorld.quickBalancing(
                "{ start: 5%, rise: 1.5%, max: 18% }", "{ plenty: 40%, famine_1: 60% }")
                .replaceFirst("evaluation: 1s", "evaluation: { min: 15m, typical: 20m, max: 25m }")));
        Balancing b = c.balancing(WorldState.BALANCE);
        assertEquals(new Timing(900, 1_200, 1_500), b.evaluation());
        assertEquals(0.05, b.start(), 1e-12);
        assertEquals(0.015, b.rise(), 1e-12);
        assertEquals(0.18, b.max(), 1e-12);
        assertEquals(0.40, b.to().get(WorldState.PLENTY), 1e-12);
        assertEquals(0.08, b.chance(2), 1e-12);
        assertEquals(1.0, c.balancing(WorldState.PLENTY).to().get(WorldState.BALANCE), 1e-12,
                "a state with one way out needs no split");
        assertEquals(1.0, c.balancing(WorldState.PLENTY).max(), 1e-12, "max defaults to 100%");
        assertEquals(new Balancing.TierAges(3, 6), b.tiers());
        assertEquals(new Balancing.TierAges(3, 6), c.balancing(WorldState.PLENTY).tiers());
        assertNull(c.balancing(WorldState.FAMINE_1).tiers(), "famines have no tiers");
        assertTrue(c.warnings().stream().noneMatch(m -> m.contains("tiers")), all(c.warnings()));
    }

    @Test
    void tierAgesSplitAVisitByAge() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.BALANCING, TestWorld.quickBalancing("{ start: 5% }",
                "{ plenty: 50%, famine_1: 50% }").replaceFirst("tier_2: 3s, tier_3: 6s", "tier_2: 1h, tier_3: 2h 30m")));
        Balancing.TierAges ages = c.balancing(WorldState.BALANCE).tiers();
        assertEquals(3_600, ages.tier2Seconds(), 1e-9);
        assertEquals(9_000, ages.tier3Seconds(), 1e-9);
        long hour = 20L * 3_600;
        assertEquals(1, c.tierNumber(WorldState.BALANCE, 0));
        assertEquals(1, c.tierNumber(WorldState.BALANCE, hour - 1));
        assertEquals(2, c.tierNumber(WorldState.BALANCE, hour));
        assertEquals(2, c.tierNumber(WorldState.BALANCE, hour * 5 / 2 - 1));
        assertEquals(3, c.tierNumber(WorldState.BALANCE, hour * 5 / 2));
        assertEquals(3, c.tierNumber(WorldState.BALANCE, hour * 1_000), "tier_3 lasts until the state ends");
        assertEquals(1, c.tierNumber(WorldState.FAMINE_2, hour * 1_000), "states without tiers");
        assertEquals("tier_2", c.tier(WorldState.BALANCE, hour).orElseThrow().id());
        assertTrue(c.tier(WorldState.FAMINE_2, hour).isEmpty());
        assertEquals(hour, c.tierStartTicks(WorldState.BALANCE, 2));
        assertEquals(0, c.tierStartTicks(WorldState.BALANCE, 1));
    }

    @Test
    void missingTierAgesAreAWarningWithAFallback() throws Exception {
        // A 1.0-dev.5 balancing.yaml: no tiers. It still loads.
        String dev5 = TestWorld.quickBalancing("{ start: 5% }", "{ plenty: 50%, famine_1: 50% }")
                .replace("  tiers: " + TestWorld.QUICK_TIERS + "\n", "")
                .replaceFirst("evaluation: 1s", "evaluation: { min: 15m, typical: 20m, max: 25m }");
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.BALANCING, dev5));
        assertEquals(new Balancing.TierAges(1_200, 2_400), c.balancing(WorldState.BALANCE).tiers(), "one and two average waits");
        String w = all(c.warnings());
        assertTrue(w.contains("balancing.yaml: balance.tiers is missing, so Balance grows older after 20m and 40m. Add tiers: { tier_2"), w);
        assertTrue(w.contains("plenty.tiers is missing"), w);
        assertFalse(w.contains("famine_1.tiers"), w);
    }

    @Test
    void tierAgeErrorsAreSpecific() {
        String base = TestWorld.quickBalancing("{ start: 5% }", "{ plenty: 50%, famine_1: 50% }");
        String p = all(fails(Map.of(ConfigLoader.BALANCING, base
                .replaceFirst("tier_2: 3s, tier_3: 6s", "tier_2: 2h, tier_3: 1h")
                .replaceFirst("tier_2: 3s, tier_3: 6s", "tier_1: 0s, tier_3: 10"))).problems());
        assertTrue(p.contains("balancing.yaml: balance.tiers.tier_3 must be later than tier_2 (2h)"), p);
        assertTrue(p.contains("plenty.tiers.tier_1 is not needed: tier_1 always begins when the state begins"), p);
        assertTrue(p.contains("plenty.tiers.tier_2 is required"), p);
        assertTrue(p.contains("plenty.tiers.tier_3 must be a duration with units"), p);

        String famine = all(fails(Map.of(ConfigLoader.BALANCING, base.replace(
                "famine_1:\n  evaluation: 1s\n", "famine_1:\n  evaluation: 1s\n  tiers: { tier_2: 1h, tier_3: 2h }\n"))).problems());
        assertTrue(famine.contains("famine_1.tiers is not used: Famine I has no tiers"), famine);

        String flat = all(fails(Map.of(ConfigLoader.BALANCING, base.replaceFirst("tiers: \\{ tier_2: 3s, tier_3: 6s }", "tiers: 1h"))).problems());
        assertTrue(flat.contains("balance.tiers must be a mapping"), flat);
    }

    @Test
    void balancingErrorsAreSpecific() {
        String text = """
                balance:
                  evaluation: { min: 0s, typical: 1m, max: 2m }
                  change: { start: 30%, max: 20% }
                  to: { plenty: 60%, famine_1: 50% }
                plenty:
                  change: { start: 5% }
                famine_1:
                  evaluation: 10m
                  change: { rise: 1% }
                  to: { blight: 100% }
                famine_2:
                  evaluation: 10m
                  change: { start: 5% }
                famine_3:
                  evaluation: 10m
                  change: { start: "lots" }
                  to: { balance: 50%, blight: 50% }
                """;
        String p = all(fails(Map.of(ConfigLoader.BALANCING, text)).problems());
        assertTrue(p.contains("balancing.yaml: balance.evaluation.min must be at least 1s"), p);
        assertTrue(p.contains("balance.change.start is more than max (20%)"), p);
        assertTrue(p.contains("balance.to adds up to 110%"), p);
        assertTrue(p.contains("plenty.evaluation is required"), p);
        assertTrue(p.contains("famine_1.change.start is required"), p);
        assertTrue(p.contains("famine_1.to.blight is not allowed: Famine I can only change to"), p);
        assertTrue(p.contains("famine_2.to is required"), p);
        assertTrue(p.contains("famine_3.change.start must be a percentage"), p);
        assertTrue(p.contains("blight is missing"), p);
    }

    @Test
    void aStateThatNeverChangesIsWarnedAbout() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.BALANCING,
                TestWorld.quickBalancing("{ start: 0% }", "{ plenty: 50%, famine_1: 50% }") + "drought: {}\n"));
        String w = all(c.warnings());
        assertTrue(w.contains("balancing.yaml: balance: the chance of change is always 0%"), w);
        assertTrue(w.contains("drought is not a known setting"), w);
    }

    // --- states --------------------------------------------------------------------------------

    @Test
    void tiersAreExactlyThreeAndOnlyPresentation() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.stateFile(WorldState.PLENTY), """
                name: "Plenty"
                color: "&a"
                tiers:
                  tier_1: { name: "Young" }
                  tier_3: { name: "Old Harvest", color: "&e", messages: ["a", "b"] }
                """));
        StateDefinition p = c.state(WorldState.PLENTY);
        assertEquals(3, p.tiers().size());
        assertEquals("Young", p.tier(1).orElseThrow().name());
        assertEquals("&a", p.tier(1).orElseThrow().color(), "a tier's colour defaults to the state's");
        assertEquals("Aging", p.tier(2).orElseThrow().name(), "a missing tier gets a default name");
        assertEquals(2, p.tier(3).orElseThrow().messages().size());
        assertEquals("tier_1", c.tier(WorldState.PLENTY, 0).orElseThrow().id());
        assertEquals("tier_3", c.tier(WorldState.PLENTY, 20L * 86_400).orElseThrow().id(), "tier_3 is sticky");

        assertEquals(Optional.of(3), Tier.find(p.tiers(), "tier_3"));
        assertEquals(Optional.of(3), Tier.find(p.tiers(), "3"));
        assertEquals(Optional.of(3), Tier.find(p.tiers(), "old harvest"));
        assertEquals(Optional.of(2), Tier.find(p.tiers(), "TIER2"));
        assertEquals(Optional.empty(), Tier.find(p.tiers(), "4"));
        assertEquals(Optional.empty(), Tier.find(p.tiers(), "nowhere"));

        assertTrue(c.state(WorldState.FAMINE_1).tiers().isEmpty());
        assertTrue(c.state(WorldState.BLIGHT).tier(1).isEmpty());
    }

    @Test
    void stateErrorsAreSpecific() {
        Map<String, String> files = new HashMap<>();
        files.put(ConfigLoader.stateFile(WorldState.BALANCE), """
                tiers:
                  tier_4: { name: "Ancient" }
                arrival: [ 5 ]
                warning:
                  toward: { drought: "z" }
                  messages: { chat: "x", shout: "y" }
                """);
        files.put(ConfigLoader.stateFile(WorldState.FAMINE_2), "tiers: { tier_1: { name: \"Lean\" } }\n");
        files.put(ConfigLoader.stateFile(WorldState.BLIGHT), "tiers: {}\n");
        String p = all(fails(files).problems());
        assertTrue(p.contains("advanced/states/balance.yaml: tiers.tier_4 is not a tier: Balance has exactly tier_1, tier_2 and tier_3"), p);
        assertTrue(p.contains("arrival[0] must be text or a mapping"), p);
        assertTrue(p.contains("warning.toward.drought is not a state"), p);
        assertTrue(p.contains("warning.messages.shout is not a message channel"), p);
        assertTrue(p.contains("advanced/states/famine_2.yaml: tiers is not used: Famine II has no tiers (a famine's progression is its severity"), p);
        assertTrue(p.contains("advanced/states/blight.yaml: tiers is not used: Blight has no tiers (Blight stands alone)"), p);
    }

    @Test
    void messagesSupportVariantsChannelsAndPerDestinationWarnings() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.stateFile(WorldState.BALANCE), """
                arrival:
                  - { chat: "{prefix}Back.", title: "&aBalance", subtitle: "calm", sound: { id: "minecraft:block.note_block.chime", pitch: 1.5 } }
                  - "{prefix}Back again."
                join: "{prefix}Hello"
                tiers:
                  tier_2: { messages: ["a", "b", { actionbar: "c" }] }
                warning:
                  messages: "{prefix}Change."
                  sound: { id: "minecraft:block.bell.resonate" }
                  toward:
                    famine_1: "{prefix}Lean times ahead."
                bossbar: { text: "{state}", pending: "{state} changing", color: green, overlay: notched_6 }
                """));
        StateDefinition m = c.state(WorldState.BALANCE);
        assertEquals(2, m.arrival().size());
        assertEquals("&aBalance", m.arrival().get(0).title());
        assertEquals(1.5f, m.arrival().get(0).sound().pitch());
        assertEquals("{prefix}Back again.", m.arrival().get(1).chat());
        assertEquals(3, m.tier(2).orElseThrow().messages().size());
        assertEquals("c", m.tier(2).orElseThrow().messages().get(2).actionbar());
        assertEquals(List.of(), m.tier(1).orElseThrow().messages());
        assertEquals("{prefix}Lean times ahead.", m.warningsFor(WorldState.FAMINE_1).get(0).chat());
        assertEquals("{prefix}Change.", m.warningsFor(WorldState.PLENTY).get(0).chat(), "other destinations use the general warnings");
        assertEquals("minecraft:block.bell.resonate", m.warningSound().id());
        assertEquals("{state} changing", m.bossbarPending());
        assertEquals("green", m.bossbarColor());
        assertEquals("notched_6", m.bossbarOverlay());
    }

    @Test
    void unquotedBracesGiveAHelpfulYamlError() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.stateFile(WorldState.PLENTY), "arrival: {prefix} Plenty!\n");
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(all(e.problems()).contains("advanced/states/plenty.yaml: is not valid YAML (text that starts with { or & must be in \"quotes\")"),
                all(e.problems()));
    }

    // --- folder handling -----------------------------------------------------------------------

    @Test
    void everyFileIsThereToEditAndAMissingOneHasItsDefault() throws Exception {
        TestWorld w = new TestWorld(root);
        try (var files = Files.list(w.config)) {
            assertEquals(List.of("advanced", "balancing.yaml", "hardship.yaml", "loot.yaml", "settings.yaml", "storage"),
                    files.map(p -> p.getFileName().toString()).sorted().toList());
        }
        for (String file : ConfigLoader.shippedFiles()) assertTrue(Files.exists(w.config.resolve(file)), file);
        Files.delete(w.config.resolve("advanced/states/blight.yaml"));
        Files.delete(w.config.resolve("loot.yaml"));
        FafConfig c = ConfigLoader.load(w.config);
        assertEquals(List.of(), c.warnings());
        assertEquals(6, c.hardship().champions().size());
        assertFalse(c.state(WorldState.BLIGHT).arrival().isEmpty());
        assertEquals(0.1, c.hardship().loot().goldenApples().chance(), 1e-9);
    }

    @Test
    void aPhaseFolderFrom2Dev1IsMovedAsideNotDeleted() throws Exception {
        Path dir = root.resolve("config");
        Files.createDirectories(dir.resolve("states"));
        Files.createDirectories(dir.resolve("messages"));
        Files.writeString(dir.resolve("states/balance.yaml"), "evaluation: 20m\nphases:\n  - id: settled\n");
        Files.writeString(dir.resolve("messages/balance.yaml"), "arrival: \"kept\"\n");
        ConfigLoader.seed(dir, null);
        assertTrue(Files.exists(dir.resolve("storage/backups/states.1.0-dev.4/balance.yaml")));
        assertEquals("arrival: \"kept\"\n", Files.readString(dir.resolve("storage/backups/messages.1.0-dev.4/balance.yaml")));
        assertFalse(Files.exists(dir.resolve("messages")));
        assertFalse(Files.exists(dir.resolve("states")));
        assertEquals(List.of(), ConfigLoader.load(dir).warnings(), "the new defaults load cleanly");
    }

    @Test
    void seedingNeverOverwrites() throws Exception {
        TestWorld w = new TestWorld(root).write(ConfigLoader.SETTINGS, "debug: true\n");
        Files.delete(w.config.resolve("loot.yaml"));
        assertEquals(List.of("loot.yaml"), ConfigLoader.seed(w.config, null));
        assertEquals("debug: true\n", Files.readString(w.config.resolve(ConfigLoader.SETTINGS)));
    }

    @Test
    void webhookEndpointsNeedAUrlAndARealToken() throws Exception {
        FafConfig c = ConfigLoader.parse(Map.of(ConfigLoader.SETTINGS, """
                webhooks:
                  enabled: true
                  server-id: smp
                  endpoints:
                  - { url: "http://127.0.0.1:8000/webhook", token: "CHANGE_ME" }
                  - { url: "not a url", token: "x" }
                  - { url: "https://bot.example/webhook", token: "secret", events: [FAF_STATE_CHANGED] }
                """));
        assertEquals(1, c.webhooks().endpoints().size());
        assertTrue(c.webhooks().endpoints().get(0).accepts("faf_state_changed"));
        assertFalse(c.webhooks().endpoints().get(0).accepts("faf_tier_changed"));
        String w = all(c.warnings());
        assertTrue(w.contains("endpoints[0].token is not set"), w);
        assertTrue(w.contains("endpoints[1].url is not an http(s) URL"), w);
    }

    @Test
    void defaultsAreNeutral() {
        FafConfig c = ConfigLoader.defaults();
        for (WorldState s : WorldState.values()) {
            assertEquals(0, c.balancing(s).chance(100), 1e-12);
            assertEquals(1.0, c.state(s).effects().exhaustionMultiplier());
            assertEquals(s.hasTiers() ? 3 : 0, c.state(s).tiers().size());
        }
    }

    // --- mistakes that used to pass silently ------------------------------------------------------

    @Test
    void anEmptySplitIsRefused() throws Exception {
        TestWorld w = new TestWorld(root).quick().quickChange("{ start: 10% }", "{}");
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(all(e.problems()).contains("balance.to is empty"), all(e.problems()));
    }

    @Test
    void aFileThatIsNotUtf8IsNamedWithOtherUnreadableFiles() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        Files.write(w.config.resolve("advanced/states/plenty.yaml"), "name: \"F\u00eate\"\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        w.write(ConfigLoader.SETTINGS, "persistence: { autosave-seconds: 5\n");
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(all(e.problems()).contains("advanced/states/plenty.yaml: is not saved as UTF-8"), all(e.problems()));
        assertTrue(e.problems().stream().anyMatch(p -> p.startsWith("settings.yaml")), all(e.problems()));
        assertDoesNotThrow(() -> ConfigLoader.seed(w.config, null), "looking for 1.0-dev.4 files must not fail on it");
    }

    @Test
    void misspelledKeysInsideSectionsAreReported() throws Exception {
        TestWorld w = new TestWorld(root).quick()
                .write(ConfigLoader.SETTINGS, """
                        world: { inital-state: plenty }
                        transition-warnings: { dely: 5s }
                        display: { tittles: false }
                        bossbar: { enable: true }
                        webhooks:
                          enabled: true
                          server-id: smp
                          max-atempts: 3
                          endpoints:
                          - { url: "http://127.0.0.1:1/x", token: "t", events: [faf_state_change] }
                        """);
        String warnings = all(ConfigLoader.load(w.config).warnings());
        for (String typo : List.of("inital-state", "dely", "tittles", "enable", "max-atempts", "faf_state_change ")) {
            assertTrue(warnings.contains(typo), typo + " not reported:\n" + warnings);
        }
    }
}
