package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.List;
import java.util.Map;

/** {@code settings.yaml}: everything that is not specific to one state. */
public record Settings(boolean debug, WorldState initialState, boolean evaluationsEnabled, boolean warningsEnabled,
                       Timing warningDelay, int autosaveSeconds, Map<String, Integer> permissions, Display display,
                       Join join, Bossbar bossbar, int effectApplyIntervalSeconds, PlayerDefaults playerDefaults) {

    /** Command permission nodes, in help order. */
    public static final List<String> PERMISSION_NODES =
            List.of("state-query", "state-set", "state-next", "settings", "info", "reload", "debug");

    public static final Map<String, Integer> DEFAULT_PERMISSIONS = Map.of(
            "state-query", 0, "state-set", 2, "state-next", 2, "settings", 0, "info", 0, "reload", 3, "debug", 3);

    public static final Timing DEFAULT_WARNING_DELAY = new Timing(45, 60, 90);

    /** Global channel switches and title timings. */
    public record Display(boolean chat, boolean titles, boolean actionbar, boolean sounds,
                          int fadeInTicks, int stayTicks, int fadeOutTicks) {}

    public record Join(boolean enabled, int delayTicks) {}

    /** {@code progress}: {@code phase} fills the bar as the state ages, {@code full} keeps it full. */
    public record Bossbar(boolean enabled, String progress) {
        public static final List<String> PROGRESS = List.of("phase", "full");
        public boolean showsPhase() { return "phase".equals(progress); }
    }

    /** What a player gets until they choose otherwise with {@code /faf settings}. */
    public record PlayerDefaults(boolean joinMessages, boolean actionbar, boolean bossbar) {}

    public int permissionLevel(String node) {
        return permissions.getOrDefault(node, 4);
    }
}
