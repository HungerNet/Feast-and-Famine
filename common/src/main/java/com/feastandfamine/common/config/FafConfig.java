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
    private final Map<WorldState, StateDefinition> states;
    private final Map<WorldState, StateMessages> messages;
    private final String prefix;
    private final WebhookSettings webhooks;
    private final List<String> warnings;

    FafConfig(Settings settings, Map<WorldState, StateDefinition> states, Map<WorldState, StateMessages> messages,
              String prefix, WebhookSettings webhooks, List<String> warnings) {
        this.settings = settings;
        this.states = Collections.unmodifiableMap(new EnumMap<>(states));
        this.messages = Collections.unmodifiableMap(new EnumMap<>(messages));
        this.prefix = prefix;
        this.webhooks = webhooks;
        this.warnings = List.copyOf(warnings);
    }

    public Settings settings() { return settings; }
    public StateDefinition state(WorldState state) { return states.get(state); }
    public StateMessages messages(WorldState state) { return messages.get(state); }
    public String prefix() { return prefix; }
    public WebhookSettings webhooks() { return webhooks; }
    /** Problems that did not stop the load (shown on startup and to the sender of /faf reload). */
    public List<String> warnings() { return warnings; }
    public boolean debug() { return settings.debug(); }

    public String displayName(WorldState state) {
        return state(state).name();
    }
}
