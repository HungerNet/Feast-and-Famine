package com.feastandfamine.common.persistence;

import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads and writes the world state, {@code <world>/feastandfamine/state.json} (format 3), through
 * an {@link AtomicJsonFile}.
 *
 * <ul>
 *   <li>Format 2 (1.0-dev.4, phases) is read and carried over: the state, its age, the
 *       evaluations it has held, the scheduled wait and a pending change are kept; the phase is
 *       dropped. The next save writes format 3.</li>
 *   <li>Format 1 (1.0-dev.3 and older) is kept aside as {@code state.json.v1} and the world starts fresh.</li>
 * </ul>
 */
public final class StateStore {

    public static final String FILE_NAME = "state.json";

    public record LoadResult(PersistedState state, AtomicJsonFile.LoadResult.Source source, String problem, String note) {}

    private final AtomicJsonFile file;

    public StateStore(Path dir) {
        this.file = new AtomicJsonFile(dir, FILE_NAME);
    }

    public Path file() { return file.file(); }

    public LoadResult load() {
        String note = null;
        if (Files.exists(file.file())) {
            long format = file.formatOf();
            if (format == 1) {
                try {
                    Path aside = file.keepAside("v1");
                    note = FILE_NAME + " was written by Feast and Famine 1.0-dev.3 or older; it is kept as " + aside.getFileName()
                            + " and the world starts fresh";
                } catch (IOException e) {
                    note = FILE_NAME + " was written by Feast and Famine 1.0-dev.3 or older and could not be moved aside: " + e.getMessage();
                }
            } else if (format == 2) {
                note = FILE_NAME + " was written by Feast and Famine 1.0-dev.4; the state and its age carry over (phases are gone)";
            }
        }
        AtomicJsonFile.LoadResult<PersistedState> r = file.load(StateStore::read);
        return new LoadResult(r.value(), r.source(), r.problem(), note);
    }

    public void save(PersistedState state) throws IOException {
        file.save(toJson(state));
    }

    // --- JSON ------------------------------------------------------------------------------------

    static JsonObject toJson(PersistedState s) {
        JsonObject o = new JsonObject();
        o.addProperty("format", PersistedState.FORMAT);
        o.addProperty("state", s.state.id());
        o.addProperty("evaluations_held", s.evaluationsHeld);
        o.addProperty("previous_state", s.previousState == null ? null : s.previousState.id());
        o.addProperty("evaluation_count", s.evaluationCount);
        o.addProperty("total_active_ticks", s.totalActiveTicks);
        o.addProperty("state_entered_tick", s.stateEnteredTick);
        JsonObject wait = new JsonObject();
        wait.addProperty("elapsed_ticks", s.waitElapsedTicks);
        wait.addProperty("total_ticks", s.waitTotalTicks);
        o.add("wait", wait);
        if (s.pending == null) {
            o.add("pending", null);
        } else {
            PersistedState.Pending p = s.pending;
            JsonObject po = new JsonObject();
            po.addProperty("state", p.target.id());
            po.addProperty("elapsed_ticks", p.elapsedTicks);
            po.addProperty("delay_ticks", p.delayTicks);
            po.addProperty("cause", p.cause);
            po.addProperty("actor", p.actor);
            po.addProperty("created_at", p.createdAt);
            po.addProperty("event_id", p.eventId);
            o.add("pending", po);
        }
        o.addProperty("state_entered_at", s.stateEnteredAt);
        o.addProperty("last_evaluation_at", s.lastEvaluationAt);
        o.addProperty("last_transition_cause", s.lastTransitionCause);
        o.addProperty("updated_at", s.updatedAt);
        return o;
    }

    static PersistedState read(JsonObject o) throws IOException {
        long format = number(o, "format");
        if (format != PersistedState.FORMAT && format != 2) throw new IOException("unsupported format " + format);
        PersistedState s = new PersistedState();
        s.state = state(o, "state", false);
        // Format 2 counted the same thing as evaluations_in_state.
        s.evaluationsHeld = nonNegative(o, format == 2 ? "evaluations_in_state" : "evaluations_held");
        s.previousState = state(o, "previous_state", true);
        s.evaluationCount = nonNegative(o, "evaluation_count");
        s.totalActiveTicks = nonNegative(o, "total_active_ticks");
        // May be below 0: an admin who sets a tier makes the state as old as that tier, even in a young world.
        s.stateEnteredTick = number(o, "state_entered_tick");
        JsonObject wait = object(o, "wait");
        s.waitElapsedTicks = nonNegative(wait, "elapsed_ticks");
        s.waitTotalTicks = nonNegative(wait, "total_ticks");
        JsonElement pending = o.get("pending");
        if (pending != null && !pending.isJsonNull()) {
            if (!pending.isJsonObject()) throw new IOException("pending must be an object or null");
            JsonObject po = pending.getAsJsonObject();
            PersistedState.Pending p = new PersistedState.Pending();
            p.target = state(po, "state", false);
            p.elapsedTicks = nonNegative(po, "elapsed_ticks");
            p.delayTicks = nonNegative(po, "delay_ticks");
            p.cause = text(po, "cause");
            p.actor = text(po, "actor");
            p.createdAt = text(po, "created_at");
            p.eventId = text(po, "event_id");
            s.pending = p;
        }
        s.stateEnteredAt = text(o, "state_entered_at");
        s.lastEvaluationAt = text(o, "last_evaluation_at");
        String cause = text(o, "last_transition_cause");
        s.lastTransitionCause = cause == null ? "initial" : cause;
        s.updatedAt = text(o, "updated_at");
        return s;
    }

    private static JsonObject object(JsonObject o, String key) throws IOException {
        JsonElement v = o.get(key);
        if (v == null || !v.isJsonObject()) throw new IOException(key + " is missing or not an object");
        return v.getAsJsonObject();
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
