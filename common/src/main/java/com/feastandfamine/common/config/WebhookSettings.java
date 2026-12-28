package com.feastandfamine.common.config;

import java.util.List;
import java.util.Set;

/** {@code webhooks.yaml}: HungerCore-compatible event delivery. */
public record WebhookSettings(boolean enabled, String serverId, int timeoutSeconds, int maxAttempts,
                              int retryDelaySeconds, List<Endpoint> endpoints) {

    public static final WebhookSettings DISABLED = new WebhookSettings(false, "", 5, 3, 2, List.of());

    /** Every event name an endpoint can subscribe to. */
    public static final List<String> EVENTS =
            List.of("faf_state_changed", "faf_tier_changed", "faf_transition_warning", "faf_surge_started", "faf_surge_ended",
                    "faf_champion_warning", "faf_champion_appeared", "faf_champion_defeated", "faf_bounty_completed", "faf_webhook_test");

    /** {@code events} empty means every event. */
    public record Endpoint(String url, String token, Set<String> events) {
        public boolean accepts(String event) {
            return events.isEmpty() || events.contains(event);
        }
    }
}
