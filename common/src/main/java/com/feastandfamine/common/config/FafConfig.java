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
 * {@code config.yaml}: customization (effects, display, permissions, webhooks, debug).
 * Authoritative for customization; contains no balancing. Missing keys fall back to neutral
 * values (no effect, nothing shown); a key with an invalid value rejects the whole file, so a
 * reload keeps the previous configuration instead of applying half of a broken one.
 */
public final class FafConfig {

    public static final String FILE_NAME = "config.yaml";
    public static final String PLACEHOLDER_TOKEN = "CHANGE_ME";

    public static final List<String> PERMISSION_NODES = List.of("state", "info", "state-set", "state-advance", "reload", "debug");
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

    /** Copies the bundled template to {@code dir/config.yaml} when the file does not exist. Returns true if copied. */
    public static boolean seed(Path dir, Logger logger) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve(FILE_NAME);
        if (Files.exists(target)) return false;
        try (InputStream in = FafConfig.class.getResourceAsStream("/autogen/" + FILE_NAME)) {
            if (in == null) return false;
            Files.copy(in, target);
        }
        if (logger != null) logger.info("Created default " + FILE_NAME + " in " + dir);
        return true;
    }

    public static FafConfig load(Path file) throws IOException, ConfigException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static FafConfig defaults() {
        try {
            return parse("{}");
        } catch (ConfigException e) {
            throw new IllegalStateException(e);
        }
    }

    public static FafConfig parse(String yamlText) throws ConfigException {
        Object loaded;
        try {
            loaded = new Yaml().load(yamlText);
        } catch (YAMLException e) {
            throw new ConfigException(FILE_NAME, "is not valid YAML: " + e.getMessage());
        }
        if (loaded == null) loaded = Map.of();
        if (!(loaded instanceof Map<?, ?> rootMap)) throw new ConfigException(FILE_NAME, "must be a YAML mapping");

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
            if (WorldState.parse(String.valueOf(key)).isEmpty()) problems.add("states." + key + " is not a state");
        }
        for (WorldState state : WorldState.values()) {
            if (!statesNode.has(state.id())) {
                states.put(state, StateSettings.defaults(state));
                continue;
            }
            states.put(state, stateSettings(state, statesNode.child(state.id())));
        }

        Webhooks webhooks = webhooks(root.child("webhooks"), warnings);

        if (!problems.isEmpty()) throw new ConfigException(FILE_NAME, problems);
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
