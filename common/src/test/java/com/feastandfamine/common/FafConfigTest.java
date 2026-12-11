package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FafConfigTest {

    @Test
    void bundledTemplateIsValidAndConfiguresEveryStateIndependently(@TempDir Path dir) throws Exception {
        assertTrue(FafConfig.seed(dir, Logger.NOOP));
        assertFalse(FafConfig.seed(dir, Logger.NOOP), "an existing file is never overwritten");
        FafConfig c = FafConfig.load(dir, 3);

        assertTrue(c.warnings().isEmpty(), c.warnings().toString());
        assertFalse(c.debug());
        assertTrue(c.schedulerEnabled());
        assertEquals(60, c.autosaveSeconds());
        for (WorldState s : activeStates()) {
            FafConfig.StateSettings st = c.state(s);
            assertNotNull(st, s.id());
            assertFalse(st.announcement().chat().isEmpty(), s.id() + " has an announcement");
            assertFalse(st.join().chat().isEmpty(), s.id() + " has a join message");
        }
        assertEquals("Famine II", c.state(WorldState.FAMINE_2).displayName());
        assertNotEquals(c.state(WorldState.FAMINE_1).effects(), c.state(WorldState.FAMINE_2).effects());
        assertEquals(2.0, c.state(WorldState.BLIGHT).effects().exhaustionMultiplier());
        assertEquals(2, c.state(WorldState.BLIGHT).effects().potionEffects().size());
        assertEquals("minecraft:hunger", c.state(WorldState.BLIGHT).effects().potionEffects().get(1).effect());
        assertEquals("purple", c.state(WorldState.BLIGHT).bossbar().color());
        assertEquals(0, c.permissionLevel("state"));
        assertEquals(2, c.permissionLevel("state-set"));
        assertEquals(2, c.permissionLevel("state-roll"));
        assertEquals(3, c.permissionLevel("reload"));
        assertFalse(c.webhooks().enabled());
    }

    @Test
    void emptyFileGivesNeutralDefaults() throws Exception {
        FafConfig c = FafConfig.parse("");
        for (WorldState s : activeStates()) {
            assertEquals(FafConfig.Effects.NEUTRAL, c.state(s).effects());
            assertEquals(s.defaultName(), c.state(s).displayName());
        }
        assertEquals(4, c.permissionLevel("unknown-node"));
    }

    @Test
    void invalidValuesRejectTheWholeFile() {
        ConfigException e = assertThrows(ConfigException.class, () -> FafConfig.parse("""
                permissions: { state-set: 7 }
                states:
                  famine_1:
                    effects: { exhaustion-multiplier: -1, potion-effects: [ { amplifier: 1 } ] }
                    bossbar: { color: orange }
                  drought: {}
                """));
        assertEquals(5, e.problems().size(), e.problems().toString());
        assertThrows(ConfigException.class, () -> FafConfig.parse("debug: maybe"));
        assertThrows(ConfigException.class, () -> FafConfig.parse("- a list"));
        assertThrows(ConfigException.class, () -> FafConfig.parse("bossbar: { progress: sometimes }"));
    }

    @Test
    void unusableWebhookEndpointsAreSkippedWithWarnings() throws Exception {
        FafConfig c = FafConfig.parse("""
                webhooks:
                  enabled: true
                  server-id: smp
                  endpoints:
                    - { url: "http://127.0.0.1:8000/webhook", token: "CHANGE_ME" }
                    - { url: "ftp://example", token: "x" }
                    - { url: "https://bot.example/webhook", token: "secret", events: [FAF_STATE_CHANGED] }
                """);
        assertEquals(1, c.webhooks().endpoints().size());
        FafConfig.Endpoint e = c.webhooks().endpoints().get(0);
        assertEquals("secret", e.token());
        assertTrue(e.accepts("faf_state_changed"));
        assertFalse(e.accepts("faf_webhook_test"));
        assertEquals(2, c.warnings().stream().filter(w -> w.startsWith("webhooks.")).count(), c.warnings().toString());
    }

    @Test
    void seededTemplateIsWrittenVerbatim(@TempDir Path dir) throws Exception {
        FafConfig.seed(dir, Logger.NOOP);
        String text = Files.readString(dir.resolve(FafConfig.FILE_NAME));
        assertTrue(text.startsWith("# Global Feast and Famine settings"));
    }

    private static java.util.List<WorldState> activeStates() {
        return java.util.List.of(WorldState.PLENTY, WorldState.BALANCE, WorldState.FAMINE_1,
                WorldState.FAMINE_2, WorldState.FAMINE_3, WorldState.BLIGHT);
    }
}
