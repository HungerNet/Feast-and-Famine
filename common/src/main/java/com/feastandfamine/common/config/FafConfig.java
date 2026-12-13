package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The whole configuration folder, loaded and validated as one unit by {@link ConfigLoader}.
 * Immutable: a reload builds a new instance and swaps it in only if every file is valid.
 */
public final class FafConfig {

    private final Settings settings;
    private final Map<WorldState, Balancing> balancing;
    private final Map<WorldState, StateDefinition> states;
    private final WebhookSettings webhooks;
    private final List<String> warnings;

    FafConfig(Settings settings, Map<WorldState, Balancing> balancing, Map<WorldState, StateDefinition> states,
              WebhookSettings webhooks, List<String> warnings) {
        this.settings = settings;
        this.balancing = Collections.unmodifiableMap(new EnumMap<>(balancing));
        this.states = Collections.unmodifiableMap(new EnumMap<>(states));
        this.webhooks = webhooks;
        this.warnings = List.copyOf(warnings);
    }

    public Settings settings() { return settings; }
    /** How {@code state} moves ({@code balancing.yaml}). */
    public Balancing balancing(WorldState state) { return balancing.get(state); }
    /** What {@code state} is and says ({@code states/<state>.yaml}). */
    public StateDefinition state(WorldState state) { return states.get(state); }
    public String prefix() { return settings.display().prefix(); }
    public WebhookSettings webhooks() { return webhooks; }
    /** Problems that did not stop the load (shown on startup and to the sender of /faf reload). */
    public List<String> warnings() { return warnings; }
    public boolean debug() { return settings.debug(); }

    public String displayName(WorldState state) {
        return state(state).name();
    }
}
