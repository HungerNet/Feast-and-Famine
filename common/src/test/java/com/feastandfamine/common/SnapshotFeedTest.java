package com.feastandfamine.common;

import com.feastandfamine.api.FeastAndFamineApi;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.share.SnapshotFeed;
import com.feastandfamine.common.share.WorldSnapshot;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** What other mods on the server can read. */
class SnapshotFeedTest {

    @TempDir Path root;
    volatile WorldSnapshot.Server now = new WorldSnapshot.Server("paper", "26.4", "1.0-test", false, List.of());
    Instant time = Instant.EPOCH;
    final AtomicInteger changes = new AtomicInteger();
    TestWorld world;
    WorldEngine engine;
    SnapshotFeed feed;
    Runnable stop;

    @BeforeEach
    void prepare() throws Exception {
        world = new TestWorld(root);
        stop = FeastAndFamineApi.onChange(changes::incrementAndGet);
    }

    @AfterEach
    void close() {
        stop.run();
        feed.close();
        assertNull(FeastAndFamineApi.snapshot());
    }

    void start() {
        engine = new WorldEngine(world.config, world.store(), Logger.NOOP, new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId z) { return this; }
            @Override public Instant instant() { return time; }
        });
        feed = new SnapshotFeed(engine, () -> now, Logger.NOOP);
        engine.addListener(feed);
        engine.start();
        feed.start();
    }

    void ticks(int count) {
        for (int i = 0; i < count; i++) {
            engine.tick();
            feed.tick();
        }
    }

    static JsonObject read() { return JsonParser.parseString(FeastAndFamineApi.snapshot()).getAsJsonObject(); }

    static JsonObject state() { return read().getAsJsonObject("world"); }

    static JsonObject byId(JsonArray list, String id) {
        for (JsonElement e : list) if (e.getAsJsonObject().get("id").getAsString().equals(id)) return e.getAsJsonObject();
        throw new AssertionError("no " + id + " in " + list);
    }

    @Test
    void theShippedConfigurationIsThereAsWritten() {
        start();
        assertNull(FeastAndFamineApi.snapshot(), "not before the first tick");
        ticks(1);
        JsonObject body = read();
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
        assertEquals(3, blight.get("rare_multiplier").getAsDouble());
        assertEquals(0.05, blight.get("bonus_chance").getAsDouble());
        assertEquals(16, drops.getAsJsonArray("pool").size());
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
        assertEquals(11, drops.getAsJsonArray("bounties").size());
        assertTrue(byId(drops.getAsJsonArray("bounties"), "unbroken").get("rotates").getAsBoolean());
        assertEquals(3, drops.get("bounty_rotation").getAsInt());
        JsonObject hunt = drops.getAsJsonObject("hunt");
        assertEquals(3, hunt.get("max_champions").getAsInt());
        assertEquals(12, hunt.get("kills").getAsInt());
        assertEquals(0.5, hunt.get("weapon_chance").getAsDouble());
        assertEquals("Grave Bread", drops.getAsJsonObject("special_food").get("name").getAsString());

        JsonObject creatures = body.getAsJsonObject("creatures");
        JsonObject witch = byId(creatures.getAsJsonObject("blighted").getAsJsonArray("mobs"), "minecraft:witch");
        assertEquals(1.5, witch.get("health").getAsDouble());
        assertEquals(1.4, witch.get("damage").getAsDouble(), "the common value");
        assertEquals("[\"swift\",\"bulwark\"]", witch.get("traits").toString());
        JsonObject mirage = byId(creatures.getAsJsonArray("champions"), "mirage");
        assertEquals("minecraft:illusioner", mirage.get("mob").getAsString());
        assertEquals(0.7, mirage.get("health_per_player").getAsDouble());
        assertEquals(400, mirage.get("health").getAsDouble());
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
    void whatComesNextIsNotInIt() {
        start();
        engine.setPending(WorldState.FAMINE_1, "Server");
        ticks(1);
        JsonObject body = read();
        assertTrue(state().get("change_coming").getAsBoolean());
        assertEquals(Set.of("state", "tier", "age_seconds", "change_coming", "surge", "champions", "paused"), state().keySet());
        assertEquals(Set.of("id", "average_seconds", "reconsiders", "tiers"),
                body.getAsJsonObject("timings").getAsJsonArray("states").get(0).getAsJsonObject().keySet());
        assertFalse(body.getAsJsonObject("timings").getAsJsonObject("surge").has("chance_per_minute"));
    }

    @Test
    void listenersHearOfChangesAndNotOfTime() throws Exception {
        start();
        ticks(1);
        changes.set(0);
        ticks(100);
        assertEquals(0, changes.get());
        assertEquals(5, state().get("age_seconds").getAsLong());

        engine.setState(WorldState.PLENTY, null, "Server");
        ticks(1);
        assertEquals(1, changes.get());
        assertEquals("plenty", state().get("state").getAsString());

        now = new WorldSnapshot.Server("paper", "26.4", "1.0-test", true, List.of("The Starved"));
        ticks(20);
        assertEquals(2, changes.get());
        assertTrue(state().get("surge").getAsBoolean());

        world.write("loot.yaml", "golden-apples: { enabled: true, chance: 25%, leaves: [\"minecraft:oak_leaves\"] }\n");
        assertTrue(engine.reload().ok());
        ticks(1);
        assertEquals(3, changes.get());
        assertEquals(0.25, read().getAsJsonObject("drops").get("golden_apple_chance").getAsDouble());
    }

    @Test
    void aPausedServerSaysSoUntilItGoesOn() {
        start();
        ticks(101);
        assertFalse(state().get("paused").getAsBoolean());
        time = time.plusSeconds(10);
        assertTrue(state().get("paused").getAsBoolean());
        assertEquals(5, state().get("age_seconds").getAsLong(), "as old as it was when it stopped");

        engine.setState(WorldState.PLENTY, null, "Server");
        assertEquals("plenty", state().get("state").getAsString(), "a change without a tick");
        ticks(1);
        assertFalse(state().get("paused").getAsBoolean());
    }

    @Test
    void builtInValuesAreNotShown() throws Exception {
        world.write(ConfigLoader.SETTINGS, "world: { initial-state: drought }\n");
        start();
        ticks(5);
        assertNull(FeastAndFamineApi.snapshot());
    }
}
