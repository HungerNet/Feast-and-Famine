package com.feastandfamine.common;

import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.FakeHardship.Body;
import com.feastandfamine.common.FakeHardship.Target;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.display.Announcement;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.hardship.HardshipPlatform.Spot;
import com.feastandfamine.common.hardship.LootDirector;
import com.feastandfamine.common.hardship.SpawnDirector;
import com.feastandfamine.common.hardship.Tags;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPayloads;
import com.feastandfamine.common.webhook.WebhookPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Hardship in a fake world: what a Blight brings, and what players and admins can do about it. */
class HardshipTest {

    static final String QUICK = """
            states: { blight: { blighted: 100% } }
            scourge:
              chance: 100%
              appears-after: 10s
              warning: 4s
              ready: "ready {scourge} {time}"
            night: { transition: 2s }
            surge: { chance-per-minute: 0%, start: "surge", end: "over", duration: 30s, multipliers: { rare-drops: 2 } }
            """;

    @TempDir Path root;
    TestWorld world;
    WorldEngine engine;
    Hardship hardship;
    final FakeHardship fake = new FakeHardship();
    final List<String> said = new ArrayList<>();
    final Map<String, BossbarView> bars = new HashMap<>();
    final Target steve = new Target();

    void start(String yaml, long seed) throws Exception {
        world = new TestWorld(root).quick().write("hardship.yaml", yaml);
        fake.online.add(new Spot(steve.id, "Steve", "minecraft:overworld", 0, 64, 0, 0, 0, true));
        boot(seed);
    }

    void boot(long seed) {
        engine = world.engine(seed);
        PlayerSettings players = new PlayerSettings(world.world, () -> engine.config().settings().playerDefaults(), Logger.NOOP);
        WorldDisplay<Target> display = new WorldDisplay<>(engine, players) {
            @Override protected Collection<Target> onlinePlayers() { return List.of(steve); }
            @Override protected UUID id(Target p) { return p.id; }
            @Override protected String name(Target p) { return "Steve"; }
            @Override protected void send(Target p, Announcement a, Settings.Display d) { said.add(a.chat().replaceAll("§.", "")); }
            @Override protected void showBossbar(String key, BossbarView view, List<Target> viewers) { bars.put(key, view); }
            @Override protected void hideBossbar(String key) { bars.remove(key); }
        };
        WebhookPublisher webhooks = new WebhookPublisher(engine, new WebhookPayloads.ServerInfo() {
            public String minecraftVersion() { return "0"; }
            public String modVersion() { return "0"; }
            public int playersOnline() { return 1; }
        }, Logger.NOOP);
        hardship = new Hardship(engine, world.world, display, webhooks, fake, Logger.NOOP, new SplittableRandom(seed));
        engine.addListener(hardship);
        engine.start();
        assertTrue(engine.config().hardship().hardship().enabled(), "the test's files load");
        players.load();
        hardship.start();
        tick = () -> {
            engine.tick();
            display.tick();
            hardship.tick();
            fake.act(1);
        };
    }

    Runnable tick;

    void ticks(int n) { for (int i = 0; i < n; i++) tick.run(); }

    void blight() { engine.setState(WorldState.BLIGHT, null, "test"); }

    boolean heard(String part) { return said.stream().anyMatch(s -> s.contains(part)); }

    // --- the champion ------------------------------------------------------------------------------

