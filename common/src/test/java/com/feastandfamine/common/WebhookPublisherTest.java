package com.feastandfamine.common;

import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The real publisher against a local HTTP receiver that authenticates like HungerCore's WebhookServer. */
class WebhookPublisherTest {

    record Received(String token, String contentType, JsonObject body) {}

    @TempDir Path root;
    HttpServer server;
    final List<Received> received = new CopyOnWriteArrayList<>();
    final AtomicInteger failuresBeforeSuccess = new AtomicInteger();
    final AtomicInteger requests = new AtomicInteger();

    static final WebhookPayloads.ServerInfo INFO = new WebhookPayloads.ServerInfo() {
        public String minecraftVersion() { return "26.3"; }
        public String modVersion() { return "1.0-test"; }
        public int playersOnline() { return 3; }
    };

    @BeforeEach
    void startReceiver() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            requests.incrementAndGet();
            String token = exchange.getRequestHeaders().getFirst("x-webhook-token");
            byte[] body = exchange.getRequestBody().readAllBytes();
            int status;
            if (!"good-token".equals(token)) status = 401; // HungerCore: invalid token
            else if (failuresBeforeSuccess.getAndDecrement() > 0) status = 503;
            else {
                received.add(new Received(token, exchange.getRequestHeaders().getFirst("Content-Type"),
                        JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject()));
                status = 200;
            }
            byte[] response = "{\"status\": \"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopReceiver() {
        server.stop(0);
    }

    WorldStateEngine engine(String token) throws Exception {
        Path config = root.resolve("config");
        Files.createDirectories(config);
        Files.writeString(config.resolve(FafConfig.STATES_FILE_NAME), "states: { famine_1: { display-name: \"Famine I\" } }\n");
        Files.writeString(config.resolve(FafConfig.WEBHOOKS_FILE_NAME), """
                webhooks:
                  enabled: true
                  server-id: smp
                  max-attempts: 3
                  retry-delay-seconds: 0
                  endpoints:
                    - { url: "http://127.0.0.1:%d/webhook", token: "%s" }
                """.formatted(server.getAddress().getPort(), token));
        Files.writeString(config.resolve(GeneratedConfig.FILE_NAME),
                "{\"schema_version\": 2, \"scheduler\": {\"roll_interval_seconds\": 60, \"famine_stage_count\": 3}, \"states\": {}}");
        return new WorldStateEngine(config, new StateStore(root.resolve("world")), Logger.NOOP, Clock.systemUTC());
    }

    static void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
    }

    @Test
    void stateChangeIsPostedWithTheHungerCoreTokenHeader() throws Exception {
        WorldStateEngine engine = engine("good-token");
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        assertTrue(engine.setState(WorldState.FAMINE_1, "Admin").ok());
        awaitCondition(() -> received.size() == 1);
        publisher.close(1_000);

        assertEquals(1, received.size());
        Received r = received.get(0);
        assertEquals("good-token", r.token());
        assertTrue(r.contentType().startsWith("application/json"));
        JsonObject b = r.body();
        assertEquals("faf_state_changed", b.get("event").getAsString());
        assertEquals(1, b.get("schema_version").getAsInt());
        assertEquals("smp", b.get("faf_id").getAsString());
        assertFalse(b.get("event_id").getAsString().isEmpty());
        assertEquals("famine_1", b.getAsJsonObject("state").get("id").getAsString());
        assertEquals("Famine I", b.getAsJsonObject("state").get("name").getAsString());
        assertEquals(1, b.getAsJsonObject("state").get("famine_stage").getAsInt());
        assertEquals("balance", b.getAsJsonObject("previous_state").get("id").getAsString());
        assertEquals("worsened", b.get("direction").getAsString());
        assertEquals("command", b.get("cause").getAsString());
        assertEquals("Admin", b.get("actor").getAsString());
        assertEquals(60, b.getAsJsonObject("roll").get("interval_seconds").getAsLong());
        assertTrue(b.getAsJsonObject("effects").has("exhaustion_multiplier"));
        assertEquals("26.3", b.getAsJsonObject("server").get("minecraft_version").getAsString());
        assertEquals(3, b.getAsJsonObject("server").get("players_online").getAsInt());
        assertTrue(b.getAsJsonObject("generated_config").get("loaded").getAsBoolean());
        assertEquals(1, publisher.deliveredCount());
    }

    @Test
    void transientFailuresAreRetried() throws Exception {
        failuresBeforeSuccess.set(2);
        WorldStateEngine engine = engine("good-token");
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        engine.advance("Admin");
        awaitCondition(() -> received.size() == 1);
        publisher.close(1_000);
        assertEquals(3, requests.get());
        assertEquals(1, received.size());
    }

    @Test
    void rejectedTokensAreNotRetried() throws Exception {
        WorldStateEngine engine = engine("wrong-token");
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        engine.advance("Admin");
        awaitCondition(() -> publisher.failedCount() == 1);
        publisher.close(1_000);
        assertEquals(1, requests.get());
        assertTrue(publisher.lastResult().contains("HTTP 401"), publisher.lastResult());
    }

    @Test
    void testEventAndDisabledWebhooks() throws Exception {
        WorldStateEngine engine = engine("good-token");
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        assertEquals(1, publisher.sendTest("Admin"));
        awaitCondition(() -> received.size() == 1);
        assertEquals("faf_webhook_test", received.get(0).body().get("event").getAsString());

        Files.writeString(root.resolve("config/webhooks.yaml"), "webhooks: { enabled: false }\n");
        assertTrue(engine.reload().ok());
        engine.advance("Admin");
        assertEquals(0, publisher.sendTest("Admin"));
        publisher.close(1_000);
        assertEquals(1, received.size(), "nothing is sent once webhooks are disabled");
    }
}
