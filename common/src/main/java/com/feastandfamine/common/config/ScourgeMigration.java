package com.feastandfamine.common.config;

import com.feastandfamine.common.Logger;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Brings the files of 1.0-dev.9 to 1.0-dev.12, which said champion, to what is read now. Only what is
 * out of date is rewritten in place, so values, order and comments stay, and the file is copied to
 * {@link #BACKUP} first. Files nobody changed are left to {@link ConfigFolder}.
 */
final class ScourgeMigration {

    static final String BACKUP = ConfigFolder.BACKUPS + "/before-1.0-dev.13";
    private static final String OLD_FOLDER = "champions";
    private static final List<String> SHARED = List.of(ConfigLoader.SETTINGS, "hardship.yaml", "loot.yaml", "bounties.yaml",
            ConfigFolder.OLD_WEBHOOKS);
    /** The weapons of the shipped Scourges, which no other file may have as well. */
    private static final Map<String, String> SHIPPED_WEAPONS = Map.of("windfall", "barren_gale", "tidebreaker", "drowned_king",
            "stormcaller", "drowned_king", "voidrender", "hollow", "shatterglass", "mirage", "famines_fang", "starved",
            "bow_of_decay", "withered_archer");
    private final Path dir;
    private final Set<String> weapons = new TreeSet<>();
    private final List<String> changed = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();

    private ScourgeMigration(Path dir) { this.dir = dir; }

    /** Returns the files that changed, by their current names. */
    static List<String> run(Path dir, Logger logger) throws IOException {
        ScourgeMigration m = new ScourgeMigration(dir);
        Path old = dir.resolve(OLD_FOLDER);
        boolean folder = Files.isDirectory(old);
        for (String name : SHARED) {
            if (Files.isRegularFile(dir.resolve(name))) m.file(dir.resolve(name), name, name, folder);
        }
        if (folder) m.folder(old);
        if (logger != null) {
            if (!m.changed.isEmpty()) {
                logger.info("Champions are called Scourges now. Updated " + String.join(", ", m.changed) + "; the old files are in " + BACKUP + "/");
            }
            m.problems.forEach(logger::warn);
        }
        return m.changed;
    }

    /** {@code champions/} becomes {@code scourges/}. It is deleted last, so that a start that was cut short is made up for. */
    private void folder(Path old) throws IOException {
        List<Path> files;
        try (Stream<Path> list = Files.list(old)) {
            files = list.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
        Files.createDirectories(dir.resolve("scourges"));
        boolean empty = true;
        for (Path from : files) {
            String file = from.getFileName().toString();
            String name = "scourges/" + file;
            Path to = dir.resolve(name);
            if (Files.exists(to)) {
                if (!Files.isRegularFile(from)) {
                    empty = false;
                    problems.add(OLD_FOLDER + "/" + file + " was left where it is, because " + name + " exists");
                    continue;
                }
                if (!ConfigFolder.earlier(name, Files.readAllBytes(from))) {
                    backup(from, OLD_FOLDER + "/" + file);
                    problems.add(name + " exists already and is used. Your " + OLD_FOLDER + "/" + file + " is in " + BACKUP + "/");
                }
                Files.delete(from);
            } else if (Files.isRegularFile(from) && file.endsWith(".yaml")) {
                if (ConfigFolder.earlier(name, Files.readAllBytes(from))) {
                    Files.move(from, to);
                    continue;
                }
                backup(from, OLD_FOLDER + "/" + file);
                Path part = dir.resolve(name + ".part");
                Files.copy(from, part, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                if (!file(part, name, null, true)) changed.add(name);
                Files.move(part, to);
                Files.delete(from);
            } else {
                Files.move(from, to);
            }
        }
        if (empty) Files.delete(old);
    }

    /**
     * Updates one file where it is.
     *
     * @param backup   its name in {@link #BACKUP}; null if it is there already
     * @param comments whether comments may still say champion
     * @return whether it changed
     */
    private boolean file(Path file, String name, String backup, boolean comments) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        if (ConfigFolder.earlier(name, bytes)) return false;
        String text = new String(bytes, StandardCharsets.UTF_8);
        // Whoever loads it says what is wrong with its encoding.
        if (!java.util.Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes)) return false;
        String next;
        try {
            next = rewrite(name, text, comments);
            new Yaml().load(next);
        } catch (YAMLException e) {
            if (comments) problems.add(name + " could not be updated, because it is not valid YAML. Correct it, and replace champion by scourge in it");
            return false;
        }
        if (next.equals(text)) return false;
        if (backup != null) backup(file, backup);
        Files.writeString(file, next);
        changed.add(name);
        return true;
    }

    private void backup(Path file, String name) throws IOException {
        Path to = dir.resolve(BACKUP).resolve(name);
        for (int i = 2; Files.exists(to); i++) to = dir.resolve(BACKUP).resolve(name + "." + i);
        Files.createDirectories(to.getParent());
        Files.copy(file, to, StandardCopyOption.COPY_ATTRIBUTES);
    }

    // --- the text of a file --------------------------------------------------------------------------

    private String rewrite(String name, String text, boolean comments) {
        String next = name.startsWith("scourges/") ? abilities(weapon(name, text)) : text;
        next = names(name, next);
        return comments || !next.equals(text) ? comments(next) : next;
    }

    /** Settings, values and placeholders that have a new name. */
    private static String names(String name, String text) {
        if (!(compose(text) instanceof MappingNode root)) return text;
        List<Node> out = new ArrayList<>();
        switch (name) {
            case ConfigLoader.SETTINGS -> key(value(root, "permissions"), "champion", out);
            case "hardship.yaml" -> key(root, "champion", out);
            case "loot.yaml" -> key(root, "champion-loot", out);
            case "bounties.yaml" -> {
                if (value(root, "bounties") instanceof MappingNode all) {
                    for (NodeTuple bounty : all.getValue()) {
                        key(bounty.getValueNode(), "champion", out);
                        if (value(bounty.getValueNode(), "objective") instanceof ScalarNode o && lower(o).contains("champion")) out.add(o);
                    }
                }
            }
            case ConfigFolder.OLD_WEBHOOKS -> {
                if (value(root, "endpoints") instanceof SequenceNode endpoints) {
                    for (Node endpoint : endpoints.getValue()) {
                        if (!(value(endpoint, "events") instanceof SequenceNode events)) continue;
                        for (Node event : events.getValue()) if (event instanceof ScalarNode e && lower(e).startsWith("faf_champion_")) out.add(e);
                    }
                }
            }
            default -> { }
        }
        List<Edit> edits = new ArrayList<>();
        for (Node n : out) edits.add(new Edit(start(text, n), end(text, n), s -> s.replaceFirst("(?i)champion", "scourge")));
        if (name.equals("hardship.yaml") || name.startsWith("scourges/")) {
            List<ScalarNode> texts = new ArrayList<>();
            scalars(root, texts);
            for (ScalarNode n : texts) {
                if (n.getValue().contains("{champion}")) edits.add(new Edit(start(text, n), end(text, n), s -> s.replace("{champion}", "{scourge}")));
            }
        }
        return apply(text, edits);
    }

    /** 1.0-dev.10 and older: one {@code weapon} with its own chance. */
    private String weapon(String name, String text) {
        if (!(compose(text) instanceof MappingNode root)) return text;
        Map<?, ?> all = new Yaml().load(text);
        if (value(root, "weapons") != null) {
            if (all.get("weapons") instanceof Map<?, ?> w) w.keySet().forEach(k -> weapons.add(String.valueOf(k)));
            return text;
        }
        if (!(all.get("weapon") instanceof Map<?, ?> old) || old.isEmpty()) return text;
        Map<String, Object> item = new LinkedHashMap<>();
        old.forEach((k, v) -> item.put(String.valueOf(k), v));
        Map<String, Object> now = new LinkedHashMap<>();
        Object chance = item.remove("chance");
        if (chance != null) now.put("weapon-chance", chance);
        now.put("weapons", Map.of(weaponId(name.substring("scourges/".length(), name.length() - ".yaml".length()), item.get("name")), item));
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setWidth(1_000);
        options.setSplitLines(false);
        options.setAllowUnicode(true);
        String yaml = new Yaml(options).dump(now).stripTrailing();
        return replace(text, root, "weapon", yaml);
    }

    private String weaponId(String scourge, Object name) {
        String id = name == null ? "" : String.valueOf(name).replaceAll("(?i)[&\u00a7](#[0-9a-f]{6}|[0-9a-fk-orx])", "").toLowerCase(Locale.ROOT)
                .replaceAll("['\u2019]", "").replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        if (id.isEmpty() || id.length() > 40) id = scourge + "_weapon";
        if (weapons.contains(id) || !SHIPPED_WEAPONS.getOrDefault(id, scourge).equals(scourge)) id = scourge + "_" + id;
        if (id.length() > 40) id = id.substring(0, 40);
        weapons.add(id);
        return id;
    }

    /** An illusioner no longer turns invisible: it makes copies instead, as The Mirage does. */
    private static String abilities(String text) {
        if (!(compose(text) instanceof MappingNode root)) return text;
        if (!(value(root, "mob") instanceof ScalarNode mob) || !lower(mob).replace("minecraft:", "").equals("illusioner")) return text;
        String next = text;
        for (int i = 0; i < 100; i++) {
            root = (MappingNode) compose(next);
            List<Node> lists = new ArrayList<>();
            lists.add(value(root, "abilities"));
            if (value(root, "phases") instanceof SequenceNode phases) phases.getValue().forEach(p -> lists.add(value(p, "abilities")));
            Node found = lists.stream().filter(a -> value(a, "invisibility") != null && value(a, "decoys") == null).findFirst().orElse(null);
            if (found == null) break;
            next = replace(next, (MappingNode) found, "invisibility", "decoys: { count: 2, swap-every: 14s, cooldown: 25s }");
        }
        return next;
    }

    /** Comments, and commands that a comment or a message names. */
    private static String comments(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("(?<=\n)")) {
            String l = line.replace("/faf champion", "/faf scourge");
            if (l.stripLeading().startsWith("#")) {
                l = l.replace(" Players call them Scourges; files and commands say champion.", "")
                        .replaceFirst("^(\\s*#\\s+)champion(\\s{2,})", "$1scourge$2 ")
                        .replaceFirst("^(\\s*#\\s*)champion(-loot)?:", "$1scourge$2:")
                        .replaceAll("(kill_|different_|faf_|\\{|<)champion", "$1scourge")
                        .replace("champions/", "scourges/").replace("champion-loot", "scourge-loot")
                        .replaceAll("\\b[cC]hampion(s?)\\b", "Scourge$1");
            }
            out.append(l);
        }
        return out.toString();
    }

    // --- places in it --------------------------------------------------------------------------------

    private record Edit(int start, int end, java.util.function.UnaryOperator<String> change) {}

    private static String apply(String text, List<Edit> edits) {
        StringBuilder out = new StringBuilder(text);
        edits.stream().sorted(Comparator.comparingInt(Edit::start).reversed())
                .forEach(e -> out.replace(e.start(), e.end(), e.change().apply(out.substring(e.start(), e.end()))));
        return out.toString();
    }

    /** Puts {@code yaml} in the place of a setting and its value, but not of the comments after it. */
    private static String replace(String text, MappingNode in, String key, String yaml) {
        for (NodeTuple t : in.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k) || !k.getValue().equals(key)) continue;
            int start = start(text, k), end = Math.max(end(text, t.getValueNode()), end(text, k));
            for (int line = text.lastIndexOf('\n', end - 1); line > start; line = text.lastIndexOf('\n', end - 1)) {
                String last = text.substring(line + 1, end).strip();
                if (!last.isEmpty() && !last.startsWith("#")) break;
                end = line;
            }
            if (end > start && text.charAt(end - 1) == '\r') end--;
            return text.substring(0, start) + yaml + text.substring(end);
        }
        return text;
    }

    private static Node compose(String text) { return new Yaml().compose(new StringReader(text)); }

    private static int start(String text, Node n) { return text.offsetByCodePoints(0, n.getStartMark().getIndex()); }

    private static int end(String text, Node n) { return text.offsetByCodePoints(0, n.getEndMark().getIndex()); }

    private static String lower(ScalarNode n) { return n.getValue().strip().toLowerCase(Locale.ROOT); }

    private static Node value(Node in, String key) {
        if (!(in instanceof MappingNode m)) return null;
        for (NodeTuple t : m.getValue()) if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) return t.getValueNode();
        return null;
    }

    /** Adds the name of a setting, unless its new name is there too. */
    private static void key(Node in, String key, List<Node> out) {
        if (!(in instanceof MappingNode m) || value(m, key.replace("champion", "scourge")) != null) return;
        for (NodeTuple t : m.getValue()) if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) out.add(k);
    }

    private static void scalars(Node n, List<ScalarNode> out) {
        if (n instanceof ScalarNode s) out.add(s);
        else if (n instanceof SequenceNode s) s.getValue().forEach(c -> scalars(c, out));
        else if (n instanceof MappingNode m) m.getValue().forEach(t -> scalars(t.getValueNode(), out));
    }
}