    @Test
    void aBlightWarnsThenBringsOneChampionToTheWorldSpawn() throws Exception {
        start(QUICK, 1);
        blight();
        ticks(5 * 20);
        assertFalse(heard("ready"));
        ticks(2 * 20);
        assertTrue(heard("ready The") && heard("4s"), said.toString());
        assertEquals(0, fake.placed.size(), "not yet");
        ticks(5 * 20);
        assertEquals(1, fake.placed.size());
        Body body = fake.placed.get(0);
        assertNotNull(body.profile.glow());
        assertTrue(body.totem, "it holds a totem");
        assertTrue(body.profile.stays());
        BossbarView bar = bars.get(body.id.toString());
        assertEquals(engine.config().hardship().champions().get(Tags.championId(body.profile.tags())).color().bossbar(), bar.color());

        // As long as it is not defeated, nothing else comes.
        body.removed = true;
        ticks(120 * 20);
        assertEquals(1, fake.placed.size());
        assertFalse(hardship.rollChampion().ok());
        assertFalse(hardship.setChampion("hollow").ok());

        engine.setState(WorldState.BALANCE, null, "test");
        blight();
        ticks(11 * 20);
        assertEquals(2, fake.placed.size(), "the next Blight has its own");
    }

    @Test
    void championsAreAChanceAndEveryoneCanCome() throws Exception {
        start(QUICK.replace("chance: 100%", "chance: 50%").replace("appears-after: 10s", "appears-after: 1s").replace("warning: 4s", "warning: 0s"), 5);
        Map<String, Integer> came = new HashMap<>();
        int blights = 400;
        for (int i = 0; i < blights; i++) {
            fake.placed.clear();
            blight();
            ticks(2 * 20);
            for (Body b : fake.placed) if (Tags.championId(b.profile.tags()) != null) came.merge(Tags.championId(b.profile.tags()), 1, Integer::sum);
            engine.setState(WorldState.BALANCE, null, "test");
        }
        int all = came.values().stream().mapToInt(i -> i).sum();
        assertEquals(0.5, all / (double) blights, 0.08);
        assertEquals(6, came.size(), came.toString());
        assertTrue(came.get("mirage") > all * 0.18, came.toString());
    }

    @Test
    void adminsQuerySetAndRollIt() throws Exception {
        start(QUICK, 1);
        assertTrue(hardship.championStatus().get(0).contains("no Blight"));
        assertFalse(hardship.setChampion("hollow").ok());
        blight();
        assertTrue(hardship.championStatus().get(0).contains("players do not know"));
        assertTrue(hardship.setChampion("drowned_king").ok());
        assertTrue(hardship.championStatus().get(0).startsWith("The Drowned King"));
        assertFalse(hardship.setChampion("nobody").ok());
        assertTrue(hardship.rollChampion().ok());
        assertTrue(hardship.setChampion("none").ok());
        ticks(30 * 20);
        assertEquals(0, fake.placed.size());
        assertTrue(hardship.setChampion("hollow").ok(), "also late in a Blight");
        ticks(2 * 20);
        assertTrue(heard("ready The Hollow"), "with the full warning");
        assertEquals(0, fake.placed.size());
        ticks(4 * 20);
        assertEquals("minecraft:enderman", fake.placed.get(0).mob);
        assertTrue(hardship.championStatus().get(0).contains("is here"));
    }

