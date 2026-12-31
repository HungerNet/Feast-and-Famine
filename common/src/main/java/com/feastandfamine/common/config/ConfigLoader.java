package com.feastandfamine.common.config;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.balance.BalanceSolver;
import com.feastandfamine.common.balance.BalanceTargets;
import com.feastandfamine.common.state.WorldState;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.CharacterCodingException;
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
import java.util.stream.Stream;

/**
 * Reads {@code config/FeastAndFamine/}:
 *
 * <pre>
 * settings.yaml          how the mod runs
 * balancing.yaml         how the world moves: what it should feel like, or the exact chances
 * states/&lt;state&gt;.yaml   what each state is: name, colour, effects, boss bar, messages, tiers
 * webhooks.yaml          webhook delivery
 * link.yaml              what a linked server shows on its website
 * hardship.yaml, blighted.yaml, champions/&lt;id&gt;.yaml, loot.yaml, bounties.yaml   what hardship makes possible
 * </pre>
 *
 * Loading is all or nothing: every problem in every file is collected (with its file and path)
 * and the whole folder is rejected, so a reload never applies half of a broken configuration.
 * At startup there is nothing to fall back to, so a problem in a hardship file or {@code link.yaml}
 * only turns that feature off ({@link #loadAtStartup}).
 */
public final class ConfigLoader {

    public static final String SETTINGS = "settings.yaml";
    public static final String BALANCING = "balancing.yaml";
    public static final String WEBHOOKS = "webhooks.yaml";
    public static final String LINK = "link.yaml";
    public static final String PLACEHOLDER_TOKEN = "CHANGE_ME";
    /** Files of Feast and Famine 1.0-dev.3 and older that are no longer read. */
    public static final List<String> LEGACY_FILES = List.of("config.yaml", "generated_config.json");
    /** Suffix given to the folders of a 1.0-dev.4 configuration (phases) when they are moved aside. */
    public static final String LEGACY_SUFFIX = ".1.0-dev.4";

    public static final List<String> BOSSBAR_COLORS = List.of("pink", "blue", "red", "green", "yellow", "purple", "white");
    public static final List<String> BOSSBAR_OVERLAYS = List.of("progress", "notched_6", "notched_10", "notched_12", "notched_20");

    private static final double EPSILON = 1e-6;
    /** Evaluations are at least one second apart. */
    private static final double MIN_EVALUATION_SECONDS = 1;
    private static final Pattern LEGACY_PHASES = Pattern.compile("(?m)^phases\\s*:");

    private ConfigLoader() {}

    public static String stateFile(WorldState state) { return "states/" + state.id() + ".yaml"; }

    /** Every file of the folder, in load order (also the bundled templates under /autogen/). */
    public static List<String> files() {
        List<String> files = new ArrayList<>(List.of(SETTINGS, BALANCING, WEBHOOKS));
        for (WorldState s : WorldState.values()) files.add(stateFile(s));
        return files;
    }

    /** The files that come with the mod: {@link #files()}, the hardship files and {@link #LINK}. */
    public static List<String> shippedFiles() {
        List<String> files = files();
        files.addAll(HardshipLoader.FILES);
        for (String id : HardshipLoader.SHIPPED_CHAMPIONS) files.add(HardshipLoader.CHAMPIONS + id + ".yaml");
        files.add(LINK);
        return files;
    }

