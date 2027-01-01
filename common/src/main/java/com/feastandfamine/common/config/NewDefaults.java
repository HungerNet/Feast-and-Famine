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
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Brings what is new in a default file into one that its owner changed. It compares three texts: the
 * owner's, the default that theirs is based on, and the new default.
 *
 * <ul>
 * <li>what is new in the default is added, with its comments
 * <li>a value that was left at the old default becomes the new one
 * <li>what the owner changed, added or took out stays that way, as do their comments and order
 * </ul>
 *
 * The result is only used if it means exactly that.
 */
final class NewDefaults {

    /** Parts that only make sense together: if the owner changed one of them, all stay as they are. */
    private static final Set<String> FIGHT = Set.of("abilities", "phases");

    private record Edit(int from, int to, String text) {}

    private final YamlText mine, next;
    /** What to change in the owner's text, by where it begins; in one place, in this order. */
    private final TreeMap<Integer, List<Edit>> edits = new TreeMap<>();
    /** An anchor in YAML has one node for all its uses. */
    private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    private NewDefaults(String mine, String next) {
        this.mine = new YamlText(mine);
        this.next = new YamlText(next);
    }

    /** The owner's text with what is new. Null when something in it is written in a way this cannot change safely. */
    static String merge(String mine, String old, String now) {
        boolean windows = mine.contains("\r\n");
        String text = mine.replace("\r\n", "\n");
        try {
            if (!(new Yaml().load(text) instanceof Map<?, ?> has) || !(compose(text) instanceof MappingNode root)) return null;
            NewDefaults d = new NewDefaults(text, now);
            Map<Object, Object> wanted = d.mapping(root, has, load(old), (MappingNode) compose(now), load(now));
            StringBuilder out = new StringBuilder(text);
            d.edits.descendingMap().values().forEach(here -> {
                int from = here.get(0).from(), to = here.stream().mapToInt(Edit::to).max().orElse(from);
                StringBuilder all = new StringBuilder();
                here.forEach(e -> all.append(e.text()));
                out.replace(from, to, all.toString());
            });
            String after = comments(out.toString(), old, now);
            if (!wanted.equals(new Yaml().load(after))) return null;
            return windows ? after.replace("\n", "\r\n") : after;
        } catch (YAMLException | IndexOutOfBoundsException | ClassCastException e) {
            return null;
        }
    }

    private static Node compose(String text) { return new Yaml().compose(new StringReader(text)); }
    private static Map<?, ?> load(String text) { return new Yaml().load(text); }

    /** @return what {@code in} means afterwards */
    private Map<Object, Object> mapping(MappingNode in, Map<?, ?> has, Map<?, ?> old, MappingNode def, Map<?, ?> now) {
        Map<Object, Object> out = new LinkedHashMap<>(has);
        if (!seen.add(in) || YamlText.tuple(in, "<<") != null) return out;
        boolean fight = FIGHT.stream().allMatch(k -> Objects.equals(has.get(k), old.get(k)));
        NodeTuple after = null, before = null;
        for (NodeTuple t : def.getValue()) {
            String key = ((ScalarNode) t.getKeyNode()).getValue();
            Object value = now.get(key);
            NodeTuple there = YamlText.tuple(in, key);
            if (there == null) {
                if (!old.containsKey(key) && !has.containsKey(key)) {
                    insert(in, after, def, before, t, value);
                    out.put(key, value);
                }
            } else {
                Object mineNow = has.get(key), was = old.get(key);
                if (old.containsKey(key) && !Objects.equals(was, value)) {
                    if (FIGHT.contains(key)) {
                        if (fight) {
                            replace(in, there, def, t, value);
                            out.put(key, value);
                        }
                    } else if (mineNow instanceof Map<?, ?> a && was instanceof Map<?, ?> b && value instanceof Map<?, ?> c
                            && there.getValueNode() instanceof MappingNode x && t.getValueNode() instanceof MappingNode y && !x.getValue().isEmpty()) {
                        out.put(key, mapping(x, a, b, y, c));
                    } else if (mineNow instanceof List<?> a && was instanceof List<?> b && value instanceof List<?> c
                            && there.getValueNode() instanceof SequenceNode x && t.getValueNode() instanceof SequenceNode y && named(a) && named(b) && named(c)
                            && x.getFlowStyle() == DumperOptions.FlowStyle.BLOCK && !x.getValue().isEmpty()) {
                        out.put(key, items(x, a, b, y, c));
                    } else if (Objects.equals(mineNow, was)) {
                        replace(in, there, def, t, value);
                        out.put(key, value);
                    }
                }
                after = there;
            }
            before = t;
        }
        return out;
    }

