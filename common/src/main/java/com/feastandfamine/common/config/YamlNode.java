package com.feastandfamine.common.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    private String at(String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    void problem(String key, String message) {
        problems.add(at(key) + " " + message);
    }

    boolean has(String key) {
        return map.containsKey(key) && map.get(key) != null;
    }

    Map<?, ?> raw() {
        return map;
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
        problems.add(at(key) + " must be text");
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
