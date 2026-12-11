package com.feastandfamine.common;

import com.feastandfamine.common.display.DisplayText;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DisplayTextTest {

    @Test
    void translatesColourCodes() {
        assertEquals("§aGreen §lbold§r & more", DisplayText.colorize("&aGreen &Lbold&r && more"));
        assertEquals("100& sure &z", DisplayText.colorize("100& sure &z"));
    }

    @Test
    void fillsPlaceholders() {
        String out = DisplayText.format("{prefix}World is {state} (stage {stage}) {unknown}",
                Map.of("prefix", "&8[F]&r ", "state", "&eFamine I&r", "stage", "1"));
        assertEquals("§8[F]§r World is §eFamine I§r (stage 1) {unknown}", out);
        assertEquals("Famine I", DisplayText.strip("§eFamine I§r"));
        assertEquals("", DisplayText.format("", Map.of()));
        assertEquals("", DisplayText.format(null, Map.of()));
        assertEquals("$1 \\", DisplayText.format("{a}", Map.of("a", "$1 \\")));
    }
}
