package com.feastandfamine.common.config;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.state.WorldState;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Combined runtime view of {@code settings.yaml}, {@code states.yaml}, and {@code webhooks.yaml}.
 * Balancing lives in generated_config.json. All three YAML files are validated together before
 * a reload is applied.
 */
public final class FafConfig {

    public static final String FILE_NAME = "settings.yaml";
    public static final String STATES_FILE_NAME = "states.yaml";
    public static final String WEBHOOKS_FILE_NAME = "webhooks.yaml";
    public static final String LEGACY_FILE_NAME = "config.yaml";
    private static final List<String> CONFIG_FILES = List.of(FILE_NAME, STATES_FILE_NAME, WEBHOOKS_FILE_NAME);
    public static final String PLACEHOLDER_TOKEN = "CHANGE_ME";

    public static final List<String> PERMISSION_NODES = List.of("state", "info", "state-set", "state-advance", "state-roll", "reload", "debug");
    public static final List<String> BOSSBAR_COLORS = List.of("pink", "blue", "red", "green", "yellow", "purple", "white");
    public static final List<String> BOSSBAR_OVERLAYS = List.of("progress", "notched_6", "notched_10", "notched_12", "notched_20");
    public static final List<String> BOSSBAR_PROGRESS = List.of("roll-timer", "full");

    public record Sound(String id, float volume, float pitch) {
        public static final Sound NONE = new Sound("", 1f, 1f);
        public boolean isSet() { return id != null && !id.isBlank(); }
    }

    /** Text for one occasion (announcement or join); an empty string disables that line. */
    public record Lines(String chat, String title, String subtitle, String actionbar, Sound sound) {
        public static final Lines EMPTY = new Lines("", "", "", "", Sound.NONE);
    }

    public record BossbarStyle(boolean enabled, String text, String color, String overlay) {}

    public record PotionEffect(String effect, int amplifier, boolean showParticles, boolean showIcon) {}

    public record Effects(double exhaustionMultiplier, double hungerDrainPerMinute, double nutritionMultiplier,
                          double saturationMultiplier, double regenerationMultiplier, List<PotionEffect> potionEffects) {
        public static final Effects NEUTRAL = new Effects(1.0, 0.0, 1.0, 1.0, 1.0, List.of());
    }

    public record StateSettings(String displayName, String color, Lines announcement, Lines join,
                                BossbarStyle bossbar, Effects effects) {
        static StateSettings defaults(WorldState state) {
            return new StateSettings(state.defaultName(), "&f", Lines.EMPTY, Lines.EMPTY,
                    new BossbarStyle(true, "{state}", "white", "progress"), Effects.NEUTRAL);
        }

        /** Display name with its colour codes, e.g. {@code &eFamine I}. */
        public String coloredName() { return color + displayName; }
    }

    public record Announcements(boolean chat, boolean title, boolean subtitle, boolean actionbar, boolean sound,
                                int fadeInTicks, int stayTicks, int fadeOutTicks) {}

    public record Join(boolean enabled, int delayTicks, boolean chat, boolean actionbar, boolean title,
                       boolean subtitle, boolean sound) {}

    public record Endpoint(String url, String token, Set<String> events) {
        public boolean accepts(String event) { return events.isEmpty() || events.contains(event); }
    }

    public record Webhooks(boolean enabled, String serverId, int timeoutSeconds, int maxAttempts,
                           int retryDelaySeconds, List<Endpoint> endpoints) {}

    private final boolean debug;
    private final boolean schedulerEnabled;
    private final int autosaveSeconds;
    private final Map<String, Integer> permissions;
    private final String prefix;
    private final Announcements announcements;
    private final Join join;
    private final boolean bossbarEnabled;
    private final String bossbarProgress;
    private final int effectApplyIntervalSeconds;
    private final Map<WorldState, StateSettings> states;
    private final Webhooks webhooks;
    private final List<String> warnings;

