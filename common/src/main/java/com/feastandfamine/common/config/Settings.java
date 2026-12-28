package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.List;
import java.util.Map;

/** {@code settings.yaml}: how the mod runs. Nothing here is about one particular state. */
public record Settings(boolean debug, WorldState initialState, boolean evaluationsEnabled, boolean warningsEnabled,
                       Timing warningDelay, int autosaveSeconds, Map<String, Integer> permissions, Display display,
                       Join join, Bossbar bossbar, int effectApplyIntervalSeconds, PlayerDefaults playerDefaults) {

    /** Command permission nodes, in help order. */
    public static final List<String> PERMISSION_NODES =
            List.of("state-query", "state-set", "state-next", "settings", "info", "bounties", "surge",
                    "champion", "reload", "debug");

    public static final Map<String, Integer> DEFAULT_PERMISSIONS = Map.of(
            "state-query", 0, "state-set", 2, "state-next", 2, "settings", 0, "info", 0, "bounties", 0, "surge", 2,
            "champion", 3, "reload", 3, "debug", 3);

    public static final Timing DEFAULT_WARNING_DELAY = new Timing(45, 60, 90);
    public static final String DEFAULT_PREFIX = "&8[&6Feast &7& &cFamine&8]&r ";

    /** The {@code {prefix}}, global channel switches and title timings. */
    public record Display(String prefix, boolean chat, boolean titles, boolean actionbar, boolean sounds,
                          int fadeInTicks, int stayTicks, int fadeOutTicks) {}

    public record Join(boolean enabled, int delayTicks) {}

    /**
     * {@code progress}: {@code progression} fills the bar by age tier in Balance and Plenty and by
     * severity in a famine; {@code full} keeps it full.
     */
    public record Bossbar(boolean enabled, String progress) {
        public static final List<String> PROGRESS = List.of("progression", "full");
        public boolean showsProgression() { return "progression".equals(progress); }
    }

    /** What a player gets until they choose otherwise with {@code /faf settings}. */
    public record PlayerDefaults(boolean joinMessages, boolean actionbar, boolean bossbar) {}

    public int permissionLevel(String node) {
        return permissions.getOrDefault(node, 4);
    }
}
