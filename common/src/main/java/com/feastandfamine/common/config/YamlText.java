package com.feastandfamine.common.config;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/** Where the nodes of a YAML file are in its text. */
final class YamlText {

    final String text;

    YamlText(String text) { this.text = text; }

    static NodeTuple tuple(MappingNode in, String key) {
        for (NodeTuple t : in.getValue()) if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) return t;
        return null;
    }

    int start(Node n) { return offset(n.getStartMark().getIndex()); }

    /** The column of its keys, or of its dashes. */
    int column(Node n) {
        return n instanceof MappingNode m && !m.getValue().isEmpty() ? m.getValue().get(0).getKeyNode().getStartMark().getColumn() : n.getStartMark().getColumn();
    }

    String text(Node n) { return text.substring(start(n), end(n)); }

    /** Where the last thing in {@code n} ends. */
    int end(Node n) {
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

    int lineStart(int from) { return text.lastIndexOf('\n', from - 1) + 1; }

    /** The end of the line at {@code from}, or of the comments below it that are further in than {@code column}. */
    int lineEnd(int from, int column) {
        int end = text.indexOf('\n', from);
        while (end >= 0) {
            int next = text.indexOf('\n', end + 1), start = end + 1;
            while (start < text.length() && text.charAt(start) == ' ') start++;
            if (start - end - 1 <= column || start >= text.length() || text.charAt(start) != '#') break;
            end = next;
        }
        return end < 0 ? text.length() : end;
    }

    private int offset(int codePoints) { return text.offsetByCodePoints(0, codePoints); }
}
