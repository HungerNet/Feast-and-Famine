package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Folders of earlier versions, which said champion, as this version finds them. */
class ScourgeMigrationTest {

    @TempDir Path root;

    /** What a server with that version had: its own defaults (test resources) and the files that have not changed since. */
    private Path old(String version) throws Exception {
        Path dir = root.resolve(version);
        ConfigLoader.seed(dir, null);
        try (Stream<Path> files = Files.list(dir.resolve("scourges"))) { for (Path f : files.toList()) Files.delete(f); }
        Files.delete(dir.resolve("scourges"));
        Path from = Path.of(getClass().getResource("/old/" + version).toURI());
        try (Stream<Path> files = Files.walk(from)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                Path to = dir.resolve(from.relativize(f).toString());
                Files.createDirectories(to.getParent());
                Files.writeString(to, Files.readString(f));
            }
        }
        return dir;
    }

    private static TreeMap<String, String> read(Path dir) throws IOException {
        TreeMap<String, String> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) out.put(dir.relativize(f).toString(), Files.readString(f));
        }
        out.keySet().removeIf(k -> k.startsWith("before-"));
        return out;
    }

    private static void edit(Path file, String... changes) throws IOException {
        String text = Files.readString(file);
        for (int i = 0; i < changes.length; i += 2) {
            assertTrue(text.contains(changes[i]), changes[i]);
            text = text.replace(changes[i], changes[i + 1]);
        }
        Files.writeString(file, text);
    }

    private static FafConfig load(Path dir) throws Exception {
        FafConfig c = ConfigLoader.load(dir);
        assertEquals(List.of(), c.warnings());
        return c;
    }

    @Test
    void filesNobodyChangedBecomeTheCurrentDefaults() throws Exception {
        Path fresh = root.resolve("fresh");
        ConfigLoader.seed(fresh, null);
        for (String version : List.of("dev.10", "dev.12")) {
            Path dir = old(version);
            // As Windows editors save it.
            Files.writeString(dir.resolve("loot.yaml"), Files.readString(dir.resolve("loot.yaml")).replace("\n", "\r\n"));
            TreeMap<String, String> before = read(dir);
            assertEquals(List.of(), ConfigLoader.seed(dir, null), "nothing was missing");
            assertEquals(read(fresh), read(dir), version);
            for (String kept : List.of("champions/mirage.yaml", "settings.yaml", "webhooks.yaml")) {
                assertEquals(before.get(kept), Files.readString(dir.resolve("before-1.0-dev.13").resolve(kept)));
            }
        }
    }

    @Test
    void changedFilesKeepTheirValuesAndComments() throws Exception {
        Path dir = old("dev.12");
        edit(dir.resolve("settings.yaml"), "champion: 3 ", "champion: 4 ");
        edit(dir.resolve("hardship.yaml"), "{prefix}{champion} &7will", "{prefix}Beware, champion! {champion} &7will");
        edit(dir.resolve("loot.yaml"), "rolls: 4", "rolls: 9   # my champion pays well");
        edit(dir.resolve("bounties.yaml"), "count: 10", "count: 12");
        edit(dir.resolve("webhooks.yaml"), "events: []", "events: [faf_surge_started, \"faf_champion_defeated\"]", "CHANGE_ME", "secret");
        edit(dir.resolve("champions/starved.yaml"), "weapon-chance: 50%", "weapon-chance: 7%", "{champion} &7has smelled food", "\uD83C\uDF56 {champion} &7is here");
        ConfigLoader.seed(dir, null);
        FafConfig c = load(dir);
        assertEquals(4, c.settings().permissions().get("scourge"));
        HardshipConfig h = c.hardship();
        assertTrue(Files.readString(dir.resolve("hardship.yaml")).contains("\"{prefix}Beware, champion! {scourge} &7will"));
        assertEquals(9, h.loot().champion().rolls());
        assertTrue(Files.readString(dir.resolve("loot.yaml")).contains("rolls: 9   # my champion pays well"));
        assertEquals(5, h.bounties().bounties().size());
        assertEquals("mirage", h.bounties().bounties().get("shatter_the_mirage").champion());
        assertTrue(c.webhooks().endpoints().get(0).accepts("faf_scourge_defeated"));
        assertFalse(c.webhooks().endpoints().get(0).accepts("faf_scourge_appeared"));
        assertTrue(Files.readString(dir.resolve("scourges/starved.yaml")).contains("\uD83C\uDF56 {scourge} &7is here"));
        assertFalse(Files.exists(dir.resolve("champions")));

        // Nothing is left of the old name but what the owner wrote, and the next start changes nothing.
        TreeMap<String, String> after = read(dir);
        List<String> left = new ArrayList<>();
        after.forEach((f, text) -> text.lines().filter(l -> l.toLowerCase().contains("champion")).forEach(l -> left.add(f)));
        assertEquals(List.of("hardship.yaml", "loot.yaml"), left);
        ConfigLoader.seed(dir, null);
        assertEquals(after, read(dir));
    }

    @Test
    void theOneWeaponOfAnOlderFileIsKept() throws Exception {
        Path dir = old("dev.10");
        edit(dir.resolve("champions/hollow.yaml"), "  chance: 50%", "  chance: { famine_3: 10%, blight: 25% }\n# after it", "sharpness: 6", "sharpness: 9");
        Files.writeString(dir.resolve("champions/baker.yaml"), """
                name: "&6The Baker"   # mine
                mob: husk
                health: 60
                weapon: { item: "minecraft:bread", name: "&eWindfall", chance: 100% }
                defeat: "{champion} is toast"
                """);
        ConfigLoader.seed(dir, null);
        HardshipConfig h = load(dir).hardship();
        Champion hollow = h.champions().get("hollow");
        assertEquals("voidrender", hollow.weapons().get(0).id());
        assertEquals(9, hollow.weapons().get(0).item().enchantments().get("minecraft:sharpness"));
        assertEquals(1, hollow.weapons().size());
        assertTrue(Files.readString(dir.resolve("scourges/hollow.yaml")).contains("\n# after it\n"));
        // The Barren Gale has a weapon of that name.
        assertEquals("baker_windfall", h.champions().get("baker").weapons().get(0).id());
        assertTrue(Files.readString(dir.resolve("scourges/baker.yaml")).startsWith("name: \"&6The Baker\"   # mine\n"));
    }

    @Test
    void anIllusionerMakesCopiesInsteadOfTurningInvisible() throws Exception {
        Path dir = old("dev.10");
        edit(dir.resolve("champions/mirage.yaml"), "health: 250", "health: 300");
        ConfigLoader.seed(dir, null);
        Champion mirage = load(dir).hardship().champions().get("mirage");
        assertEquals(300, mirage.health());
        assertEquals("decoys", mirage.phases().get(0).abilities().get(0).type().id());
        assertEquals(14, mirage.phases().get(0).abilities().get(0).number("swap-every"));
    }

    @Test
    void whatCannotBeConvertedIsKept() throws Exception {
        Path dir = old("dev.12");
        Files.createDirectories(dir.resolve("scourges"));
        Files.writeString(dir.resolve("scourges/hollow.yaml"), "mob: husk\nhealth: 5\n");
        edit(dir.resolve("champions/hollow.yaml"), "damage: 9", "damage: 9\nspeed: 2");
        Files.writeString(dir.resolve("champions/broken.yaml"), "arrival: {champion} is here: now\n");
        Files.writeString(dir.resolve("champions/notes.txt"), "champion");
        ConfigLoader.seed(dir, null);
        assertEquals("mob: husk\nhealth: 5\n", Files.readString(dir.resolve("scourges/hollow.yaml")));
        assertTrue(Files.readString(dir.resolve("before-1.0-dev.13/champions/hollow.yaml")).contains("speed: 2"));
        assertEquals("arrival: {champion} is here: now\n", Files.readString(dir.resolve("scourges/broken.yaml")));
        assertEquals("champion", Files.readString(dir.resolve("scourges/notes.txt")));
        assertFalse(Files.exists(dir.resolve("champions")));
    }
}