    private FafConfig(boolean debug, boolean schedulerEnabled, int autosaveSeconds, Map<String, Integer> permissions,
                      String prefix, Announcements announcements, Join join, boolean bossbarEnabled, String bossbarProgress,
                      int effectApplyIntervalSeconds, Map<WorldState, StateSettings> states, Webhooks webhooks,
                      List<String> warnings) {
        this.debug = debug;
        this.schedulerEnabled = schedulerEnabled;
        this.autosaveSeconds = autosaveSeconds;
        this.permissions = permissions;
        this.prefix = prefix;
        this.announcements = announcements;
        this.join = join;
        this.bossbarEnabled = bossbarEnabled;
        this.bossbarProgress = bossbarProgress;
        this.effectApplyIntervalSeconds = effectApplyIntervalSeconds;
        this.states = states;
        this.webhooks = webhooks;
        this.warnings = List.copyOf(warnings);
    }

    // --- loading ---------------------------------------------------------------------------------

    /** Seeds missing split config files from bundled templates. Existing files are never overwritten. */
    public static boolean seed(Path dir, Logger logger) throws IOException {
        Files.createDirectories(dir);
        boolean copied = false;
        for (String fileName : CONFIG_FILES) {
            Path target = dir.resolve(fileName);
            if (Files.exists(target)) continue;
            try (InputStream in = FafConfig.class.getResourceAsStream("/autogen/" + fileName)) {
                if (in == null) throw new IOException("Bundled template is missing: " + fileName);
                Files.copy(in, target);
                copied = true;
            }
        }
        if (copied && logger != null) logger.info("Created split configuration files in " + dir);
        return copied;
    }

    public static FafConfig load(Path file) throws IOException, ConfigException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static FafConfig load(Path dir, int famineStageCount) throws IOException, ConfigException {
        Map<Object, Object> combined = new LinkedHashMap<>();
        combined.putAll(yamlMap(Files.readString(dir.resolve(FILE_NAME), StandardCharsets.UTF_8), FILE_NAME));
        combined.putAll(yamlMap(Files.readString(dir.resolve(STATES_FILE_NAME), StandardCharsets.UTF_8), STATES_FILE_NAME));
        combined.putAll(yamlMap(Files.readString(dir.resolve(WEBHOOKS_FILE_NAME), StandardCharsets.UTF_8), WEBHOOKS_FILE_NAME));
        return parseRoot(combined, famineStageCount);
    }

    public static FafConfig defaults() {
        return defaults(WorldState.DEFAULT_FAMINE_STAGES);
    }

    public static FafConfig defaults(int famineStageCount) {
        try {
            return parseRoot(Map.of(), famineStageCount);
        } catch (ConfigException e) {
            throw new IllegalStateException(e);
        }
    }

    public static FafConfig parse(String yamlText) throws ConfigException {
        return parseRoot(yamlMap(yamlText, FILE_NAME), WorldState.DEFAULT_FAMINE_STAGES);
    }

    private static Map<?, ?> yamlMap(String yamlText, String fileName) throws ConfigException {
        Object loaded;
        try {
            loaded = new Yaml().load(yamlText);
        } catch (YAMLException e) {
            throw new ConfigException(fileName, "is not valid YAML: " + e.getMessage());
        }
        if (loaded == null) loaded = Map.of();
        if (!(loaded instanceof Map<?, ?> rootMap)) throw new ConfigException(fileName, "must be a YAML mapping");
        return rootMap;
    }

