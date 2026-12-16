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
    void worldValuesNameTheStateTierAndAge(@TempDir Path root) throws Exception {
        FafConfig config = ConfigLoader.load(new TestWorld(root).config);
        // The shipped Balance is Restless from about an hour of age and at a Crossroads from about 2h 30m.
        Map<String, String> v = DisplayText.values(config, WorldState.BALANCE, 20 * 5_400, WorldState.FAMINE_2, "Steve");
        assertEquals("Balance", v.get("state_plain"));
        assertEquals("balance", v.get("state_id"));
        assertEquals("0", v.get("stage"));
        assertEquals("Restless", v.get("tier_plain"));
        assertEquals("tier_2", v.get("tier_id"));
        assertEquals("1h 30m", v.get("age"));
        assertEquals("Steve", v.get("player"));
        assertTrue(v.get("previous_state").contains("Famine II"));
        assertEquals("Balance, Restless, 1h 30m", DisplayText.plain("{prefix}{state}, {tier}, {age}", v));

        assertEquals("Settled", DisplayText.values(config, WorldState.BALANCE, 20 * 1_800, null, null).get("tier_plain"),
                "half an hour in, Balance is still young");
        assertEquals("Crossroads", DisplayText.values(config, WorldState.BALANCE, 20 * 4 * 3_600, null, null).get("tier_plain"));
    }

    @Test
    void statesWithoutTiersLeaveTheTierEmpty(@TempDir Path root) throws Exception {
        FafConfig config = ConfigLoader.load(new TestWorld(root).config);
        Map<String, String> v = DisplayText.values(config, WorldState.FAMINE_3, 20 * 86_400, null, null);
        assertEquals("3", v.get("stage"));
        assertEquals("", v.get("tier"));
        assertEquals("", v.get("tier_id"));
        assertEquals("-", v.get("previous_state"));
        assertEquals("Famine III", DisplayText.plain("{state}{tier}", v));
    }
}
