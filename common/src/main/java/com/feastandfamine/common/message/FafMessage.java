package com.feastandfamine.common.message;

import java.util.List;

/**
 * One line of {@code /faf} command output, rendered by the loader (same model and glyphs as
 * HungerBridge's {@code BridgeMessage}).
 *
 * <pre>
 * Feast &amp; Famine » State                       HEADER   brand + title
 *   ✔ Moved to Famine I                        SUCCESS
 *     Rolls run every 30 minutes               INFO
 *   • Phase  Restless                          DETAIL   key + value
 *   ▲ A change is imminent                     WARNING
 *   ✖ Balance has no phase 'dusk'              ERROR
 *   › /faf state query  the world's state      USAGE    command + optional description
 * </pre>
 */
public record FafMessage(Kind kind, String text, String value) {

    public enum Kind { HEADER, SUCCESS, INFO, DETAIL, WARNING, ERROR, USAGE }

    /** Semantic colour of a segment; the loader maps these to its colour API. */
    public enum Tone { BRAND, TEXT, MUTED, VALUE, COMMAND, SUCCESS, WARNING, ERROR }

    public record Segment(String text, Tone tone, boolean bold) {}

    public static final String BRAND = "Feast & Famine";

    public static FafMessage header(String title) { return new FafMessage(Kind.HEADER, title, null); }
    public static FafMessage success(String text) { return new FafMessage(Kind.SUCCESS, text, null); }
    public static FafMessage info(String text) { return new FafMessage(Kind.INFO, text, null); }
    public static FafMessage detail(String key, String value) { return new FafMessage(Kind.DETAIL, key, value); }
    public static FafMessage warning(String text) { return new FafMessage(Kind.WARNING, text, null); }
    public static FafMessage error(String text) { return new FafMessage(Kind.ERROR, text, null); }
    public static FafMessage usage(String command) { return new FafMessage(Kind.USAGE, command, null); }
    /** A command with a short description of what it does. */
    public static FafMessage usage(String command, String description) {
        return new FafMessage(Kind.USAGE, command, description == null || description.isEmpty() ? null : description);
    }

    public List<Segment> segments() {
        return switch (kind) {
            case HEADER -> List.of(new Segment(BRAND, Tone.BRAND, true), new Segment(" » ", Tone.MUTED, false), new Segment(text, Tone.TEXT, false));
            case SUCCESS -> List.of(new Segment("  ✔ ", Tone.SUCCESS, false), new Segment(text, Tone.TEXT, false));
            case INFO -> List.of(new Segment("    ", Tone.MUTED, false), new Segment(text, Tone.MUTED, false));
            case DETAIL -> List.of(new Segment("  • ", Tone.MUTED, false), new Segment(text, Tone.MUTED, false),
                    new Segment("  ", Tone.MUTED, false), new Segment(value == null ? "" : value, Tone.VALUE, false));
            case WARNING -> List.of(new Segment("  ▲ ", Tone.WARNING, false), new Segment(text, Tone.WARNING, false));
            case ERROR -> List.of(new Segment("  ✖ ", Tone.ERROR, false), new Segment(text, Tone.ERROR, false));
            case USAGE -> value == null
                    ? List.of(new Segment("  › ", Tone.MUTED, false), new Segment(text, Tone.COMMAND, false))
                    : List.of(new Segment("  › ", Tone.MUTED, false), new Segment(text, Tone.COMMAND, false),
                            new Segment("  " + value, Tone.MUTED, false));
        };
    }

    /** The line without colours. */
    public String plain() {
        StringBuilder sb = new StringBuilder();
        for (Segment s : segments()) sb.append(s.text());
        return sb.toString();
    }

    @Override
    public String toString() {
        return plain();
    }
}
