package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DisplayTextTest {

    static final String S = "§";

    @Test
    void translatesColourCodes() {
        assertEquals(S + "aGreen " + S + "lbold" + S + "r & more", DisplayText.colorize("&aGreen &Lbold&r && more"));
        assertEquals("100& sure &z", DisplayText.colorize("100& sure &z"));
        assertEquals("Famine I", DisplayText.strip(S + "eFamine I" + S + "r"));
    }

    @Test
    void fillsPlaceholders() {
        String out = DisplayText.format("{prefix}World is {state} (stage {stage}) {unknown}",
                Map.of("prefix", "&8[F]&r ", "state", "&eFamine I&r", "stage", "1"));
        assertEquals(S + "8[F]" + S + "r World is " + S + "eFamine I" + S + "r (stage 1) {unknown}", out);
        assertEquals("", DisplayText.format("", Map.of()));
        assertEquals("", DisplayText.format(null, Map.of()));
        assertEquals("$1 \\", DisplayText.format("{a}", Map.of("a", "$1 \\")));
    }

    @Test
    void worldValuesNameTheStatePhaseAndAge(@TempDir Path root) throws Exception {
        FafConfig config = ConfigLoader.load(new TestWorld(root).config);
        Map<String, String> v = DisplayText.values(config, WorldState.FAMINE_3, 2, 20 * 3_660, WorldState.FAMINE_2, "Steve");
        assertEquals("Famine III", v.get("state_plain"));
        assertEquals("famine_3", v.get("state_id"));
        assertEquals("3", v.get("stage"));
        assertEquals("Knife's Edge", v.get("phase_plain"));
        assertEquals("knifes-edge", v.get("phase_id"));
        assertEquals("1h 1m", v.get("age"));
        assertEquals("Steve", v.get("player"));
        assertTrue(v.get("previous_state").contains("Famine II"));
        assertEquals("Famine III, Knife's Edge, 1h 1m", DisplayText.plain("{prefix}{state}, {phase}, {age}", v));
    }

    @Test
    void phaseMessagesNestWithoutADoubledPrefix() {
        Map<String, String> v = new HashMap<>(Map.of("prefix", "[F] ", "state", "Balance"));
        v.put(DisplayText.PHASE_MESSAGE, "{prefix}The fields are quiet in {state}.");
        assertEquals("[F] Welcome. The fields are quiet in Balance.", DisplayText.format("{prefix}Welcome. {phase_message}", v));
        v.remove(DisplayText.PHASE_MESSAGE);
        assertEquals("[F] Welcome.", DisplayText.format("{prefix}Welcome. {phase_message}", v), "a silent phase leaves no gap");
    }
}
