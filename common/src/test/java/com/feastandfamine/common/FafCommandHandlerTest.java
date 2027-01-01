package com.feastandfamine.common;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FafCommandHandlerTest {

    record Sender(String name, boolean isConsole, int level, UUID playerId) implements CommandSender {
        public boolean hasPermissionLevel(int required) { return level >= required; }
    }

    static final Sender CONSOLE = new Sender("Server", true, 4, null);
    static final Sender PLAYER = new Sender("Steve", false, 0, UUID.fromString("00000000-0000-0000-0000-000000000001"));
    static final Sender OP = new Sender("Alex", false, 2, UUID.fromString("00000000-0000-0000-0000-000000000002"));

    @TempDir Path root;
    TestWorld world;
    WorldEngine engine;
    PlayerSettings players;
    FafCommandHandler.Context ctx;

    @BeforeEach
    void setUp() throws Exception {
        TestWorld w = world = new TestWorld(root).quick().quickChange("{ start: 25% }", "{ famine_1: 100% }");
        engine = w.started(1);
        players = new PlayerSettings(w.world, () -> engine.config().settings().playerDefaults(), Logger.NOOP);
        players.load();
        ctx = new FafCommandHandler.Context(engine, null, players, null, "1.0-test");
    }

    List<FafMessage> run(CommandSender sender, String... args) {
        return FafCommandHandler.handle(ctx, sender, args);
    }

    static String text(List<FafMessage> lines) {
        StringBuilder sb = new StringBuilder();
        for (FafMessage m : lines) {
            sb.append(m.kind() == FafMessage.Kind.DETAIL ? m.text() + ": " + m.value() : m.plain()).append('\n');
        }
        return sb.toString();
    }

    static boolean hasError(List<FafMessage> lines) {
        return lines.stream().anyMatch(m -> m.kind() == FafMessage.Kind.ERROR);
    }

    static final List<String> HIDDEN = List.of("%", "evaluation", "Evaluation", "Held", "held", "tier_", "roll", "Pending", "chance", "window");

    // --- query ---------------------------------------------------------------------------------

    @Test
    void playersSeeTheStoryNotTheMachine() {
        assertFalse(hasError(run(OP, "state", "set", "balance", "tier_2")));
        TestWorld.ticks(engine, 7);
        String out = text(run(PLAYER, "state", "query"));
        assertTrue(out.contains("State: Balance · Restless"), out);
        for (String hidden : HIDDEN) {
            assertFalse(out.contains(hidden), "players must not see '" + hidden + "':\n" + out);
        }
        assertEquals(out, text(run(PLAYER, "state")), "/faf state is /faf state query");

        // A famine has no tier: just the state and how long it has lasted.
        assertFalse(hasError(run(OP, "state", "set", "famine_1")));
        TestWorld.ticks(engine, 20 * 65);
        String famine = text(run(PLAYER, "state", "query"));
        assertTrue(famine.contains("State: Famine I\n"), famine);
        assertTrue(famine.contains("Lasted: 1m 5s"), famine);
        for (String hidden : HIDDEN) assertFalse(famine.contains(hidden), hidden + "\n" + famine);
    }

    @Test
    void aPausedServerSaysWhyNoTimePasses() {
        java.time.Instant[] now = { java.time.Instant.EPOCH };
        java.time.Clock clock = new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId z) { return this; }
            @Override public java.time.Instant instant() { return now[0]; }
        };
        engine = new WorldEngine(world.config, world.store(), Logger.NOOP, clock);
        engine.start();
        ctx = new FafCommandHandler.Context(engine, null, players, null, "1.0-test");
        assertFalse(text(run(CONSOLE, "state")).contains("paused"));
        now[0] = now[0].plusSeconds(90);
        assertTrue(text(run(CONSOLE, "state")).contains("paused because nobody is online"));
        engine.tick();
        assertFalse(text(run(CONSOLE, "state")).contains("paused"));
    }

    @Test
    void playersLearnOnlyThatAChangeIsImminent() {
        engine.setPending(WorldState.PLENTY, "Admin");
        String player = text(run(PLAYER, "state", "query"));
        assertTrue(player.contains("A change is imminent"), player);
        assertFalse(player.contains("Plenty"), "the destination is not revealed:\n" + player);

        String admin = text(run(OP, "state", "query"));
        assertTrue(admin.contains("Pending: Plenty"), admin);
        assertTrue(admin.contains("Held: 0 evaluation(s)\n"), admin);
        assertTrue(admin.contains("Tier: tier_1, tier_2 at 3s of age (in 3s)"), admin);
        assertTrue(admin.contains("Next evaluation: none while a change is pending"), admin);
    }

    @Test
    void adminsSeeWhenTheWorldNextReconsiders() {
        TestWorld.ticks(engine, 1);
        String admin = text(run(OP, "state", "query"));
        assertTrue(admin.contains("Next evaluation: in "), admin);
    }

    // --- set / next ----------------------------------------------------------------------------

    @Test
    void setAcceptsATierOnlyForBalanceAndPlenty() {
        List<FafMessage> ok = run(OP, "state", "set", "plenty", "3");
        assertFalse(hasError(ok), text(ok));
        assertEquals(WorldState.PLENTY, engine.currentState());
        assertEquals(3, engine.currentTierNumber());
        assertFalse(hasError(run(OP, "state", "set", "Famine I")), "state by display name");
        assertEquals(WorldState.FAMINE_1, engine.currentState());

        assertTrue(hasError(run(OP, "state", "set", "drought")));
        assertTrue(hasError(run(OP, "state", "set")));
        List<FafMessage> famineTier = run(OP, "state", "set", "famine_2", "tier_2");
        assertTrue(hasError(famineTier));
        assertTrue(text(famineTier).contains("Famine II has no tiers"), text(famineTier));
        List<FafMessage> badTier = run(OP, "state", "set", "balance", "9");
        assertTrue(hasError(badTier));
        assertTrue(text(badTier).contains("tier_1 Settled, tier_2 Restless, tier_3 Crossroads"), text(badTier));
    }

    @Test
    void advanceIsGone() {
        List<FafMessage> out = run(CONSOLE, "state", "advance");
        assertTrue(hasError(out));
        assertTrue(text(out).contains("Unknown state command"), text(out));
        assertEquals(WorldState.BALANCE, engine.currentState());
    }

    @Test
    void nextQueryNeverCreatesAChange() {
        List<FafMessage> out = run(OP, "state", "next", "query");
        String t = text(out);
        assertTrue(t.contains("No change is pending"), t);
        assertTrue(t.contains("/faf state next set <state>"), t);
        assertTrue(t.contains("/faf state next roll"), t);
        assertTrue(engine.pending().isEmpty(), "querying does not decide anything");
        assertEquals(t, text(run(OP, "state", "next")));
    }

    @Test
    void nextSetRollQueryAndClear() {
        assertFalse(hasError(run(OP, "state", "next", "set", "plenty")));
        String q = text(run(OP, "state", "next", "query"));
        assertTrue(q.contains("Next state: Plenty"), q);
        assertTrue(q.contains("Decided by: set by Alex"), q);
        assertTrue(q.contains("they were not told where to"), q);

        List<FafMessage> roll = run(OP, "state", "next", "roll");
        assertTrue(hasError(roll), "already pending: " + text(roll));
        assertFalse(hasError(run(OP, "state", "next", "clear")));
        List<FafMessage> rolled = run(OP, "state", "next", "roll");
        assertFalse(hasError(rolled), text(rolled));
        assertEquals(WorldState.FAMINE_1, engine.pending().orElseThrow().target, "only famine_1 has a share in this test");
        assertTrue(text(run(OP, "state", "next")).contains("rolled by Alex"));
        assertTrue(hasError(run(OP, "state", "next", "set", "balance")), "the current state cannot be next");
    }
    // --- permissions ---------------------------------------------------------------------------

    @Test
    void administrativeCommandsArePermissionProtected() {
        for (String[] args : new String[][] {{"state", "set", "famine_1"}, {"state", "next", "set", "plenty"},
                {"state", "next", "roll"}, {"state", "next", "query"}, {"state", "next", "clear"}, {"reload"}, {"debug"},
                {"debug", "evaluate"}}) {
            List<FafMessage> out = run(PLAYER, args);
            assertTrue(text(out).contains("You do not have permission"), String.join(" ", args) + "\n" + text(out));
        }
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertTrue(engine.pending().isEmpty());
        assertEquals(0, engine.snapshot().evaluationCount);

        assertTrue(FafCommandHandler.allowed(engine, OP, "state-set"));
        assertFalse(FafCommandHandler.allowed(engine, OP, "reload"), "reload needs level 3 by default");
        assertTrue(FafCommandHandler.allowed(engine, CONSOLE, "reload"));
    }

    @Test
    void helpListsOnlyWhatTheSenderMayRun() {
        String player = text(run(PLAYER));
        assertTrue(player.contains("/faf state query"), player);
        assertTrue(player.contains("/faf settings"), player);
        assertFalse(player.contains("/faf state set"), player);
        assertFalse(player.contains("/faf reload"), player);
        String console = text(run(CONSOLE, "help"));
        assertTrue(console.contains("/faf state next roll"), console);
        assertTrue(console.contains("/faf debug"), console);
        assertFalse(console.contains("advance"), console);
        assertTrue(hasError(run(CONSOLE, "explode")));
    }

    // --- settings ------------------------------------------------------------------------------

    @Test
    void playersChooseTheirOwnSettings() {
        String all = text(run(PLAYER, "settings"));
        assertTrue(all.contains("Join messages: on (server default)"), all);
        assertTrue(all.contains("Actionbar: on (server default)"), all);

        assertFalse(hasError(run(PLAYER, "settings", "actionbar", "false")));
        assertFalse(players.effective(PLAYER.playerId(), PlayerSetting.ACTIONBAR));
        assertTrue(players.effective(OP.playerId(), PlayerSetting.ACTIONBAR), "one player's choice is theirs alone");
        assertEquals("Actionbar: off\n", text(run(PLAYER, "settings", "actionbar")).replaceFirst("^[^\n]*\n", ""));

        assertFalse(hasError(run(PLAYER, "settings", "join-messages", "off")));
        assertFalse(players.effective(PLAYER.playerId(), PlayerSetting.JOIN_MESSAGES));
        assertTrue(hasError(run(PLAYER, "settings", "join-messages", "maybe")));
        assertTrue(hasError(run(PLAYER, "settings", "sounds", "true")));
        assertTrue(hasError(run(CONSOLE, "settings")), "the console has no settings");
    }

    @Test
    void oneFileIsResetAndTheOldOneKept() throws Exception {
        java.nio.file.Path dir = engine.configDir(), loot = dir.resolve("loot.yaml"), starved = dir.resolve("advanced/scourges/starved.yaml");
        String was = java.nio.file.Files.readString(loot), other = java.nio.file.Files.readString(dir.resolve("settings.yaml"));
        for (String name : List.of("loot", "LOOT.yaml", "loot.yml")) {
            java.nio.file.Files.writeString(loot, "scourge-loot: { rolls: 1 }\n");
            List<FafMessage> out = run(CONSOLE, "config", "reset", name);
            assertFalse(hasError(out), text(out));
            assertTrue(text(out).contains("storage/backups/reset/loot.yaml"), text(out));
            assertEquals(was, java.nio.file.Files.readString(loot));
        }
        assertEquals(6, engine.config().hardship().loot().champion().rolls(), "it is in use");
        assertEquals("scourge-loot: { rolls: 1 }\n", java.nio.file.Files.readString(dir.resolve("storage/backups/reset/loot.yaml.3")));
        assertTrue(text(run(CONSOLE, "config", "reset", "loot")).contains("already"));
        for (String name : List.of("starved", "scourges/starved", "advanced/scourges/starved.yaml")) {
            java.nio.file.Files.writeString(starved, "mob: zombie\nhealth: 5\n");
            assertFalse(hasError(run(CONSOLE, "config", "reset", name)));
            assertEquals(220, engine.config().hardship().champions().get("starved").health());
        }
        assertEquals(other, java.nio.file.Files.readString(dir.resolve("settings.yaml")), "nothing else is touched");
        java.nio.file.Path mine = dir.resolve("advanced/scourges/baker.yaml");
        java.nio.file.Files.writeString(mine, "mob: husk\nhealth: 5\n");
        assertTrue(text(run(CONSOLE, "config", "reset", "baker")).contains("your own"));
        assertTrue(java.nio.file.Files.exists(mine));
        for (String bad : List.of("nothing", "../settings", "storage/written.json", "")) assertTrue(hasError(run(CONSOLE, "config", "reset", bad)), bad);
        assertTrue(text(run(PLAYER, "config", "reset", "loot")).contains("You do not have permission"));
        assertEquals(List.of("blight", "blighted"), FafCommandHandler.complete(ctx, CONSOLE, "config", "reset", "bligh").stream().sorted().toList());
        assertTrue(text(run(CONSOLE, "config")).contains("/faf config reset"));
    }

    // --- info / reload / debug -----------------------------------------------------------------

    @Test
    void infoReloadAndDebug() {
        String info = text(run(PLAYER, "info"));
        assertTrue(info.contains("Version: 1.0-test"), info);
        assertTrue(info.contains("Can become: Plenty or Famine I"), info);
        assertTrue(info.contains("State: Balance · Settled"), info);

        List<FafMessage> reload = run(CONSOLE, "reload");
        assertFalse(hasError(reload), text(reload));

        String debug = text(run(CONSOLE, "debug"));
        assertTrue(debug.contains("Chance now: 25% (start 25%, +0% per hold, max 100%)"), debug);
        assertTrue(debug.contains("Leads to: Famine I 100%"), debug);
        assertTrue(debug.contains("State: balance / tier_1 (held 0"), debug);
        assertTrue(debug.contains("Tier ages: tier_2 at 3s, tier_3 at 6s"), debug);
        assertTrue(debug.contains("Evaluations: on"), debug);
        assertTrue(debug.contains("Warnings: on, delay 2s"), debug);

        String evaluate = text(run(CONSOLE, "debug", "evaluate"));
        assertTrue(evaluate.contains("Evaluation: #0 in Balance after holding 0 time(s)"), evaluate);
        assertTrue(evaluate.contains("Chance of change: 25%"), evaluate);
        assertTrue(evaluate.contains("Draw: "), evaluate);
        assertEquals(1, engine.snapshot().evaluationCount);

        assertTrue(text(run(CONSOLE, "debug", "webhook")).contains("Webhooks are off"));
    }

    @Test
    void balanceReportsAveragesAndCheckAppliesNothing() throws Exception {
        assertTrue(text(run(PLAYER, "balance")).contains("You do not have permission"));
        String active = text(run(CONSOLE, "balance"));
        assertTrue(active.contains("Balance: about 6s per visit; older at 3s and 6s"), active);
        assertTrue(active.contains("Blight: never ends on its own"), active);
        assertTrue(active.contains("used as written"), active);

        java.nio.file.Path file = engine.configDir().resolve("balancing.yaml");
        java.nio.file.Files.writeString(file, BalanceSolverTest.shipped());
        String check = text(run(CONSOLE, "balance", "check"));
        assertTrue(check.contains("Balance: about 2h 59m per visit") || check.contains("Balance: about 3h"), check);
        assertTrue(check.contains("older at 1h 4m and 2h 33m (33% / 33% / 33%)"), check);
        assertTrue(check.contains("Blight: 1 a day; 37% of famines get that far"), check);
        assertTrue(check.contains("Nothing was applied"), check);
        assertTrue(text(run(CONSOLE, "balance")).contains("used as written"), "the active balancing is unchanged");

        java.nio.file.Files.writeString(file, BalanceSolverTest.shipped().replace("memory: 2 }", "memory: 99 }"));
        assertTrue(text(run(CONSOLE, "balance", "check")).contains("states.blight.memory"));
        assertTrue(hasError(run(CONSOLE, "balance", "explode")));
        assertEquals(List.of("check"), FafCommandHandler.complete(ctx, CONSOLE, "balance", ""));
    }

    // --- numbers, permissions, completion ----------------------------------------------------------

    @Test
    void smallNumbersAreShownWithoutADanglingPoint() throws Exception {
        TestWorld w = new TestWorld(root.resolve("numbers")).quick();
        w.write("advanced/states/balance.yaml", TestWorld.QUICK_BALANCE + "effects: { exhaustion-multiplier: 1.001, nutrition-multiplier: 10, saturation-multiplier: 0.5 }\n");
        engine = w.started(1);
        ctx = new FafCommandHandler.Context(engine, null, players, null, "test");
        String out = text(run(PLAYER, "info"));
        assertTrue(out.contains("Exhaustion: x1\n"), out);
        assertTrue(out.contains("Nutrition: x10\n"), out);
        assertTrue(out.contains("Saturation: x0.5\n"), out);
    }

    @Test
    void aPlatformCanDecidePermissionsByNode() {
        CommandSender granted = new CommandSender() {
            @Override public String name() { return "Helper"; }
            @Override public boolean isConsole() { return false; }
            @Override public boolean hasPermissionLevel(int level) { return false; }
            @Override public boolean hasPermission(String node, int level) { return level <= 0 || node.equals("state-set"); }
            @Override public UUID playerId() { return null; }
        };
        assertFalse(hasError(run(granted, "state", "set", "plenty")));
        assertTrue(hasError(run(granted, "reload")));
    }

    @Test
    void completionOffersOnlyWhatTheSenderMayRun() {
        assertEquals(List.of("help", "state", "settings", "info", "bounties"), FafCommandHandler.complete(ctx, PLAYER, ""));
        assertEquals(List.of("query"), FafCommandHandler.complete(ctx, PLAYER, "state", ""));
        assertEquals(List.of(), FafCommandHandler.complete(ctx, PLAYER, "state", "set", ""));
        assertEquals(List.of("query", "set", "next"), FafCommandHandler.complete(ctx, OP, "state", ""));
        assertEquals(List.of("famine_1", "famine_2", "famine_3"), FafCommandHandler.complete(ctx, OP, "state", "set", "fam"));
        assertEquals(List.of("tier_1", "tier_2", "tier_3"), FafCommandHandler.complete(ctx, OP, "state", "set", "plenty", ""));
        assertEquals(List.of(), FafCommandHandler.complete(ctx, OP, "state", "set", "blight", ""));
        assertEquals(WorldState.ids(), FafCommandHandler.complete(ctx, OP, "state", "next", "set", ""));
        assertEquals(List.of("true", "false"), FafCommandHandler.complete(ctx, PLAYER, "settings", "bossbar", ""));
        assertEquals(List.of("evaluate", "webhook", "hardship"), FafCommandHandler.complete(ctx, CONSOLE, "debug", ""));
        assertEquals(List.of(), FafCommandHandler.complete(ctx, PLAYER, "debug", ""));
    }
}