    private static FafConfig parseRoot(Map<?, ?> rootMap, int famineStageCount) throws ConfigException {
        if (famineStageCount < 1 || famineStageCount > WorldState.MAX_FAMINE_STAGES) {
            throw new ConfigException(STATES_FILE_NAME, "famine_stage_count must be between 1 and " + WorldState.MAX_FAMINE_STAGES);
        }
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        YamlNode root = new YamlNode(rootMap, "", problems);

        boolean debug = root.bool("debug", false);
        boolean schedulerEnabled = root.child("scheduler").bool("enabled", true);
        int autosave = root.child("persistence").integer("autosave-seconds", 60, 5, 86_400);

        YamlNode perms = root.child("permissions");
        Map<String, Integer> permissions = new LinkedHashMap<>();
        for (String node : PERMISSION_NODES) {
            int fallback = node.equals("state") || node.equals("info") ? 0 : node.startsWith("state-") ? 2 : 3;
            permissions.put(node, perms.integer(node, fallback, 0, 4));
        }
        for (Object key : perms.raw().keySet()) {
            if (!PERMISSION_NODES.contains(String.valueOf(key))) warnings.add("permissions." + key + " is not a known command node");
        }

        String prefix = root.child("messages").string("prefix", "");

        YamlNode a = root.child("announcements");
        Announcements announcements = new Announcements(a.bool("chat", true), a.bool("title", true), a.bool("subtitle", true),
                a.bool("actionbar", false), a.bool("sound", true),
                a.integer("title-fade-in-ticks", 10, 0, 72_000), a.integer("title-stay-ticks", 70, 0, 72_000),
                a.integer("title-fade-out-ticks", 20, 0, 72_000));

        YamlNode j = root.child("join");
        Join join = new Join(j.bool("enabled", true), j.integer("delay-ticks", 40, 0, 72_000), j.bool("chat", true),
                j.bool("actionbar", false), j.bool("title", false), j.bool("subtitle", false), j.bool("sound", false));

        YamlNode b = root.child("bossbar");
        boolean bossbarEnabled = b.bool("enabled", true);
        String bossbarProgress = b.choice("progress", "roll-timer", BOSSBAR_PROGRESS);

        int applyInterval = root.child("effects").integer("apply-interval-seconds", 5, 1, 3_600);

        Map<WorldState, StateSettings> states = new EnumMap<>(WorldState.class);
        YamlNode statesNode = root.child("states");
        for (Object key : statesNode.raw().keySet()) {
            WorldState state = WorldState.parse(String.valueOf(key)).orElse(null);
            if (state == null) problems.add("states." + key + " is not a supported state");
            else if (state.isFamine() && state.famineStage() > famineStageCount) {
                problems.add("states." + key + " is inactive for famine_stage_count " + famineStageCount);
            }
        }
        List<WorldState> activeStates = new ArrayList<>();
        activeStates.add(WorldState.PLENTY);
        activeStates.add(WorldState.BALANCE);
        for (int stage = 1; stage <= famineStageCount; stage++) activeStates.add(WorldState.famineStage(stage));
        activeStates.add(WorldState.BLIGHT);
        for (WorldState state : activeStates) {
            if (!statesNode.has(state.id())) {
                states.put(state, StateSettings.defaults(state));
                warnings.add("states." + state.id() + " is missing; using neutral defaults");
                continue;
            }
            states.put(state, stateSettings(state, statesNode.child(state.id())));
        }

        Webhooks webhooks = webhooks(root.child("webhooks"), warnings);

        if (!problems.isEmpty()) throw new ConfigException("split configuration", problems);
        return new FafConfig(debug, schedulerEnabled, autosave, Collections.unmodifiableMap(permissions), prefix,
                announcements, join, bossbarEnabled, bossbarProgress, applyInterval,
                Collections.unmodifiableMap(states), webhooks, warnings);
    }

    private static StateSettings stateSettings(WorldState state, YamlNode node) {
        String name = node.string("display-name", state.defaultName());
        String color = node.string("color", "&f");
        YamlNode bossbar = node.child("bossbar");
        BossbarStyle style = new BossbarStyle(bossbar.bool("enabled", true), bossbar.string("text", "{state}"),
                bossbar.choice("color", "white", BOSSBAR_COLORS), bossbar.choice("overlay", "progress", BOSSBAR_OVERLAYS));

        YamlNode e = node.child("effects");
        List<PotionEffect> potions = new ArrayList<>();
        for (YamlNode p : e.mappings("potion-effects")) {
            String id = p.string("effect", "").trim();
            if (id.isEmpty()) {
                p.problem("effect", "is required (an effect id such as minecraft:hunger)");
                continue;
            }
            potions.add(new PotionEffect(id.toLowerCase(Locale.ROOT), p.integer("amplifier", 0, 0, 255),
                    p.bool("show-particles", false), p.bool("show-icon", true)));
        }
        Effects effects = new Effects(
                e.decimal("exhaustion-multiplier", 1.0, 0.0, 100.0),
                e.decimal("hunger-drain-per-minute", 0.0, 0.0, 1_000.0),
                e.decimal("nutrition-multiplier", 1.0, 0.0, 100.0),
                e.decimal("saturation-multiplier", 1.0, 0.0, 100.0),
                e.decimal("regeneration-multiplier", 1.0, 0.0, 100.0),
                List.copyOf(potions));

        return new StateSettings(name, color, lines(node.child("announcement")), lines(node.child("join")), style, effects);
    }

