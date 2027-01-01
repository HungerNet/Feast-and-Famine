package com.feastandfamine.common.config;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Writes the options that a hardship file leaves out into it, with the values they have anyway, so that
 * everything that can be set is there to see. Only adds: what is in the file stays as it is, with its
 * comments and order, and the file means the same afterwards.
 */
final class MissingOptions {

    /** @param value as YAML; null: only says where the key belongs, and it is never added */
    private record Option(String key, String value, String comment) {}

    private static Option place(String key) { return new Option(key, null, ""); }

    private static final List<Option> WEAPON = List.of(place("name"), place("item"), place("lore"), place("enchantments"),
            new Option("weight", "1", "how often this is the one it leaves, relative to its others"),
            new Option("locked", "false", "true: takes no other enchantments"),
            new Option("merge", "{}", "{ <enchantment>: <level> }: two in an anvil raise it, up to this level"),
            new Option("reach", "0", "extra attack reach in blocks"));

    private final String text;
    private final String newLine;
    /** What to add, by where. */
    private final TreeMap<Integer, StringBuilder> added = new TreeMap<>();
    /** An anchor in YAML has one node for all its uses. */
    private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    private MissingOptions(String text) {
        this.text = text;
        this.newLine = text.contains("\r\n") ? "\r\n" : "\n";
    }

    /**
     * {@code text} with its missing options; the same text when there are none. Null when the file has a
     * problem, or when something in it is written in a way that this cannot add to safely.
     */
    static String add(String file, String text) {
        try {
            HardshipConfig before = read(file, text);
            if (before == null) return null;
            MissingOptions m = new MissingOptions(text);
            if (!(new Yaml().compose(new StringReader(text)) instanceof MappingNode root)) return text;
            if (file.startsWith(HardshipLoader.CHAMPIONS)) m.scourge(root);
            else if (file.equals(HardshipLoader.BOUNTIES)) m.bounties(root);
            else if (file.equals(HardshipLoader.HARDSHIP)) m.hardship(root);
            StringBuilder out = new StringBuilder(text);
            m.added.descendingMap().forEach((at, what) -> out.insert(at, what));
            String after = out.toString();
            return before.equals(read(file, after)) ? after : null;
        } catch (YAMLException | IndexOutOfBoundsException e) {
            return null;
        }
    }

    /** What the file means, or null if it has problems. */
    private static HardshipConfig read(String file, String text) {
        Object doc = new Yaml().load(text);
        if (doc != null && !(doc instanceof Map<?, ?>)) return null;
        Map<?, ?> map = doc == null ? Map.of() : (Map<?, ?>) doc;
        List<String> problems = new ArrayList<>();
        HardshipConfig c = HardshipLoader.load(f -> f.equals(file) ? map : Map.of(),
                file.startsWith(HardshipLoader.CHAMPIONS) ? List.of(file) : List.of(), new ArrayList<>(), problems);
        return problems.isEmpty() ? c : null;
    }

    // --- the files -----------------------------------------------------------------------------------

    private void scourge(MappingNode root) {
        // First what is inside: where both end in the same place, its lines come before those of the whole.
        abilities(value(root, "abilities"));
        if (value(root, "phases") instanceof SequenceNode phases) phases.getValue().forEach(p -> abilities(value(p, "abilities")));
        each(value(root, "weapons"), (id, weapon) -> complete(weapon, WEAPON));
        String damage = value(root, "damage") instanceof ScalarNode d ? d.getValue() : "6";
        complete(root, List.of(
                new Option("enabled", "true", "false: never comes"), place("name"), place("mob"),
                new Option("color", "red", "of its outline and boss bar"),
                new Option("weight", "1", "how often this one is chosen, relative to the others"), place("health"),
                new Option("damage", "6", "in melee"),
                new Option("ranged-damage", damage, "with projectiles"),
                new Option("speed", "1", "multiplier"),
                new Option("knockback-resistance", "0.5", "0: none, 1: cannot be knocked back"),
                new Option("scale", "1", "size"),
                new Option("follow-range", "64", "blocks from which it hunts players"),
                new Option("totems", "1", "Totems of Undying it uses up before it can die (0 to 100)"),
                new Option("equipment", "{}", "mainhand, offhand, head, chest, legs, feet"), place("abilities"),
                new Option("phases", "[]", "{ below, message, abilities }: more abilities as its health falls")));
    }

    private void abilities(Node abilities) {
        each(abilities, (id, settings) -> AbilityType.parse(id).ifPresent(type -> complete(settings, type.params().values().stream()
                .map(p -> new Option(p.key(), p.fallback() == null ? null : written(p), "")).toList())));
    }

