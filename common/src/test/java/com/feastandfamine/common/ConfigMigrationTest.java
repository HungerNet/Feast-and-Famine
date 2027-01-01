package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigFolder;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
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
        assertEquals(11, h.bounties().bounties().size());
        assertEquals("mirage", h.bounties().bounties().get("shatter_the_mirage").champion());
        assertTrue(c.webhooks().endpoints().get(0).accepts("faf_scourge_defeated"));
        assertFalse(c.webhooks().endpoints().get(0).accepts("faf_scourge_appeared"));
        assertTrue(Files.readString(dir.resolve("advanced/scourges/starved.yaml")).contains("\uD83C\uDF56 {scourge} &7is here"));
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
        assertTrue(Files.readString(dir.resolve("advanced/scourges/hollow.yaml")).contains("\n# after it\n"));
        // The Barren Gale has a weapon of that name.
        assertEquals("baker_windfall", h.champions().get("baker").weapons().get(0).id());
        assertTrue(Files.readString(dir.resolve("advanced/scourges/baker.yaml")).contains("\nname: \"&6The Baker\"   # mine\n"));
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
        assertEquals(5, ConfigLoader.loadAtStartup(dir, new ArrayList<>()).hardship().champions().get("hollow").health());
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.13/champions/hollow.yaml")).contains("speed: 2"));
        assertEquals("arrival: {champion} is here: now\n", Files.readString(dir.resolve("advanced/scourges/broken.yaml")));
        assertEquals("champion", Files.readString(dir.resolve("advanced/scourges/notes.txt")));
        assertFalse(Files.exists(dir.resolve("champions")));
    }

    private static List<String> main(Path dir) throws IOException {
        return read(dir).keySet().stream().filter(f -> !f.startsWith("storage/")).toList();
    }

    @Test
    void webhooksMoveIntoSettingsAndTheRestIntoAdvanced() throws Exception {
        Path dir = old("dev.14");
        edit(dir.resolve("webhooks.yaml"), "enabled: false", "enabled: true", "\"smp\"", "\"hunger\"   # ours", "CHANGE_ME", "secret", "events: []", "events: [faf_surge_started]");
        edit(dir.resolve("states/blight.yaml"), "Blight", "Rot");
        edit(dir.resolve("link.yaml"), "timings: true", "timings: false");
        Files.writeString(dir.resolve("link-token"), "hnff_0123456789abcdefghijklmnop");
        Files.createDirectories(dir.resolve("before-1.0-dev.13/champions"));
        Files.writeString(dir.resolve("before-1.0-dev.13/champions/x.yaml"), "a: 1\n");
        Files.writeString(dir.resolve("scourges/mine.yaml"), "name: Mine\nmob: husk\nhealth: 50\n");
        ConfigLoader.seed(dir, null);
        TreeSet<String> all = new TreeSet<>(ConfigLoader.shippedFiles());
        all.add("advanced/scourges/mine.yaml");
        assertEquals(List.copyOf(all), main(dir));
        assertTrue(Files.readString(dir.resolve("advanced/states/blight.yaml")).contains("Rot"));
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
        try (Stream<Path> paths = Files.walk(dir)) { assertTrue(paths.noneMatch(p -> p.endsWith("link-token") || p.toString().endsWith(".part"))); }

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

    private static String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** A 1.0-dev.15 folder: four files, those that were taken out, and copies of all in storage/defaults. */
    private Path dev15(String... takenOut) throws Exception {
        Path dir = root.resolve("dev.15");
        TreeMap<String, String> written = new TreeMap<>();
        for (String name : ConfigLoader.shippedFiles()) {
            String old = name.replace("advanced/", "");
            var in = getClass().getResourceAsStream("/old/dev.15/" + old);
            if (in == null) in = getClass().getResourceAsStream("/autogen/" + name);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            in.close();
            for (String to : name.equals(old) || List.of(takenOut).contains(old) ? List.of(old, "storage/defaults/" + old) : List.of("storage/defaults/" + old)) {
                Files.createDirectories(dir.resolve(to).getParent());
                Files.writeString(dir.resolve(to), text);
                written.put(to, hash(text));
            }
        }
        Files.writeString(dir.resolve("storage/written.json"), new Gson().toJson(written));
        return dir;
    }

    @Test
    void aFolderOfDev15GetsEveryFileAndKeepsWhatWasChanged() throws Exception {
        Path fresh = root.resolve("fresh");
        ConfigLoader.seed(fresh, null);
        Path dir = dev15("bounties.yaml");
        ConfigLoader.seed(dir, null);
        assertEquals(read(fresh), read(dir), "nothing changed");
        try (Stream<Path> paths = Files.walk(dir)) { for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p); }

        dev15("states/blight.yaml", "bounties.yaml");
        edit(dir.resolve("settings.yaml"), "autosave-seconds: 60", "autosave-seconds: 90   # slow disk", "webhooks:\n  enabled: false", "webhooks:\n  enabled: true", "CHANGE_ME", "secret");
        edit(dir.resolve("hardship.yaml"), "warning: 2m", "warning: 3m");
        edit(dir.resolve("states/blight.yaml"), "Blight", "Rot");
        Files.createDirectories(dir.resolve("scourges/ideas"));
        Files.writeString(dir.resolve("scourges/ideas/one.txt"), "a baker");
        Files.writeString(dir.resolve("scourges/mine.yaml"), "name: Mine\nmob: husk\nhealth: 50\n");
        edit(dir.resolve("storage/defaults/loot.yaml"), "rolls: 4", "rolls: 9");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        FafConfig c = load(dir);
        assertEquals(90, c.settings().autosaveSeconds());
        assertTrue(c.webhooks().enabled());
        assertEquals(7, c.hardship().champions().size());
        assertTrue(Files.readString(dir.resolve("advanced/states/blight.yaml")).contains("Rot"));
        assertEquals("a baker", Files.readString(dir.resolve("advanced/scourges/ideas/one.txt")));
        for (String gone : List.of("states", "scourges", "bounties.yaml", "storage/defaults")) assertFalse(Files.exists(dir.resolve(gone)), gone);
        assertTrue(Files.readString(dir.resolve("storage/backups/edited-defaults/loot.yaml")).contains("rolls: 9"));
        // What the two edited files say about the folder is right again, and nothing else in them changed.
        for (String f : List.of("settings.yaml", "hardship.yaml")) {
            String text = Files.readString(dir.resolve(f));
            assertTrue(text.contains("#   advanced/") && !text.contains("/faf config"), text.substring(0, 900));
            assertTrue(Files.exists(dir.resolve("storage/backups/before-1.0-dev.16/" + f)), f);
        }
        assertTrue(Files.readString(dir.resolve("settings.yaml")).contains("90   # slow disk"));
        assertTrue(log.stream().anyMatch(l -> l.contains("are in advanced/ now") && l.contains("states/blight.yaml") && !l.contains("bounties.yaml")), log.toString());

        TreeMap<String, String> after = read(dir);
        log.clear();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(after, read(dir), "the next start changes nothing");
        assertEquals(List.of(), log);
    }

    @Test
    void aFilePutWhereItUsedToBeIsUsedUnlessTheOtherWasChanged() throws Exception {
        Path dir = root.resolve("new");
        ConfigLoader.seed(dir, null);
        edit(dir.resolve("advanced/bounties.yaml"), "count: 10", "count: 12");
        Files.writeString(dir.resolve("bounties.yaml"), "old: 1\n");
        Files.writeString(dir.resolve("blighted.yaml"), "bonus-loot: 3\n");
        ConfigLoader.seed(dir, null);
        assertTrue(Files.readString(dir.resolve("advanced/bounties.yaml")).contains("count: 12"));
        assertEquals("old: 1\n", Files.readString(dir.resolve("storage/backups/before-1.0-dev.16/bounties.yaml")));
        assertEquals("bonus-loot: 3\n", Files.readString(dir.resolve("advanced/blighted.yaml")));
        assertFalse(Files.exists(dir.resolve("bounties.yaml")) || Files.exists(dir.resolve("blighted.yaml")));
        ConfigLoader.seed(dir, null);
        assertEquals("bonus-loot: 3\n", Files.readString(dir.resolve("advanced/blighted.yaml")), "it is the owner's");
    }

    @Test
    void filesFollowDefaultsUntilTheyAreChangedAndADeletedOneComesBack() throws Exception {
        Path dir = root.resolve("new");
        ConfigLoader.seed(dir, null);
        String blight = Files.readString(dir.resolve("advanced/states/blight.yaml"));

        // As if an earlier version had written these three, and the owner changed one since.
        Path written = dir.resolve("storage/written.json");
        TreeMap<String, String> record = new Gson().fromJson(Files.readString(written), new TypeToken<TreeMap<String, String>>() {}.getType());
        for (String f : List.of("loot.yaml", "advanced/states/blight.yaml", "advanced/bounties.yaml")) {
            Files.writeString(dir.resolve(f), "old: 1\n");
            record.put(f, hash("old: 1\n"));
            record.put("default:" + f, hash("old: 1\n"));
        }
        Files.writeString(written, new Gson().toJson(record));
        Files.writeString(dir.resolve("advanced/bounties.yaml"), "old: 2\n");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(blight, Files.readString(dir.resolve("advanced/states/blight.yaml")));
        assertEquals("old: 2\n", Files.readString(dir.resolve("advanced/bounties.yaml")));
        assertTrue(log.stream().anyMatch(l -> l.contains("had not changed them: ") && l.contains("states/blight.yaml") && l.contains("loot.yaml")), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.contains("Yours are used as they are: advanced/bounties.yaml")), log.toString());
        log.clear();
        Files.delete(dir.resolve("advanced/bounties.yaml"));
        assertEquals(List.of("advanced/bounties.yaml"), ConfigFolder.restore(dir));
        assertEquals(List.of(), ConfigFolder.restore(dir));
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(List.of(), log);
    }

    @Test
    void missingOptionsAreAddedOnceToFilesThatWereChanged() throws Exception {
        Path fresh = root.resolve("fresh");
        ConfigLoader.seed(fresh, null);
        Path dir = root.resolve("dev.16");
        ConfigLoader.seed(dir, null);
        copy("dev.16", dir);
        try (Stream<Path> files = Files.list(dir.resolve("scourges"))) {
            for (Path f : files.toList()) Files.move(f, dir.resolve("advanced/scourges").resolve(f.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Files.delete(dir.resolve("scourges"));
        Files.move(dir.resolve("bounties.yaml"), dir.resolve("advanced/bounties.yaml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.delete(dir.resolve("storage/written.json"));
        Path starved = dir.resolve("advanced/scourges/starved.yaml"), baker = dir.resolve("advanced/scourges/baker.yaml"), broken = dir.resolve("advanced/scourges/broken.yaml");
        edit(starved, "health: 80", "health: 90   # tougher\ntotems: 3");
        edit(dir.resolve("hardship.yaml"), "blighted: 2%", "blighted: 5%");
        Files.writeString(baker, "mob: husk\nhealth: 50\n");
        Files.writeString(broken, "mob: husk\nhealth: lots\n");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        HardshipConfig now = ConfigLoader.loadAtStartup(dir, new ArrayList<>()).hardship();
        assertEquals(90, now.champions().get("starved").health());
        assertEquals(3, now.champions().get("starved").totems());

        String text = Files.readString(starved);
        assertTrue(text.contains("health: 90   # tougher\n") && text.contains("totems: 3\n") && text.contains("follow-range: 64 "), text);
        assertTrue(Files.readString(baker).contains("totems: 1 "));
        assertTrue(Files.readString(dir.resolve("hardship.yaml")).contains("famine_1: { blighted: 5%, illusioners: 0% }"));
        assertEquals(Files.readString(fresh.resolve("advanced/scourges/mirage.yaml")), Files.readString(dir.resolve("advanced/scourges/mirage.yaml")));
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.18/advanced/scourges/baker.yaml")).equals("mob: husk\nhealth: 50\n"));
        assertEquals("mob: husk\nhealth: lots\n", Files.readString(broken));
        assertTrue(log.stream().anyMatch(l -> l.startsWith("What is new in this version was added") && l.contains("starved") && !l.contains("mirage")), log.toString());
        assertTrue(log.stream().noneMatch(l -> l.contains("new defaults for files you changed")), log.toString());

        // Taken out again, it stays out. Once the broken one is corrected, it gets them too.
        Files.writeString(baker, "mob: husk\nhealth: 50\n");
        Files.writeString(broken, "mob: husk\nhealth: 20\n");
        log.clear();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals("mob: husk\nhealth: 50\n", Files.readString(baker));
        assertTrue(Files.readString(broken).contains("health: 20\n") && Files.readString(broken).contains("totems: 1 "));
        log.clear();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(List.of(), log);
    }

    /** A 1.0-dev.17 folder that nobody changed. */
    private Path dev17() throws Exception {
        Path dir = root.resolve("dev.17");
        ConfigLoader.seed(dir, null);
        Path written = dir.resolve("storage/written.json");
        TreeMap<String, String> record = new Gson().fromJson(Files.readString(written), new TypeToken<TreeMap<String, String>>() {}.getType());
        for (String name : ConfigLoader.shippedFiles()) {
            try (var in = getClass().getResourceAsStream("/earlier/1.0-dev.17/" + name)) {
                if (in == null) continue;
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                Files.writeString(dir.resolve(name), text);
                record.put(name, hash(text));
                record.put("default:" + name, hash(text));
            }
        }
        record.replaceAll((k, v) -> k.startsWith("options:") ? "1.0-dev.17" : v);
        Files.writeString(written, new Gson().toJson(record));
        return dir;
    }

    @Test
    void whatIsNewInDev18ComesIntoFilesThatWereChanged() throws Exception {
        Path fresh = root.resolve("fresh");
        ConfigLoader.seed(fresh, null);
        Path dir = dev17();
        ConfigLoader.seed(dir, null);
        assertEquals(read(fresh), read(dir), "nothing changed");

        dev17();
        edit(dir.resolve("hardship.yaml"), "chance: 75%", "chance: 60%   # ours", "warning: 2m ", "warning: 3m ");
        edit(dir.resolve("loot.yaml"), "item: \"minecraft:emerald\", count: 4-8", "item: \"minecraft:emerald\", count: 9", "  rolls: 4", "  rolls: 9");
        edit(dir.resolve("advanced/blighted.yaml"), "bonus-loot: 4", "bonus-loot: 7");
        edit(dir.resolve("advanced/bounties.yaml"), "count: 10", "count: 12   # more", "bounties:\n", "bounties:\n  mine:\n    name: \"Mine\"\n    objective: kill_blighted\n    count: 2\n    states: [blight]\n    rewards:\n      - { item: \"minecraft:dirt\" }\n");
        edit(dir.resolve("advanced/scourges/starved.yaml"), "health: 80", "health: 90", "warning: 0.5s", "warning: 0.6s");
        edit(dir.resolve("advanced/scourges/hollow.yaml"), "damage: 9\n", "damage: 12\n");
        Files.writeString(dir.resolve("loot.yaml"), Files.readString(dir.resolve("loot.yaml")).replace("\n", "\r\n"));
        Path baker = dir.resolve("advanced/scourges/baker.yaml");
        Files.writeString(baker, "mob: husk\nhealth: 50\n");
        edit(dir.resolve("storage/written.json"), "{", "{\"options:advanced/scourges/baker.yaml\": \"1.0-dev.17\",");
        List<String> log = new ArrayList<>();
        ConfigLoader.seed(dir, (level, message) -> log.add(level + " " + message));
        assertTrue(log.stream().noneMatch(l -> l.startsWith("WARN") || l.contains("new defaults for files you changed")), log.toString());
        HardshipConfig h = load(dir).hardship(), now = load(fresh).hardship();

        String hardship = Files.readString(dir.resolve("hardship.yaml"));
        assertTrue(hardship.contains("chance: 60%   # ours") && hardship.contains("\nhunt:\n  enabled: true\n") && hardship.contains("  health-per-player: 70% "), hardship);
        assertTrue(hardship.contains("# Once a Blight's first Scourge is defeated") && !hardship.contains("never more than one"), "comments too");
        assertEquals(now.hardship().hunt(), h.hardship().hunt());
        assertEquals(180, h.hardship().champion().warningSeconds());

        String loot = Files.readString(dir.resolve("loot.yaml"));
        assertTrue(loot.contains("count: 9 }\r\n") && !loot.replace("\r\n", "").contains("\n"));
        assertEquals(9, h.loot().champion().rolls());
        assertEquals(now.loot().champion().pool().size(), h.loot().champion().pool().size());
        assertEquals(now.loot().bonus(), h.loot().bonus());

        assertEquals(7, h.blighted().bonusLoot());
        assertEquals(now.blighted().spoils(), h.blighted().spoils());
        assertEquals(now.blighted().food(), h.blighted().food());

        assertEquals(12, h.bounties().bounties().size());
        assertEquals(12, h.bounties().bounties().values().stream().filter(b -> !b.id().equals("mine")).mapToInt(b -> b.count()).filter(c -> c == 12).findFirst().orElse(0));
        String bounties = Files.readString(dir.resolve("advanced/bounties.yaml"));
        assertTrue(bounties.contains("count: 12   # more") && bounties.contains("\nrotation: 3\n") && bounties.contains("#   deathless"), bounties);
        assertTrue(bounties.contains("    objective: kill_blighted\n    rotates: false\n    deathless: false\n    count: 2\n"), "also theirs can rotate");

        Champion starved = h.champions().get("starved"), hollow = h.champions().get("hollow");
        assertEquals(90, starved.health());
        assertEquals(9, starved.damage(), "left at the old default");
        assertEquals(0, starved.phases().size(), "its abilities were changed, so how it fights stays");
        assertEquals(12, hollow.damage());
        assertEquals(240, hollow.health());
        assertEquals(now.champions().get("hollow").phases(), hollow.phases());
        assertEquals(now.champions().get("hollow").abilities(), hollow.abilities());
        assertEquals("mob: husk\nhealth: 50\n", Files.readString(baker), "options taken out before are not added again");
        assertTrue(Files.readString(dir.resolve("storage/backups/before-1.0-dev.18/hardship.yaml")).contains("never more than one"));

        // Taken out, it stays out.
        edit(dir.resolve("advanced/bounties.yaml"), "rotation: 3\n", "");
        TreeMap<String, String> after = read(dir);
        log.clear();
        ConfigLoader.seed(dir, (level, message) -> log.add(message));
        assertEquals(after, read(dir), "the next start changes nothing");
        assertEquals(List.of(), log);
    }

    @Test
    void whoWantsNoScourgesGetsNoHunt() throws Exception {
        Path dir = dev17();
        edit(dir.resolve("hardship.yaml"), "chance: 75%", "chance: 0%");
        assertFalse(ConfigLoader.loadAtStartup(dir, new ArrayList<>()).hardship().hardship().hunt().enabled());
        ConfigLoader.seed(dir, null);
        assertFalse(load(dir).hardship().hardship().hunt().enabled());
        assertTrue(Files.readString(dir.resolve("hardship.yaml")).contains("\nhunt:\n  enabled: false\n"));
    }
}
