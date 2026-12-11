package com.feastandfamine.common;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FafCommandHandlerTest {

    record Sender(String name, boolean isConsole, int level) implements CommandSender {
        public boolean hasPermissionLevel(int required) { return level >= required; }
    }

    static final Sender CONSOLE = new Sender("Server", true, 4);
    static final Sender PLAYER = new Sender("Steve", false, 0);
    static final Sender OP = new Sender("Alex", false, 2);

    @TempDir Path root;
    WorldStateEngine engine;
    FafCommandHandler.Context ctx;

    @BeforeEach
    void setUp() throws Exception {
        Path config = root.resolve("config");
        FafConfig.seed(config, Logger.NOOP);
        Files.writeString(config.resolve("generated_config.json"), """
                {"schema_version": 2, "scheduler": {"roll_interval_seconds": 600, "famine_stage_count": 3},
                 "states": {"balance": {"progression": [{"from_roll": 0, "transitions": {"famine_1": 1.0}}]}}}""");
        engine = new WorldStateEngine(config, new StateStore(root.resolve("world")), Logger.NOOP, Clock.systemUTC());
        engine.start();
        ctx = new FafCommandHandler.Context(engine, null, "1.0-test");
    }

    static String text(List<FafMessage> lines) {
        StringBuilder sb = new StringBuilder();
        for (FafMessage m : lines) sb.append(m.plain()).append('\n');
        return sb.toString();
    }

    static boolean hasError(List<FafMessage> lines) {
        return lines.stream().anyMatch(m -> m.kind() == FafMessage.Kind.ERROR);
    }

    @Test
    void everyoneCanSeeTheState() {
        List<FafMessage> out = FafCommandHandler.handle(ctx, PLAYER, "state");
        assertFalse(hasError(out), text(out));
        assertTrue(text(out).contains("Balance"));
        assertTrue(text(out).contains("in 10m 0s"), text(out));
        assertFalse(hasError(FafCommandHandler.handle(ctx, PLAYER, "info")));
    }

    @Test
    void administrativeCommandsArePermissionProtected() {
        for (String[] args : new String[][] {{"state", "set", "famine_1"}, {"state", "advance"}, {"state", "roll"}, {"reload"}, {"debug"}, {"debug", "roll"}}) {
            List<FafMessage> out = FafCommandHandler.handle(ctx, PLAYER, args);
            assertTrue(text(out).contains("You do not have permission"), String.join(" ", args) + "\n" + text(out));
        }
        assertEquals(WorldState.BALANCE, engine.currentState());
        assertEquals(0, engine.snapshot().rollIndex);

        assertTrue(FafCommandHandler.allowed(engine, OP, "state-set"));
        assertFalse(FafCommandHandler.allowed(engine, OP, "reload"), "reload needs level 3 by default");
        assertTrue(FafCommandHandler.allowed(engine, CONSOLE, "reload"));
    }

    @Test
    void setAndAdvance() {
        List<FafMessage> bad = FafCommandHandler.handle(ctx, OP, "state", "set", "famine_3");
        assertTrue(hasError(bad));
        assertTrue(hasError(FafCommandHandler.handle(ctx, OP, "state", "set", "drought")));
        assertTrue(hasError(FafCommandHandler.handle(ctx, OP, "state", "set")));

        List<FafMessage> ok = FafCommandHandler.handle(ctx, OP, "state", "set", "famine_1");
        assertFalse(hasError(ok), text(ok));
        assertEquals(WorldState.FAMINE_1, engine.currentState());
        assertFalse(hasError(FafCommandHandler.handle(ctx, CONSOLE, "state", "advance")));
        assertEquals(WorldState.FAMINE_2, engine.currentState());
    }

    @Test
    void stateRollRunsOneNormalRollAndRestartsTimer() {
        for (int i = 0; i < 40; i++) engine.tick();

        List<FafMessage> out = FafCommandHandler.handle(ctx, OP, "state", "roll");

        assertFalse(hasError(out), text(out));
        assertTrue(text(out).contains("Moved to Famine I"), text(out));
        assertTrue(text(out).contains("Next roll timer: restarted"), text(out));
        assertEquals(WorldState.FAMINE_1, engine.currentState());
        assertEquals(1, engine.snapshot().rollIndex);
        assertEquals(0, engine.snapshot().ticksSinceLastRoll);
    }

    @Test
    void reloadDebugAndHelp() {
        List<FafMessage> reload = FafCommandHandler.handle(ctx, CONSOLE, "reload");
        assertFalse(hasError(reload), text(reload));
        List<FafMessage> debug = FafCommandHandler.handle(ctx, CONSOLE, "debug");
        assertTrue(text(debug).contains("Rolls processed"), text(debug));
        List<FafMessage> roll = FafCommandHandler.handle(ctx, CONSOLE, "debug", "roll");
        assertTrue(text(roll).contains("Moved to Famine I"), text(roll));
        assertTrue(text(FafCommandHandler.handle(ctx, CONSOLE, "debug", "webhook")).contains("disabled"));
        assertTrue(text(FafCommandHandler.handle(ctx, PLAYER)).contains("/faf state set <state>"));
        assertTrue(hasError(FafCommandHandler.handle(ctx, CONSOLE, "explode")));
    }

    @Test
    void durationFormatting() {
        assertEquals("0s", FafCommandHandler.duration(0));
        assertEquals("42s", FafCommandHandler.duration(840));
        assertEquals("1m 5s", FafCommandHandler.duration(1_300));
        assertEquals("2h 30m", FafCommandHandler.duration(180_000));
    }
}