    private static String written(AbilityType.Param p) {
        if (!(p.fallback() instanceof Double d)) return String.valueOf(p.fallback());
        return switch (p.kind()) {
            case DURATION -> number(d) + "s";
            case CHANCE -> number(d * 100) + "%";
            default -> number(d);
        };
    }

    private static String number(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }

    private void bounties(MappingNode root) {
        each(value(root, "bounties"), (id, bounty) -> complete(bounty, List.of(new Option("enabled", "true", ""))));
    }

    private void hardship(MappingNode root) {
        each(value(root, "states"), (id, state) -> complete(state, List.of(place("blighted"), new Option("illusioners", "0%", ""))));
    }

    // --- places in the text --------------------------------------------------------------------------

    private static Node value(Node in, String key) {
        if (!(in instanceof MappingNode m)) return null;
        for (NodeTuple t : m.getValue()) if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) return t.getValueNode();
        return null;
    }

    private static void each(Node in, java.util.function.BiConsumer<String, MappingNode> what) {
        if (!(in instanceof MappingNode m)) return;
        for (NodeTuple t : m.getValue()) {
            if (t.getKeyNode() instanceof ScalarNode k && t.getValueNode() instanceof MappingNode v) what.accept(k.getValue(), v);
        }
    }

    /** Adds what is missing in {@code in}, each after the nearest option that comes before it in {@code options}. */
    private void complete(MappingNode in, List<Option> options) {
        // With <<, what is not here may come from somewhere else.
        if (!seen.add(in) || value(in, "<<") != null) return;
        List<NodeTuple> there = in.getValue();
        if (in.getFlowStyle() == DumperOptions.FlowStyle.FLOW) {
            StringBuilder out = new StringBuilder();
            for (Option o : options) {
                if (o.value() != null && value(in, o.key()) == null) out.append(out.isEmpty() && there.isEmpty() ? " " : ", ").append(o.key()).append(": ").append(o.value());
            }
            if (out.isEmpty()) return;
            at(there.isEmpty() ? offset(in.getStartMark().getIndex()) + 1 : end(there.get(there.size() - 1).getValueNode())).append(out).append(there.isEmpty() ? " " : "");
            return;
        }
        if (there.isEmpty()) return;
        Node first = there.get(0).getKeyNode();
        String indent = " ".repeat(first.getStartMark().getColumn());
        NodeTuple after = null;
        for (Option o : options) {
            NodeTuple present = there.stream().filter(t -> t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(o.key())).findFirst().orElse(null);
            if (present != null) {
                after = present;
                continue;
            }
            if (o.value() == null) continue;
            String line = indent + o.key() + ": " + o.value();
            if (!o.comment().isEmpty()) line = String.format("%-" + (indent.length() + 30) + "s # %s", line, o.comment());
            if (after == null) {
                // Before the first one, whose indentation is there already (also after "- ").
                at(offset(first.getStartMark().getIndex())).append(line.substring(indent.length())).append(newLine).append(indent);
                continue;
            }
            int end = lineEnd(end(after.getValueNode()), indent.length());
            if (end < 0) at(text.length()).append(newLine).append(line);
            else at(end > 0 && text.charAt(end - 1) == '\r' ? end - 1 : end).append(newLine).append(line);
        }
    }

    private StringBuilder at(int offset) { return added.computeIfAbsent(offset, k -> new StringBuilder()); }

    /** Where the last thing in {@code n} ends; that of a block includes the comments after it. */
    private int end(Node n) {
        if (n instanceof MappingNode m && m.getFlowStyle() != DumperOptions.FlowStyle.FLOW && !m.getValue().isEmpty()) {
            return end(m.getValue().get(m.getValue().size() - 1).getValueNode());
        }
        if (n instanceof SequenceNode s && s.getFlowStyle() != DumperOptions.FlowStyle.FLOW && !s.getValue().isEmpty()) {
            return end(s.getValue().get(s.getValue().size() - 1));
        }
        int end = offset(n.getEndMark().getIndex());
        // The end of | and > is the start of the line after them.
        if (n instanceof ScalarNode s && (s.getScalarStyle() == DumperOptions.ScalarStyle.LITERAL || s.getScalarStyle() == DumperOptions.ScalarStyle.FOLDED)) {
            while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        }
        return end;
    }

    /** The end of the line at {@code from}, or of the comments below it that are further in than {@code column}; -1: the text has no more line ends. */
    private int lineEnd(int from, int column) {
        int end = text.indexOf('\n', from);
        while (end >= 0) {
            int next = text.indexOf('\n', end + 1), start = end + 1;
            while (start < text.length() && text.charAt(start) == ' ') start++;
            if (start - end - 1 <= column || start >= text.length() || text.charAt(start) != '#') break;
            end = next;
        }
        return end;
    }

    private int offset(int codePoints) { return text.offsetByCodePoints(0, codePoints); }
}
