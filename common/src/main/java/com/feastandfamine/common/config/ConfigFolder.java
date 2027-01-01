package com.feastandfamine.common.config;

import com.feastandfamine.common.Logger;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * What is in the configuration folder, and how it gets there.
 *
 * <pre>
 * settings.yaml, balancing.yaml, hardship.yaml, loot.yaml   what most servers change
 * advanced/           everything else: states/, scourges/ (also the owner's own), blighted.yaml, bounties.yaml
 * storage/backups/    what migrations replaced
 * storage/written.json   what this class wrote, to recognise files nobody changed
 * </pre>
 *
 * A file that is missing has its default, and is written again. A file the owner never changed follows the
 * defaults of a new version; one they changed is theirs, and only migrations touch it.
 */
public final class ConfigFolder {

    /** The folder of the files that few servers change. */
    static final String ADVANCED = "advanced/";
    /** What was beside settings.yaml until 1.0-dev.15. */
    private static final List<String> MOVED = List.of("states", "scourges", "blighted.yaml", "bounties.yaml");
    public static final String STORAGE = "storage";
    /** Copies to read, which 1.0-dev.15 had. */
    private static final String OLD_DEFAULTS = STORAGE + "/defaults";
    /** Before a file's name in the record: the default this version has for it. */
    private static final String DEFAULT = "default:";
    /** Before a file's name in the record: which missing options were added to it. Once, so that the owner can take them out again. */
    private static final String OPTIONS = "options:", OPTIONS_NOW = "1.0-dev.18";
    /** The defaults as they were before the last change to them: what owners who changed a file started from. */
    private static final String EARLIER_TEXTS = "/earlier/1.0-dev.17/";
    public static final String BACKUPS = STORAGE + "/backups";
    /** The backup folders of the move of the webhooks, and of the move to {@link #ADVANCED}. */
    private static final String BEFORE = "before-1.0-dev.15", BEFORE_ADVANCED = "before-1.0-dev.16",
            BEFORE_OPTIONS = "before-1.0-dev.18", RESET = "reset";
    private static final String WRITTEN = STORAGE + "/written.json";
    static final String OLD_WEBHOOKS = "webhooks.yaml";
    private static final String OLD_LINK = "link.yaml", OLD_TOKEN = "link-token";
    private static final String WEBHOOKS_BEGIN = "# --- Webhooks ---";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path dir;
    private final Logger logger;
    /** SHA-256 by file of what was last written, and of the defaults ({@link #DEFAULT}). */
    private final Map<String, String> written = new TreeMap<>();
    private final boolean first;
    private final List<String> created = new ArrayList<>();
    private final List<String> updated = new ArrayList<>();
    private final List<String> moved = new ArrayList<>();
    private final List<String> newer = new ArrayList<>();
    private final List<String> completed = new ArrayList<>();
    private final List<String> unable = new ArrayList<>();

    private ConfigFolder(Path dir, Logger logger) throws IOException {
        this.dir = dir;
        this.logger = logger == null ? Logger.NOOP : logger;
        Path record = dir.resolve(WRITTEN);
        first = !Files.exists(record);
        if (!first) {
            try {
                Map<String, String> read = GSON.fromJson(Files.readString(record), new TypeToken<Map<String, String>>() {}.getType());
                if (read != null) written.putAll(read);
            } catch (JsonParseException | IOException e) {
                this.logger.warn(WRITTEN + " cannot be read, so files nobody changed may be taken for edited ones");
            }
        }
    }

    /** SHA-256 of what versions up to 1.0-dev.14 wrote, by file. */
    private static final Map<String, Set<String>> EARLIER = readEarlier();

    private static Map<String, Set<String>> readEarlier() {
        Map<String, Set<String>> out = new HashMap<>();
        try (InputStream in = ConfigFolder.class.getResourceAsStream("/earlier-defaults.txt")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.strip().split(" +", 2);
                if (parts.length == 2 && !line.startsWith("#")) out.computeIfAbsent(parts[1], k -> new LinkedHashSet<>()).add(parts[0]);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out;
    }

    /** Whether a version up to 1.0-dev.14 wrote exactly this. */
    static boolean earlier(String name, byte[] bytes) {
        return earlier(name, hash(new String(bytes, StandardCharsets.UTF_8)));
    }

    /** The record of earlier versions has the names of their layout. */
    private static boolean earlier(String name, String hash) {
        return EARLIER.getOrDefault(name.startsWith(ADVANCED) ? name.substring(ADVANCED.length()) : name, Set.of()).contains(hash);
    }

    /** Creates, migrates and updates the folder. Returns the files it created. */
    static List<String> prepare(Path dir, Logger logger) throws IOException {
        Files.createDirectories(dir);
        ConfigFolder f = new ConfigFolder(dir, logger);
        f.tidy();
        f.advanced();
        f.oldDefaults();
        f.follow();
        f.webhooks();
        f.comments();
        f.link();
        f.create();
        f.options();
        f.remember();
        f.report();
        return f.created;
    }

    /** Writes the default of every file that is not there. A reload does this too, so that deleting a file resets it. */
    public static List<String> restore(Path dir) throws IOException {
        ConfigFolder f = new ConfigFolder(dir, null);
        f.create();
        if (!f.created.isEmpty()) f.remember();
        return f.created;
    }

    /**
     * The file somebody means: {@code loot}, {@code starved.yaml}, {@code scourges/starved} or
     * {@code advanced/scourges/starved.yaml}. Null when the mod has no such file.
     */
    public static String find(String wanted) {
        String w = bare(wanted);
        for (String name : ConfigLoader.shippedFiles()) if (bare(name).equals(w) || shortName(name).equals(w)) return name;
        return null;
    }

    /** What {@link #find} takes, one word for each file. */
    public static List<String> names() { return ConfigLoader.shippedFiles().stream().map(ConfigFolder::shortName).toList(); }

    /** Whether this is a Scourge that the owner made, which has no default. */
    public static boolean own(Path dir, String wanted) {
        String id = bare(wanted).replaceFirst("^scourges/", "");
        return find(wanted) == null && HardshipLoader.CHAMPION_ID.matcher(id).matches() && Files.exists(dir.resolve(HardshipLoader.CHAMPIONS + id + ".yaml"));
    }

    private static String bare(String name) {
        return name.strip().toLowerCase(java.util.Locale.ROOT).replace('\\', '/').replaceFirst("^" + ADVANCED, "").replaceFirst("\\.ya?ml$", "");
    }

    private static String shortName(String name) { return bare(name).substring(bare(name).lastIndexOf('/') + 1); }

    /**
     * Gives one file ({@link #find}) its default again.
     *
     * @return where the one that was there is now, from the configuration folder; "" when there was none, null when it was the default already
     */
    public static String reset(Path dir, String name) throws IOException {
        ConfigFolder f = new ConfigFolder(dir, null);
        Path file = dir.resolve(name);
        String now = shipped(name), kept = "";
        if (Files.exists(file)) {
            if (same(file, now)) return null;
            kept = dir.relativize(f.backup(file, RESET, name)).toString().replace('\\', '/');
        }
        f.write(name, now);
        f.written.put(DEFAULT + name, hash(now));
        f.written.put(OPTIONS + name, OPTIONS_NOW);
        f.remember();
        return kept;
    }

    /** The text of a file as it comes with the mod, or null. */
    static String shipped(String name) throws IOException { return resource("/autogen/" + name); }

    private static String resource(String path) throws IOException {
        try (InputStream in = ConfigFolder.class.getResourceAsStream(path)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // --- the steps -----------------------------------------------------------------------------

    /** Backups of earlier versions, and files that nothing has read for a long time, go to {@link #BACKUPS}. */
    private void tidy() throws IOException {
        List<Path> old = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path p : entries) {
                String name = p.getFileName().toString();
                if (name.startsWith("before-1.0-") || name.contains(ConfigLoader.LEGACY_SUFFIX) || ConfigLoader.LEGACY_FILES.contains(name)) old.add(p);
            }
        }
        for (Path p : old) {
            Path to = free(dir.resolve(BACKUPS).resolve(p.getFileName().toString()));
            Files.createDirectories(to.getParent());
            Files.move(p, to);
            logger.info("Moved " + p.getFileName() + " to " + BACKUPS + "/");
        }
    }

    /** What was beside settings.yaml goes to {@link #ADVANCED}, with everything in its folders. */
    private void advanced() throws IOException {
        for (String old : MOVED) {
            Path from = dir.resolve(old);
            if (!Files.isDirectory(from)) {
                if (Files.exists(from)) advance(from, old);
                continue;
            }
            List<Path> entries;
            try (Stream<Path> list = Files.list(from)) { entries = list.sorted().toList(); }
            for (Path p : entries) advance(p, old + "/" + p.getFileName());
            Files.delete(from);
        }
    }

    private void advance(Path from, String old) throws IOException {
        String name = ADVANCED + old, hash = written.remove(old);
        Path to = dir.resolve(name);
        boolean file = Files.isRegularFile(from), edited = !file || !(untouched(old, from) || text(from) != null && hash(text(from)).equals(hash));
        if (Files.exists(to)) {
            if (!edited) {
                Files.delete(from);
                return;
            }
            String now = shipped(name);
            if (!file || !Files.isRegularFile(to) || now == null || !same(to, now) && !untouched(name, to)) {
                Path kept = free(dir.resolve(BACKUPS).resolve(BEFORE_ADVANCED).resolve(old));
                Files.createDirectories(kept.getParent());
                Files.move(from, kept);
                logger.warn(name + " exists already and is used. " + old + " is in " + BACKUPS + "/" + BEFORE_ADVANCED + "/");
                return;
            }
        }
        Files.createDirectories(to.getParent());
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        written.remove(name);
        if (hash != null) written.put(name, hash);
        if (edited) moved.add(name);
    }

    /** The copies of the defaults are not needed when every file is there. One that somebody edited is kept. */
    private void oldDefaults() throws IOException {
        Path folder = dir.resolve(OLD_DEFAULTS);
        if (Files.isDirectory(folder)) {
            List<Path> all;
            try (Stream<Path> walk = Files.walk(folder)) { all = walk.sorted(Comparator.reverseOrder()).toList(); }
            for (Path p : all) {
                String name = folder.relativize(p).toString().replace('\\', '/');
                if (Files.isRegularFile(p) && !untouched(OLD_DEFAULTS + "/" + name, p)) {
                    Path kept = free(dir.resolve(BACKUPS).resolve("edited-defaults").resolve(name));
                    Files.createDirectories(kept.getParent());
                    Files.move(p, kept);
                    logger.warn(OLD_DEFAULTS + "/" + name + " was edited, but was never read. It is in " + BACKUPS + "/edited-defaults/");
                } else {
                    Files.delete(p);
                }
            }
        }
        written.keySet().removeIf(k -> k.startsWith(OLD_DEFAULTS));
    }

    /** What edited files say about the folder. Only comments change. */
    private void comments() throws IOException {
        for (String name : List.of(ConfigLoader.SETTINGS, HardshipLoader.HARDSHIP)) {
            Path file = dir.resolve(name);
            String text = Files.isRegularFile(file) ? text(file) : null, now = shipped(name);
            if (text == null || same(file, now)) continue;
            String next = text.replace("\r\n", "\n");
            if (name.equals(ConfigLoader.SETTINGS)) {
                if (next.contains("/faf config edit")) next = overview(next, now);
            } else {
                next = next.replace(OLD_ASK, NEW_ASK);
                for (String[] line : LINES) next = next.replace(line[0], line[1]);
            }
            if (next.equals(text.replace("\r\n", "\n"))) continue;
            try {
                if (!mapping(next).equals(mapping(text))) continue;
            } catch (YAMLException e) {
                continue; // whoever loads it says what is wrong
            }
            backup(file, BEFORE_ADVANCED, name);
            write(name, next);
            written.remove(name);
        }
    }

    /** Brings the options of this version into files the owner changed or made ({@link MissingOptions}, {@link NewDefaults}). */
    private void options() throws IOException {
        Set<String> names = new LinkedHashSet<>(List.of(HardshipLoader.HARDSHIP, HardshipLoader.LOOT, HardshipLoader.BLIGHTED, HardshipLoader.BOUNTIES));
        Path folder = dir.resolve(HardshipLoader.CHAMPIONS);
        if (Files.isDirectory(folder)) {
            try (Stream<Path> files = Files.list(folder)) {
                files.map(p -> p.getFileName().toString()).sorted().filter(n -> n.endsWith(".yaml")
                        && HardshipLoader.CHAMPION_ID.matcher(n.substring(0, n.length() - ".yaml".length())).matches())
                        .forEach(n -> names.add(HardshipLoader.CHAMPIONS + n));
            }
        }
        for (String name : names) {
            Path file = dir.resolve(name);
            if (OPTIONS_NOW.equals(written.get(OPTIONS + name)) || !Files.isRegularFile(file)) continue;
            String text = text(file), now = shipped(name);
            if (text == null) continue;
            if (now == null || !same(file, now)) {
                HardshipConfig before = MissingOptions.read(name, text);
                if (before == null) continue; // not now: it has a problem that the owner will correct
                String next = MissingOptions.add(name, text, !written.containsKey(OPTIONS + name)), old = resource(EARLIER_TEXTS + name);
                if (next != null && now != null && old != null) {
                    // Who wants no Scourges is not given a hunt for them.
                    if (name.equals(HardshipLoader.HARDSHIP) && !before.hardship().hunt().enabled()) now = now.replace("\nhunt:\n  enabled: true\n", "\nhunt:\n  enabled: false\n");
                    next = NewDefaults.merge(next, old, now);
                }
                if (next == null || MissingOptions.read(name, next) == null) {
                    unable.add(name);
                    next = text;
                }
                if (!next.equals(text)) {
                    backup(file, BEFORE_OPTIONS, name);
                    write(name, next);
                    written.remove(name);
                    completed.add(name);
                }
            }
            written.put(OPTIONS + name, OPTIONS_NOW);
        }
    }

    private static final String OLD_ASK = "# Get those that are not in this folder with /faf config edit <file>. A new file in scourges/ is a\n# Scourge of your own.\n";
    private static final String NEW_ASK = "# A new file in advanced/scourges/ is a Scourge of your own.\n";
    private static final String[][] LINES = {
            {"\n#   blighted.yaml     which", "\n#   advanced/blighted.yaml   which"},
            {"\n#   scourges/         one", "\n#   advanced/scourges/       one"},
            {"\n#   loot.yaml         what", "\n#   loot.yaml                what"},
            {"\n#   bounties.yaml     goals", "\n#   advanced/bounties.yaml   goals"}};

    /** Files nobody changed get the current default, or leave the folder when they came with the old layout. */
    private void follow() throws IOException {
        for (String name : ConfigLoader.shippedFiles()) {
            Path file = dir.resolve(name);
            if (!Files.isRegularFile(file)) continue;
            String now = shipped(name);
            boolean current = same(file, now);
            if (!current && !untouched(name, file)) {
                String before = written.get(DEFAULT + name);
                if (before != null && !before.equals(hash(now))) newer.add(name);
                written.remove(name);
            } else if (current) {
                written.put(name, hash(now));
            } else {
                write(name, now);
                updated.add(name);
            }
        }
        for (String name : ConfigLoader.shippedFiles()) written.put(DEFAULT + name, hash(shipped(name)));
    }

    /** {@code webhooks.yaml} becomes the section {@code webhooks} of settings.yaml. */
    private void webhooks() throws IOException {
        Path file = dir.resolve(OLD_WEBHOOKS), target = dir.resolve(ConfigLoader.SETTINGS);
        boolean there = Files.isRegularFile(file);
        boolean edited = there && !untouched(OLD_WEBHOOKS, file);
        String now = shipped(ConfigLoader.SETTINGS);
        boolean ours = !Files.exists(target) || same(target, now);
        if (!edited) {
            if (there) Files.delete(file);
            if (ours || !first) return;
        }
        String settings = ours ? now : text(target);
        String hooks = edited ? text(file) : null;
        String merged;
        try {
            if (settings == null || edited && hooks == null) throw new YAMLException("not UTF-8");
            Map<Object, Object> expected = mapping(settings);
            if (expected.containsKey("webhooks") && !ours) {
                if (!edited) return;
                move(file, OLD_WEBHOOKS);
                logger.warn("settings.yaml has webhooks: already, so webhooks.yaml is no longer read. It is in " + BACKUPS + "/" + BEFORE + "/");
                return;
            }
            String standard = now.substring(now.indexOf(WEBHOOKS_BEGIN));
            expected.put("webhooks", edited ? mapping(hooks) : mapping(standard).get("webhooks"));
            merged = (ours ? now.substring(0, now.indexOf(WEBHOOKS_BEGIN)) : overview(settings, now).stripTrailing() + "\n\n")
                    + (edited ? standard.substring(0, standard.indexOf("webhooks:\n")) + section(hooks) : standard);
            if (!expected.equals(mapping(merged))) throw new YAMLException("the two do not fit together");
        } catch (YAMLException e) {
            if (edited) {
                logger.warn("Webhooks are set in settings.yaml now, but webhooks.yaml could not be moved there, because one of the two is not valid. "
                        + "Correct it and restart; until then no webhook is sent");
            }
            return;
        }
        if (Files.exists(target)) backup(target, BEFORE, ConfigLoader.SETTINGS);
        write(ConfigLoader.SETTINGS, merged);
        written.remove(ConfigLoader.SETTINGS); // it has the owner's values
        if (!edited) return;
        updated.remove(ConfigLoader.SETTINGS);
        move(file, OLD_WEBHOOKS);
        logger.info("Webhooks are set in settings.yaml now, under webhooks:. Yours were moved there");
    }

    /** The list of files at the top of settings.yaml, as it is now. */
    private static String overview(String settings, String now) {
        String begin = "# The configuration is a folder:", end = "# Edit any file";
        int from = settings.indexOf(begin), to = settings.indexOf(end);
        if (from < 0 || to < from) return settings;
        return settings.substring(0, from) + now.substring(now.indexOf(begin), now.indexOf(end)) + settings.substring(to);
    }

    /** The old file one level deeper, without the comment at its top (settings.yaml has that). */
    private static String section(String hooks) {
        String text = hooks.replace("\uFEFF", "").replace("\r\n", "\n").replaceFirst("(?m)^---[ \\t]*\\n", "");
        text = text.replaceFirst("\\A(?:#[^\\n]*\\n)+", "").strip()
                .replace(" In HungerNet Bot, set the same value as\n# faf-id in server.yaml.", "")
                .replaceFirst("(?m)^ *# HungerNet Bot: webhook-secrets\\.hungercore in its data/config\\.yaml\\n", "");
        StringBuilder out = new StringBuilder("webhooks:\n");
        for (String line : text.split("\n")) out.append(line.isBlank() ? "" : "  " + line).append('\n');
        return out.toString();
    }

    /** The link to a website is the business of another mod now ({@code com.feastandfamine.api}). */
    private void link() throws IOException {
        Path file = dir.resolve(OLD_LINK), token = dir.resolve(OLD_TOKEN);
        boolean linked = Files.exists(token);
        if (Files.isRegularFile(file)) {
            if (untouched(OLD_LINK, file)) Files.delete(file);
            else move(file, OLD_LINK);
        }
        if (linked) {
            Files.delete(token);
            logger.info("Feast and Famine no longer links itself to a website, so its token was deleted. Hunger SMP Link 1.5.0 or newer does that now");
        }
    }

    private void create() throws IOException {
        for (String name : ConfigLoader.shippedFiles()) {
            if (Files.exists(dir.resolve(name))) continue;
            write(name, shipped(name));
            created.add(name);
        }
    }

    private void remember() throws IOException {
        Path file = dir.resolve(WRITTEN);
        String now = GSON.toJson(written) + "\n";
        if (Files.exists(file) && Files.readString(file).equals(now)) return;
        Files.createDirectories(file.getParent());
        Files.writeString(file, now);
    }

    private void report() {
        if (!moved.isEmpty()) logger.info("These files are in " + ADVANCED + " now: " + String.join(", ", moved));
        if (!created.isEmpty()) {
            logger.info("Created " + (created.size() == ConfigLoader.shippedFiles().size() ? "the default configuration" : "default " + String.join(", ", created))
                    + " in " + dir);
        }
        if (!updated.isEmpty()) logger.info("Updated to this version's defaults, because you had not changed them: " + String.join(", ", updated));
        if (!completed.isEmpty()) {
            logger.info("What is new in this version was added to files you changed: " + String.join(", ", completed)
                    + ". What you had set yourself is as it was. The files as they were are in " + BACKUPS + "/" + BEFORE_OPTIONS + "/");
        }
        if (!unable.isEmpty()) {
            logger.warn("What is new in this version could not be written into " + String.join(", ", unable)
                    + ", so these files stay as they are. New options work with their defaults; /faf config reset <file> writes the new file");
        }
        newer.removeAll(completed);
        newer.removeAll(unable);
        if (!newer.isEmpty()) {
            logger.info("This version has new defaults for files you changed. Yours are used as they are: " + String.join(", ", newer)
                    + ". /faf config reset <file> replaces one with the new default");
        }
    }

    // --- files ---------------------------------------------------------------------------------

    private boolean untouched(String name, Path file) throws IOException {
        String text = text(file);
        if (text == null) return false;
        String hash = hash(text);
        return hash.equals(written.get(name)) || earlier(name, hash);
    }

    private static boolean same(Path file, String text) throws IOException {
        String there = text(file);
        return there != null && hash(there).equals(hash(text));
    }

    /** The text of a file, or null when it is not UTF-8 (whoever loads it says so). */
    private static String text(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        String text = new String(bytes, StandardCharsets.UTF_8);
        return java.util.Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes) ? text : null;
    }

    private static Map<Object, Object> mapping(String yaml) {
        Object loaded = new Yaml().load(yaml);
        if (loaded == null) return new HashMap<>();
        if (!(loaded instanceof Map<?, ?> m)) throw new YAMLException("not a mapping");
        return new HashMap<>(m);
    }

    /** By way of a second file, so that a server that is stopped halfway does not leave half a file. */
    private void write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.writeString(part, text);
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        written.put(name, hash(text));
    }

    private Path backup(Path file, String before, String name) throws IOException {
        Path to = free(dir.resolve(BACKUPS).resolve(before).resolve(name));
        Files.createDirectories(to.getParent());
        Files.copy(file, to, StandardCopyOption.COPY_ATTRIBUTES);
        return to;
    }

    private void move(Path file, String name) throws IOException {
        backup(file, BEFORE, name);
        Files.delete(file);
    }

    static Path free(Path wanted) {
        Path p = wanted;
        for (int i = 2; Files.exists(p); i++) p = wanted.resolveSibling(wanted.getFileName() + "." + i);
        return p;
    }

    /** SHA-256 with \n line ends, because editors change those without anybody meaning to. */
    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
