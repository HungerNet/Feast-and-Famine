package com.feastandfamine.common;

import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.engine.WorldEngine;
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

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** The real publisher against a local HTTP receiver that authenticates like HungerCore's WebhookServer. */
class WebhookPublisherTest {

    record Received(String token, String contentType, JsonObject body) {
        String event() { return body.get("event").getAsString(); }
    }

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

    String webhooks(String token, String events) {
        return """
                enabled: true
                server-id: smp
                max-attempts: 3
                retry-delay-seconds: 0
                endpoints:
                  - { url: "http://127.0.0.1:%d/webhook", token: "%s", events: %s }
                """.formatted(server.getAddress().getPort(), token, events);
    }

    record Running(WorldEngine engine, WebhookPublisher publisher, TestWorld world) {}

    Running start(String token, String events, String to) throws Exception {
        TestWorld w = new TestWorld(root).quick().webhooks("", webhooks(token, events));
        if (to != null) w.quickChange("{ start: 100% }", to);
        WorldEngine engine = w.engine(1);
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        return new Running(engine, publisher, w);
    }

    static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
    }

    Received event(String name) {
        return received.stream().filter(r -> r.event().equals(name)).findFirst().orElseThrow(() -> new AssertionError(
                "no " + name + " in " + received.stream().map(Received::event).toList()));
    }

    @Test
    void stateChangeIsPostedWithTheHungerCoreTokenHeader() throws Exception {
        Running run = start("good-token", "[]", null);
        // Thirty quiet seconds without evaluations: Balance still grows older twice (tier_2 at 3s,
        // tier_3 at 6s of age), then an admin change.
        run.world().webhooks("world: { evaluations: false }\n", webhooks("good-token", "[]"));
        assertTrue(run.engine().reload().ok());
        TestWorld.ticks(run.engine(), 20 * 30);
        assertTrue(run.engine().setState(WorldState.FAMINE_1, null, "Admin").ok());
        await(() -> received.size() == 3);
        run.publisher().close(1_000);

        assertEquals(List.of("faf_tier_changed", "faf_tier_changed", "faf_state_changed"),
                received.stream().map(Received::event).toList());
        for (Received t : received.subList(0, 2)) {
            assertEquals("age", t.body().get("cause").getAsString(), "a tier begins with age");
            assertFalse(t.body().has("actor") && !t.body().get("actor").isJsonNull(), t.body().toString());
        }
        assertEquals(3, received.get(1).body().getAsJsonObject("world").getAsJsonObject("tier").get("number").getAsInt());
        Received r = received.get(2);
        assertEquals("good-token", r.token());
        assertTrue(r.contentType().startsWith("application/json"));
        JsonObject b = r.body();
        assertEquals("faf_state_changed", b.get("event").getAsString());
        assertEquals(3, b.get("schema_version").getAsInt());
        assertEquals("smp", b.get("faf_id").getAsString());
        assertFalse(b.get("event_id").getAsString().isEmpty());
        JsonObject world = b.getAsJsonObject("world");
        assertEquals("famine_1", world.getAsJsonObject("state").get("id").getAsString());
        assertEquals("Famine I", world.getAsJsonObject("state").get("name").getAsString());
        assertEquals(1, world.getAsJsonObject("state").get("famine_stage").getAsInt());
        assertTrue(world.getAsJsonObject("state").get("is_famine").getAsBoolean());
        assertTrue(world.get("tier").isJsonNull(), "a famine has no tier");
        assertFalse(world.has("phase"));
        assertEquals(0, world.get("state_age_seconds").getAsLong());
        assertFalse(world.get("pending").getAsBoolean());
        assertEquals("balance", b.getAsJsonObject("previous_state").get("id").getAsString());
        assertEquals(30, b.get("previous_state_lasted_seconds").getAsLong());
        assertEquals("worsened", b.get("direction").getAsString());
        assertEquals("admin-set", b.get("cause").getAsString());
        assertEquals("Admin", b.get("actor").getAsString());
        assertFalse(b.get("message").getAsString().contains("&"), "plain text: " + b.get("message"));
        assertFalse(b.has("phase_message"));
        assertTrue(b.getAsJsonObject("effects").has("exhaustion_multiplier"));
        assertEquals("26.3", b.getAsJsonObject("server").get("minecraft_version").getAsString());
        assertEquals(3, b.getAsJsonObject("server").get("players_online").getAsInt());
        assertEquals(3, run.publisher().deliveredCount());
    }

    @Test
    void tiersAndWarningsAreSentWithoutRevealingTheFuture() throws Exception {
        Running run = start("good-token", "[]", "{ famine_1: 100% }");
        // An admin tier move (faf_tier_changed), then an evaluation that decides a change (warning).
        run.engine().setState(WorldState.BALANCE, "tier_2", "Admin");
        TestWorld.ticks(run.engine(), 20);
        await(() -> received.size() == 2);

        JsonObject tb = event("faf_tier_changed").body();
        assertEquals("tier_1", tb.getAsJsonObject("previous_tier").get("id").getAsString());
        JsonObject tier = tb.getAsJsonObject("world").getAsJsonObject("tier");
        assertEquals("tier_2", tier.get("id").getAsString());
        assertEquals("Restless", tier.get("name").getAsString());
        assertEquals(2, tier.get("number").getAsInt());
        assertEquals("Restless now.", tb.get("message").getAsString(), "prefix and colours removed");
        assertEquals("admin-set", tb.get("cause").getAsString());
        assertEquals(3, tb.getAsJsonObject("world").get("state_age_seconds").getAsLong(), "as old as tier_2 begins");

        JsonObject wb = event("faf_transition_warning").body();
        assertTrue(wb.getAsJsonObject("world").get("pending").getAsBoolean());
        assertEquals("balance", wb.getAsJsonObject("world").getAsJsonObject("state").get("id").getAsString());
        String json = wb.toString();
        assertFalse(json.contains("famine_1"), "a warning never names where the world is going: " + json);
        for (String key : List.of("target", "delay", "chance", "next_state", "seconds_until")) {
            assertFalse(json.contains(key), key + " leaks in " + json);
        }
        run.publisher().close(1_000);
    }

    @Test
    void endpointsReceiveOnlyTheEventsTheyAskFor() throws Exception {
        Running run = start("good-token", "[faf_state_changed]", null);
        run.engine().setState(WorldState.BALANCE, "tier_2", "Admin");
        run.engine().setPending(WorldState.PLENTY, "Admin");
        run.engine().setState(WorldState.FAMINE_1, null, "Admin");
        await(() -> received.size() == 1);
        Thread.sleep(200);
        run.publisher().close(1_000);
        assertEquals(List.of("faf_state_changed"), received.stream().map(Received::event).toList());
    }

    @Test
    void transientFailuresAreRetried() throws Exception {
        failuresBeforeSuccess.set(2);
        Running run = start("good-token", "[]", null);
        run.engine().setState(WorldState.PLENTY, null, "Admin");
        await(() -> received.size() == 1);
        run.publisher().close(1_000);
        assertEquals(3, requests.get());
        assertEquals(1, received.size());
    }

    @Test
    void aRetryComesBeforeNewerEvents() throws Exception {
        failuresBeforeSuccess.set(1);
        Running run = start("good-token", "[]", null);
        List<String> sent = List.of("plenty", "famine_1", "blight");
        for (String state : sent) assertTrue(run.engine().setState(WorldState.parse(state).orElseThrow(), null, "Admin").ok());
        await(() -> received.size() == sent.size());
        run.publisher().close(1_000);
        assertEquals(sent, received.stream().map(r -> r.body().getAsJsonObject("world").getAsJsonObject("state")
                .get("id").getAsString()).toList());
        assertEquals(4, requests.get());
    }

    @Test
    void rejectedTokensAreNotRetried() throws Exception {
        Running run = start("wrong-token", "[]", null);
        run.engine().setState(WorldState.PLENTY, null, "Admin");
        await(() -> run.publisher().failedCount() == 1);
        run.publisher().close(1_000);
        assertEquals(1, requests.get());
        assertTrue(run.publisher().lastResult().contains("HTTP 401"), run.publisher().lastResult());
    }

    @Test
    void anEndpointThatDoesNotAnswerDelaysOnlyItself() throws Exception {
        // Accepts connections and never answers, like a host that hangs.
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            TestWorld w = new TestWorld(root).quick().webhooks("", """
                    enabled: true
                    timeout-seconds: 60
                    endpoints:
                      - { url: "http://127.0.0.1:%d/webhook", token: "t" }
                      - { url: "http://127.0.0.1:%d/webhook", token: "good-token" }
                    """.formatted(silent.getLocalPort(), server.getAddress().getPort()));
            WorldEngine engine = w.engine(1);
            WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
            engine.addListener(publisher);
            engine.start();
            List<String> sent = List.of("plenty", "famine_1", "blight", "balance", "famine_3");
            for (String state : sent) assertTrue(engine.setState(WorldState.parse(state).orElseThrow(), null, "Admin").ok());

            await(() -> received.size() == sent.size());
            assertEquals(sent, received.stream().map(r -> r.body().getAsJsonObject("world").getAsJsonObject("state")
                    .get("id").getAsString()).toList(), "all delivered, in order, while the first endpoint hangs");
            assertEquals(0, publisher.failedCount());

            long start = System.nanoTime();
            publisher.close(500);
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "a hanging endpoint does not hold up the stop");
        }
    }

    @Test
    void testEventAndDisabledWebhooks() throws Exception {
        Running run = start("good-token", "[]", null);
        assertEquals(1, run.publisher().sendTest("Admin"));
        await(() -> received.size() == 1);
        assertEquals("faf_webhook_test", received.get(0).event());
        assertEquals("balance", received.get(0).body().getAsJsonObject("world").getAsJsonObject("state").get("id").getAsString());

        run.world().webhooks("", "enabled: false\n");
        assertTrue(run.engine().reload().ok());
        run.engine().setState(WorldState.PLENTY, null, "Admin");
        assertEquals(0, run.publisher().sendTest("Admin"));
        run.publisher().close(1_000);
        assertEquals(1, received.size(), "nothing is sent once webhooks are disabled");
    }

    @Test
    void otherModsHearEventsWithoutWebhooks() throws Exception {
        TestWorld w = new TestWorld(root).quick();
        WorldEngine engine = w.engine(1);
        WebhookPublisher publisher = new WebhookPublisher(engine, INFO, Logger.NOOP);
        engine.addListener(publisher);
        engine.start();
        List<String> heard = new java.util.ArrayList<>();
        Runnable broken = com.feastandfamine.api.FeastAndFamineApi.onEvent(json -> { throw new IllegalStateException("a bug of theirs"); });
        Runnable stop = com.feastandfamine.api.FeastAndFamineApi.onEvent(heard::add);
        try {
            assertTrue(engine.setState(WorldState.BLIGHT, null, "Admin").ok());
            assertEquals(1, publisher.sendTest("Admin"));
        } finally {
            stop.run();
            broken.run();
        }
        assertTrue(engine.setState(WorldState.BALANCE, null, "Admin").ok());
        assertEquals(2, heard.size());
        JsonObject body = JsonParser.parseString(heard.get(0)).getAsJsonObject();
        assertEquals("faf_state_changed", body.get("event").getAsString());
        assertEquals("blight", body.getAsJsonObject("world").getAsJsonObject("state").get("id").getAsString());
        assertTrue(heard.get(1).contains("faf_webhook_test"));
        assertEquals(0, publisher.sendTest("Admin"));
        assertEquals(0, received.size());
        publisher.close(0);
    }
}