    // --- lists of items ------------------------------------------------------------------------------

    /** What makes an entry of a pool that one and not another. */
    private static Object name(Object entry) {
        return entry instanceof Map<?, ?> m && m.get("item") != null ? List.of(m.get("item"), m.get("from") == null ? "" : m.get("from")) : null;
    }

    private static boolean named(List<?> list) {
        List<Object> names = new ArrayList<>();
        for (Object o : list) names.add(name(o));
        return !names.contains(null) && Set.copyOf(names).size() == names.size();
    }

    private List<Object> items(SequenceNode in, List<?> has, List<?> old, SequenceNode def, List<?> now) {
        Map<Object, Object> was = new HashMap<>();
        for (Object o : old) was.put(name(o), o);
        List<Object> names = new ArrayList<>(), out = new ArrayList<>(has);
        for (Object o : has) names.add(name(o));
        if (!seen.add(in)) return out;
        int after = -1;
        Map<Integer, List<Object>> added = new TreeMap<>(Collections.reverseOrder());
        for (int i = 0; i < now.size(); i++) {
            Object value = now.get(i);
            int there = names.indexOf(name(value));
            if (there >= 0) {
                if (has.get(there).equals(was.get(name(value))) && !has.get(there).equals(value)) {
                    Node x = in.getValue().get(there), y = def.getValue().get(i);
                    edit(mine.start(x), mine.end(x), flow(x) && flow(y) ? next.text(y) : dump(value));
                    out.set(there, value);
                }
                after = there;
            } else if (!was.containsKey(name(value)) && after >= 0) {
                Node near = in.getValue().get(after);
                int dash = mine.column(in), end = mine.lineEnd(mine.end(near), dash);
                edit(end, end, "\n" + " ".repeat(dash) + "- " + (flow(def.getValue().get(i)) ? next.text(def.getValue().get(i)) : dump(value)));
                added.computeIfAbsent(after, k -> new ArrayList<>()).add(value);
            }
        }
        added.forEach((at, values) -> out.addAll(at + 1, values));
        return out;
    }

    // --- the text ------------------------------------------------------------------------------------

    private void edit(int from, int to, String text) { edits.computeIfAbsent(from, k -> new ArrayList<>()).add(new Edit(from, to, text)); }

    private static boolean flow(Node n) {
        return n instanceof MappingNode m ? m.getFlowStyle() == DumperOptions.FlowStyle.FLOW
                : n instanceof SequenceNode s ? s.getFlowStyle() == DumperOptions.FlowStyle.FLOW
                : n instanceof ScalarNode v && v.getScalarStyle() != DumperOptions.ScalarStyle.LITERAL && v.getScalarStyle() != DumperOptions.ScalarStyle.FOLDED;
    }

    private static String dump(Object value) {
        DumperOptions o = new DumperOptions();
        o.setDefaultFlowStyle(DumperOptions.FlowStyle.FLOW);
        o.setWidth(Integer.MAX_VALUE);
        o.setSplitLines(false);
        return new Yaml(o).dump(value).strip();
    }