    /**
     * Copies each bundled template whose file does not exist yet. Existing files are never
     * overwritten; a 1.0-dev.4 folder (with phases) is moved aside first, so it is kept, and files
     * that say champion are brought up to date ({@link ScourgeMigration}).
     */
    public static List<String> seed(Path dir, Logger logger) throws IOException {
        moveAsideLegacy(dir, logger);
        ScourgeMigration.run(dir, logger);
        List<String> created = new ArrayList<>();
        for (String name : shippedFiles()) {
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

    /**
     * 1.0-dev.4 kept phases in {@code states/} and text in {@code messages/}. Both folders are
     * moved aside (never deleted) so fresh templates can be created. Returns the folders moved.
     */
    static List<Path> moveAsideLegacy(Path dir, Logger logger) throws IOException {
        boolean legacy = Files.isDirectory(dir.resolve("messages"));
        for (WorldState s : WorldState.values()) {
            Path file = dir.resolve(stateFile(s));
            // Decoded leniently: a file with broken characters is reported by load(), not here.
            if (!legacy && Files.isRegularFile(file)
                    && LEGACY_PHASES.matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)).find()) {
                legacy = true;
            }
        }
        List<Path> moved = new ArrayList<>();
        if (!legacy) return moved;
        for (String folder : List.of("states", "messages")) {
            Path from = dir.resolve(folder);
            if (!Files.exists(from)) continue;
            Path to = dir.resolve(folder + LEGACY_SUFFIX);
            for (int i = 2; Files.exists(to); i++) to = dir.resolve(folder + LEGACY_SUFFIX + "-" + i);
            Files.move(from, to);
            moved.add(to);
        }
        if (logger != null) {
            logger.warn("The configuration was written for Feast and Famine 1.0-dev.4 (phases). Its folders were kept as "
                    + String.join(", ", moved.stream().map(p -> p.getFileName().toString()).toList())
                    + " and new defaults were created. Copy any text you want to keep into states/<state>.yaml.");
        }
        return moved;
    }

