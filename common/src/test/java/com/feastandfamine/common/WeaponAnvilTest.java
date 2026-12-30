package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.hardship.WeaponAnvil;
import com.feastandfamine.common.hardship.WeaponAnvil.Result;
import com.feastandfamine.common.hardship.WeaponAnvil.Slot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WeaponAnvilTest {

    static final String MULTISHOT = "minecraft:multishot", CHANNELING = "minecraft:channeling", MENDING = "minecraft:mending", SHARPNESS = "minecraft:sharpness";

    @TempDir Path root;
    HardshipConfig config;

    @BeforeEach
    void load() throws Exception { config = ConfigLoader.load(new TestWorld(root).config).hardship(); }

    /** One of the shipped weapons, with other levels. */
    Slot weapon(String id, int damage, int durability, Object... levels) {
        Map<String, Integer> e = new HashMap<>(config.weapon(id).item().enchantments());
        for (int i = 0; i < levels.length; i += 2) e.put((String) levels[i], (Integer) levels[i + 1]);
        return new Slot("weapon:" + id, e, damage, durability);
    }

    Result combine(Slot left, Slot right, Slot vanilla) { return WeaponAnvil.combine(config.marked(left.marker()), left, right, vanilla); }

    @Test
    void twoShatterglassesMakeABetterOneUpToTheCap() {
        for (int level = 3; level < 10; level++) {
            Slot one = weapon("shatterglass", 100, 465, MULTISHOT, level);
            Result r = combine(one, one, null); // Minecraft itself finds it too expensive
            assertEquals(level + 1, r.enchantments().get(MULTISHOT));
            assertEquals(4, r.enchantments().get("minecraft:piercing"));
            assertEquals(5, r.enchantments().get("minecraft:unbreaking"));
            assertTrue(r.cost() > 0 && r.cost() < 40, "affordable: " + r.cost());
            assertEquals(0, r.damage(), "and repaired");
        }
        Slot best = weapon("shatterglass", 0, 465, MULTISHOT, 10);
        assertSame(Result.NOTHING, combine(best, best, best), "nothing to gain");
        Slot worn = weapon("shatterglass", 465, 465, MULTISHOT, 10);
        Result repaired = combine(worn, weapon("shatterglass", 400, 465), worn);
        assertEquals(10, repaired.enchantments().get(MULTISHOT), "a lower one only repairs");
        assertEquals(465 - 65 - 55, repaired.damage());
    }

    @Test
    void aLockedWeaponTakesRepairsButNoEnchantments() {
        Slot sword = weapon("voidrender", 500, 2031);
        assertSame(Result.NOTHING, combine(sword, new Slot(null, Map.of(MENDING, 1), 0, 0), weapon("voidrender", 500, 2031, MENDING, 1)));
        Result r = combine(sword, new Slot(null, Map.of(MENDING, 1), 0, 2031), weapon("voidrender", 0, 2031, MENDING, 1, SHARPNESS, 5));
        assertEquals(sword.enchantments(), r.enchantments());
        assertEquals(0, r.damage());
        assertEquals(0, r.cost(), "Minecraft's own price");
        assertEquals(sword.enchantments(), combine(sword, null, sword).enchantments(), "a new name");
    }

    @Test
    void othersTakeEnchantmentsAndKeepTheirHighLevels() {
        Slot mace = weapon("windfall", 0, 500);
        Result r = combine(mace, new Slot(null, Map.of("minecraft:density", 5), 0, 0), weapon("windfall", 0, 500, "minecraft:density", 5, "minecraft:wind_burst", 3));
        assertEquals(5, r.enchantments().get("minecraft:density"));
        assertEquals(5, r.enchantments().get("minecraft:wind_burst"));
        assertNull(combine(mace, null, mace), "nothing to correct");
        assertNull(combine(mace, new Slot(null, Map.of(), 0, 0), null));
    }

    @Test
    void onlyTwoStormcallersMakeChannelingIII() {
        Slot storm = weapon("stormcaller", 10, 250), plain = new Slot(null, Map.of(CHANNELING, 1), 0, 250);
        assertEquals(3, combine(storm, storm, null).enchantments().get(CHANNELING));
        assertEquals(2, combine(storm, plain, weapon("stormcaller", 0, 250, CHANNELING, 1)).enchantments().get(CHANNELING));
        Slot three = weapon("stormcaller", 0, 250, CHANNELING, 3);
        assertSame(Result.NOTHING, combine(three, three, three));
        Slot added = weapon("stormcaller", 10, 250, "minecraft:impaling", 5);
        assertEquals(5, combine(storm, added, weapon("stormcaller", 0, 250, "minecraft:impaling", 5)).enchantments().get("minecraft:impaling"), "what a player added stays");
    }

    @Test
    void aWeaponThatIsNoLongerConfiguredKeepsItsLevels() {
        Slot old = new Slot("weapon:gone", Map.of(SHARPNESS, 7), 0, 100);
        assertEquals(7, combine(old, new Slot(null, Map.of(), 0, 0), new Slot("weapon:gone", Map.of(SHARPNESS, 5), 0, 100)).enchantments().get(SHARPNESS));
    }
}
