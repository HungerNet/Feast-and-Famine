package com.feastandfamine.common;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.display.Announcement;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.GameplayModifiers;
import com.feastandfamine.common.gameplay.WorldEffects;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.runtime.FafRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The whole mod on a fake server: what every loader shares, down to what a player is sent. */
class FafRuntimeTest {

    record Player(UUID id, String name) {}

    static final Player STEVE = new Player(new UUID(0, 1), "Steve");
    static final Player ALEX = new Player(new UUID(0, 2), "Alex");

    final List<Player> online = new ArrayList<>(List.of(STEVE, ALEX));
    final List<String> sent = new ArrayList<>();
    final List<String> applied = new ArrayList<>();
    final List<String> removed = new ArrayList<>();
    BossbarView bar;
    List<Player> viewers = List.of();

    @TempDir Path root;
    TestWorld world;
    FafRuntime runtime;

    final class Platform implements FafRuntime.Platform {
        @Override public String name() { return "test"; }
        @Override public String minecraftVersion() { return "0"; }
        @Override public String modVersion() { return "0"; }
        @Override public int playersOnline() { return online.size(); }

        @Override public WorldDisplay<?> display(WorldEngine engine, PlayerSettings players) {
            return new WorldDisplay<Player>(engine, players) {
                @Override protected Collection<Player> onlinePlayers() { return online; }
                @Override protected UUID id(Player p) { return p.id(); }
                @Override protected String name(Player p) { return p.name(); }
                @Override protected void send(Player p, Announcement a, Settings.Display d) {
                    assertFalse(a.isEmpty());
                    sent.add(p.name() + "|" + a.chat() + "|" + a.actionbar() + "|" + a.title());
                }
                @Override protected void showBossbar(String key, BossbarView view, List<Player> to) { if (key.equals("state")) { bar = view; viewers = List.copyOf(to); } }
                @Override protected void hideBossbar(String key) { if (key.equals("state")) { bar = null; viewers = List.of(); } }
            };
        }

        @Override public com.feastandfamine.common.hardship.HardshipPlatform hardship() { return new FakeHardship(); }

        @Override public WorldEffects<?> effects(WorldEngine engine) {
            return new WorldEffects<Player>(engine) {
                @Override protected UUID id(Player p) { return p.id(); }
                @Override protected Collection<Player> onlinePlayers() { return online; }
                @Override protected void apply(Player p, float drain, List<Effects.PotionEffect> effects, int ticks) {
                    applied.add(p.name() + " " + drain + " " + effects.size() + " " + ticks);
                }
                @Override protected void remove(Player p, List<Effects.PotionEffect> effects, int maxTicks) {
                    removed.add(p.name() + " " + effects.get(0).effect());
                }
            };
        }
    }

    void start(String settings) throws Exception {
        world = new TestWorld(root).quick().write("settings.yaml", TestWorld.QUICK_SETTINGS + settings);
        world.write("advanced/states/famine_1.yaml", """
                name: "Famine I"
                arrival: { chat: "Hunger.", title: "Famine", actionbar: "hungry" }
                bossbar: { text: "{state}", color: red }
                effects:
                  exhaustion-multiplier: 2
                  regeneration-multiplier: 0
                  hunger-drain-per-minute: 6
                  potion-effects: [ { effect: "minecraft:weakness" } ]
                """);
        runtime = new FafRuntime(world.config, world.world, new Platform(), Logger.NOOP);
        runtime.start();
    }

    void command(CommandSender sender, String... args) {
        FafCommandHandler.handle(runtime.commandContext(), sender, args);
        runtime.playerSettingChanged();
    }

    void ticks(int count) {
        for (int i = 0; i < count; i++) runtime.tick();
    }

    @AfterEach
    void stop() {
        if (runtime != null) runtime.stop();
        assertEquals(1f, GameplayModifiers.exhaustion(null, 1f), "a stopped server leaves no modifiers behind");
    }

    @Test
    void aStateReachesPlayersFoodAndBossbar() throws Exception {
        start("bossbar: { enabled: true }\n");
        ticks(1);
        assertEquals(2, viewers.size());
        command(new FafCommandHandlerTest.Sender("Steve", false, 0, STEVE.id()), "settings", "actionbar", "false");
        command(new FafCommandHandlerTest.Sender("Alex", false, 0, ALEX.id()), "settings", "bossbar", "false");
        assertEquals(List.of(STEVE), viewers, "a player's own choice applies at once");

        command(FafCommandHandlerTest.CONSOLE, "state", "set", "famine_1");
        assertEquals(List.of("Steve|Hunger.||Famine", "Alex|Hunger.|hungry|Famine"), sent);
        assertEquals("red", bar.color());
        assertTrue(bar.title().contains("Famine I"), bar.title());

        ticks(1);
        assertEquals(2f, GameplayModifiers.exhaustion(null, 1f));
        assertEquals(0f, GameplayModifiers.regeneration(1f));
        assertEquals(0f, GameplayModifiers.regenerationCost(6f), "healing that is off costs no hunger");
        assertEquals(List.of("Steve 0.5 1 160", "Alex 0.5 1 160"), applied, "6 per minute, every 5 seconds, unscaled");

        command(FafCommandHandlerTest.CONSOLE, "state", "set", "balance");
        assertEquals(List.of("Steve minecraft:weakness", "Alex minecraft:weakness"), removed);
        ticks(1);
        assertEquals(6f, GameplayModifiers.regenerationCost(6f));
    }

    @Test
    void joinMessagesWaitAndRespectThePlayer() throws Exception {
        start("join: { enabled: true, delay-ticks: 3 }\n");
        command(new FafCommandHandlerTest.Sender("Alex", false, 0, ALEX.id()), "settings", "join-messages", "false");
        runtime.playerJoined(STEVE.id());
        runtime.playerJoined(ALEX.id());
        ticks(2);
        assertEquals(List.of(), sent);
        ticks(1);
        assertEquals(1, sent.size(), sent.toString());
        assertTrue(sent.get(0).startsWith("Steve|") && sent.get(0).contains("You join in"), sent.get(0));

        runtime.playerJoined(STEVE.id());
        online.remove(STEVE);
        ticks(5);
        assertEquals(1, sent.size(), "someone who left is not greeted");
    }

    @Test
    void stoppingSavesTheWorldAndHidesTheBar() throws Exception {
        start("bossbar: { enabled: true }\n");
        ticks(1);
        command(FafCommandHandlerTest.CONSOLE, "state", "set", "famine_1");
        runtime.stop();
        runtime = null;
        assertNull(bar);
        assertTrue(Files.readString(world.world.resolve("state.json")).toLowerCase().contains("famine_1"));
    }
}
