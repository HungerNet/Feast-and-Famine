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
import java.util.regex.Pattern;

/**
 * Reads {@code config/FeastAndFamine/}:
 *
 * <pre>
 * settings.yaml            global settings
 * webhooks.yaml            webhook delivery
 * states/&lt;state&gt;.yaml     how each state behaves: phases, chances, timing, effects
 * messages/general.yaml    shared text (prefix)
 * messages/&lt;state&gt;.yaml   what each state says: arrival, join, phase messages, warnings
 * </pre>
 *
 * Loading is all or nothing: every problem in every file is collected (with its file and path)
 * and the whole folder is rejected, so a reload never applies half of a broken configuration.
 */
public final class ConfigLoader {

    public static final String SETTINGS = "settings.yaml";
    public static final String WEBHOOKS = "webhooks.yaml";
    public static final String GENERAL_MESSAGES = "messages/general.yaml";
    public static final String PLACEHOLDER_TOKEN = "CHANGE_ME";
    /** Files of Feast and Famine 1.x that this version no longer reads. */
    public static final List<String> LEGACY_FILES = List.of("config.yaml", "generated_config.json");

    public static final List<String> BOSSBAR_COLORS = List.of("pink", "blue", "red", "green", "yellow", "purple", "white");
    public static final List<String> BOSSBAR_OVERLAYS = List.of("progress", "notched_6", "notched_10", "notched_12", "notched_20");

    private static final Pattern PHASE_ID = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final double EPSILON = 1e-9;
    /** Evaluations are at least one second apart. */
    private static final double MIN_EVALUATION_SECONDS = 1;

    private ConfigLoader() {}

    public static String stateFile(WorldState state) { return "states/" + state.id() + ".yaml"; }
    public static String messagesFile(WorldState state) { return "messages/" + state.id() + ".yaml"; }

    /** Every file of the folder, in load order (also the bundled templates under /autogen/). */
    public static List<String> files() {
        List<String> files = new ArrayList<>(List.of(SETTINGS, WEBHOOKS));
        for (WorldState s : WorldState.values()) files.add(stateFile(s));
        files.add(GENERAL_MESSAGES);
        for (WorldState s : WorldState.values()) files.add(messagesFile(s));
        return files;
    }

    /** Copies each bundled template whose file does not exist yet. Existing files are never touched. */
    public static List<String> seed(Path dir, Logger logger) throws IOException {
        List<String> created = new ArrayList<>();
        for (String name : files()) {
            Path target = dir.resolve(name);
            if (Files.exists(target)) continue;
            try (InputStream in = ConfigLoader.class.getResourceAsStream("/autogen/" + name)) {
                if (in == null) continue;
                Files.createDirectories(target.getParent());
                Files.copy(in, target);
                created.add(name);
            }
        }
        if (!created.isEmpty() && logger != null) logger.info("Created default " + String.join(", ", created) + " in " + dir);
        return created;
    }

    /** Built-in neutral configuration, used only when the folder cannot be read at startup. */
    public static FafConfig defaults() {
        Map<String, Object> empty = Map.of();
        try {
            return build(name -> empty, List.of());
        } catch (ConfigException e) {
            throw new IllegalStateException(e);
        }
    }

