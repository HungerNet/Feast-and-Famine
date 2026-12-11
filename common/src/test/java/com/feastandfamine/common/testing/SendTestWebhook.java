package com.feastandfamine.common.testing;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

/**
 * Cross-language check against a real receiver (HungerNet Bot): starts an engine with webhooks
 * pointed at {@code faf.url}, performs one transition (Balance → Famine I) and waits for the
 * production {@link WebhookPublisher} to deliver it. Exit code 0 only if the receiver answered 2xx.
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
        Files.writeString(config.resolve("webhooks.yaml"), """
                webhooks:
                  enabled: true
                  server-id: "%s"
                  max-attempts: 1
                  endpoints:
                    - { url: "%s", token: "%s" }
                """.formatted(id, url, token));
        Logger log = (level, message) -> System.out.println(level + " " + message);
        WorldStateEngine engine = new WorldStateEngine(config, new StateStore(root.resolve("world")), log, Clock.systemUTC());
        WebhookPublisher publisher = new WebhookPublisher(engine, new WebhookPayloads.ServerInfo() {
            public String minecraftVersion() { return "cross-language-test"; }
            public String modVersion() { return "test"; }
            public int playersOnline() { return 0; }
        }, log);
        engine.addListener(publisher);
        engine.start();
        engine.setState(WorldState.FAMINE_1, "CrossLanguageTest");
        long deadline = System.currentTimeMillis() + 15_000;
        while (publisher.deliveredCount() + publisher.failedCount() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        publisher.close(1_000);
        System.out.println("RESULT " + publisher.lastResult());
        System.exit(publisher.deliveredCount() == 1 ? 0 : 1);
    }
}