    @Test
    void aRestartKeepsThePlanAndTheChampion() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("hollow");
        ticks(7 * 20);
        hardship.stop();
        engine.stop();
        said.clear();
        boot(99);
        assertTrue(hardship.championStatus().get(0).startsWith("The Hollow"));
        ticks(5 * 20);
        assertFalse(heard("ready"), "nobody is warned twice");
        assertEquals(1, fake.placed.size());
        Body body = fake.placed.get(0);
        hardship.stop();
        engine.stop();
        boot(100);
        Body loaded = fake.new Body(body.mob, body.profile);
        hardship.loaded(loaded, body.profile.tags());
        assertFalse(loaded.removed);
        assertTrue(hardship.championStatus().get(0).contains("is here"));
        engine.setState(WorldState.BALANCE, null, "test");
        blight();
        Body late = fake.new Body(body.mob, body.profile);
        hardship.loaded(late, body.profile.tags());
        assertTrue(late.removed, "a champion of an earlier Blight does not come back");
    }

    @Test
    void itKeepsTryingWhenThereIsNoRoom() throws Exception {
        start(QUICK, 1);
        fake.room = false;
        blight();
        ticks(15 * 20);
        fake.room = true;
        ticks(31 * 20);
        assertEquals(1, fake.placed.size());
    }

    @Test
    void itLeavesWithTheBlight() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("hollow");
        ticks(12 * 20);
        Body body = fake.placed.get(0);
        engine.setState(WorldState.BALANCE, null, "test");
        ticks(20);
        assertTrue(body.removed);
        assertFalse(bars.containsKey(body.id.toString()));
    }

    @Test
    void aFightGivesCreditCapsHitsAndUsesTotems() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("starved");
        ticks(12 * 20);
        Body body = fake.placed.get(0);
        Set<String> tags = body.profile.tags();
        assertEquals(body.maxHealth() * 0.2, hardship.mobHurt(body.id, tags, steve, true, 10_000), 1e-9, "no single hit ends it");
        for (int i = 0; i < 4; i++) {
            body.health -= hardship.mobHurt(body.id, tags, steve, true, 10_000);
        }
        LootDirector.Drops drops = hardship.died(death(body.id, "minecraft:zombie", tags));
        assertTrue(drops.items().size() >= 4, drops.toString());
        assertTrue(heard("hungers no more") && heard("(Steve)"), said.toString());
        assertTrue(hardship.championStatus().get(0).contains("defeated"));
        assertTrue(fake.given.contains("5x diamond"), "Named Prey: " + fake.given);
    }

    @Test
    void nobodyGetsLootForAChampionThatFellByItself() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("starved");
        ticks(12 * 20);
        Body body = fake.placed.get(0);
        assertEquals(List.of(), hardship.died(death(body.id, "minecraft:zombie", body.profile.tags())).items());
    }

    @Test
    void abilitiesReachPlayers() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("barren_gale");
        ticks(11 * 20);
        Body body = fake.placed.get(0);
        steve.x = 3;
        body.foes.add(steve);
        ticks(60 * 20);
        assertTrue(steve.pushedUp > 0.9, "the updraft throws high enough for a mace: " + steve.pushedUp);
    }

    @Test
    void theMiragesCopiesVanishWithIt() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("mirage");
        ticks(11 * 20);
        Body body = fake.placed.get(0);
        steve.x = 6;
        body.foes.add(steve);
        body.health = body.maxHealth() * 0.5;
        for (int i = 0; i < 30 && body.copies.isEmpty(); i++) {
            hardship.playerHurt(body.id, body.mob, body.profile.tags(), false, steve, 1); // keeps the fight going
            body.health = body.maxHealth() * 0.5;
            ticks(20);
        }
        assertEquals(3, body.copies.size());
        Body copy = body.copies.get(0);
        assertTrue(hardship.mobHurt(copy.id, copy.profile.tags(), steve, true, 1) < 0, "a copy breaks at a touch");
        assertEquals(LootDirector.Drops.NONE, hardship.died(death(copy.id, body.mob, copy.profile.tags())));
        assertEquals(1, hardship.playerHurt(copy.id, copy.mob, copy.profile.tags(), true, steve, 4));
        body.removed = true;
        ticks(40);
        assertTrue(body.copies.stream().allMatch(b -> b.removed));
    }

    @Test
    void theMirageOnlyTradesPlacesWithACopyThatCanFight() throws Exception {
        start(QUICK, 1);
        blight();
        hardship.setChampion("mirage");
        ticks(11 * 20);
        Body body = fake.placed.get(0);
        steve.x = 6;
        body.foes.add(steve);
        for (int i = 0; i < 30 && body.copies.isEmpty(); i++) {
            hardship.playerHurt(body.id, body.mob, body.profile.tags(), false, steve, 1);
            body.health = body.maxHealth() * 0.5;
            ticks(20);
        }
        for (Body copy : body.copies) {
            copy.x = 3;
            copy.blind = true; // behind a wall
        }
        body.x = 0;
        ticks(15 * 20);
        assertEquals(0, body.x);
        body.copies.get(1).blind = false;
        body.copies.get(1).x = 4;
        ticks(20);
        assertEquals(4, body.x);
    }

    @Test
    void theDrownedKingLeavesEitherTrident() throws Exception {
        start(QUICK, 1);
        java.util.Map<String, Integer> left = new java.util.TreeMap<>();
        var king = engine.config().hardship().champions().get("drowned_king");
        java.util.Random r = new java.util.Random(4);
        for (int i = 0; i < 10_000; i++) left.merge(LootDirector.weapon(king, r).marker(), 1, Integer::sum);
        assertEquals(java.util.Set.of("weapon:stormcaller", "weapon:tidebreaker"), left.keySet());
        assertEquals(5_000, left.get("weapon:stormcaller"), 200);
    }

    // --- the sky -----------------------------------------------------------------------------------

    @Test
    void aBlightIsMidnightAndEndsInTheMorning() throws Exception {
        start(QUICK, 1);
        blight();
        List<Long> steps = new ArrayList<>();
        long before = fake.time;
        for (int i = 0; i < 40; i++) {
            ticks(1);
            steps.add(fake.time - before);
            before = fake.time;
        }
        assertEquals(18_000, fake.time);
        assertTrue(steps.get(0) < steps.get(20) / 10 && steps.get(39) < steps.get(20) / 10, "eased in and out: " + steps);
        for (int i = 0; i < 100; i++) {
            fake.time++;
            ticks(1);
        }
        assertEquals(18_000, fake.time);
        fake.time = 24_000; // everyone slept
        ticks(1);
        assertEquals(18_000, fake.time);
        engine.setState(WorldState.FAMINE_3, null, "test");
        ticks(41);
        assertEquals(25_000, fake.time, "the next morning, not noon");
        fake.time += 500;
        ticks(5);
        assertEquals(25_500, fake.time, "and time is free again");
    }

    @Test
    void pastMidnightTheSkyGoesBackInsteadOfThroughAWholeDay() throws Exception {
        start(QUICK, 1);
        fake.time = 3 * 24_000 + 21_000;
        blight();
        ticks(41);
        assertEquals(3 * 24_000 + 18_000, fake.time);
    }

    // --- spawns, loot, surges, bounties --------------------------------------------------------------

    static LootDirector.Death death(UUID id, String mob, Set<String> tags, UUID player) {
        return new LootDirector.Death(id, mob, "minecraft:overworld", 0, 64, 0, player, "Steve", 0, tags);
    }

    LootDirector.Death death(UUID id, String mob, Set<String> tags) { return death(id, mob, tags, steve.id); }

    @Test
    void blightedMobsHuntFromFarAway() throws Exception {
        start(QUICK.replace("chance: 100%", "chance: 0%"), 1);
        SpawnDirector.Spawn spawn = new SpawnDirector.Spawn("minecraft:zombie", "minecraft:overworld", 30, 64, 30, false);
        assertTrue(hardship.spawns().decide(spawn).keep(), "nothing in Balance");
        blight();
        SpawnDirector.Decision d = hardship.spawns().decide(spawn);
        assertEquals(64, d.profile().followRange());
        Body body = fake.new Body("minecraft:zombie", d.profile());
        fake.placed.add(body);
        hardship.spawns().arrived(d, body);
        steve.x = 60;
        body.foes.add(steve);
        ticks(31);
        assertEquals(steve, body.attacked);
        assertTrue(hardship.spawns().decide(new SpawnDirector.Spawn("minecraft:zombie", "minecraft:the_nether", 0, 64, 0, false)).keep());
    }

    @Test
    void rareDropsComeAsOftenAsConfigured() throws Exception {
        start(QUICK, 1);
        world.write("loot.yaml", "rare-drops: { blight: 3 }\nfarm-damping: { enabled: false }\n");
        assertTrue(engine.reload().ok());
        blight();
        int found = 0, kills = 100_000;
        for (int i = 0; i < kills; i++) {
            found += hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of())).items().size();
        }
        assertEquals(0.05, found / (double) kills, 0.004, "vanilla's own 2.5% roll makes it three times in all");
        assertEquals(0, hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of(Tags.ARTIFICIAL))).items().size());
        assertEquals(LootDirector.Drops.NONE, hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of(), null)));
    }

    @Test
    void farmsFadeOut() throws Exception {
        start(QUICK, 1);
        world.write("loot.yaml", "rare-drops: { blight: 100 }\nfarm-damping: { enabled: true, window: 10m, full-value-kills: 5, no-value-kills: 10 }\n");
        assertTrue(engine.reload().ok());
        blight();
        for (int i = 0; i < 10; i++) hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of()));
        for (int i = 0; i < 50; i++) assertEquals(LootDirector.Drops.NONE, hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of())));
    }

    @Test
    void goldenApplesOnlyGrowInPlenty() throws Exception {
        start(QUICK, 1);
        assertEquals(0, hardship.loot().goldenApples("minecraft:oak_leaves", 1_000));
        engine.setState(WorldState.PLENTY, null, "test");
        assertEquals(1_000, hardship.loot().goldenApples("minecraft:oak_leaves", 10_000), 120);
        assertEquals(0, hardship.loot().goldenApples("minecraft:birch_leaves", 1_000));
    }

    @Test
    void aSurgeRunsAndEndsWithTheBlight() throws Exception {
        start(QUICK, 1);
        assertFalse(hardship.startSurge().ok());
        blight();
        assertTrue(hardship.startSurge().ok());
        ticks(40);
        assertTrue(hardship.view().surge() && bars.containsKey("surge") && heard("surge"));
        ticks(31 * 20);
        assertFalse(hardship.view().surge() || bars.containsKey("surge"));
        hardship.startSurge();
        engine.setState(WorldState.BALANCE, null, "test");
        assertFalse(hardship.view().surge());
        ticks(20);
        assertFalse(bars.containsKey("surge"));
    }

    @Test
    void bountiesPayOnceAndWaitForRoom() throws Exception {
        start(QUICK, 1);
        blight();
        fake.inventoryFull = true;
        for (int i = 0; i < 25; i++) hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of(Tags.BLIGHTED)));
        assertEquals(2, hardship.unclaimed(steve.id));
        hardship.stop();
        engine.stop();
        boot(3);
        assertEquals(2, hardship.unclaimed(steve.id), "saved");
        fake.inventoryFull = false;
        assertEquals(2, hardship.claim(steve.id));
        assertEquals(0, hardship.claim(steve.id));
        assertEquals(List.of("3x diamond", "golden apple"), fake.given);
        assertTrue(hardship.bounties(steve.id).get(0).done());
    }

    // --- the hunt for more, and what Blighted Creatures give -------------------------------------------

    void kill(String trait) {
        hardship.died(new LootDirector.Death(UUID.randomUUID(), "minecraft:zombie", "minecraft:overworld", 0, 64, 0, steve.id, "Steve", 0,
                Set.of(Tags.BLIGHTED, "faf.trait." + trait.toLowerCase(java.util.Locale.ROOT))));
    }

    /** Warned, here and defeated. */
    Body fight() {
        ticks(6 * 20);
        Body body = fake.placed.get(fake.placed.size() - 1);
        hardship.mobHurt(body.id, body.profile.tags(), steve, true, 10_000);
        hardship.died(death(body.id, body.mob, body.profile.tags()));
        body.removed = true;
        ticks(20);
        return body;
    }

    private static final String HUNT = QUICK.replace("chance: 100%", "chance: 0%")
            + "hunt: { enabled: true, max-scourges: 3, kills: 4, stronger: 50%, weapon-chance: 0%, more-loot: 3, start: \"hunt {left}\" }\n";

    private void noDamping() throws Exception {
        world.write("loot.yaml", "farm-damping: { enabled: false }\nscourge-loot: { rolls: 1, pool: [{ item: diamond }] }\n");
        assertTrue(engine.reload().ok());
    }

    @Test
    void blightedKillsDrawOutUpToThreeDifferentScourges() throws Exception {
        start(HUNT, 1);
        noDamping();
        blight();
        ticks(40);
        assertTrue(heard("hunt 4") && bars.containsKey("hunt"), said.toString());
        Set<String> came = new java.util.HashSet<>();
        for (int n = 1; n <= 3; n++) {
            for (int i = 0; i < 3; i++) kill("SWIFT");
            ticks(40);
            assertEquals(n - 1, fake.placed.size());
            assertEquals(0.75f, bars.get("hunt").progress(), 1e-4);
            assertTrue(hardship.championStatus().toString().contains("1 more Blighted"), hardship.championStatus().toString());
            kill("SWIFT");
            ticks(20);
            assertFalse(bars.containsKey("hunt"), "one is on its way");
            for (int i = 0; i < 10; i++) kill("SWIFT");
            Body body = fight();
            assertEquals(n, fake.placed.size());
            String id = Tags.championId(body.profile.tags());
            assertTrue(came.add(id), "a different one each time");
            assertEquals(engine.config().hardship().champions().get(id).health() * (1 + 0.5 * (n - 1)), body.maxHealth(), 1e-6);
            if (n == 2) { // what a restart keeps
                hardship.stop();
                engine.stop();
                boot(7);
                ticks(20);
            }
        }
        for (int i = 0; i < 20; i++) kill("SWIFT");
        ticks(20 * 20);
        assertEquals(3, fake.placed.size());
        assertFalse(bars.containsKey("hunt"));
        assertEquals(1, said.stream().filter(s -> s.startsWith("hunt")).count() / 3);
    }

    @Test
    void laterScourgesLeaveMoreButFewerWeapons() throws Exception {
        start(HUNT, 1);
        noDamping();
        blight();
        for (int n = 0; n < 2; n++) {
            for (int i = 0; i < 4; i++) kill("SWIFT");
            ticks(6 * 20);
            Body body = fake.placed.get(n);
            hardship.mobHurt(body.id, body.profile.tags(), steve, true, 10_000);
            List<String> items = hardship.died(death(body.id, body.mob, body.profile.tags())).items().stream().map(i -> i.describe()).toList();
            body.removed = true;
            ticks(20);
            if (n == 1) assertEquals(4, items.size(), "1 and 3 more, and never a weapon: " + items);
        }
    }

    @Test
    void noneMeansNoHuntEither() throws Exception {
        start(HUNT, 1);
        noDamping();
        blight();
        assertTrue(hardship.setChampion("none").ok());
        for (int i = 0; i < 20; i++) kill("SWIFT");
        ticks(20 * 20);
        assertEquals(0, fake.placed.size());
        assertTrue(hardship.rollChampion().ok());
        ticks(6 * 20);
        assertEquals(1, fake.placed.size());
    }

    @Test
    void moreHealthThanMinecraftAllowsBecomesToughness() throws Exception {
        start(QUICK, 1);
        world.write("advanced/scourges/giant.yaml", "mob: zombie\nhealth: 1000\ntotems: 0\nphases: [{ below: 50%, message: \"half\" }]\n");
        assertTrue(engine.reload().ok());
        for (int i = 0; i < 2; i++) fake.online.add(new Spot(UUID.randomUUID(), "A" + i, "minecraft:overworld", 1, 64, 0, 0, 0, true));
        blight();
        hardship.setChampion("giant");
        ticks(12 * 20);
        Body body = fake.placed.get(0);
        assertEquals(1_024, body.maxHealth());
        assertEquals(1_000 * 2.4 / 1_024, 10 / hardship.mobHurt(body.id, body.profile.tags(), steve, true, 10), 0.01);
        assertFalse(heard("half"));
        body.health = 400;
        ticks(20);
        assertTrue(heard("half"), "also the first phase is announced");
    }

    @Test
    void blightedKillsFeedAndRelieve() throws Exception {
        start(HUNT, 1);
        world.write("loot.yaml", "farm-damping: { enabled: true, window: 10m, full-value-kills: 2, no-value-kills: 4 }\n")
                .write("advanced/blighted.yaml", "spoils: { relief: 60s, relief-at-most: 100s, message: \"relief {time}\" }\nspecial-food: { chance: 100% }\n");
        assertTrue(engine.reload().ok());
        kill("SWIFT");
        assertEquals(List.of(), fake.fed, "only in a Blight");
        assertFalse(com.feastandfamine.common.gameplay.Relief.active(steve.id));
        blight();
        kill("SWIFT");
        assertEquals(List.of("2 2.0"), fake.fed);
        assertEquals(4f, com.feastandfamine.common.gameplay.GameplayModifiers.nutrition(steve.id, 4));
        for (int i = 0; i < 10; i++) kill("SWIFT");
        assertTrue(fake.fed.size() < 5, "a farm is worth nothing: " + fake.fed);
        assertTrue(heard("relief 1m") && !heard("relief 2m"), said.toString());
        hardship.stop();
        assertFalse(com.feastandfamine.common.gameplay.Relief.active(steve.id));
        hardship.eats(steve.id, "weapon:windfall");
        assertFalse(com.feastandfamine.common.gameplay.Relief.active(steve.id));
        hardship.eats(steve.id, HardshipConfig.SpecialFood.MARKER);
        assertTrue(com.feastandfamine.common.gameplay.Relief.active(steve.id));
        com.feastandfamine.common.gameplay.Relief.clear();
    }

    @Test
    void someBlightedCreaturesCarryTheSpecialFood() throws Exception {
        start(HUNT, 1);
        world.write("loot.yaml", "farm-damping: { enabled: false }\nbonus-drops: { chance: {} }\nrare-drops: {}\n")
                .write("advanced/blighted.yaml", "special-food: { chance: 20% }\n");
        assertTrue(engine.reload().ok());
        blight();
        int found = 0;
        for (int i = 0; i < 20_000; i++) {
            found += (int) hardship.died(death(UUID.randomUUID(), "minecraft:zombie", Set.of(Tags.BLIGHTED))).items().stream()
                    .filter(s -> HardshipConfig.SpecialFood.MARKER.equals(s.marker())).count();
        }
        assertEquals(0.2, found / 20_000.0, 0.01);
    }

    private void bounty(String yaml) throws Exception {
        world.write("advanced/bounties.yaml", "rotation: 9\ndrawn: \"drawn {bounties}\"\nbounties:\n  it: { name: It, rotates: true, states: [blight], rewards: [{ item: diamond }], " + yaml + " }\n");
        noDamping();
    }

    @Test
    void rotatingBountiesStartOverInEveryBlight() throws Exception {
        start(HUNT, 1);
        bounty("objective: kill_different_traits, count: 2");
        assertEquals(List.of(), hardship.bounties(steve.id), "only in a Blight");
        blight();
        ticks(20);
        assertTrue(heard("drawn It"), said.toString());
        kill("SWIFT");
        kill("SWIFT");
        assertEquals(1, hardship.bounties(steve.id).get(0).progress());
        engine.setState(WorldState.BALANCE, null, "test");
        ticks(20);
        blight();
        assertEquals(0, hardship.bounties(steve.id).get(0).progress());
        for (int i = 0; i < 2; i++) for (String t : List.of("SWIFT", "ASHEN")) kill(t);
        assertEquals(List.of("diamond"), fake.given, "once in a Blight");
        engine.setState(WorldState.FAMINE_3, null, "test");
        ticks(20);
        blight();
        for (String t : List.of("SWIFT", "ASHEN")) kill(t);
        assertEquals(2, fake.given.size(), "and again in the next one of the same hardship");
    }

    @Test
    void dyingLosesADeathlessBounty() throws Exception {
        start(HUNT, 1);
        bounty("objective: kill_blighted, count: 3, deathless: true");
        blight();
        kill("SWIFT");
        kill("SWIFT");
        hardship.playerDied(steve.id);
        kill("SWIFT");
        kill("SWIFT");
        assertEquals(List.of(), fake.given);
        kill("SWIFT");
        assertEquals(1, fake.given.size());
    }

    @Test
    void someBountiesWaitForTheEndOfTheBlight() throws Exception {
        start(HUNT, 1);
        bounty("objective: survive_blight, count: 2");
        blight();
        for (int i = 0; i < 5; i++) kill("SWIFT");
        assertEquals("2/2", hardship.bounties(steve.id).get(0).progress() + "/2");
        assertEquals(List.of(), fake.given);
        engine.setState(WorldState.BALANCE, null, "test");
        assertEquals(1, fake.given.size());
    }

    @Test
    void twoSurgesAndTheThirdScourge() throws Exception {
        start(HUNT.replace("chance-per-minute: 0%", "chance-per-minute: 1%"), 1);
        bounty("objective: kill_in_different_surges, count: 2");
        blight();
        kill("SWIFT");
        for (int i = 0; i < 2; i++) {
            assertEquals(List.of(), fake.given);
            hardship.startSurge();
            kill("SWIFT");
            hardship.stopSurge();
            ticks(20);
        }
        assertEquals(1, fake.given.size());

        bounty("objective: kill_scourges, count: 1, order: 2");
        engine.setState(WorldState.BALANCE, null, "test");
        blight();
        fake.given.clear();
        fake.placed.clear();
        for (int n = 1; n <= 2; n++) {
            assertEquals(List.of(), fake.given);
            for (int i = 0; i < 4; i++) kill("SWIFT");
            fight();
        }
        assertEquals(1, fake.given.size());
    }

    @Test
    void aBlightDrawsOnlyBountiesItCanHave() throws Exception {
        start(QUICK.replace("chance: 100%", "chance: 0%") + "hunt: { enabled: false }\n", 1);
        bounty("objective: kill_scourges, count: 1");
        blight();
        assertEquals(List.of(), hardship.bounties(steve.id));
    }

    @Test
    void aRunningBlightOfDev17GoesOn() throws Exception {
        start(HUNT, 1);
        noDamping();
        blight();
        hardship.setChampion("hollow");
        ticks(6 * 20);
        hardship.stop();
        engine.stop();
        java.nio.file.Path file;
        try (var all = java.nio.file.Files.walk(world.world)) { file = all.filter(p -> p.endsWith("hardship.json")).findFirst().orElseThrow(); }
        com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
        o.remove("bounties");
        for (String k : List.of("number", "before", "none", "hunted", "told")) o.getAsJsonObject("champion").remove(k);
        o.getAsJsonObject("champion").addProperty("defeated", true);
        java.nio.file.Files.writeString(file, o.toString());
        boot(3);
        assertEquals(3, hardship.bounties(steve.id).stream().filter(Hardship.BountyLine::thisBlight).count());
        ticks(40);
        assertTrue(bars.containsKey("hunt"));
        for (int i = 0; i < 4; i++) kill("SWIFT");
        ticks(6 * 20);
        Body second = fake.placed.get(fake.placed.size() - 1);
        assertNotEquals("hollow", Tags.championId(second.profile.tags()));
        assertTrue(second.profile.tags().contains("faf.order.2"));
    }
}
