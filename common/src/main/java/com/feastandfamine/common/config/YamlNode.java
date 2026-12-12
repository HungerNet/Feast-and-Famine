package com.feastandfamine.common.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Typed, path-aware reads from a parsed YAML mapping. A missing key returns the default; a
 * present key of the wrong type records a problem (with its dotted path) and returns the default.
 */
final class YamlNode {

    private final Map<?, ?> map;
    private final String path;
    private final List<String> problems;

    YamlNode(Map<?, ?> map, String path, List<String> problems) {
        this.map = map == null ? Map.of() : map;
        this.path = path;
        this.problems = problems;
    }

    String at(String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    String path() {
        return path;
    }

    void problem(String key, String message) {
        problems.add(at(key) + " " + message);
    }

    boolean has(String key) {
        return map.containsKey(key) && map.get(key) != null;
    }

    Object get(String key) {
        return map.get(key);
    }

    Map<?, ?> raw() {
        return map;
    }

    /** A node for a mapping found under {@code subPath} (e.g. a list item), sharing this node's problems. */
    YamlNode nested(Map<?, ?> value, String subPath) {
        return new YamlNode(value, at(subPath), problems);
    }

    YamlNode child(String key) {
        Object value = map.get(key);
        if (value == null) return new YamlNode(Map.of(), at(key), problems);
        if (value instanceof Map<?, ?> m) return new YamlNode(m, at(key), problems);
        problems.add(at(key) + " must be a mapping");
        return new YamlNode(Map.of(), at(key), problems);
    }

    boolean bool(String key, boolean fallback) {
        Object value = map.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        problems.add(at(key) + " must be true or false");
        return fallback;
    }

    String string(String key, String fallback) {
        Object value = map.get(key);
        if (value == null) return fallback;
        if (value instanceof String s) return s;
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        problems.add(at(key) + " must be text (put text in \"quotes\", especially when it starts with { or &)");
        return fallback;
    }

    int integer(String key, int fallback, int min, int max) {
        Object value = map.get(key);
        if (value == null) return fallback;
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            long v = n.longValue();
            if (v >= min && v <= max) return (int) v;
        }
        problems.add(at(key) + " must be a whole number from " + min + " to " + max);
        return fallback;
    }

    double decimal(String key, double fallback, double min, double max) {
        Object value = map.get(key);
        if (value == null) return fallback;
        if (value instanceof Number n) {
            double v = n.doubleValue();
            if (Double.isFinite(v) && v >= min && v <= max) return v;
        }
        problems.add(at(key) + " must be a number from " + min + " to " + max);
        return fallback;
    }

    /** One of {@code allowed} (case-insensitive), returned in lower case. */
    String choice(String key, String fallback, List<String> allowed) {
        String value = string(key, fallback);
        String lower = value.toLowerCase(Locale.ROOT);
        if (allowed.contains(lower)) return lower;
        problems.add(at(key) + " must be one of " + String.join(", ", allowed) + " (got " + value + ")");
        return fallback;
    }

    /** A duration such as {@code 20m} or {@code 1h 30m}, in seconds; {@code fallback} when absent. */
    double duration(String key, double fallback) {
        Object value = map.get(key);
        if (value == null) return fallback;
        OptionalDouble seconds = value instanceof String s ? Units.seconds(s) : OptionalDouble.empty();
        if (seconds.isPresent()) return seconds.getAsDouble();
        problems.add(at(key) + " must be a duration with units, such as 90s, 20m or 1h 30m (got " + value + ")");
        return fallback;
    }

    /**
     * {@code { min: 15m, typical: 20m, max: 25m }}, or null when the key is absent. A single
     * duration ({@code delay: 1m}) means exactly that long. {@code minFloor} is the smallest
     * allowed {@code min} in seconds.
     */
    Timing timing(String key, double minFloor) {
        Object value = map.get(key);
        if (value == null) return null;
        if (value instanceof String) {
            double s = duration(key, -1);
            if (s < 0) return null;
            if (s < minFloor) {
                problem(key, "must be at least " + Units.describeSeconds(minFloor));
                return null;
            }
            return new Timing(s, s, s);
        }
        if (!(value instanceof Map<?, ?>)) {
            problem(key, "must be a duration with units (such as 20m) or { min: 15m, typical: 20m, max: 25m } (got " + value + ")");
            return null;
        }
        YamlNode node = child(key);
        for (String required : List.of("min", "typical", "max")) {
            if (!node.has(required)) node.problem(required, "is required (for example min: 15m, typical: 20m, max: 25m)");
        }
        double min = node.duration("min", -1), typical = node.duration("typical", -1), max = node.duration("max", -1);
        if (min < 0 || typical < 0 || max < 0) return null;
        if (min < minFloor) {
            node.problem("min", "must be at least " + Units.describeSeconds(minFloor));
            return null;
        }
        if (!(min <= typical && typical <= max)) {
            problems.add(at(key) + " must have min <= typical <= max");
            return null;
        }
        for (Object k : node.raw().keySet()) {
            if (!List.of("min", "typical", "max").contains(String.valueOf(k))) node.problem(String.valueOf(k), "is not a timing key (min, typical, max)");
        }
        return new Timing(min, typical, max);
    }

    /** A chance written as a percentage ({@code 6%}), as a probability; -1 when invalid. */
    double chance(String key) {
        Object value = map.get(key);
        if (value instanceof String s) {
            OptionalDouble p = Units.chance(s);
            if (p.isPresent()) return p.getAsDouble();
        }
        if (value instanceof Number) {
            problems.add(at(key) + " must be a percentage with a % sign, such as " + value + "% (got " + value + ")");
        } else {
            problems.add(at(key) + " must be a percentage from 0% to 100%, such as 6% (got " + value + ")");
        }
        return -1;
    }

    List<YamlNode> mappings(String key) {
        Object value = map.get(key);
        List<YamlNode> out = new ArrayList<>();
        if (value == null) return out;
        if (!(value instanceof List<?> list)) {
            problems.add(at(key) + " must be a list");
            return out;
        }
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            String itemPath = at(key) + "[" + i + "]";
            if (item instanceof Map<?, ?> m) out.add(new YamlNode(m, itemPath, problems));
            else problems.add(itemPath + " must be a mapping");
        }
        return out;
    }

    List<String> strings(String key) {
        Object value = map.get(key);
        List<String> out = new ArrayList<>();
        if (value == null) return out;
        if (!(value instanceof List<?> list)) {
            problems.add(at(key) + " must be a list");
            return out;
        }
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) out.add(s.trim());
            else problems.add(at(key) + " must contain only text");
        }
        return out;
    }
}
