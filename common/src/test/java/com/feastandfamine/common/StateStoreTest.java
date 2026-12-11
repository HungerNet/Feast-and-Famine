package com.feastandfamine.common;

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

    static PersistedState sample() {
        PersistedState s = PersistedState.fresh(WorldState.FAMINE_2, -1234567890123L, Instant.parse("2026-12-10T10:00:00Z"));
        s.previousState = WorldState.FAMINE_1;
        s.rollIndex = 42;
        s.rollsInState = 3;
        s.ticksSinceLastRoll = 17_999;
        s.totalActiveTicks = 1_000_000;
        s.stateEnteredTick = 900_000;
        s.lastRollAt = "2026-12-10T11:00:00Z";
        s.lastTransitionCause = "roll";
        return s;
    }

    @Test
    void roundTripsEveryField(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir.resolve("feastandfamine"));
        assertEquals(StateStore.LoadResult.Source.NONE, store.load().source());
        assertNull(store.load().problem());

        PersistedState s = sample();
        store.save(s);
        StateStore.LoadResult r = store.load();
        assertEquals(StateStore.LoadResult.Source.PRIMARY, r.source());
        PersistedState l = r.state();
        assertEquals(WorldState.FAMINE_2, l.state);
        assertEquals(2, l.famineStage());
        assertEquals(WorldState.FAMINE_1, l.previousState);
        assertEquals(s.rngSeed, l.rngSeed);
        assertEquals(42, l.rollIndex);
        assertEquals(3, l.rollsInState);
        assertEquals(17_999, l.ticksSinceLastRoll);
        assertEquals(1_000_000, l.totalActiveTicks);
        assertEquals(900_000, l.stateEnteredTick);
        assertEquals("2026-12-10T10:00:00Z", l.stateEnteredAt);
        assertEquals("2026-12-10T11:00:00Z", l.lastRollAt);
        assertEquals("roll", l.lastTransitionCause);

        String json = Files.readString(store.file());
        assertTrue(json.contains("\"famine_stage\": 2"), json);
        assertFalse(Files.exists(dir.resolve("feastandfamine/state.json.tmp")), "no temp file is left behind");
    }

    @Test
    void keepsThePreviousVersionAsBackup(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        PersistedState s = sample();
        store.save(s);
        s.rollIndex = 43;
        store.save(s);
        assertEquals(43, store.load().state().rollIndex);
        assertTrue(Files.readString(dir.resolve("state.json.bak")).contains("\"roll_index\": 42"));
    }

    @Test
    void corruptPrimaryFallsBackToBackupAndIsKeptAside(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        PersistedState s = sample();
        store.save(s);
        s.rollIndex = 43;
        store.save(s);
        Files.writeString(store.file(), "{ truncated");

        StateStore.LoadResult r = store.load();
        assertEquals(StateStore.LoadResult.Source.BACKUP, r.source());
        assertEquals(42, r.state().rollIndex);
        assertNotNull(r.problem());
        try (var files = Files.list(dir)) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("state.json.corrupt-")).count());
        }
        // saving again does not destroy the good backup with the corrupt file
        store.save(r.state());
        assertTrue(Files.readString(dir.resolve("state.json.bak")).contains("\"roll_index\": 42"));
    }

    @Test
    void unreadableFilesAreNeverSilentlyOverwritten(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        Files.writeString(store.file(), "{\"format\": 99}");
        StateStore.LoadResult r = store.load();
        assertEquals(StateStore.LoadResult.Source.NONE, r.source());
        assertNull(r.state());
        assertTrue(r.problem().contains("unsupported format"), r.problem());
        assertFalse(Files.exists(store.file()));
        try (var files = Files.list(dir)) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("state.json.corrupt-")).count());
        }
    }

    @Test
    void rejectsInvalidValues(@TempDir Path dir) throws Exception {
        StateStore store = new StateStore(dir);
        store.save(sample());
        String json = Files.readString(store.file()).replace("\"famine_2\"", "\"drought\"");
        Files.writeString(store.file(), json);
        Files.deleteIfExists(dir.resolve("state.json.bak"));
        assertNull(store.load().state());
    }
}