    private static Lines lines(YamlNode node) {
        YamlNode sound = node.child("sound");
        Sound s = new Sound(sound.string("id", "").trim(),
                (float) sound.decimal("volume", 1.0, 0.0, 10.0), (float) sound.decimal("pitch", 1.0, 0.0, 2.0));
        return new Lines(node.string("chat", ""), node.string("title", ""), node.string("subtitle", ""),
                node.string("actionbar", ""), s);
    }

    private static Webhooks webhooks(YamlNode node, List<String> warnings) {
        boolean enabled = node.bool("enabled", false);
        String serverId = node.string("server-id", "").trim();
        int timeout = node.integer("timeout-seconds", 5, 1, 120);
        int attempts = node.integer("max-attempts", 3, 1, 20);
        int retryDelay = node.integer("retry-delay-seconds", 2, 0, 600);
        List<Endpoint> endpoints = new ArrayList<>();
        int index = 0;
        for (YamlNode e : node.mappings("endpoints")) {
            String label = "webhooks.endpoints[" + index++ + "]";
            String url = e.string("url", "").trim();
            String token = e.string("token", "").trim();
            Set<String> events = new LinkedHashSet<>();
            for (String event : e.strings("events")) events.add(event.toLowerCase(Locale.ROOT));
            URI uri = null;
            try {
                uri = url.isEmpty() ? null : URI.create(url);
            } catch (IllegalArgumentException ignored) {
                // reported below
            }
            if (uri == null || uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                if (enabled) warnings.add(label + ".url is not an http(s) URL; the endpoint is skipped");
                continue;
            }
            if (token.isEmpty() || token.equals(PLACEHOLDER_TOKEN)) {
                if (enabled) warnings.add(label + ".token is not set; the endpoint is skipped");
                continue;
            }
            endpoints.add(new Endpoint(url, token, Collections.unmodifiableSet(events)));
        }
        if (enabled && serverId.isEmpty()) warnings.add("webhooks.server-id is empty; receivers cannot tell servers apart");
        if (enabled && endpoints.isEmpty()) warnings.add("webhooks are enabled but no endpoint is usable");
        return new Webhooks(enabled, serverId, timeout, attempts, retryDelay, List.copyOf(endpoints));
    }

    // --- accessors ----------------------------------------------------------------------------

    public boolean debug() { return debug; }
    public boolean schedulerEnabled() { return schedulerEnabled; }
    public int autosaveSeconds() { return autosaveSeconds; }
    /** Required operator level for a command node (see {@link #PERMISSION_NODES}). */
    public int permissionLevel(String node) { return permissions.getOrDefault(node, 4); }
    public Map<String, Integer> permissions() { return permissions; }
    public String prefix() { return prefix; }
    public Announcements announcements() { return announcements; }
    public Join join() { return join; }
    public boolean bossbarEnabled() { return bossbarEnabled; }
    public boolean bossbarShowsRollTimer() { return "roll-timer".equals(bossbarProgress); }
    public int effectApplyIntervalSeconds() { return effectApplyIntervalSeconds; }
    public StateSettings state(WorldState state) { return states.get(state); }
    public Webhooks webhooks() { return webhooks; }
    public List<String> warnings() { return warnings; }
}
