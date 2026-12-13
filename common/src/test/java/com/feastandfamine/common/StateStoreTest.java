package com.feastandfamine.common;

import com.feastandfamine.common.persistence.AtomicJsonFile;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class StateStoreTest {

    static final AtomicJsonFile.LoadResult.Source PRIMARY = AtomicJsonFile.LoadResult.Source.PRIMARY;
    static final AtomicJsonFile.LoadResult.Source BACKUP = AtomicJsonFile.LoadResult.Source.BACKUP;
    static final AtomicJsonFile.LoadResult.Source NONE = AtomicJsonFile.LoadResult.Source.NONE;

    static PersistedState sample() {
        PersistedState s = PersistedState.fresh(WorldState.FAMINE_2, Instant.parse("2026-12-10T10:00:00Z"));
        s.previousState = WorldState.FAMINE_1;
        s.evaluationCount = 42;
        s.evaluationsHeld = 3;
        s.totalActiveTicks = 1_000_000;
        s.stateEnteredTick = 900_000;
        s.waitElapsedTicks = 1_234;
        s.waitTotalTicks = 13_000;
        s.lastEvaluationAt = "2026-12-10T11:00:00Z";
        s.lastTransitionCause = "evaluation";
        PersistedState.Pending p = new PersistedState.Pending();
        p.target = WorldState.BALANCE;
        p.elapsedTicks = 300;
        p.delayTicks = 1_200;
        p.cause = "admin-next";
        p.actor = "Alex";
        p.createdAt = "2026-12-10T11:05:00Z";
        p.eventId = "e-1";
        s.pending = p;
        return s;
    }

    @Test
    void roundTripsEveryField(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir.resolve("feastandfamine"));
        assertEquals(NONE, store.load().source());
        assertNull(store.load().problem());

        store.save(sample());
        StateStore.LoadResult r = store.load();
        assertEquals(PRIMARY, r.source());
        assertNull(r.note());
        PersistedState l = r.state();
        assertEquals(WorldState.FAMINE_2, l.state);
        assertEquals(WorldState.FAMINE_1, l.previousState);
        assertEquals(42, l.evaluationCount);
        assertEquals(3, l.evaluationsHeld);
        assertEquals(1_000_000, l.totalActiveTicks);
        assertEquals(900_000, l.stateEnteredTick);
        assertEquals(1_234, l.waitElapsedTicks);
        assertEquals(13_000, l.waitTotalTicks);
        assertEquals(100_000, l.stateAgeTicks());
        assertEquals("2026-12-10T10:00:00Z", l.stateEnteredAt);
        assertEquals("2026-12-10T11:00:00Z", l.lastEvaluationAt);
        assertEquals("evaluation", l.lastTransitionCause);
        PersistedState.Pending p = l.pending;
        assertEquals(WorldState.BALANCE, p.target);
        assertEquals(300, p.elapsedTicks);
        assertEquals(1_200, p.delayTicks);
        assertEquals(900, p.remainingTicks());
        assertEquals("admin-next", p.cause);
        assertEquals("Alex", p.actor);
        assertEquals("e-1", p.eventId);
        assertFalse(Files.exists(dir.resolve("feastandfamine/state.json.tmp")), "no temp file is left behind");

        PersistedState none = sample();
        none.pending = null;
        store.save(none);
        assertNull(store.load().state().pending);
    }

    @Test
    void aPhaseFileFrom2Dev1KeepsItsStateAndAge(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        Files.writeString(store.file(), """
                {"format": 2, "state": "balance", "phase": {"id": "crossroads", "index": 2},
                 "evaluations_in_state": 7, "evaluation_count": 50, "total_active_ticks": 5000,
                 "state_entered_tick": 1000, "phase_entered_tick": 4000,
                 "wait": {"elapsed_ticks": 10, "total_ticks": 400},
                 "pending": {"state": "plenty", "phase": {"id": "bountiful", "index": 0}, "elapsed_ticks": 5, "delay_ticks": 60,
                             "cause": "evaluation", "actor": null, "created_at": null, "event_id": "x"},
                 "last_transition_cause": "evaluation"}
                """);
        StateStore.LoadResult r = store.load();
        assertNotNull(r.state(), r.problem());
        assertEquals(WorldState.BALANCE, r.state().state);
        assertEquals(7, r.state().evaluationsHeld, "the state's memory carries over");
        assertEquals(4_000, r.state().stateAgeTicks());
        assertEquals(WorldState.PLENTY, r.state().pending.target);
        assertTrue(r.note().contains("2.0-dev.1"), r.note());
        store.save(r.state());
        assertFalse(Files.readString(store.file()).contains("phase"), "phases are not written back");
    }

    @Test
    void keepsThePreviousVersionAsBackup(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        PersistedState s = sample();
        store.save(s);
        s.evaluationCount = 43;
        store.save(s);
        assertEquals(43, store.load().state().evaluationCount);
        assertTrue(Files.readString(dir.resolve("state.json.bak")).contains("\"evaluation_count\": 42"));
    }

    @Test
    void corruptPrimaryFallsBackToBackupAndIsKeptAside(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        PersistedState s = sample();
        store.save(s);
        s.evaluationCount = 43;
        store.save(s);
        Files.writeString(store.file(), "{ truncated");

        StateStore.LoadResult r = store.load();
        assertEquals(BACKUP, r.source());
        assertEquals(42, r.state().evaluationCount);
        assertNotNull(r.problem());
        try (var files = Files.list(dir)) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("state.json.corrupt-")).count());
        }
        store.save(r.state());
        assertTrue(Files.readString(dir.resolve("state.json.bak")).contains("\"evaluation_count\": 42"),
                "saving again does not replace the good backup with the corrupt file");
    }

    @Test
    void aVersionOneFileIsKeptAsideAndTheWorldStartsFresh(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        Files.writeString(store.file(), "{\"format\": 1, \"state\": \"famine_2\", \"roll_index\": 12}");
        StateStore.LoadResult r = store.load();
        assertNull(r.state());
        assertNotNull(r.note());
        assertTrue(r.note().contains("state.json.v1"), r.note());
        assertTrue(Files.exists(dir.resolve("state.json.v1")));
        assertFalse(Files.exists(store.file()));
    }

    @Test
    void invalidValuesAreRejected(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        store.save(sample());
        Files.writeString(store.file(), Files.readString(store.file()).replace("\"famine_2\"", "\"drought\""));
        Files.deleteIfExists(dir.resolve("state.json.bak"));
        StateStore.LoadResult r = store.load();
        assertNull(r.state());
        assertTrue(r.problem().contains("drought"), r.problem());

        Files.writeString(store.file(), "{\"format\": 99}");
        assertTrue(store.load().problem().contains("unsupported format"));
    }
}