    public static FafConfig load(Path dir) throws IOException, ConfigException {
        List<String> warnings = new ArrayList<>();
        for (String legacy : LEGACY_FILES) {
            if (Files.exists(dir.resolve(legacy))) {
                warnings.add(legacy + " is from Feast and Famine 1.x and is no longer read; its settings now live in "
                        + "settings.yaml, states/ and messages/ (see the README). You can delete it.");
            }
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (String name : files()) {
            Path file = dir.resolve(name);
            if (!Files.exists(file)) {
                warnings.add(name + " is missing; built-in neutral values are used (restart to recreate it)");
                raw.put(name, Map.of());
                continue;
            }
            Object loaded;
            try {
                loaded = new Yaml().load(Files.readString(file, StandardCharsets.UTF_8));
            } catch (YAMLException e) {
                problems.add(name + ": is not valid YAML (text that starts with { or & must be in \"quotes\"): "
                        + e.getMessage().replace('\n', ' '));
                continue;
            }
            if (loaded == null) loaded = Map.of();
            if (!(loaded instanceof Map<?, ?>)) {
                problems.add(name + ": must be a YAML mapping");
                continue;
            }
            raw.put(name, loaded);
        }
        if (!problems.isEmpty()) throw new ConfigException("config", problems);
        return build(name -> raw.getOrDefault(name, Map.of()), warnings);
    }

    /** Parses already-loaded YAML documents (for tests and the generator's cross-check). */
    public static FafConfig parse(Map<String, String> yamlByFile) throws ConfigException {
        Map<String, Object> raw = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (String name : files()) {
            String text = yamlByFile.get(name);
            if (text == null) {
                raw.put(name, Map.of());
                continue;
            }
            try {
                Object loaded = new Yaml().load(text);
                raw.put(name, loaded == null ? Map.of() : loaded);
            } catch (YAMLException e) {
                problems.add(name + ": is not valid YAML: " + e.getMessage());
            }
        }
        if (!problems.isEmpty()) throw new ConfigException("config", problems);
        return build(name -> raw.get(name), List.of());
    }

    // --- building ------------------------------------------------------------------------------

    private interface Source {
        Object document(String file);
    }

    private static FafConfig build(Source source, List<String> initialWarnings) throws ConfigException {
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>(initialWarnings);

        Settings settings = settings(node(source, SETTINGS, problems), warnings);
        WebhookSettings webhooks = webhooks(node(source, WEBHOOKS, problems), warnings);

        Map<WorldState, StateDefinition> states = new EnumMap<>(WorldState.class);
        Map<WorldState, StateMessages> messages = new EnumMap<>(WorldState.class);
        for (WorldState state : WorldState.values()) {
            List<String> local = new ArrayList<>();
            List<String> localWarnings = new ArrayList<>();
            Map<?, ?> doc = map(source.document(stateFile(state)));
            StateDefinition def = doc.isEmpty() ? StateDefinition.fallback(state)
                    : stateDefinition(state, new YamlNode(doc, "", local), localWarnings);
            if (def == null) def = StateDefinition.fallback(state);
            states.put(state, def);
            prefix(stateFile(state), local, problems);
            prefix(stateFile(state), localWarnings, warnings);

            local.clear();
            localWarnings.clear();
            Map<?, ?> mdoc = map(source.document(messagesFile(state)));
            StateMessages m = mdoc.isEmpty() ? StateMessages.empty()
                    : stateMessages(def, new YamlNode(mdoc, "", local), localWarnings);
            messages.put(state, m);
            for (Phase phase : def.phases()) {
                if (!phase.silent() && m.phase(phase.id()).isEmpty() && !mdoc.isEmpty()) {
                    localWarnings.add("phases." + phase.id() + " has no messages, so the " + phase.name()
                            + " phase is silent (add messages, or set silent: true in " + stateFile(state) + ")");
                }
            }
            prefix(messagesFile(state), local, problems);
            prefix(messagesFile(state), localWarnings, warnings);
        }

        List<String> generalProblems = new ArrayList<>();
        String prefix = new YamlNode(map(source.document(GENERAL_MESSAGES)), "", generalProblems).string("prefix", "");
        prefix(GENERAL_MESSAGES, generalProblems, problems);

        if (!problems.isEmpty()) throw new ConfigException("config", problems);
        return new FafConfig(settings, states, messages, prefix, webhooks, warnings);
    }

    private static void prefix(String file, List<String> from, List<String> to) {
        for (String p : from) to.add(file + ": " + p);
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> m ? m : Map.of();
    }

    private static YamlNode node(Source source, String file, List<String> problems) {
        // Problems in this node are prefixed by its file via a wrapping list.
        return new YamlNode(map(source.document(file)), "", new FilePrefixedList(file, problems));
    }

    /** A problem list that prefixes entries with their file name. */
    private static final class FilePrefixedList extends java.util.AbstractList<String> {
        private final String file;
        private final List<String> target;

        FilePrefixedList(String file, List<String> target) {
            this.file = file;
            this.target = target;
        }

        @Override public boolean add(String s) { return target.add(file + ": " + s); }
        @Override public String get(int index) { return target.get(index); }
        @Override public int size() { return target.size(); }
    }

    private static void unknownKeys(YamlNode node, Set<String> known, List<String> warnings) {
        for (Object key : node.raw().keySet()) {
            String k = String.valueOf(key);
            if (!known.contains(k)) warnings.add(node.at(k) + " is not a known setting and is ignored");
        }
    }

    // --- settings.yaml -------------------------------------------------------------------------

    private static Settings settings(YamlNode root, List<String> warnings) {
        List<String> local = new ArrayList<>();
        unknownKeys(root, Set.of("debug", "world", "transition-warnings", "persistence", "permissions", "display",
                "join", "bossbar", "effects", "player-defaults"), local);
        prefix(SETTINGS, local, warnings);

        boolean debug = root.bool("debug", false);
        YamlNode world = root.child("world");
        WorldState initial = WorldState.BALANCE;
        if (world.has("initial-state")) {
            String raw = world.string("initial-state", "balance");
            initial = WorldState.parse(raw).orElse(null);
            if (initial == null) {
                world.problem("initial-state", "is not a state (" + stateIds() + ")");
                initial = WorldState.BALANCE;
            }
        }
        boolean evaluations = world.bool("evaluations", true);

        YamlNode tw = root.child("transition-warnings");
        boolean warningsEnabled = tw.bool("enabled", true);
        Timing delay = tw.timing("delay", 0);
        if (delay == null) delay = Settings.DEFAULT_WARNING_DELAY;

        int autosave = root.child("persistence").integer("autosave-seconds", 60, 5, 86_400);

        YamlNode perms = root.child("permissions");
        Map<String, Integer> permissions = new LinkedHashMap<>();
        for (String node : Settings.PERMISSION_NODES) {
            permissions.put(node, perms.integer(node, Settings.DEFAULT_PERMISSIONS.get(node), 0, 4));
        }
        for (Object key : perms.raw().keySet()) {
            if (!Settings.PERMISSION_NODES.contains(String.valueOf(key))) {
                warnings.add(SETTINGS + ": permissions." + key + " is not a command node (" + String.join(", ", Settings.PERMISSION_NODES) + ")");
            }
        }

        YamlNode d = root.child("display");
        Settings.Display display = new Settings.Display(d.bool("chat", true), d.bool("titles", true), d.bool("actionbar", true),
                d.bool("sounds", true), d.integer("title-fade-in-ticks", 10, 0, 72_000),
                d.integer("title-stay-ticks", 70, 0, 72_000), d.integer("title-fade-out-ticks", 20, 0, 72_000));

        YamlNode j = root.child("join");
        Settings.Join join = new Settings.Join(j.bool("enabled", true), j.integer("delay-ticks", 40, 0, 72_000));

        YamlNode b = root.child("bossbar");
        Settings.Bossbar bossbar = new Settings.Bossbar(b.bool("enabled", true), b.choice("progress", "phase", Settings.Bossbar.PROGRESS));

        int applyInterval = root.child("effects").integer("apply-interval-seconds", 5, 1, 3_600);

        YamlNode pd = root.child("player-defaults");
        Settings.PlayerDefaults defaults = new Settings.PlayerDefaults(pd.bool("join-messages", true),
                pd.bool("actionbar", true), pd.bool("bossbar", true));

        return new Settings(debug, initial, evaluations, warningsEnabled, delay, autosave,
                Collections.unmodifiableMap(permissions), display, join, bossbar, applyInterval, defaults);
    }

    // --- states/<state>.yaml -------------------------------------------------------------------

    private static StateDefinition stateDefinition(WorldState state, YamlNode root, List<String> warnings) {
        unknownKeys(root, Set.of("name", "color", "evaluation", "transition-warning", "phases", "effects", "bossbar"), warnings);
        String name = root.string("name", state.defaultName());
        String color = root.string("color", "&f");

        Timing evaluation = root.timing("evaluation", MIN_EVALUATION_SECONDS);
        if (evaluation == null) {
            if (!root.has("evaluation")) root.problem("evaluation", "is required, for example evaluation: { min: 15m, typical: 20m, max: 25m }");
            evaluation = new Timing(1_200, 1_200, 1_200);
        }
        Timing warningDelay = root.timing("transition-warning", 0);

        List<Phase> phases = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        List<YamlNode> phaseNodes = root.mappings("phases");
        if (phaseNodes.isEmpty() && !root.has("phases")) root.problem("phases", "is required: a list with at least one phase");
        else if (phaseNodes.isEmpty()) root.problem("phases", "must contain at least one phase");
        for (YamlNode p : phaseNodes) {
            unknownKeys(p, Set.of("id", "name", "chances", "evaluation", "silent", "repeat"), warnings);
            String id = p.string("id", "").trim();
            if (id.isEmpty()) {
                p.problem("id", "is required (lowercase letters, digits, - or _), for example id: settled");
                continue;
            }
            if (!PHASE_ID.matcher(id).matches()) {
                p.problem("id", "must be 1-32 lowercase letters, digits, - or _ (got " + id + ")");
                continue;
            }
            if (!ids.add(id)) {
                p.problem("id", "is used by another phase of this state: " + id);
                continue;
            }
            String phaseName = p.string("name", titleCase(id));
            Map<WorldState, Double> chances = new EnumMap<>(WorldState.class);
            YamlNode c = p.child("chances");
            double sum = 0;
            for (Object key : c.raw().keySet()) {
                String k = String.valueOf(key);
                WorldState target = WorldState.parse(k).orElse(null);
                if (target == null) {
                    c.problem(k, "is not a state (" + stateIds() + ")");
                    continue;
                }
                if (!state.canTransitionTo(target)) {
                    c.problem(k, "is not allowed: " + state.defaultName() + " cannot change to " + target.defaultName()
                            + " (it can change to " + successors(state) + ")");
                    continue;
                }
                if (chances.containsKey(target)) {
                    c.problem(k, "is listed twice");
                    continue;
                }
                double chance = c.chance(k);
                if (chance < 0) continue;
                chances.put(target, chance);
                sum += chance;
            }
            if (sum > 1.0 + EPSILON) {
                p.problem("chances", "add up to " + Units.describeChance(sum) + "; together they can be at most 100%");
            }
            Timing phaseTiming = p.timing("evaluation", MIN_EVALUATION_SECONDS);
            phases.add(new Phase(id, phaseName, chances, phaseTiming, p.bool("silent", false), p.bool("repeat", false)));
        }
        if (phases.isEmpty()) return null;

        if (phases.stream().allMatch(ph -> ph.leaveChance() <= 0)) {
            warnings.add("no phase has a chance to change, so " + name + " never changes on its own");
        } else if (phases.get(phases.size() - 1).leaveChance() <= 0) {
            warnings.add("the final phase (" + phases.get(phases.size() - 1).id() + ") has no chance to change, so "
                    + name + " never changes on its own once it gets there");
        }

        YamlNode e = root.child("effects");
        unknownKeys(e, Set.of("exhaustion-multiplier", "hunger-drain-per-minute", "nutrition-multiplier",
                "saturation-multiplier", "regeneration-multiplier", "potion-effects"), warnings);
        List<Effects.PotionEffect> potions = new ArrayList<>();
        for (YamlNode pe : e.mappings("potion-effects")) {
            String effectId = pe.string("effect", "").trim();
            if (effectId.isEmpty()) {
                pe.problem("effect", "is required (an effect id such as minecraft:hunger)");
                continue;
            }
            potions.add(new Effects.PotionEffect(effectId.toLowerCase(Locale.ROOT), pe.integer("amplifier", 0, 0, 255),
                    pe.bool("show-particles", false), pe.bool("show-icon", true)));
        }
        Effects effects = new Effects(
                e.decimal("exhaustion-multiplier", 1.0, 0.0, 100.0),
                e.decimal("hunger-drain-per-minute", 0.0, 0.0, 1_000.0),
                e.decimal("nutrition-multiplier", 1.0, 0.0, 100.0),
                e.decimal("saturation-multiplier", 1.0, 0.0, 100.0),
                e.decimal("regeneration-multiplier", 1.0, 0.0, 100.0),
                List.copyOf(potions));

        YamlNode bb = root.child("bossbar");
        return new StateDefinition(state, name, color, evaluation, warningDelay, phases, effects,
                bb.choice("color", "white", BOSSBAR_COLORS), bb.choice("overlay", "progress", BOSSBAR_OVERLAYS));
    }

    // --- messages/<state>.yaml -----------------------------------------------------------------

    private static StateMessages stateMessages(StateDefinition def, YamlNode root, List<String> warnings) {
        unknownKeys(root, Set.of("arrival", "join", "bossbar", "phases", "warning"), warnings);
        List<MessageVariant> arrival = variants(root, "arrival");
        List<MessageVariant> join = variants(root, "join");

        YamlNode bossbar = root.child("bossbar");
        String bossbarText = bossbar.string("text", "{state} &8· &7{phase}");
        String bossbarPending = bossbar.string("pending", "");

        Map<String, List<MessageVariant>> phases = new LinkedHashMap<>();
        YamlNode phaseNode = root.child("phases");
        for (Object key : phaseNode.raw().keySet()) {
            String id = String.valueOf(key);
            if (def.indexOfId(id).isEmpty()) {
                phaseNode.problem(id, "is not a phase of " + def.name() + " (phases: " + phaseIds(def) + ")");
                continue;
            }
            phases.put(id, variants(phaseNode, id));
        }

        YamlNode warning = root.child("warning");
        List<MessageVariant> warnings2 = variants(warning, "messages");
        Sound warningSound = sound(warning.child("sound"));
        Map<WorldState, List<MessageVariant>> toward = new EnumMap<>(WorldState.class);
        YamlNode towardNode = warning.child("toward");
        for (Object key : towardNode.raw().keySet()) {
            String k = String.valueOf(key);
            WorldState target = WorldState.parse(k).orElse(null);
            if (target == null) {
                towardNode.problem(k, "is not a state (" + stateIds() + ")");
                continue;
            }
            toward.put(target, variants(towardNode, k));
        }
        if (warnings2.isEmpty() && toward.isEmpty()) {
            warnings.add("warning.messages is empty, so changes away from " + def.name() + " come without a warning message");
        }
        return new StateMessages(arrival, join, bossbarText, bossbarPending, phases, warnings2, warningSound, toward);
    }

    /** A single variant (text or mapping) or a list of them. */
    private static List<MessageVariant> variants(YamlNode parent, String key) {
        Object value = parent.get(key);
        List<MessageVariant> out = new ArrayList<>();
        if (value == null) return out;
        List<?> items = value instanceof List<?> list ? list : List.of(value);
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            String path = value instanceof List<?> ? key + "[" + i + "]" : key;
            MessageVariant v = variant(parent, path, item);
            if (v != null && !v.isEmpty()) out.add(v);
        }
        return out;
    }

