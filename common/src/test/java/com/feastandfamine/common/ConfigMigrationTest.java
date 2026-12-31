package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigFolder;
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

/** Folders of earlier versions as this one finds them. */
class ConfigMigrationTest {

    @TempDir Path root;

    /** What a server with that version had: its own defaults (test resources) and the files that have not changed since. */
    private Path old(String version) throws Exception {
        Path dir = root.resolve(version);
        copy("dev.14", dir);
        if (version.equals("dev.14")) return dir;
        try (Stream<Path> files = Files.list(dir.resolve("scourges"))) { for (Path f : files.toList()) Files.delete(f); }
        Files.delete(dir.resolve("scourges"));
        copy(version, dir);
        return dir;
    }

    private void copy(String version, Path dir) throws Exception {
        Path from = Path.of(getClass().getResource("/old/" + version).toURI());
        try (Stream<Path> files = Files.walk(from)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                Path to = dir.resolve(from.relativize(f).toString());
                Files.createDirectories(to.getParent());
                Files.writeString(to, Files.readString(f));
            }
        }
    }

    private static TreeMap<String, String> read(Path dir) throws IOException {
        TreeMap<String, String> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) out.put(dir.relativize(f).toString(), Files.readString(f).replace("\r\n", "\n"));
        }
        out.keySet().removeIf(k -> k.startsWith("storage/backups/"));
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
        for (String version : List.of("dev.10", "dev.12", "dev.14")) {
            Path dir = old(version);
            // As Windows editors save it.
            Files.writeString(dir.resolve("loot.yaml"), Files.readString(dir.resolve("loot.yaml")).replace("\n", "\r\n"));
            ConfigLoader.seed(dir, null);
            assertEquals(read(fresh), read(dir), version);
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
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.13/champions/hollow.yaml")).contains("speed: 2"));
        assertEquals("arrival: {champion} is here: now\n", Files.readString(dir.resolve("scourges/broken.yaml")));
        assertEquals("champion", Files.readString(dir.resolve("scourges/notes.txt")));
        assertFalse(Files.exists(dir.resolve("champions")));
    }

    private static List<String> main(Path dir) throws IOException {
        return read(dir).keySet().stream().filter(f -> !f.startsWith("storage/")).toList();
    }

    @Test
    void onlyEditedFilesStayAndWebhooksMoveIntoSettings() throws Exception {
        Path dir = old("dev.14");
        edit(dir.resolve("webhooks.yaml"), "enabled: false", "enabled: true", "\"smp\"", "\"hunger\"   # ours", "CHANGE_ME", "secret", "events: []", "events: [faf_surge_started]");
        edit(dir.resolve("states/blight.yaml"), "Blight", "Rot");
        edit(dir.resolve("link.yaml"), "timings: true", "timings: false");
        Files.writeString(dir.resolve("link-token"), "hnff_0123456789abcdefghijklmnop");
        Files.createDirectories(dir.resolve("before-1.0-dev.13/champions"));
        Files.writeString(dir.resolve("before-1.0-dev.13/champions/x.yaml"), "a: 1\n");
        Files.writeString(dir.resolve("scourges/mine.yaml"), "name: Mine\nmob: husk\nhealth: 50\n");
        ConfigLoader.seed(dir, null);
        assertEquals(List.of("balancing.yaml", "hardship.yaml", "loot.yaml", "scourges/mine.yaml", "settings.yaml", "states/blight.yaml"), main(dir));
        FafConfig c = load(dir);
        assertTrue(c.webhooks().enabled());
        assertEquals("hunger", c.webhooks().serverId());
        assertEquals("secret", c.webhooks().endpoints().get(0).token());
        assertFalse(c.webhooks().endpoints().get(0).accepts("faf_surge_ended"));
        assertEquals(7, c.hardship().champions().size());
        String settings = Files.readString(dir.resolve("settings.yaml"));
        assertTrue(settings.contains("  server-id: \"hunger\"   # ours\n"), settings);
        for (String gone : List.of("webhooks.yaml", "link.yaml", "faf-id", "hungercore")) assertFalse(settings.contains(gone), gone);
        assertTrue(Files.exists(dir.resolve("storage/backups/before-1.0-dev.13/champions/x.yaml")));
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.15/link.yaml")).contains("timings: false"));
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.15/webhooks.yaml")).contains("secret"));
        try (Stream<Path> all = Files.walk(dir)) { assertTrue(all.noneMatch(p -> p.endsWith("link-token") || p.toString().endsWith(".part"))); }

        TreeMap<String, String> after = read(dir);
        ConfigLoader.seed(dir, null);
        assertEquals(after, read(dir), "the next start changes nothing");
    }

    @Test
    void editedSettingsKeepTheirValuesAndGetTheSection() throws Exception {
        for (boolean hooks : List.of(false, true)) {
            Path dir = old("dev.14");
            edit(dir.resolve("settings.yaml"), "autosave-seconds: 60", "autosave-seconds: 90   # slow disk");
            if (hooks) Files.writeString(dir.resolve("webhooks.yaml"), "---\r\nenabled: true\r\nserver-id: a\r\nendpoints: [{ url: \"http://a.example/x\",\r\n  token: t }]\r\n");
            ConfigLoader.seed(dir, null);
            FafConfig c = load(dir);
            assertEquals(90, c.settings().autosaveSeconds());
            assertEquals(hooks, c.webhooks().enabled());
            String settings = Files.readString(dir.resolve("settings.yaml"));
            assertTrue(settings.contains("90   # slow disk"));
            assertTrue(settings.contains("\nwebhooks:\n  enabled: " + hooks));
            assertTrue(settings.contains("#   storage/ ") && !settings.contains("link.yaml"), settings.substring(0, 900));
            try (Stream<Path> all = Files.walk(dir)) { for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p); }
        }
    }

    @Test
    void brokenWebhooksWaitUntilTheyAreCorrected() throws Exception {
        Path dir = old("dev.14");
        Files.writeString(dir.resolve("webhooks.yaml"), "enabled: true\nserver-id: {a\n");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(level + " " + message));
        assertTrue(log.stream().anyMatch(l -> l.startsWith("WARN") && l.contains("webhooks.yaml")), log.toString());
        assertFalse(load(dir).webhooks().enabled());
        Files.writeString(dir.resolve("webhooks.yaml"), "enabled: true\nserver-id: a\nendpoints: [{ url: \"http://a.example/x\", token: t }]\n");
        ConfigLoader.seed(dir, null);
        assertEquals("a", load(dir).webhooks().serverId());
        assertFalse(Files.exists(dir.resolve("webhooks.yaml")));
    }

    @Test
    void aFileTakenOutIsUsedAndFollowsDefaultsUntilItIsChanged() throws Exception {
        Path dir = root.resolve("new");
        ConfigLoader.seed(dir, null);
        assertEquals("states/blight.yaml", ConfigFolder.find("Blight"));
        assertEquals("scourges/mirage.yaml", ConfigFolder.find("scourges/mirage"));
        assertNull(ConfigFolder.find("../settings"));
        assertTrue(ConfigFolder.takeOut(dir, "states/blight.yaml"));
        assertFalse(ConfigFolder.takeOut(dir, "states/blight.yaml"));
        assertTrue(ConfigFolder.takeOut(dir, "bounties.yaml"));
        ConfigLoader.seed(dir, null);
        assertTrue(main(dir).contains("states/blight.yaml"), "still there after a restart");

        // As if an earlier version had written these three, and the owner changed one since.
        Path written = dir.resolve("storage/written.json");
        String record = Files.readString(written);
        for (String f : List.of("loot.yaml", "states/blight.yaml", "bounties.yaml")) {
            Files.writeString(dir.resolve(f), "old: 1\n");
            Files.writeString(dir.resolve("storage/defaults/" + f), "old: 1\n");
            record = record.replaceAll("(\"(?:storage/defaults/)?" + f + "\": \")[0-9a-f]+", "$17d3a5a8e4d1a4c1c5b1e");
        }
        String old = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("old: 1\n".getBytes()));
        Files.writeString(written, record.replace("7d3a5a8e4d1a4c1c5b1e", old));
        Files.writeString(dir.resolve("bounties.yaml"), "old: 2\n");
        Files.writeString(dir.resolve("storage/defaults/balancing.yaml"), "edited: by mistake\n");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(Files.readString(dir.resolve("storage/defaults/loot.yaml")), Files.readString(dir.resolve("loot.yaml")));
        assertTrue(Files.readString(dir.resolve("states/blight.yaml")).contains("Blight"));
        assertEquals("old: 2\n", Files.readString(dir.resolve("bounties.yaml")));
        assertEquals("edited: by mistake\n", Files.readString(dir.resolve("storage/backups/edited-defaults/balancing.yaml")));
        assertTrue(log.stream().anyMatch(l -> l.contains("had not changed them: ") && l.contains("states/blight.yaml") && l.contains("loot.yaml")), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.contains("Yours are used as they are: bounties.yaml")), log.toString());
        log.clear();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(List.of(), log);
    }
}
