package com.feastandfamine.common;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.LinkSettings;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.link.LinkPublisher;
import com.feastandfamine.common.link.LinkSnapshot;
import com.feastandfamine.common.link.LinkToken;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** The optional link to the website, against a local receiver that answers like HungerNet's API. */
class LinkTest {

    static final String TOKEN = "hnff_0123456789abcdefghijklmnop";

    record Received(String authorization, JsonObject body) {}

    @TempDir Path root;
    HttpServer api;
    final List<Received> received = new CopyOnWriteArrayList<>();
    final List<String> log = new CopyOnWriteArrayList<>();
    volatile int status = 200;
    volatile LinkSnapshot.Server now = new LinkSnapshot.Server("paper", "26.4", "1.0-test", false, List.of());
    TestWorld world;
    WorldEngine engine;
    LinkPublisher link;

    @BeforeEach
    void startApi() throws Exception {
        api = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        api.createContext("/api/v1/minecraft/bridge/feast-and-famine", exchange -> {
            JsonObject body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            received.add(new Received(exchange.getRequestHeaders().getFirst("Authorization"), body));
            byte[] answer = (status == 200 ? "{\"server\": \"Hunger SMP\"}" : "{\"message\": \"No\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        api.start();
        world = new TestWorld(root).write(ConfigLoader.LINK, address());
    }

    @AfterEach
    void stopApi() {
        if (link != null) link.close(0);
        api.stop(0);
    }

    String address() {
        return "api-url: \"http://127.0.0.1:" + api.getAddress().getPort() + "/api/v1/\"\n";
    }

    void start(long repeatMillis) {
        engine = world.engine(1);
        link = new LinkPublisher(engine, () -> now, (level, message) -> log.add(message), repeatMillis);
        engine.addListener(link);
        engine.start();
        link.start();
    }

    void ticks(int count) {
        for (int i = 0; i < count; i++) {
            engine.tick();
            link.tick();
        }
    }

    static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting for " + what);
            Thread.sleep(5);
        }
    }

    List<String> run(CommandSender sender, String... args) {
        List<String> out = new ArrayList<>();
        FafCommandHandler.handle(new FafCommandHandler.Context(engine, null, null, null, link, "1.0-test"), sender, args)
                .forEach(m -> out.add(m.plain()));
        return out;
    }

    static JsonObject byId(JsonArray list, String id) {
        for (JsonElement e : list) if (e.getAsJsonObject().get("id").getAsString().equals(id)) return e.getAsJsonObject();
        throw new AssertionError("no " + id + " in " + list);
    }

    @Test
    void nothingIsSentWithoutAToken() throws Exception {
        start(20);
        ticks(2_500);
        Thread.sleep(150);
        assertEquals(List.of(), received);
        assertFalse(link.linked());
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("FeastAndFamine-Link")));
    }

    @Test
    void theShippedConfigurationArrivesAsWritten() throws Exception {
        start(60_000);
        run(FafCommandHandlerTest.CONSOLE, "link", "setup", TOKEN);
        await("the snapshot", () -> link.connectedTo() != null);
        assertEquals("Bearer " + TOKEN, received.get(0).authorization());
        assertEquals("Hunger SMP", link.connectedTo());
        JsonObject body = received.get(0).body();
        assertEquals("paper", body.get("platform").getAsString());

        JsonObject timings = body.getAsJsonObject("timings");
        assertEquals(1, timings.get("blights_per_day").getAsDouble(), 0.01);
        JsonObject balance = byId(timings.getAsJsonArray("states"), "balance");
        assertEquals(3 * 3_600, balance.get("average_seconds").getAsDouble(), 5);
        assertEquals(1_200, balance.getAsJsonObject("reconsiders").get("typical").getAsDouble());
        assertEquals("Restless", balance.getAsJsonArray("tiers").get(1).getAsJsonObject().get("name").getAsString());
        assertEquals(0, byId(timings.getAsJsonArray("states"), "blight").getAsJsonArray("tiers").size());
        assertEquals(360, timings.getAsJsonObject("champion").getAsJsonObject("appears_after").get("typical").getAsDouble());
        assertEquals(1_200, timings.getAsJsonObject("surge").get("cooldown_seconds").getAsDouble());

        JsonObject drops = body.getAsJsonObject("drops");
        JsonObject blight = byId(drops.getAsJsonArray("states"), "blight");
        assertEquals(2.5, blight.get("rare_multiplier").getAsDouble());
        assertEquals(0.03, blight.get("bonus_chance").getAsDouble());
        assertEquals(14, drops.getAsJsonArray("pool").size());
        assertEquals(0.1, drops.get("golden_apple_chance").getAsDouble());
        JsonObject starved = byId(drops.getAsJsonArray("champions"), "starved");
        assertEquals("The Starved", starved.get("name").getAsString(), "no color codes");
        assertEquals(0.5, starved.get("weapon_chance").getAsDouble());
        assertEquals("Famine's Fang", starved.getAsJsonArray("weapons").get(0).getAsJsonObject().get("name").getAsString());
        com.google.gson.JsonArray tridents = byId(drops.getAsJsonArray("champions"), "drowned_king").getAsJsonArray("weapons");
        assertEquals(2, tridents.size());
        JsonObject storm = tridents.get(1).getAsJsonObject();
        assertTrue(storm.get("lightning").getAsBoolean());
        assertEquals(3, storm.getAsJsonObject("merges").get("minecraft:channeling").getAsInt());
        assertFalse(storm.get("locked").getAsBoolean());
        assertEquals(6, drops.getAsJsonArray("champions").size());
        assertTrue(drops.getAsJsonArray("bounties").size() > 0);

        JsonObject creatures = body.getAsJsonObject("creatures");
        JsonObject witch = byId(creatures.getAsJsonObject("blighted").getAsJsonArray("mobs"), "minecraft:witch");
        assertEquals(1.5, witch.get("health").getAsDouble());
        assertEquals(1.4, witch.get("damage").getAsDouble(), "the common value");
        assertEquals("[\"swift\",\"bulwark\"]", witch.get("traits").toString());
        JsonObject mirage = byId(creatures.getAsJsonArray("champions"), "mirage");
        assertEquals("minecraft:illusioner", mirage.get("mob").getAsString());
        assertEquals(250, mirage.get("health").getAsDouble());
        JsonObject phase = mirage.getAsJsonArray("phases").get(1).getAsJsonObject();
        assertEquals(0.66, phase.get("below").getAsDouble());
        JsonObject decoys = phase.getAsJsonArray("abilities").get(0).getAsJsonObject();
        assertEquals("decoys", decoys.get("type").getAsString());
        assertEquals(12, decoys.getAsJsonObject("settings").get("swap_every").getAsDouble(), "seconds");

        JsonObject state = body.getAsJsonObject("world");
        assertEquals("balance", state.get("state").getAsString());
        assertFalse(state.get("change_coming").getAsBoolean());
    }

    @Test
    void whatComesNextIsNeverSent() throws Exception {
        start(60_000);
        engine.setPending(WorldState.FAMINE_1, "Server");
        run(FafCommandHandlerTest.CONSOLE, "link", "setup", TOKEN);
        await("the snapshot", () -> !received.isEmpty());
        JsonObject body = received.get(0).body();
        JsonObject state = body.getAsJsonObject("world");
        assertTrue(state.get("change_coming").getAsBoolean());
        assertEquals(java.util.Set.of("state", "tier", "age_seconds", "change_coming", "surge", "champions", "paused"), state.keySet());
        assertEquals(java.util.Set.of("id", "average_seconds", "reconsiders", "tiers"),
                body.getAsJsonObject("timings").getAsJsonArray("states").get(0).getAsJsonObject().keySet());
        assertFalse(body.getAsJsonObject("timings").getAsJsonObject("surge").has("chance_per_minute"));
    }

    @Test
    void changesAreSentAtOnceAndReloadsWithTheirNewValues() throws Exception {
        start(60_000);
        run(FafCommandHandlerTest.CONSOLE, "link", "setup", TOKEN);
        await("the first", () -> received.size() == 1);
        ticks(100);
        Thread.sleep(50);
        assertEquals(1, received.size(), "nothing changed");

        engine.setState(WorldState.PLENTY, null, "Server");
        ticks(1);
        await("the state", () -> received.size() == 2);
        assertEquals("plenty", received.get(1).body().getAsJsonObject("world").get("state").getAsString());

        now = new LinkSnapshot.Server("paper", "26.4", "1.0-test", true, List.of("The Starved"));
        ticks(20);
        await("the surge", () -> received.size() == 3);
        assertTrue(received.get(2).body().getAsJsonObject("world").get("surge").getAsBoolean());

        world.write("loot.yaml", "golden-apples: { enabled: true, chance: 25%, leaves: [\"minecraft:oak_leaves\"] }\n")
                .write(ConfigLoader.LINK, address() + "share: { timings: false, creatures: false }\n");
        assertTrue(engine.reload().ok());
        ticks(1);
        await("the reload", () -> received.size() == 4);
        JsonObject body = received.get(3).body();
        assertEquals(0.25, body.getAsJsonObject("drops").get("golden_apple_chance").getAsDouble());
        assertTrue(body.get("timings").isJsonNull());
        assertTrue(body.get("creatures").isJsonNull());
    }

    @Test
    void aPausedServerIsStillShownAsLinked() throws Exception {
        new LinkToken(world.config).save(TOKEN);
        start(40);
        ticks(1);
        await("three without a tick", () -> received.size() >= 3);
        assertEquals(received.get(0).body(), received.get(2).body());
    }

    @Test
    void aPausedServerSaysSoUntilItGoesOn() throws Exception {
        new LinkToken(world.config).save(TOKEN);
        java.util.concurrent.atomic.AtomicReference<java.time.Instant> time = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.EPOCH);
        engine = new WorldEngine(world.config, world.store(), Logger.NOOP, new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId z) { return this; }
            @Override public java.time.Instant instant() { return time.get(); }
        });
        // Long enough that nothing here is only a repetition; it looks four times as often.
        link = new LinkPublisher(engine, () -> now, (level, message) -> log.add(message), 400);
        engine.addListener(link);
        engine.start();
        link.start();
        ticks(1);
        await("the first", () -> received.size() == 1);
        assertFalse(last().get("paused").getAsBoolean());
        for (int i = 0; i < 99; i++) engine.tick();

        time.set(time.get().plusSeconds(10));
        await("the pause", () -> last().get("paused").getAsBoolean());
        assertEquals(5, last().get("age_seconds").getAsLong(), "as old as it was when it stopped");

        engine.setState(WorldState.PLENTY, null, "Server");
        await("a change without a tick", () -> last().get("state").getAsString().equals("plenty"));
        assertTrue(last().get("paused").getAsBoolean());

        ticks(1);
        await("somebody joined", () -> !last().get("paused").getAsBoolean());
    }

    private JsonObject last() { return received.get(received.size() - 1).body().getAsJsonObject("world"); }

    @Test
    void aRefusedTokenIsReportedOnceAndNotTriedAgainAndAgain() throws Exception {
        status = 401;
        new LinkToken(world.config).save(TOKEN);
        start(20);
        ticks(1);
        await("the refusal", () -> link.problem() != null);
        Thread.sleep(150);
        assertEquals(1, received.size());
        assertEquals(1, log.stream().filter(l -> l.contains("refused")).count());
        assertTrue(log.stream().noneMatch(l -> l.contains(TOKEN)));

        status = 200;
        run(FafCommandHandlerTest.CONSOLE, "link", "send");
        await("the link", () -> link.connectedTo() != null);
        assertNull(link.problem());
    }

    @Test
    void onlyTheConsoleLinks() throws Exception {
        start(60_000);
        CommandSender owner = new FafCommandHandlerTest.Sender("Alex", false, 4, FafCommandHandlerTest.OP.playerId());
        assertTrue(run(owner, "link", "setup", TOKEN).get(1).contains("console"));
        assertFalse(link.linked());
        assertFalse(String.join("\n", run(owner, "help")).contains("/faf link"));
        assertTrue(run(FafCommandHandlerTest.CONSOLE, "link", "setup", "hnmc_0123456789abcdefghijklmnop").get(1).contains("hnff_"));
        assertFalse(link.linked());

        run(FafCommandHandlerTest.CONSOLE, "link", "setup", TOKEN);
        Path file = world.config.resolve(LinkToken.FILE);
        assertEquals(TOKEN, Files.readString(file).trim());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertFalse(String.join("\n", run(FafCommandHandlerTest.CONSOLE, "link")).contains(TOKEN));

        run(FafCommandHandlerTest.CONSOLE, "link", "remove");
        assertFalse(link.linked());
        assertFalse(Files.exists(file));
        int before = received.size();
        ticks(1_300);
        Thread.sleep(50);
        assertEquals(before, received.size());
    }

    @Test
    void theTokenOnlyGoesOverAnEncryptedConnection() throws Exception {
        world.write(ConfigLoader.LINK, "api-url: \"http://example.com/api/v1\"\n");
        ConfigException refused = assertThrows(ConfigException.class, () -> ConfigLoader.load(world.config));
        assertTrue(refused.problems().get(0).startsWith("link.yaml: api-url"), refused.problems().toString());

        List<String> featureProblems = new ArrayList<>();
        assertEquals(LinkSettings.DEFAULT_API_URL, ConfigLoader.loadAtStartup(world.config, featureProblems).link().apiUrl().toString());
        assertEquals(1, featureProblems.size(), "the world still runs when only the link is wrong");
    }
}
