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
            assertEquals(c.id().equals("drowned_king") ? 2 : 1, c.weapons().size(), c.id());
            assertEquals(0.5, c.weaponChance(WorldState.BLIGHT), c.id());
        }
        assertEquals(5, h.weapon("windfall").item().enchantments().get("minecraft:wind_burst"));
        assertEquals(2, h.champions().get("hollow").abilities().get(0).number("level"));
        // A Blight always lasts longer than its champion takes to appear.
        assertTrue(h.hardship().champion().after().maxSeconds() < config.balancing(WorldState.BLIGHT).evaluation().minSeconds());
    }

    @Test
    void theShippedWeaponsAreAsDesigned() throws Exception {
        HardshipConfig h = ConfigLoader.load(new TestWorld(root).config).hardship();
        assertEquals(List.of("famines_fang", "bow_of_decay", "voidrender", "tidebreaker", "stormcaller", "windfall", "shatterglass"), h.weaponIds());
        java.util.Map<String, String> made = new java.util.TreeMap<>();
        for (String id : h.weaponIds()) {
            HardshipConfig.Weapon w = h.weapon(id);
            assertEquals(w, h.marked(w.item().marker()));
            assertEquals(0, w.item().reach(), id);
            made.put(id, w.item().id().substring(10) + " " + new java.util.TreeMap<>(w.item().enchantments()).toString().replace("minecraft:", "") + (w.locked() ? " locked" : ""));
        }
        assertEquals("iron_sword {looting=5, sharpness=6, unbreaking=5}", made.get("famines_fang"));
        assertEquals("bow {infinity=1, power=5, punch=3, unbreaking=5}", made.get("bow_of_decay"));
        assertEquals("netherite_sword {sharpness=7, sweeping_edge=3} locked", made.get("voidrender"));
        assertEquals("trident {mending=1, riptide=5, unbreaking=5}", made.get("tidebreaker"));
        assertEquals("trident {channeling=2, loyalty=5, mending=1, unbreaking=5}", made.get("stormcaller"));
        assertEquals("mace {mending=1, unbreaking=5, wind_burst=5}", made.get("windfall"));
        assertEquals("crossbow {multishot=3, piercing=4, unbreaking=5} locked", made.get("shatterglass"));
        assertNull(h.marked("champion:starved"));
        assertNull(h.marked(null));
    }

    @Test
    void everyWeaponHasItsOwnId() throws Exception {
        TestWorld w = new TestWorld(root).write("advanced/scourges/baker.yaml",
                "mob: zombie\nhealth: 5\nweapons: { windfall: { item: stick } }\n");
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(String.join("\n", e.problems()).contains("weapons.windfall is also in advanced/scourges/barren_gale.yaml"), e.problems().toString());
    }

    @Test
    void aMobAndAChampionAreAddedByConfigurationAlone() throws Exception {
        TestWorld w = new TestWorld(root).write("advanced/scourges/baker.yaml", """
                name: "&2The Baker"
                mob: piglin_brute
                color: green
                totems: 2
                health: 50
                abilities: { updraft: { height: 12 } }
                """).write("advanced/blighted.yaml", "mobs: { \"minecraft:creeper\": { health: 1.2 } }\n");
        HardshipConfig h = ConfigLoader.load(w.config).hardship();
        Champion c = h.champions().get("baker");
        assertEquals("minecraft:piglin_brute", c.mob());
        assertEquals("green", c.color().glow);
        assertEquals(2, c.totems());
        assertEquals(1.2, h.blighted().mobs().get("minecraft:creeper").health());
    }

    @Test
    void aBrokenFileTurnsOffOnlyItselfAtStartAndRefusesAReload() throws Exception {
        TestWorld w = new TestWorld(root).write("advanced/scourges/starved.yaml", "mob: zombie\nhealth: lots\ncolor: teal\nabilities: { fly: {} }\n");
        List<String> problems = new ArrayList<>();
        FafConfig config = ConfigLoader.loadAtStartup(w.config, problems);
        assertFalse(config.hardship().champions().containsKey("starved"));
        assertEquals(5, config.hardship().champions().size());
        String all = String.join("\n", problems);
        for (String part : List.of("advanced/scourges/starved.yaml", "health", "teal", "fly")) assertTrue(all.contains(part), all);
        ConfigException e = assertThrows(ConfigException.class, () -> ConfigLoader.load(w.config));
        assertTrue(String.join("\n", e.problems()).contains("fly"));
    }
}