    private static MessageVariant variant(YamlNode parent, String path, Object item) {
        if (item instanceof String s) return MessageVariant.chat(s);
        if (item instanceof Map<?, ?> m) {
            YamlNode node = parent.nested(m, path);
            for (Object k : m.keySet()) {
                if (!List.of("chat", "actionbar", "title", "subtitle", "sound").contains(String.valueOf(k))) {
                    node.problem(String.valueOf(k), "is not a message channel (chat, actionbar, title, subtitle, sound)");
                }
            }
            return new MessageVariant(node.string("chat", ""), node.string("actionbar", ""), node.string("title", ""),
                    node.string("subtitle", ""), sound(node.child("sound")));
        }
        parent.problem(path, "must be text or a mapping of chat/actionbar/title/subtitle/sound (put text in \"quotes\")");
        return null;
    }

    private static Sound sound(YamlNode node) {
        return new Sound(node.string("id", "").trim(),
                (float) node.decimal("volume", 1.0, 0.0, 10.0), (float) node.decimal("pitch", 1.0, 0.0, 2.0));
    }

    // --- webhooks.yaml -------------------------------------------------------------------------

    private static WebhookSettings webhooks(YamlNode node, List<String> warnings) {
        boolean enabled = node.bool("enabled", false);
        String serverId = node.string("server-id", "").trim();
        int timeout = node.integer("timeout-seconds", 5, 1, 120);
        int attempts = node.integer("max-attempts", 3, 1, 20);
        int retryDelay = node.integer("retry-delay-seconds", 2, 0, 600);
        List<WebhookSettings.Endpoint> endpoints = new ArrayList<>();
        int index = 0;
        for (YamlNode e : node.mappings("endpoints")) {
            String label = WEBHOOKS + ": endpoints[" + index++ + "]";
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
            endpoints.add(new WebhookSettings.Endpoint(url, token, Collections.unmodifiableSet(events)));
        }
        if (enabled && serverId.isEmpty()) warnings.add(WEBHOOKS + ": server-id is empty; receivers cannot tell servers apart");
        if (enabled && endpoints.isEmpty()) warnings.add(WEBHOOKS + ": webhooks are enabled but no endpoint is usable");
        return new WebhookSettings(enabled, serverId, timeout, attempts, retryDelay, List.copyOf(endpoints));
    }

    // --- helpers -------------------------------------------------------------------------------

    static String titleCase(String id) {
        StringBuilder sb = new StringBuilder();
        for (String part : id.split("[_-]")) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    private static String stateIds() {
        List<String> ids = new ArrayList<>();
        for (WorldState s : WorldState.values()) ids.add(s.id());
        return String.join(", ", ids);
    }

    private static String successors(WorldState s) {
        List<String> names = new ArrayList<>();
        for (WorldState t : s.successors()) names.add(t.id());
        return String.join(" or ", names);
    }

    private static String phaseIds(StateDefinition def) {
        List<String> ids = new ArrayList<>();
        for (Phase p : def.phases()) ids.add(p.id());
        return String.join(", ", ids);
    }
}
