package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HardshipConfigTest {

    @TempDir Path root;

    @Test
    void theShippedFilesLoadWithoutWarnings() throws Exception {
        TestWorld w = new TestWorld(root);
        FafConfig config = ConfigLoader.load(w.config);
        assertEquals(List.of(), config.warnings());
        HardshipConfig h = config.hardship();
        assertEquals(6, h.champions().size());
        assertTrue(h.hardship().night().enabled());
        assertTrue(h.hardship().champion().enabled());
        assertEquals(0.75, h.hardship().champion().chance());
        assertEquals(120, h.hardship().champion().warningSeconds());
        assertEquals(0.1, h.loot().goldenApples().chance(), 1e-9);
        assertEquals(64, h.blighted().followRange());
        Set<HardshipConfig.Color> colors = new HashSet<>();
        for (Champion c : h.champions().values()) {
            assertTrue(colors.add(c.color()), c.id() + " shares its color");
            assertEquals(1, c.totems(), c.id());
            assertNotNull(c.weapon(), c.id());
        }
        assertEquals(5, h.champions().get("barren_gale").weapon().item().enchantments().get("minecraft:wind_burst"));
        assertEquals(2, h.champions().get("hollow").abilities().get(0).number("level"));
        // A Blight always lasts longer than its champion takes to appear.
        assertTrue(h.hardship().champion().after().maxSeconds() < config.balancing(WorldState.BLIGHT).evaluation().minSeconds());
    }

    @Test
    void aMobAndAChampionAreAddedByConfigurationAlone() throws Exception {
        TestWorld w = new TestWorld(root).write("champions/baker.yaml", """
                name: "&2The Baker"
                mob: piglin_brute
                color: green
                totems: 2
                health: 50
                abilities: { updraft: { height: 12 } }
                """).write("blighted.yaml", "mobs: { \"minecraft:creeper\": { health: 1.2 } }\n");
        HardshipConfig h = ConfigLoader.load(w.config).hardship();
        Champion c = h.champions().get("baker");
        assertEquals("minecraft:piglin_brute", c.mob());
        assertEquals("green", c.color().glow);
        assertEquals(2, c.totems());
        assertEquals(1.2, h.blighted().mobs().get("minecraft:creeper").health());
    }

    @Test
    void aBrokenFileTurnsOffOnlyItselfAtStartAndRefusesAReload() throws Exception {
        TestWorld w = new TestWorld(root).write("champions/starved.yaml", "mob: zombie\nhealth: lots\ncolor: teal\nabilities: { fly: {} }\n");
        List<String> problems = new ArrayList<>();
        FafConfig config = ConfigLoader.loadAtStartup(w.config, problems);
        assertFalse(config.hardship().champions().containsKey("starved"));
        assertEquals(5, config.hardship().champions().size());
        String all = String.join("\n", problems);
        for (String part : List.of("champions/starved.yaml", "health", "teal", "fly")) assertTrue(all.contains(part), all);
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(String.join("\n", e.problems()).contains("fly"));
    }
}
