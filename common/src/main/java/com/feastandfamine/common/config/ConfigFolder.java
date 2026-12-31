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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * What is in the configuration folder, and how it gets there.
 *
 * <pre>
 * settings.yaml, balancing.yaml, hardship.yaml, loot.yaml   always here
 * states/, scourges/, blighted.yaml, bounties.yaml          only what the owner took out to edit, and their own Scourges
 * storage/defaults/   every file as this version has it, to read
 * storage/backups/    what migrations replaced
 * storage/written.json   what this class wrote, to recognise files nobody changed
 * </pre>
 *
 * A file that is not in the folder has its default. A file the owner never changed follows the
 * defaults of a new version; one they changed is theirs, and only migrations touch it.
 */
public final class ConfigFolder {

    /** The files that are always in the folder. */
    public static final List<String> MAIN = List.of(ConfigLoader.SETTINGS, ConfigLoader.BALANCING, "hardship.yaml", "loot.yaml");
    public static final String STORAGE = "storage";
    public static final String DEFAULTS = STORAGE + "/defaults";
    public static final String BACKUPS = STORAGE + "/backups";
    /** The backup folder of the move to this layout. */
    static final String BEFORE = "before-1.0-dev.15";
    private static final String WRITTEN = STORAGE + "/written.json";
    static final String OLD_WEBHOOKS = "webhooks.yaml";
    private static final String OLD_LINK = "link.yaml", OLD_TOKEN = "link-token";
    private static final String WEBHOOKS_BEGIN = "# --- Webhooks ---";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path dir;
    private final Logger logger;
    /** SHA-256 by file of what was last written, also below {@link #DEFAULTS}. */
    private final Map<String, String> written = new TreeMap<>();
    private final boolean first;
    private final List<String> created = new ArrayList<>();
    private final List<String> updated = new ArrayList<>();
    private final List<String> removed = new ArrayList<>();
    private final List<String> newer = new ArrayList<>();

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
        return EARLIER.getOrDefault(name, Set.of()).contains(hash(new String(bytes, StandardCharsets.UTF_8)));
    }

    /** Creates, migrates and updates the folder. Returns the files it created. */
    static List<String> prepare(Path dir, Logger logger) throws IOException {
        Files.createDirectories(dir);
        ConfigFolder f = new ConfigFolder(dir, logger);
        f.tidy();
        f.follow();
        f.webhooks();
        f.link();
        f.main();
        f.defaults();
        f.remember();
        f.report();
        return f.created;
    }

    // --- what the owner can ask for ------------------------------------------------------------

    /** The files that are not in the folder, so that they have their defaults. */
    public static List<String> hidden(Path dir) {
        return ConfigLoader.shippedFiles().stream().filter(f -> !Files.exists(dir.resolve(f))).toList();
    }

    /** The shipped file that {@code typed} means ({@code states/blight.yaml}, {@code states/blight} or {@code blight}), or null. */
    public static String find(String typed) {
        String name = typed.strip().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (name.endsWith(".yaml")) name = name.substring(0, name.length() - 5);
        for (String file : ConfigLoader.shippedFiles()) {
            String id = file.substring(0, file.length() - 5);
            if (id.equals(name) || id.substring(id.indexOf('/') + 1).equals(name)) return file;
        }
        return null;
    }

    /** Puts the default of {@code file} into the folder, where it can be edited. False if it is there already. */
    public static boolean takeOut(Path dir, String file) throws IOException {
        if (!ConfigLoader.shippedFiles().contains(file)) throw new IllegalArgumentException(file);
        if (Files.exists(dir.resolve(file))) return false;
        ConfigFolder f = new ConfigFolder(dir, null);
        f.write(file, shipped(file));
        f.remember();
        return true;
    }

    /** The text of a file as it comes with the mod, or null. */
    static String shipped(String name) throws IOException {
        try (InputStream in = ConfigFolder.class.getResourceAsStream("/autogen/" + name)) {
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

    /** Files nobody changed get the current default, or leave the folder when they came with the old layout. */
    private void follow() throws IOException {
        for (String name : ConfigLoader.shippedFiles()) {
            Path file = dir.resolve(name);
            if (!Files.isRegularFile(file)) continue;
            String now = shipped(name);
            boolean current = same(file, now);
            if (!current && !untouched(name, file)) {
                String before = written.get(DEFAULTS + "/" + name);
                if (before != null && !before.equals(hash(now))) newer.add(name);
                written.remove(name);
            } else if (first && !MAIN.contains(name)) {
                Files.delete(file);
                removed.add(name);
            } else if (current) {
                written.put(name, hash(now));
            } else {
                write(name, now);
                updated.add(name);
            }
        }
        for (String folder : List.of("states", "scourges")) {
            Path p = dir.resolve(folder);
            if (Files.isDirectory(p) && empty(p)) Files.delete(p);
        }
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
        if (Files.exists(target)) backup(target, ConfigLoader.SETTINGS);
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

    private void main() throws IOException {
        for (String name : MAIN) {
            if (Files.exists(dir.resolve(name))) continue;
            write(name, shipped(name));
            created.add(name);
        }
    }

    /** Writes the copies to read. A change somebody made there by mistake is kept, because it does nothing there. */
    private void defaults() throws IOException {
        Path folder = dir.resolve(DEFAULTS);
        Set<Path> wanted = new LinkedHashSet<>();
        for (String name : ConfigLoader.shippedFiles()) {
            String key = DEFAULTS + "/" + name, now = shipped(name);
            Path file = folder.resolve(name);
            wanted.add(file);
            if (Files.exists(file)) {
                if (same(file, now)) {
                    written.put(key, hash(now));
                    continue;
                }
                String text = text(file);
                if (text == null || !hash(text).equals(written.get(key))) {
                    Path kept = free(dir.resolve(BACKUPS).resolve("edited-defaults").resolve(name));
                    Files.createDirectories(kept.getParent());
                    Files.move(file, kept);
                    logger.warn(key + " was edited, but it is only there to read. Your copy is in " + BACKUPS + "/edited-defaults/. "
                            + "To change that file, run /faf config edit " + name + " and edit the one that makes");
                }
            }
            write(key, now);
        }
        written.keySet().removeIf(k -> k.startsWith(DEFAULTS) && !wanted.contains(dir.resolve(k)) && !Files.exists(dir.resolve(k)));
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path p : files.filter(Files::isRegularFile).toList()) {
                String key = DEFAULTS + "/" + folder.relativize(p).toString().replace('\\', '/');
                if (!wanted.contains(p) && written.remove(key) != null) Files.delete(p); // this version no longer has it
            }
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
        if (!created.isEmpty()) logger.info("Created default " + String.join(", ", created) + " in " + dir);
        if (!removed.isEmpty()) {
            logger.info("The configuration folder has only what you change now. " + removed.size() + " files you had not changed are gone from it and keep "
                    + "their defaults: " + String.join(", ", removed) + ". To change one, run /faf config edit <file>");
        }
        if (!updated.isEmpty()) logger.info("Updated to this version's defaults, because you had not changed them: " + String.join(", ", updated));
        if (!newer.isEmpty()) {
            logger.info("This version has new defaults for files you changed. Yours are used as they are: " + String.join(", ", newer)
                    + ". The new ones are in " + DEFAULTS + "/");
        }
    }

    // --- files ---------------------------------------------------------------------------------

    private boolean untouched(String name, Path file) throws IOException {
        String text = text(file);
        if (text == null) return false;
        String hash = hash(text);
        return hash.equals(written.get(name)) || EARLIER.getOrDefault(name, Set.of()).contains(hash);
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

    private void backup(Path file, String name) throws IOException {
        Path to = free(dir.resolve(BACKUPS).resolve(BEFORE).resolve(name));
        Files.createDirectories(to.getParent());
        Files.copy(file, to, StandardCopyOption.COPY_ATTRIBUTES);
    }

    private void move(Path file, String name) throws IOException {
        backup(file, name);
        Files.delete(file);
    }

    static Path free(Path wanted) {
        Path p = wanted;
        for (int i = 2; Files.exists(p); i++) p = wanted.resolveSibling(wanted.getFileName() + "." + i);
        return p;
    }

    private static boolean empty(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) { return files.findAny().isEmpty(); }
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
