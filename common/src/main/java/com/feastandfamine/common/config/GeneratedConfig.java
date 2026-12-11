package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * {@code generated_config.json}: schema-v2 balancing data.
 * Authoritative for balancing. The mod only <em>looks values up</em> in it; it never derives,
 * normalizes or adjusts a probability. See {@code docs/generated-config.md} for the contract.
 *
 * <p>Validation is strict: any problem rejects the whole file, so a mismatched generator is
 * reported instead of being silently misread.
 */
public final class GeneratedConfig {

    public static final String FILE_NAME = "generated_config.json";
    public static final int SCHEMA_VERSION = 2;
    public static final long TICKS_PER_SECOND = 20L;
    /** Sum tolerance for floating-point output of the generator. */
    static final double EPSILON = 1e-9;

    /** One progression (escalation) step: the table used once {@code rolls_in_state >= fromRoll}. */
    public record Step(long fromRoll, Map<WorldState, Double> transitions) {
        public Step {
            EnumMap<WorldState, Double> copy = new EnumMap<>(WorldState.class);
            copy.putAll(transitions);
            transitions = Collections.unmodifiableMap(copy); // EnumMap: canonical state order
        }

        /** Probability of staying, as given by the data (1 minus the listed probabilities). */
        public double stayProbability() {
            double sum = 0;
            for (double p : transitions.values()) sum += p;
            return Math.max(0.0, 1.0 - sum);
        }
    }

    private final long rollIntervalSeconds;
    private final int famineStageCount;
    private final WorldState initialState;
    private final Map<WorldState, List<Step>> progression;
    private final String generatorName;
    private final String generatorVersion;
    private final String generatedAt;
    private final String sha256;
    private final List<String> warnings;

    private GeneratedConfig(long rollIntervalSeconds, int famineStageCount, WorldState initialState,
                            Map<WorldState, List<Step>> progression,
                            String generatorName, String generatorVersion, String generatedAt, String sha256,
                            List<String> warnings) {
        this.rollIntervalSeconds = rollIntervalSeconds;
        this.famineStageCount = famineStageCount;
        this.initialState = initialState;
        this.progression = progression;
        this.generatorName = generatorName;
        this.generatorVersion = generatorVersion;
        this.generatedAt = generatedAt;
        this.sha256 = sha256;
        this.warnings = List.copyOf(warnings);
    }