    private void replace(MappingNode in, NodeTuple there, MappingNode def, NodeTuple t, Object value) {
        Node x = there.getValueNode(), y = t.getValueNode();
        if (flow(x) && (flow(y) || flow(in))) {
            edit(mine.start(x), mine.end(x), flow(y) ? next.text(y) : dump(value));
            return;
        }
        // The whole entry, with what is written beside and below it.
        int column = mine.column(in), from = mine.start(there.getKeyNode());
        edit(from, mine.lineEnd(mine.end(x), column), indented(next.start(t.getKeyNode()), next.lineEnd(next.end(y), next.column(def)), next.column(def), column));
    }

    private void insert(MappingNode in, NodeTuple after, MappingNode def, NodeTuple before, NodeTuple t, Object value) {
        List<NodeTuple> there = in.getValue();
        String key = ((ScalarNode) t.getKeyNode()).getValue();
        if (flow(in)) {
            String entry = key + ": " + (flow(t.getValueNode()) ? next.text(t.getValueNode()) : dump(value));
            if (there.isEmpty()) edit(mine.start(in) + 1, mine.start(in) + 1, " " + entry + " ");
            else if (after == null) edit(mine.start(there.get(0).getKeyNode()), mine.start(there.get(0).getKeyNode()), entry + ", ");
            else edit(mine.end(after.getValueNode()), mine.end(after.getValueNode()), ", " + entry);
            return;
        }
        int from = next.column(def), column = mine.column(in);
        int end = flow(def) ? 0 : next.lineEnd(next.end(t.getValueNode()), from);
        if (after == null) {
            int at = mine.start(there.get(0).getKeyNode());
            edit(at, at, (flow(def) ? key + ": " + dump(value) : indented(next.start(t.getKeyNode()), end, from, column)) + "\n" + " ".repeat(column));
            return;
        }
        int at = mine.lineEnd(mine.end(after.getValueNode()), column);
        if (flow(def)) {
            edit(at, at, "\n" + " ".repeat(column) + key + ": " + dump(value));
            return;
        }
        // From the end of the entry before it, so that the comments above it come along.
        int begin = before == null ? next.lineStart(next.start(t.getKeyNode())) - 1 : next.lineEnd(next.end(before.getValueNode()), from);
        edit(at, at, begin < 0 ? "\n" + indented(0, end, from, column) : indented(begin, end, from, column));
    }

    /** A part of the new default, moved from one column to another. Its first line is already there. */
    private String indented(int from, int to, int was, int is) {
        String[] lines = next.text.substring(from, to).split("\n", -1);
        for (int i = 1; i < lines.length; i++) {
            if (!lines[i].isBlank()) lines[i] = " ".repeat(Math.max(0, lines[i].length() - lines[i].stripLeading().length() + is - was)) + lines[i].stripLeading();
        }
        return String.join("\n", lines);
    }

    /** What the default says above a part, where the owner still has it as it was. */
    private static String comments(String text, String old, String now) {
        Map<String, String> was = above(old), is = above(now);
        for (Map.Entry<String, String> e : was.entrySet()) {
            String then = is.get(e.getKey());
            String wanted = e.getValue() + e.getKey();
            if (then == null || then.equals(e.getValue()) || e.getValue().isBlank()) continue;
            int at = text.indexOf(wanted);
            if (at < 0 || at > 0 && text.charAt(at - 1) != '\n' || text.indexOf(wanted, at + 1) >= 0) continue;
            text = text.substring(0, at) + then + text.substring(at + e.getValue().length());
        }
        return text;
    }

    /** By key (at the beginning of a line): the comment lines right above it. */
    private static Map<String, String> above(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        StringBuilder comment = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.startsWith("#") || line.isBlank()) {
                comment.append(line).append('\n');
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0 && !Character.isWhitespace(line.charAt(0))) {
                String all = comment.toString();
                out.put(line.substring(0, colon + 1), all.replaceFirst("\\A\\n+", ""));
            }
            comment.setLength(0);
        }
        return out;
    }
}