    /** Built-in neutral configuration, used only when the folder cannot be read at startup. */
    public static FafConfig defaults() {
        try {
            return build(name -> Map.of(), List.of(), List.of(), null);
        } catch (ConfigException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads the folder; any problem refuses all of it. */
    public static FafConfig load(Path dir) throws ConfigException {
        return load(dir, null);
    }

    /**
     * Reads the folder when there is no earlier configuration to keep. Problems in the hardship
     * files and {@link #LINK} are added to {@code featureProblems} and turn off only what they concern.
     */
    public static FafConfig loadAtStartup(Path dir, List<String> featureProblems) throws ConfigException {
        return load(dir, featureProblems);
    }

    private static FafConfig load(Path dir, List<String> featureProblems) throws ConfigException {
        List<String> warnings = new ArrayList<>();
        for (String legacy : LEGACY_FILES) {
            if (Files.exists(dir.resolve(legacy))) {
                warnings.add(legacy + " is from Feast and Famine 1.0-dev.3 or older and is no longer read (see the README). You can delete it.");
            }
        }
        List<String> champions = championFiles(dir, warnings);
        List<String> names = files();
        int core = names.size();
        names.addAll(HardshipLoader.FILES);
        names.addAll(champions);
        names.add(LINK);
        Map<String, Object> raw = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            Path file = dir.resolve(name);
            if (!Files.exists(file)) {
                warnings.add(name + (i < core ? " is missing; built-in neutral values are used (restart to recreate it)"
                        : " is missing; what it sets up is off (restart to recreate it)"));
                continue;
            }
            try {
                raw.put(name, document(file));
            } catch (IOException e) {
                (i >= core && featureProblems != null ? featureProblems : problems).add(name + ": " + e.getMessage());
            }
        }
        if (!problems.isEmpty()) throw new ConfigException("config", problems);
        return build(name -> raw.getOrDefault(name, Map.of()), champions, warnings, featureProblems);
    }

    /** The YAML mapping in {@code file}; the exception's message says what is wrong with it. */
    private static Object document(Path file) throws IOException {
        Object loaded;
        try {
            loaded = new Yaml().load(Files.readString(file, StandardCharsets.UTF_8));
        } catch (CharacterCodingException e) {
            throw new IOException("is not saved as UTF-8; save it again with UTF-8 encoding");
        } catch (IOException e) {
            throw new IOException("could not be read: " + e);
        } catch (YAMLException e) {
            throw new IOException("is not valid YAML (text that starts with { or & must be in \"quotes\"): "
                    + e.getMessage().replace('\n', ' '));
        }
        if (loaded == null) return Map.of();
        if (!(loaded instanceof Map<?, ?>)) throw new IOException("must be a YAML mapping");
        return loaded;
    }

    /** Every {@code scourges/*.yaml}: the shipped ones first, then the owner's own by name. */
    private static List<String> championFiles(Path dir, List<String> warnings) {
        List<String> found = new ArrayList<>();
        Path folder = dir.resolve(HardshipLoader.CHAMPIONS);
        if (!Files.isDirectory(folder)) return found;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".yaml")) continue;
                String id = name.substring(0, name.length() - ".yaml".length());
                if (HardshipLoader.CHAMPION_ID.matcher(id).matches()) found.add(HardshipLoader.CHAMPIONS + name);
                else warnings.add(HardshipLoader.CHAMPIONS + name + " is ignored: use lowercase letters, digits and _ in its name");
            }
        } catch (IOException e) {
            warnings.add("scourges/ could not be read: " + e);
        }
        found.sort(java.util.Comparator.comparingInt(f -> {
            int shipped = HardshipLoader.SHIPPED_CHAMPIONS.indexOf(HardshipLoader.championId(f));
            return shipped < 0 ? Integer.MAX_VALUE : shipped;
        }));
        return found;
    }

    /** Parses YAML documents given as text, by file name (for tests). Missing files are empty. */
    public static FafConfig parse(Map<String, String> yamlByFile) throws ConfigException {
        Map<String, Object> raw = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        List<String> champions = yamlByFile.keySet().stream().filter(f -> f.startsWith(HardshipLoader.CHAMPIONS)).toList();
        List<String> names = files();
        names.addAll(HardshipLoader.FILES);
        names.addAll(champions);
        names.add(LINK);
        for (String name : names) {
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
        return build(raw::get, champions, List.of(), null);
    }

    // --- building ------------------------------------------------------------------------------

    private interface Source {
        Object document(String file);
    }

    private static FafConfig build(Source source, List<String> championFiles, List<String> initialWarnings,
                                   List<String> featureProblems) throws ConfigException {
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>(initialWarnings);

        Settings settings = settings(node(source, SETTINGS, problems), warnings);
        WebhookSettings webhooks = webhooks(node(source, WEBHOOKS, problems), warnings);

        Map<?, ?> balancingDoc = map(source.document(BALANCING));
        Map<WorldState, Balancing> balancing = new EnumMap<>(WorldState.class);
        YamlNode balancingRoot = new YamlNode(balancingDoc, "", new FilePrefixedList(BALANCING, problems));
        boolean solved = isTargets(balancingRoot);
        if (solved) {
            int before = problems.size();
            BalanceTargets targets = targets(balancingRoot, prefixed(BALANCING, warnings));
            if (problems.size() == before) {
                BalanceSolver.Solution solution = BalanceSolver.solve(targets, settings.warningsEnabled() ? settings.warningDelay() : null);
                balancing.putAll(solution.balancing());
                prefixed(BALANCING, warnings).addAll(solution.notes());
            }
        } else {
            unknownKeys(balancingRoot, stateIdSet(), prefixed(BALANCING, warnings));
            for (WorldState state : WorldState.values()) {
                Balancing b = balancingDoc.isEmpty() ? Balancing.still(state) : balancing(state, balancingRoot, prefixed(BALANCING, warnings));
                balancing.put(state, b);
            }
        }

        Map<WorldState, StateDefinition> states = new EnumMap<>(WorldState.class);
        for (WorldState state : WorldState.values()) {
            String file = stateFile(state);
            Map<?, ?> doc = map(source.document(file));
            StateDefinition def = doc.isEmpty() ? StateDefinition.fallback(state)
                    : stateDefinition(state, new YamlNode(doc, "", new FilePrefixedList(file, problems)), prefixed(file, warnings));
            states.put(state, def);
        }

        HardshipConfig hardship = HardshipLoader.load(file -> map(source.document(file)), championFiles, warnings,
                featureProblems == null ? problems : featureProblems);
        LinkSettings link = link(node(source, LINK, featureProblems == null ? problems : featureProblems), warnings);

        if (!problems.isEmpty()) throw new ConfigException("config", problems);
        return new FafConfig(settings, balancing, solved, states, webhooks, hardship, link, warnings);
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> m ? m : Map.of();
    }

    private static YamlNode node(Source source, String file, List<String> problems) {
        return new YamlNode(map(source.document(file)), "", new FilePrefixedList(file, problems));
    }

    static List<String> prefixed(String file, List<String> target) {
        return new FilePrefixedList(file, target);
    }

    /** A message list that prefixes entries with their file name. */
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

    static void unknownKeys(YamlNode node, Set<String> known, List<String> warnings) {
        for (Object key : node.raw().keySet()) {
            String k = String.valueOf(key);
            if (!known.contains(k)) warnings.add(node.at(k) + " is not a known setting and is ignored");
        }
    }

    // --- settings.yaml -------------------------------------------------------------------------

    private static Settings settings(YamlNode root, List<String> warnings) {
        List<String> w = prefixed(SETTINGS, warnings);
        unknownKeys(root, Set.of("debug", "world", "transition-warnings", "persistence", "permissions", "display",
                "join", "bossbar", "effects", "player-defaults"), w);

        boolean debug = root.bool("debug", false);
        YamlNode world = root.child("world");
        unknownKeys(world, Set.of("initial-state", "evaluations"), w);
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
        unknownKeys(tw, Set.of("enabled", "delay"), w);
        boolean warningsEnabled = tw.bool("enabled", true);
        Timing delay = tw.timing("delay", 0);
        if (delay == null) delay = Settings.DEFAULT_WARNING_DELAY;

        YamlNode persistence = root.child("persistence");
        unknownKeys(persistence, Set.of("autosave-seconds"), w);
        int autosave = persistence.integer("autosave-seconds", 60, 5, 86_400);

        YamlNode perms = root.child("permissions");
        Map<String, Integer> permissions = new LinkedHashMap<>();
        for (String node : Settings.PERMISSION_NODES) {
            permissions.put(node, perms.integer(node, Settings.DEFAULT_PERMISSIONS.get(node), 0, 4));
        }
        for (Object key : perms.raw().keySet()) {
            if (!Settings.PERMISSION_NODES.contains(String.valueOf(key))) {
                w.add("permissions." + key + " is not a command node (" + String.join(", ", Settings.PERMISSION_NODES) + ")");
            }
        }

        YamlNode d = root.child("display");
        unknownKeys(d, Set.of("prefix", "chat", "titles", "actionbar", "sounds", "title-fade-in-ticks",
                "title-stay-ticks", "title-fade-out-ticks"), w);
        Settings.Display display = new Settings.Display(d.string("prefix", Settings.DEFAULT_PREFIX),
                d.bool("chat", true), d.bool("titles", true), d.bool("actionbar", true),
                d.bool("sounds", true), d.integer("title-fade-in-ticks", 10, 0, 72_000),
                d.integer("title-stay-ticks", 70, 0, 72_000), d.integer("title-fade-out-ticks", 20, 0, 72_000));

        YamlNode j = root.child("join");
        unknownKeys(j, Set.of("enabled", "delay-ticks"), w);
        Settings.Join join = new Settings.Join(j.bool("enabled", true), j.integer("delay-ticks", 40, 0, 72_000));

        YamlNode b = root.child("bossbar");
        unknownKeys(b, Set.of("enabled", "progress"), w);
        if ("phase".equals(b.get("progress"))) {
            w.add("bossbar.progress: phase is from 1.0-dev.4; it now means progression");
        }
        String progress = "phase".equals(b.get("progress")) ? "progression"
                : b.choice("progress", "progression", Settings.Bossbar.PROGRESS);
        Settings.Bossbar bossbar = new Settings.Bossbar(b.bool("enabled", true), progress);

        YamlNode fx = root.child("effects");
        unknownKeys(fx, Set.of("apply-interval-seconds"), w);
        int applyInterval = fx.integer("apply-interval-seconds", 5, 1, 3_600);

        YamlNode pd = root.child("player-defaults");
        unknownKeys(pd, Set.of("join-messages", "actionbar", "bossbar"), w);
        Settings.PlayerDefaults defaults = new Settings.PlayerDefaults(pd.bool("join-messages", true),
                pd.bool("actionbar", true), pd.bool("bossbar", true));

        return new Settings(debug, initial, evaluations, warningsEnabled, delay, autosave,
                Collections.unmodifiableMap(permissions), display, join, bossbar, applyInterval, defaults);
    }

    // --- balancing.yaml ------------------------------------------------------------------------

    private static final Set<String> TARGET_KEYS = Set.of("states", "balance-to-plenty", "blights-per-day", "worsen-weight", "tier-time");

    /**
     * {@code balancing.yaml} has two forms. With {@code states:} (or any other target) the owner says
     * what the world should feel like and the mod works out the chances. With the states at the top
     * level (every file up to 1.0-dev.8) the chances are used exactly as written.
     */
    private static boolean isTargets(YamlNode root) {
        for (String key : TARGET_KEYS) if (root.has(key)) return true;
        return false;
    }

    private static BalanceTargets targets(YamlNode root, List<String> warnings) {
        for (WorldState s : WorldState.values()) {
            if (root.has(s.id())) root.problem(s.id(), "belongs under states: (or remove states: and the other targets to write exact chances)");
        }
        for (Object key : root.raw().keySet()) {
            String k = String.valueOf(key);
            if (!TARGET_KEYS.contains(k) && !stateIdSet().contains(k)) warnings.add(k + " is not a known setting and is ignored");
        }
        YamlNode states = root.child("states");
        unknownKeys(states, stateIdSet(), warnings);
        Map<WorldState, BalanceTargets.StateTarget> targets = new EnumMap<>(WorldState.class);
        for (WorldState s : WorldState.values()) {
            if (!states.has(s.id())) {
                states.problem(s.id(), "is missing (every state needs average-duration and evaluation)");
                continue;
            }
            YamlNode node = states.child(s.id());
            for (String exact : List.of("change", "to", "tiers")) {
                if (node.has(exact)) node.problem(exact, "is worked out from the targets here; to write it yourself, use the exact form (see the README)");
            }
            unknownKeys(node, Set.of("average-duration", "evaluation", "memory", "change", "to", "tiers"), warnings);
            double average = node.duration("average-duration", -1);
            if (!node.has("average-duration")) node.problem("average-duration", "is required, for example average-duration: 1h 30m");
            else if (average >= 0 && average < 60) node.problem("average-duration", "must be at least 1m");
            Timing evaluation = node.timing("evaluation", MIN_EVALUATION_SECONDS);
            if (!node.has("evaluation")) node.problem("evaluation", "is required, for example evaluation: { min: 15m, typical: 20m, max: 25m }");
            if (evaluation == null) evaluation = new Timing(1_200, 1_200, 1_200);
            targets.put(s, new BalanceTargets.StateTarget(average, evaluation, node.decimal("memory", 2.5, 1, 20)));
        }
        double plenty = root.has("balance-to-plenty") ? root.chance("balance-to-plenty") : 0.4;
        double blights = root.decimal("blights-per-day", 0.5, 0, 1_000);

        YamlNode weights = root.child("worsen-weight");
        Map<WorldState, Double> worsen = new EnumMap<>(WorldState.class);
        List<String> famines = List.of("famine_1", "famine_2", "famine_3");
        for (Object key : weights.raw().keySet()) {
            String k = String.valueOf(key);
            if (!famines.contains(k)) weights.problem(k, "is not a famine (" + String.join(", ", famines) + ")");
        }
        for (String id : famines) worsen.put(WorldState.parse(id).orElseThrow(), weights.decimal(id, 1, 0, 1_000));

        YamlNode shares = root.child("tier-time");
        for (Object key : shares.raw().keySet()) {
            if (!Tier.IDS.contains(String.valueOf(key))) shares.problem(String.valueOf(key), "is not a tier (" + String.join(", ", Tier.IDS) + ")");
        }
        double[] tierTime = new double[Tier.COUNT];
        for (int i = 0; i < Tier.COUNT; i++) tierTime[i] = shares.decimal(Tier.IDS.get(i), 1, 0.01, 1_000);
        return new BalanceTargets(targets, plenty, blights, worsen, tierTime);
    }

    private static Balancing balancing(WorldState state, YamlNode root, List<String> warnings) {
        if (!root.has(state.id())) {
            root.problem(state.id(), "is missing (every state needs evaluation and change; or delete the file and restart for the default)");
            return Balancing.still(state);
        }
        YamlNode node = root.child(state.id());
        unknownKeys(node, Set.of("evaluation", "change", "to", "tiers"), warnings);

        Timing evaluation = node.timing("evaluation", MIN_EVALUATION_SECONDS);
        if (evaluation == null) {
            if (!node.has("evaluation")) node.problem("evaluation", "is required, for example evaluation: { min: 15m, typical: 20m, max: 25m }");
            evaluation = new Timing(1_200, 1_200, 1_200);
        }

        YamlNode change = node.child("change");
        unknownKeys(change, Set.of("start", "rise", "max"), warnings);
        double start = 0, rise = 0, max = 1;
        if (!node.has("change")) {
            node.problem("change", "is required, for example change: { start: 5%, rise: 1.5%, max: 20% }");
        } else {
            if (!change.has("start")) change.problem("start", "is required: the chance of change at the first evaluation, such as 5%");
            else start = Math.max(0, change.chance("start"));
            if (change.has("rise")) rise = Math.max(0, change.chance("rise"));
            if (change.has("max")) max = Math.max(0, change.chance("max"));
            if (start > max + EPSILON) change.problem("start", "is more than max (" + Units.describeChance(max) + ")");
        }

        Map<WorldState, Double> to = new EnumMap<>(WorldState.class);
        Set<WorldState> successors = state.successors();
        YamlNode toNode = node.child("to");
        if (!node.has("to")) {
            if (successors.size() == 1) to.put(successors.iterator().next(), 1.0);
            else node.problem("to", "is required: where a change goes, such as to: { " + shareExample(state) + " }");
        } else {
            double sum = 0;
            if (toNode.raw().isEmpty() && node.get("to") instanceof Map<?, ?>) {
                node.problem("to", "is empty: say where a change goes, such as to: { " + shareExample(state) + " }");
            }
            for (Object key : toNode.raw().keySet()) {
                String k = String.valueOf(key);
                WorldState target = WorldState.parse(k).orElse(null);
                if (target == null) {
                    toNode.problem(k, "is not a state (" + stateIds() + ")");
                    continue;
                }
                if (!state.canTransitionTo(target)) {
                    toNode.problem(k, "is not allowed: " + state.defaultName() + " can only change to " + successors(state));
                    continue;
                }
                double share = toNode.chance(k);
                if (share < 0) continue;
                to.put(target, share);
                sum += share;
            }
            if (Math.abs(sum - 1.0) > 0.0005 && !to.isEmpty()) {
                node.problem("to", "adds up to " + Units.describeChance(sum) + "; the shares must add up to 100%");
            }
        }

        Balancing result = new Balancing(evaluation, start, rise, max, to, tierAges(state, node, evaluation, warnings));
        if (result.never()) warnings.add(state.id() + ": the chance of change is always 0%, so "
                + state.defaultName() + " never changes on its own");
        return result;
    }

    /**
     * {@code tiers: { tier_2: 1h, tier_3: 2h 30m }}: the ages at which Balance or Plenty enters its
     * later tiers. Missing (a 1.0-dev.5 file): a warning, and one and two average waits.
     */
    private static Balancing.TierAges tierAges(WorldState state, YamlNode node, Timing evaluation, List<String> warnings) {
        if (!state.hasTiers()) {
            if (node.has("tiers")) {
                node.problem("tiers", "is not used: " + state.defaultName() + " has no tiers (only balance and plenty do). Remove it.");
            }
            return null;
        }
        Balancing.TierAges fallback = Balancing.TierAges.fallback(evaluation);
        if (!node.has("tiers")) {
            warnings.add(state.id() + ".tiers is missing, so " + state.defaultName() + " grows older after "
                    + Units.describeSeconds(fallback.tier2Seconds()) + " and " + Units.describeSeconds(fallback.tier3Seconds())
                    + ". Add tiers: { tier_2: <age>, tier_3: <age> } to give each tier its share of a visit.");
            return fallback;
        }
        if (!(node.get("tiers") instanceof Map<?, ?>)) {
            node.problem("tiers", "must be a mapping, such as tiers: { tier_2: 1h, tier_3: 2h 30m }");
            return fallback;
        }
        YamlNode tiers = node.child("tiers");
        for (Object key : tiers.raw().keySet()) {
            String k = String.valueOf(key);
            if (k.equals("tier_1")) tiers.problem(k, "is not needed: tier_1 always begins when the state begins");
            else if (!List.of("tier_2", "tier_3").contains(k)) tiers.problem(k, "is not a tier (tier_2, tier_3)");
        }
        double t2 = -1, t3 = -1;
        for (String id : List.of("tier_2", "tier_3")) {
            if (!tiers.has(id)) tiers.problem(id, "is required: the age at which " + state.defaultName() + " enters " + id + ", such as 1h");
        }
        if (tiers.has("tier_2")) t2 = tiers.duration("tier_2", -1);
        if (tiers.has("tier_3")) t3 = tiers.duration("tier_3", -1);
        if (t2 < 0 || t3 < 0) return fallback;
        if (t2 <= 0) {
            tiers.problem("tier_2", "must be longer than 0s");
            return fallback;
        }
        if (t3 <= t2) {
            tiers.problem("tier_3", "must be later than tier_2 (" + Units.describeSeconds(t2) + ")");
            return fallback;
        }
        return new Balancing.TierAges(t2, t3);
    }

    private static String shareExample(WorldState state) {
        List<String> parts = new ArrayList<>();
        for (WorldState t : state.successors()) parts.add(t.id() + ": " + 100 / state.successors().size() + "%");
        return String.join(", ", parts);
    }

    // --- states/<state>.yaml -------------------------------------------------------------------

    private static StateDefinition stateDefinition(WorldState state, YamlNode root, List<String> warnings) {
        unknownKeys(root, Set.of("name", "color", "tiers", "arrival", "join", "warning", "bossbar", "effects"), warnings);
        String name = root.string("name", state.defaultName());
        String color = root.string("color", "&f");

        List<Tier> tiers = StateDefinition.fallbackTiers(state, color);
        if (state.hasTiers()) {
            tiers = new ArrayList<>();
            YamlNode tiersNode = root.child("tiers");
            for (Object key : tiersNode.raw().keySet()) {
                if (!Tier.IDS.contains(String.valueOf(key))) {
                    tiersNode.problem(String.valueOf(key), "is not a tier: " + name + " has exactly tier_1, tier_2 and tier_3");
                }
            }
            for (int n = 1; n <= Tier.COUNT; n++) {
                String id = Tier.IDS.get(n - 1);
                YamlNode t = tiersNode.child(id);
                unknownKeys(t, Set.of("name", "color", "messages"), warnings);
                tiers.add(new Tier(n, t.string("name", Tier.DEFAULT_NAMES.get(n - 1)), t.string("color", color), variants(t, "messages")));
            }
        } else if (root.has("tiers")) {
            root.problem("tiers", "is not used: " + state.defaultName() + " has no tiers ("
                    + (state.isFamine() ? "a famine's progression is its severity, Famine I to III" : "Blight stands alone")
                    + "). Remove this section.");
        }

        List<MessageVariant> arrival = variants(root, "arrival");
        List<MessageVariant> join = variants(root, "join");

        YamlNode warning = root.child("warning");
        unknownKeys(warning, Set.of("messages", "sound", "toward"), warnings);
        List<MessageVariant> warningMessages = variants(warning, "messages");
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
        if (warningMessages.isEmpty() && toward.isEmpty()) {
            warnings.add("warning.messages is empty, so changes away from " + name + " come without a warning message");
        }

        YamlNode bb = root.child("bossbar");
        unknownKeys(bb, Set.of("text", "pending", "color", "overlay"), warnings);
        String bossbarText = bb.string("text", state.hasTiers() ? StateDefinition.DEFAULT_TIERED_BOSSBAR_TEXT : StateDefinition.DEFAULT_BOSSBAR_TEXT);

        return new StateDefinition(state, name, color, effects(root.child("effects"), warnings),
                bb.choice("color", "white", BOSSBAR_COLORS), bb.choice("overlay", "progress", BOSSBAR_OVERLAYS),
                bossbarText, bb.string("pending", ""), tiers, arrival, join, warningMessages, warningSound, toward);
    }

    private static Effects effects(YamlNode e, List<String> warnings) {
        unknownKeys(e, Set.of("exhaustion-multiplier", "hunger-drain-per-minute", "nutrition-multiplier",
                "saturation-multiplier", "regeneration-multiplier", "potion-effects"), warnings);
        List<Effects.PotionEffect> potions = new ArrayList<>();
        for (YamlNode pe : e.mappings("potion-effects")) {
            unknownKeys(pe, Set.of("effect", "amplifier", "show-particles", "show-icon"), warnings);
            String effectId = pe.string("effect", "").trim();
            if (effectId.isEmpty()) {
                pe.problem("effect", "is required (an effect id such as minecraft:hunger)");
                continue;
            }
            potions.add(new Effects.PotionEffect(effectId.toLowerCase(Locale.ROOT), pe.integer("amplifier", 0, 0, 255),
                    pe.bool("show-particles", false), pe.bool("show-icon", true)));
        }
        return new Effects(
                e.decimal("exhaustion-multiplier", 1.0, 0.0, 100.0),
                e.decimal("hunger-drain-per-minute", 0.0, 0.0, 1_000.0),
                e.decimal("nutrition-multiplier", 1.0, 0.0, 100.0),
                e.decimal("saturation-multiplier", 1.0, 0.0, 100.0),
                e.decimal("regeneration-multiplier", 1.0, 0.0, 100.0),
                List.copyOf(potions));
    }

    /** A single variant (text or mapping) or a list of them. */
    static List<MessageVariant> variants(YamlNode parent, String key) {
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
        List<String> w = prefixed(WEBHOOKS, warnings);
        unknownKeys(node, Set.of("enabled", "server-id", "timeout-seconds", "max-attempts", "retry-delay-seconds", "endpoints"), w);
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
            unknownKeys(e, Set.of("url", "token", "events"), w);
            for (String event : e.strings("events")) {
                String id = event.toLowerCase(Locale.ROOT);
                if (!WebhookSettings.EVENTS.contains(id)) {
                    w.add(e.at("events") + ": " + event + " is not an event (" + String.join(", ", WebhookSettings.EVENTS) + ")");
                }
                events.add(id);
            }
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

    // --- link.yaml -----------------------------------------------------------------------------

    private static LinkSettings link(YamlNode node, List<String> warnings) {
        List<String> w = prefixed(LINK, warnings);
        unknownKeys(node, Set.of("share", "api-url"), w);
        YamlNode share = node.child("share");
        unknownKeys(share, Set.of("timings", "drops", "creatures", "world"), w);
        URI address = LinkSettings.address(node.string("api-url", LinkSettings.DEFAULT_API_URL));
        if (address == null) {
            node.problem("api-url", "must be a web address that starts with https:// (the server's token is sent to it)");
            address = LinkSettings.DEFAULT.apiUrl();
        }
        return new LinkSettings(address, share.bool("timings", true), share.bool("drops", true), share.bool("creatures", true),
                share.bool("world", true));
    }

    // --- helpers -------------------------------------------------------------------------------

    private static Set<String> stateIdSet() {
        return new LinkedHashSet<>(WorldState.ids());
    }

    private static String stateIds() {
        return String.join(", ", stateIdSet());
    }

    private static String successors(WorldState s) {
        List<String> names = new ArrayList<>();
        for (WorldState t : s.successors()) names.add(t.id());
        return String.join(" or ", names);
    }
}