    public static GeneratedConfig load(Path file) throws IOException, ConfigException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static GeneratedConfig parse(String json) throws ConfigException {
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) throw new ConfigException(FILE_NAME, "must be a JSON object");
            root = parsed.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new ConfigException(FILE_NAME, "is not valid JSON: " + e.getMessage());
        }

        Long schema = integer(root, "schema_version", problems, "schema_version");
        if (schema != null && schema != SCHEMA_VERSION) {
            problems.add("schema_version " + schema + " is not supported (expected " + SCHEMA_VERSION + ")");
        }

        long interval = 0;
        int famineStageCount = WorldState.DEFAULT_FAMINE_STAGES;
        WorldState initial = WorldState.BALANCE;
        JsonObject scheduler = object(root, "scheduler", problems, "scheduler");
        if (scheduler != null) {
            Long stageCount = integer(scheduler, "famine_stage_count", problems, "scheduler.famine_stage_count");
            if (stageCount != null) {
                if (stageCount < 1 || stageCount > WorldState.MAX_FAMINE_STAGES) {
                    problems.add("scheduler.famine_stage_count must be between 1 and " + WorldState.MAX_FAMINE_STAGES);
                } else {
                    famineStageCount = stageCount.intValue();
                }
            }
            Long seconds = integer(scheduler, "roll_interval_seconds", problems, "scheduler.roll_interval_seconds");
            if (seconds != null) {
                if (seconds <= 0) problems.add("scheduler.roll_interval_seconds must be greater than 0");
                else interval = seconds;
            }
            if (scheduler.has("initial_state")) {
                String raw = string(scheduler.get("initial_state"));
                WorldState parsedState = raw == null ? null : WorldState.parse(raw).orElse(null);
                if (parsedState == null || !isActive(parsedState, famineStageCount)) {
                    problems.add("scheduler.initial_state is not active for famine_stage_count " + famineStageCount);
                }
                else initial = parsedState;
            }
        }

        Map<WorldState, List<Step>> progression = new EnumMap<>(WorldState.class);
        JsonObject states = object(root, "states", problems, "states");
        if (states != null) {
            for (Map.Entry<String, JsonElement> entry : states.entrySet()) {
                WorldState from = WorldState.parse(entry.getKey()).orElse(null);
                String path = "states." + entry.getKey();
                if (from == null) {
                    problems.add(path + " is not a state");
                    continue;
                }
                if (!isActive(from, famineStageCount)) {
                    problems.add(path + " is inactive for famine_stage_count " + famineStageCount);
                    continue;
                }
                if (progression.containsKey(from)) {
                    problems.add(path + " duplicates " + from.id());
                    continue;
                }
                if (!entry.getValue().isJsonObject()) {
                    problems.add(path + " must be an object");
                    continue;
                }
                List<Step> steps = steps(from, entry.getValue().getAsJsonObject(), path, famineStageCount, problems);
                if (steps != null) progression.put(from, List.copyOf(steps));
            }
            for (WorldState state : activeStates(famineStageCount)) {
                if (!progression.containsKey(state)) {
                    warnings.add("states." + state.id() + " is missing: " + state.defaultName() + " never changes by roll");
                }
            }
        }

        if (!problems.isEmpty()) throw new ConfigException(FILE_NAME, problems);

        JsonObject generator = root.has("generator") && root.get("generator").isJsonObject() ? root.getAsJsonObject("generator") : new JsonObject();
        return new GeneratedConfig(interval, famineStageCount, initial, Collections.unmodifiableMap(progression),
                orDefault(string(generator.get("name")), "unknown"),
                orDefault(string(generator.get("version")), "unknown"),
                orDefault(string(generator.get("generated_at")), "unknown"),
                sha256(json), warnings);
    }

    private static List<Step> steps(WorldState from, JsonObject node, String path, int famineStageCount,
                                    List<String> problems) {
        JsonElement raw = node.get("progression");
        if (raw == null || !raw.isJsonArray()) {
            problems.add(path + ".progression must be a list");
            return null;
        }
        List<Step> steps = new ArrayList<>();
        long previousFrom = -1;
        int index = 0;
        for (JsonElement element : raw.getAsJsonArray()) {
            String stepPath = path + ".progression[" + index++ + "]";
            if (!element.isJsonObject()) {
                problems.add(stepPath + " must be an object");
                continue;
            }
            JsonObject step = element.getAsJsonObject();
            Long fromRoll = integer(step, "from_roll", problems, stepPath + ".from_roll");
            if (fromRoll == null) continue;
            if (fromRoll < 0) problems.add(stepPath + ".from_roll must be 0 or greater");
            if (fromRoll <= previousFrom) problems.add(stepPath + ".from_roll must be greater than the previous step's");
            previousFrom = fromRoll;

            JsonObject transitions = object(step, "transitions", problems, stepPath + ".transitions");
            if (transitions == null) continue;
            Map<WorldState, Double> table = new EnumMap<>(WorldState.class);
            double sum = 0;
            for (Map.Entry<String, JsonElement> t : transitions.entrySet()) {
                String tPath = stepPath + ".transitions." + t.getKey();
                WorldState target = WorldState.parse(t.getKey()).orElse(null);
                if (target == null) {
                    problems.add(tPath + " is not a state");
                    continue;
                }
                if (!from.canTransitionTo(target, famineStageCount)) {
                    problems.add(tPath + ": " + from.id() + " cannot transition to " + target.id());
                    continue;
                }
                Double p = number(t.getValue());
                if (p == null || p.isNaN() || p < 0.0 || p > 1.0) {
                    problems.add(tPath + " must be a probability between 0 and 1");
                    continue;
                }
                if (table.put(target, p) != null) problems.add(tPath + " is listed twice");
                sum += p;
            }
            if (sum > 1.0 + EPSILON) problems.add(stepPath + ".transitions sum to " + sum + " (must be at most 1)");
            steps.add(new Step(Math.max(0, fromRoll), table));
        }
        if (!steps.isEmpty() && steps.get(0).fromRoll() != 0) {
            problems.add(path + ".progression[0].from_roll must be 0");
        }
        return steps;
    }

    // --- lookups (no calculations) --------------------------------------------------------------

    /** The progression step in effect after {@code rollsInState} completed rolls in {@code state}, or null. */
    public Step stepFor(WorldState state, long rollsInState) {
        List<Step> steps = progression.get(state);
        if (steps == null) return null;
        Step found = null;
        for (Step step : steps) {
            if (step.fromRoll() <= rollsInState) found = step;
            else break;
        }
        return found;
    }

    public long rollIntervalSeconds() { return rollIntervalSeconds; }
    public long rollIntervalTicks() { return rollIntervalSeconds * TICKS_PER_SECOND; }
    public int famineStageCount() { return famineStageCount; }
    public List<WorldState> activeStates() { return activeStates(famineStageCount); }
    public WorldState initialState() { return initialState; }
    public Map<WorldState, List<Step>> progression() { return progression; }
    public String generatorName() { return generatorName; }
    public String generatorVersion() { return generatorVersion; }
    public String generatedAt() { return generatedAt; }
    /** SHA-256 of the file contents, shown in /faf debug and webhook payloads. */
    public String sha256() { return sha256; }
    public List<String> warnings() { return warnings; }

    private static boolean isActive(WorldState state, int famineStageCount) {
        return !state.isFamine() || state.famineStage() <= famineStageCount;
    }

    private static List<WorldState> activeStates(int famineStageCount) {
        List<WorldState> active = new ArrayList<>();
        active.add(WorldState.PLENTY);
        active.add(WorldState.BALANCE);
        for (int stage = 1; stage <= famineStageCount; stage++) active.add(WorldState.famineStage(stage));
        active.add(WorldState.BLIGHT);
        return List.copyOf(active);
    }

    // --- JSON helpers ----------------------------------------------------------------------------

    private static JsonObject object(JsonObject parent, String key, List<String> problems, String path) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonObject()) {
            problems.add(path + " must be an object");
            return null;
        }
        return value.getAsJsonObject();
    }

    private static Long integer(JsonObject parent, String key, List<String> problems, String path) {
        JsonElement value = parent.get(key);
        Double n = number(value);
        if (n == null || n != Math.rint(n) || Double.isInfinite(n)) {
            problems.add(path + " must be a whole number");
            return null;
        }
        return n.longValue();
    }

    private static Double number(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        return value.getAsDouble();
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return "unavailable";
        }
    }
}
