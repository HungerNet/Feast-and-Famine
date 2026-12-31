package com.feastandfamine.common.testing;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

/**
 * Cross-language check against a real receiver (HungerNet Bot): starts an engine on the shipped
 * configuration with webhooks pointed at {@code faf.url}, then produces one of each world event
 * with the production {@link WebhookPublisher}:
 * {@code faf_state_changed} (Balance to Plenty), {@code faf_tier_changed} (Plenty to tier_2) and
 * {@code faf_transition_warning} (a pending change back to Balance). Exit code 0 only if the
 * receiver answered 2xx to all three.
 *
 * <pre>./gradlew :common:sendTestWebhook -Pfaf.url=http://127.0.0.1:8000/webhook -Pfaf.token=secret -Pfaf.id=smp</pre>
 */
public final class SendTestWebhook {

    public static void main(String[] args) throws Exception {
        String url = System.getProperty("faf.url");
        String token = System.getProperty("faf.token");
        String id = System.getProperty("faf.id", "smp");
        Path root = Files.createTempDirectory("faf-webhook");
        Path config = root.resolve("config");
        Files.createDirectories(config);
        Files.writeString(config.resolve("settings.yaml"), """
                webhooks:
                  enabled: true
                  server-id: "%s"
                  max-attempts: 1
                  endpoints:
                  - { url: "%s", token: "%s" }
                """.formatted(id, url, token));
        Logger log = (level, message) -> System.out.println(level + " " + message);
        WorldEngine engine = new WorldEngine(config, new StateStore(root.resolve("world")), log, Clock.systemUTC());
        WebhookPublisher publisher = new WebhookPublisher(engine, new WebhookPayloads.ServerInfo() {
            public String minecraftVersion() { return "cross-language-test"; }
            public String modVersion() { return "test"; }
            public int playersOnline() { return 0; }
        }, log);
        engine.addListener(publisher);
        engine.start();
        engine.setState(WorldState.PLENTY, null, "CrossLanguageTest");
        engine.setState(WorldState.PLENTY, "tier_2", "CrossLanguageTest");
        engine.setPending(WorldState.BALANCE, "CrossLanguageTest");
        long deadline = System.currentTimeMillis() + 20_000;
        while (publisher.deliveredCount() + publisher.failedCount() < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        publisher.close(1_000);
        System.out.println("RESULT delivered " + publisher.deliveredCount() + ", failed " + publisher.failedCount()
                + "; last: " + publisher.lastResult());
        System.exit(publisher.deliveredCount() == 3 ? 0 : 1);
    }
}
