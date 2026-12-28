package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Trait;

import java.util.Collection;
import java.util.Locale;

/**
 * Scoreboard tags on the mod's mobs. Both loaders can read them, and they are saved with the mob,
 * so it is recognised after a restart or on another loader.
 */
public final class Tags {

    public static final String PREFIX = "faf.";
    public static final String BLIGHTED = "faf.blighted";
    public static final String DECOY = "faf.decoy";
    /** From a spawner or spawn egg: worth nothing extra. */
    public static final String ARTIFICIAL = "faf.artificial";
    private static final String CHAMPION = "faf.champion.";
    private static final String TRAIT = "faf.trait.";
    /** Called by an admin: stays in any state. */
    static final String SUMMONED = "faf.summoned";
    private static final String BLIGHT = "faf.blight.";

    private Tags() {}

    static String champion(String id) { return CHAMPION + id; }
    static String trait(Trait trait) { return TRAIT + trait.name().toLowerCase(Locale.ROOT); }
    /** @param visit the active tick at which the Blight it belongs to began */
    static String blight(long visit) { return BLIGHT + visit; }

    /** The id of the champion this mob is, or null. */
    public static String championId(Collection<String> tags) { return after(CHAMPION, tags); }

    static boolean has(Collection<String> tags, Trait trait) { return tags.contains(trait(trait)); }

    /** The Blight a champion belongs to, or -1. */
    static long blight(Collection<String> tags) {
        String value = after(BLIGHT, tags);
        try {
            return value == null ? -1 : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Whether this mob is one the mod looks after. */
    public static boolean ours(Collection<String> tags) {
        return !tags.isEmpty() && (tags.contains(BLIGHTED) || tags.contains(DECOY) || championId(tags) != null);
    }

    private static String after(String prefix, Collection<String> tags) {
        for (String t : tags) if (t.startsWith(prefix)) return t.substring(prefix.length());
        return null;
    }
}
