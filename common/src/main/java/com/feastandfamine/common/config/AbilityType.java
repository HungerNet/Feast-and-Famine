package com.feastandfamine.common.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The shared library of champion abilities and the settings each one takes. What they do is in
 * {@code hardship.ability}. A new kind of ability is one constant here and one class there;
 * every champion on every loader can then use it from its file.
 */
public enum AbilityType {

    /** Whoever it hits (also with a projectile) gets an effect. */
    ON_HIT_EFFECT(Param.text("effect", null), Param.number("level", 1, 1, 10), Param.duration("duration", 5)),
    /** Hits on hungry players heal it. */
    DEVOUR(Param.number("food-at-most", 6, 0, 20), Param.number("heals", 4, 0, 1_000)),
    /** Jumps at a target that is neither near nor far. */
    LEAP(Param.duration("cooldown", 8), Param.duration("warning", 0.5), Param.number("min-range", 5, 0, 64), Param.number("max-range", 12, 1, 64)),
    /** Several arrows at once after drawing visibly. */
    VOLLEY(Param.duration("cooldown", 9), Param.duration("warning", 1), Param.number("arrows", 3, 1, 12), Param.number("spread", 9, 0, 90),
            Param.number("range", 24, 1, 64)),
    /** Jumps away from a target that is too close. */
    BACKSTEP(Param.duration("cooldown", 6), Param.number("range", 4, 1, 16)),
    /** Appears behind its target and strikes, after a warning at the place where it will appear. */
    BLINK_STRIKE(Param.duration("cooldown", 10), Param.duration("warning", 0.75), Param.number("range", 16, 1, 64)),
    /** Trades places with its target, once. */
    SWAP_PLACES(Param.chance("below-health", 0.5), Param.duration("warning", 0.5), Param.number("range", 24, 1, 64)),
    /** Draws nearby players in; with {@code burst}, throws them out at the end. */
    PULL(Param.duration("cooldown", 20), Param.duration("warning", 0.75), Param.duration("duration", 3), Param.number("range", 8, 1, 32),
            Param.number("strength", 1, 0.1, 5), Param.flag("burst", false), Param.flag("in-water", false)),
    /** Rushes at its target. */
    DASH(Param.duration("cooldown", 8), Param.duration("warning", 0.5), Param.number("range", 14, 1, 64), Param.number("strength", 1, 0.1, 5),
            Param.flag("in-water", false)),
    /** Throws nearby players into the air. */
    UPDRAFT(Param.duration("cooldown", 14), Param.duration("warning", 1), Param.number("height", 8, 1, 40), Param.number("range", 5, 1, 32)),
    /** Players near it get an effect after a warning they can walk out of. */
    CURSE(Param.text("effect", null), Param.number("level", 1, 1, 10), Param.duration("duration", 3), Param.duration("cooldown", 20),
            Param.duration("warning", 1.5), Param.number("range", 10, 1, 64)),
    /** Is invisible most of the time. */
    INVISIBILITY(Param.duration("duration", 12), Param.duration("cooldown", 4)),
    /** Keeps copies of itself around that can be told apart, and trades places with them. */
    DECOYS(Param.number("count", 3, 1, 8), Param.duration("swap-every", 12), Param.duration("cooldown", 20));

    public enum Kind { NUMBER, DURATION, CHANCE, FLAG, TEXT }

    /** @param fallback the value when the file has none; null: the setting is required */
    public record Param(String key, Kind kind, Object fallback, double min, double max) {
        static Param number(String key, double fallback, double min, double max) { return new Param(key, Kind.NUMBER, fallback, min, max); }
        static Param duration(String key, double seconds) { return new Param(key, Kind.DURATION, seconds, 0, 3_600); }
        static Param chance(String key, double fallback) { return new Param(key, Kind.CHANCE, fallback, 0, 1); }
        static Param flag(String key, boolean fallback) { return new Param(key, Kind.FLAG, fallback, 0, 0); }
        static Param text(String key, String fallback) { return new Param(key, Kind.TEXT, fallback, 0, 0); }
    }

    private final Map<String, Param> params = new LinkedHashMap<>();

    AbilityType(Param... params) {
        for (Param p : params) this.params.put(p.key(), p);
    }

    public Map<String, Param> params() { return params; }
    public String id() { return name().toLowerCase(Locale.ROOT); }

    public static Optional<AbilityType> parse(String id) {
        for (AbilityType t : values()) if (t.id().equals(id.toLowerCase(Locale.ROOT).replace('-', '_'))) return Optional.of(t);
        return Optional.empty();
    }

    public static List<String> ids() {
        return java.util.Arrays.stream(values()).map(AbilityType::id).toList();
    }
}
