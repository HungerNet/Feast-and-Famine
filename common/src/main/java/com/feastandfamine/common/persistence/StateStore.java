package com.feastandfamine.common.persistence;

import com.feastandfamine.common.state.WorldState;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * Reads and writes {@code state.json} (by default in {@code <world>/feastandfamine/}).
 *
 * <p>Writes are atomic: the new content goes to {@code state.json.tmp}, is flushed to disk,
 * the current file is copied to {@code state.json.bak}, and the temp file is moved over
 * {@code state.json}. A reader therefore sees either the old or the new state, never a mix.
 * If {@code state.json} cannot be read, {@code state.json.bak} is used.
 */
public final class StateStore {

    public static final String FILE_NAME = "state.json";

    /** Result of {@link #load()}. */
    public record LoadResult(PersistedState state, Source source, String problem) {
        public enum Source { PRIMARY, BACKUP, NONE }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();

    private final Path dir;
    private final Path file;
    private final Path backup;
    private final Path temp;

    public StateStore(Path dir) {
        this.dir = dir;
        this.file = dir.resolve(FILE_NAME);
        this.backup = dir.resolve(FILE_NAME + ".bak");
        this.temp = dir.resolve(FILE_NAME + ".tmp");
    }

    public Path file() { return file; }

    /**
     * The persisted state: from {@code state.json}, else from the backup. When neither exists
     * the source is NONE (first start). When files exist but none can be read, the unreadable
     * primary file is preserved as {@code state.json.corrupt-<time>} so it is not overwritten,
     * and the source is NONE with {@link LoadResult#problem()} set.
     */
    public LoadResult load() {
        String primaryProblem = null;
        if (Files.exists(file)) {
            try {
                return new LoadResult(read(file), LoadResult.Source.PRIMARY, null);
            } catch (IOException | RuntimeException e) {
                primaryProblem = FILE_NAME + " is unreadable (" + e.getMessage() + ")";
            }
        }
        if (Files.exists(backup)) {
            try {
                PersistedState fromBackup = read(backup);
                // The next save copies state.json over the backup: keep a corrupt primary aside first.
                return new LoadResult(fromBackup, LoadResult.Source.BACKUP, moveAside(primaryProblem));
            } catch (IOException | RuntimeException e) {
                primaryProblem = (primaryProblem == null ? "" : primaryProblem + "; ")
                        + FILE_NAME + ".bak is unreadable (" + e.getMessage() + ")";
            }
        }
        return new LoadResult(null, LoadResult.Source.NONE, moveAside(primaryProblem));
    }

    /** Renames an unreadable state.json so a later save cannot destroy it; returns the extended problem. */
    private String moveAside(String problem) {
        if (problem == null || !Files.exists(file)) return problem;
        try {
            Path aside = dir.resolve(FILE_NAME + ".corrupt-" + Instant.now().toEpochMilli());
            Files.move(file, aside);
            return problem + "; kept as " + aside.getFileName();
        } catch (IOException e) {
            return problem + "; could not move it aside: " + e.getMessage();
        }
    }

    public synchronized void save(PersistedState state) throws IOException {
        Files.createDirectories(dir);
        byte[] bytes = (GSON.toJson(toJson(state)) + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        if (Files.exists(file)) Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // --- JSON ------------------------------------------------------------------------------------

    static JsonObject toJson(PersistedState s) {
        JsonObject o = new JsonObject();
        o.addProperty("format", PersistedState.FORMAT);
        o.addProperty("state", s.state.id());
        o.addProperty("famine_stage", s.state.famineStage());
        o.addProperty("previous_state", s.previousState == null ? null : s.previousState.id());
        o.addProperty("rng_seed", s.rngSeed);
        o.addProperty("roll_index", s.rollIndex);
        o.addProperty("rolls_in_state", s.rollsInState);
        o.addProperty("ticks_since_last_roll", s.ticksSinceLastRoll);
        o.addProperty("total_active_ticks", s.totalActiveTicks);
        o.addProperty("state_entered_tick", s.stateEnteredTick);
        o.addProperty("state_entered_at", s.stateEnteredAt);
        o.addProperty("last_roll_at", s.lastRollAt);
        o.addProperty("last_transition_cause", s.lastTransitionCause);
        o.addProperty("updated_at", s.updatedAt);
        return o;
    }

    static PersistedState read(Path path) throws IOException {
        JsonElement parsed = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) throw new IOException("not a JSON object");
        JsonObject o = parsed.getAsJsonObject();
        long format = number(o, "format");
        if (format != PersistedState.FORMAT) throw new IOException("unsupported format " + format);

        PersistedState s = new PersistedState();
        s.state = state(o, "state", false);
        s.previousState = state(o, "previous_state", true);
        s.rngSeed = number(o, "rng_seed");
        s.rollIndex = nonNegative(o, "roll_index");
        s.rollsInState = nonNegative(o, "rolls_in_state");
        s.ticksSinceLastRoll = nonNegative(o, "ticks_since_last_roll");
        s.totalActiveTicks = nonNegative(o, "total_active_ticks");
        s.stateEnteredTick = nonNegative(o, "state_entered_tick");
        s.stateEnteredAt = text(o, "state_entered_at");
        s.lastRollAt = text(o, "last_roll_at");
        String cause = text(o, "last_transition_cause");
        s.lastTransitionCause = cause == null ? "initial" : cause;
        s.updatedAt = text(o, "updated_at");
        return s;
    }

    private static long number(JsonObject o, String key) throws IOException {
        JsonElement v = o.get(key);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) throw new IOException(key + " is missing or not a number");
        return v.getAsLong();
    }

    private static long nonNegative(JsonObject o, String key) throws IOException {
        long v = number(o, key);
        if (v < 0) throw new IOException(key + " is negative");
        return v;
    }

    private static String text(JsonObject o, String key) {
        JsonElement v = o.get(key);
        return v == null || v.isJsonNull() ? null : v.getAsString();
    }

    private static WorldState state(JsonObject o, String key, boolean nullable) throws IOException {
        String v = text(o, key);
        if (v == null) {
            if (nullable) return null;
            throw new IOException(key + " is missing");
        }
        return WorldState.parse(v).orElseThrow(() -> new IOException(key + " is not a state: " + v));
    }
}
