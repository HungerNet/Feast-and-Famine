package com.feastandfamine.common.config;

import com.feastandfamine.common.balance.WorldForecast;
import com.feastandfamine.common.state.WorldState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The whole configuration folder, loaded and validated as one unit by {@link ConfigLoader}.
 * Immutable: a reload builds a new instance and swaps it in only if every file is valid.
 */
public final class FafConfig {

    private final Settings settings;
    private final Map<WorldState, Balancing> balancing;
    private final boolean balancingFromTargets;
    private final Map<WorldState, StateDefinition> states;
    private final WebhookSettings webhooks;
    private final HardshipConfig hardship;
    private final LinkSettings link;
    private final List<String> warnings;

    FafConfig(Settings settings, Map<WorldState, Balancing> balancing, boolean balancingFromTargets,
              Map<WorldState, StateDefinition> states, WebhookSettings webhooks,
              HardshipConfig hardship, LinkSettings link, List<String> warnings) {
        this.settings = settings;
        this.balancing = Collections.unmodifiableMap(new EnumMap<>(balancing));
        this.balancingFromTargets = balancingFromTargets;
        this.states = Collections.unmodifiableMap(new EnumMap<>(states));
        this.webhooks = webhooks;
        this.hardship = hardship;
        this.link = link;
        this.warnings = List.copyOf(warnings);
    }

    public Settings settings() { return settings; }
    /** How {@code state} moves ({@code balancing.yaml}). */
    public Balancing balancing(WorldState state) { return balancing.get(state); }
    /** True when the chances were worked out from targets, false when they are written in the file. */
    public boolean balancingFromTargets() { return balancingFromTargets; }
    /** What the balancing means in the long run (admins only: {@code /faf balance}). */
    public WorldForecast forecast() {
        return WorldForecast.of(balancing, settings.warningsEnabled() ? settings.warningDelay() : null);
    }
    /** What {@code state} is and says ({@code states/<state>.yaml}). */
    public StateDefinition state(WorldState state) { return states.get(state); }
    public String prefix() { return settings.display().prefix(); }
    public WebhookSettings webhooks() { return webhooks; }
    /** Blighted Creatures, champions, surges, loot and bounties. */
    public HardshipConfig hardship() { return hardship; }
    /** What a linked server shows on its website. */
    public LinkSettings link() { return link; }
    /** Problems that did not stop the load (shown on startup and to the sender of /faf reload). */
    public List<String> warnings() { return warnings; }
    public boolean debug() { return settings.debug(); }

    public String displayName(WorldState state) {
        return state(state).name();
    }

    /** The tier number (1-3) of {@code state} after it has lasted {@code ageTicks}; 1 for states without tiers. */
    public int tierNumber(WorldState state, long ageTicks) {
        return state.hasTiers() ? balancing(state).tierAt(ageTicks) : 1;
    }

    /** The tier of {@code state} after it has lasted {@code ageTicks}, or empty for a state without tiers. */
    public Optional<Tier> tier(WorldState state, long ageTicks) {
        return state(state).tier(tierNumber(state, ageTicks));
    }

    /** The age in ticks at which {@code state} enters tier {@code number} (0 for tier_1 and for states without tiers). */
    public long tierStartTicks(WorldState state, int number) {
        Balancing.TierAges ages = balancing(state).tiers();
        return ages == null ? 0 : ages.startTicks(number);
    }
}
