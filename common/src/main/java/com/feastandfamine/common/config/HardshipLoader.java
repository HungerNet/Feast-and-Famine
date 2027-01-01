package com.feastandfamine.common.config;

import com.feastandfamine.common.config.HardshipConfig.AbilityConfig;
import com.feastandfamine.common.config.HardshipConfig.ChampionPlan;
import com.feastandfamine.common.config.HardshipConfig.Blighted;
import com.feastandfamine.common.config.HardshipConfig.BlightedMob;
import com.feastandfamine.common.config.HardshipConfig.Bounties;
import com.feastandfamine.common.config.HardshipConfig.Bounty;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.ChampionLoot;
import com.feastandfamine.common.config.HardshipConfig.Color;
import com.feastandfamine.common.config.HardshipConfig.Damping;
import com.feastandfamine.common.config.HardshipConfig.GoldenApples;
import com.feastandfamine.common.config.HardshipConfig.Hardship;
import com.feastandfamine.common.config.HardshipConfig.Limits;
import com.feastandfamine.common.config.HardshipConfig.Loot;
import com.feastandfamine.common.config.HardshipConfig.Night;
import com.feastandfamine.common.config.HardshipConfig.Objective;
import com.feastandfamine.common.config.HardshipConfig.Phase;
import com.feastandfamine.common.config.HardshipConfig.PoolEntry;
import com.feastandfamine.common.config.HardshipConfig.Rates;
import com.feastandfamine.common.config.HardshipConfig.Surge;
import com.feastandfamine.common.config.HardshipConfig.Trait;
import com.feastandfamine.common.config.HardshipConfig.Lightning;
import com.feastandfamine.common.config.HardshipConfig.Weapon;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the hardship files. Each file stands alone: one with a problem leaves only its own feature
 * (for a champion's file, that champion) out of the result. Whether problems refuse the whole
 * folder (a reload) or are just reported (startup) is up to {@link ConfigLoader}.
 */
final class HardshipLoader {

    static final String HARDSHIP = "hardship.yaml";
    static final String BLIGHTED = ConfigFolder.ADVANCED + "blighted.yaml";
    static final String LOOT = "loot.yaml";
    static final String BOUNTIES = ConfigFolder.ADVANCED + "bounties.yaml";
    static final String CHAMPIONS = ConfigFolder.ADVANCED + "scourges/";
    static final List<String> FILES = List.of(HARDSHIP, BLIGHTED, LOOT, BOUNTIES);
    /** The champions that come with the mod. */
    static final List<String> SHIPPED_CHAMPIONS =
            List.of("starved", "withered_archer", "hollow", "drowned_king", "barren_gale", "mirage");

    static final Pattern CHAMPION_ID = Pattern.compile("[a-z0-9_]{1,40}");
    private static final Pattern RANGE = Pattern.compile("\\s*(\\d{1,4})\\s*(?:-\\s*(\\d{1,4})\\s*)?");
    /** The states in which there is hardship. */
    static final List<WorldState> STATES = List.of(WorldState.FAMINE_1, WorldState.FAMINE_2, WorldState.FAMINE_3, WorldState.BLIGHT);
    private static final List<String> SLOTS = List.of("mainhand", "offhand", "head", "chest", "legs", "feet");

    private final Function<String, Map<?, ?>> source;
    private final List<String> warnings;
    private final List<String> problems;

    private HardshipLoader(Function<String, Map<?, ?>> source, List<String> warnings, List<String> problems) {
        this.source = source;
        this.warnings = warnings;
        this.problems = problems;
    }

    /**
     * @param source        the mapping in a file; empty: the feature is off
     * @param championFiles names of the files in {@code champions/}, with the folder
     */
    static HardshipConfig load(Function<String, Map<?, ?>> source, List<String> championFiles, List<String> warnings, List<String> problems) {
        HardshipLoader loader = new HardshipLoader(source, warnings, problems);
        Map<String, Champion> champions = new LinkedHashMap<>();
        Map<String, String> weapons = new LinkedHashMap<>();
        for (String file : championFiles) {
            Champion c = loader.read(file, null, (node, w) -> champion(championId(file), node, w));
            if (c == null) continue;
            for (Weapon weapon : c.weapons()) {
                String other = weapons.putIfAbsent(weapon.id(), file);
                if (other != null) problems.add(file + ": weapons." + weapon.id() + " is also in " + other + "; every weapon needs its own id");
            }
            champions.put(c.id(), c);
        }
        Map<String, Champion> all = Collections.unmodifiableMap(champions);
        return new HardshipConfig(loader.read(HARDSHIP, Hardship.OFF, HardshipLoader::hardship),
                loader.read(BLIGHTED, Blighted.OFF, HardshipLoader::blighted), all,
                loader.read(LOOT, Loot.OFF, HardshipLoader::loot),
                loader.read(BOUNTIES, Bounties.OFF, (node, w) -> bounties(node, w, all.keySet())));
    }

    static String championId(String file) {
        return file.substring(CHAMPIONS.length(), file.length() - ".yaml".length());
    }

    private <T> T read(String file, T off, BiFunction<YamlNode, List<String>, T> reader) {
        Map<?, ?> doc = source.apply(file);
        if (doc == null || doc.isEmpty()) return off;
        List<String> found = new ArrayList<>();
        T value = reader.apply(new YamlNode(doc, "", found), ConfigLoader.prefixed(file, warnings));
        if (found.isEmpty()) return value;
        for (String p : found) problems.add(file + ": " + p);
        return off;
    }

    // --- hardship.yaml -------------------------------------------------------------------------

    private static Hardship hardship(YamlNode root, List<String> w) {
        ConfigLoader.unknownKeys(root, Set.of("enabled", "worlds", "states", "scourge", "hunt", "night", "surge", "limits"), w);
        Map<WorldState, Rates> states = new EnumMap<>(WorldState.class);
        YamlNode statesNode = root.child("states");
        for (WorldState s : hardshipStates(statesNode)) {
            YamlNode n = statesNode.child(s.id());
            ConfigLoader.unknownKeys(n, Set.of("blighted", "illusioners"), w);
            states.put(s, new Rates(share(n, "blighted", 0), share(n, "illusioners", 0)));
        }
        YamlNode l = root.child("limits");
        ConfigLoader.unknownKeys(l, Set.of("blighted-per-player", "blighted"), w);
        Set<String> worlds = root.has("worlds") ? ids(root, "worlds") : Set.of("minecraft:overworld");
        ChampionPlan champion = championPlan(root.child("scourge"), w);
        return new Hardship(root.bool("enabled", true), worlds, states, champion, hunt(root, champion.chance() > 0, w),
                night(root.child("night"), w), surge(root.child("surge"), w),
                new Limits(l.integer("blighted-per-player", 10, 0, 1_000), l.integer("blighted", 60, 0, 10_000)));
    }

    /**
     * A section that older files do not have: what it leaves out is as in the file that comes with the mod,
     * so that the two cannot differ.
     */
    private static YamlNode section(YamlNode root, String file, String key) {
        Map<Object, Object> all = new LinkedHashMap<>();
        if (shipped(file).get(key) instanceof Map<?, ?> m) all.putAll(m);
        all.putAll(root.child(key).raw());
        return root.nested(all, key);
    }

    private static Map<?, ?> shipped(String file) {
        return SHIPPED.computeIfAbsent(file, f -> {
            try {
                return (Map<?, ?>) new org.yaml.snakeyaml.Yaml().load(ConfigFolder.shipped(f));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static final Map<String, Map<?, ?>> SHIPPED = new java.util.concurrent.ConcurrentHashMap<>();

    /** @param wanted whether a Blight brings champions at all: who turned that off did not ask for a hunt either */
    private static HardshipConfig.Hunt hunt(YamlNode root, boolean wanted, List<String> w) {
        YamlNode n = section(root, HARDSHIP, "hunt"), b = n.child("bossbar");
        ConfigLoader.unknownKeys(n, Set.of("enabled", "max-scourges", "kills", "kills-per-player", "stronger", "weapon-chance", "more-loot", "bossbar", "start"), w);
        ConfigLoader.unknownKeys(b, Set.of("text", "color"), w);
        return new HardshipConfig.Hunt(root.child("hunt").has("enabled") ? n.bool("enabled", true) : wanted, n.integer("max-scourges", 3, 1, 100),
                n.integer("kills", 12, 1, 100_000), n.integer("kills-per-player", 6, 0, 10_000), share(n, "stronger", 0.25),
                share(n, "weapon-chance", 0.5), n.integer("more-loot", 2, 0, 64), b.string("text", ""), b.choice("color", "red", ConfigLoader.BOSSBAR_COLORS),
                message(n, "start"));
    }

    private static ChampionPlan championPlan(YamlNode n, List<String> w) {
        ConfigLoader.unknownKeys(n, Set.of("enabled", "chance", "appears-after", "warning", "health-per-player", "ready"), w);
        if (n.raw().isEmpty()) return ChampionPlan.OFF;
        Timing after = n.timing("appears-after", 0);
        if (after == null) after = ChampionPlan.OFF.after();
        return new ChampionPlan(n.bool("enabled", true), share(n, "chance", 0.75), after, n.duration("warning", 120), share(n, "health-per-player", 0.7),
                message(n, "ready"));
    }

    private static Night night(YamlNode n, List<String> w) {
        ConfigLoader.unknownKeys(n, Set.of("enabled", "transition"), w);
        return new Night(n.bool("enabled", !n.raw().isEmpty()), n.duration("transition", 20));
    }

    private static Surge surge(YamlNode n, List<String> w) {
        ConfigLoader.unknownKeys(n, Set.of("enabled", "states", "quiet-start", "chance-per-minute", "duration", "cooldown", "multipliers",
                "companions", "bossbar", "start", "end"), w);
        if (n.raw().isEmpty()) return Surge.OFF;
        Set<WorldState> states = states(n, "states", Set.of(WorldState.BLIGHT));
        Timing duration = n.timing("duration", 30);
        if (duration == null) duration = new Timing(360, 480, 600);
        YamlNode m = n.child("multipliers");
        ConfigLoader.unknownKeys(m, Set.of("blighted", "rare-drops", "bonus-drops"), w);
        YamlNode b = n.child("bossbar");
        ConfigLoader.unknownKeys(b, Set.of("text", "color"), w);
        return new Surge(n.bool("enabled", true), states, n.duration("quiet-start", 300), share(n, "chance-per-minute", 0.06), duration,
                n.duration("cooldown", 1_200), m.decimal("blighted", 1, 0, 100), 
                m.decimal("rare-drops", 1, 0, 100), m.decimal("bonus-drops", 1, 0, 100),
                share(n, "companions", 0), b.string("text", "&4Blight Surge"),
                b.choice("color", "red", ConfigLoader.BOSSBAR_COLORS), message(n, "start"), message(n, "end"));
    }

    // --- blighted.yaml -------------------------------------------------------------------------

    private static Blighted blighted(YamlNode root, List<String> w) {
        ConfigLoader.unknownKeys(root, Set.of("enabled", "name", "scale", "particles", "follow-range", "bonus-loot", "strength", "traits", "spoils", "special-food", "mobs"), w);
        YamlNode s = root.child("strength");
        ConfigLoader.unknownKeys(s, Set.of("health", "damage", "speed"), w);
        BlightedMob base = new BlightedMob(s.decimal("health", 2, 0.1, 100), s.decimal("damage", 1.4, 0, 100),
                s.decimal("speed", 1.1, 0.1, 5), traits(root, List.of(Trait.values())));
        Map<String, BlightedMob> mobs = new LinkedHashMap<>();
        YamlNode mobsNode = root.child("mobs");
        for (Object key : mobsNode.raw().keySet()) {
            String id = String.valueOf(key);
            YamlNode n = mobsNode.child(id);
            ConfigLoader.unknownKeys(n, Set.of("health", "damage", "speed", "traits"), w);
            mobs.put(id(id), new BlightedMob(n.decimal("health", base.health(), 0.1, 100), n.decimal("damage", base.damage(), 0, 100),
                    n.decimal("speed", base.speed(), 0.1, 5), traits(n, base.traits())));
        }
        return new Blighted(root.bool("enabled", true), root.string("name", "&4Blighted {mob}"), root.decimal("scale", 1.1, 0.1, 5),
                root.bool("particles", true), root.decimal("follow-range", 64, 1, 128), root.decimal("bonus-loot", 4, 0, 1_000),
                spoils(root, w), specialFood(root, w), Collections.unmodifiableMap(mobs));
    }

    private static HardshipConfig.Spoils spoils(YamlNode root, List<String> w) {
        YamlNode n = section(root, BLIGHTED, "spoils");
        ConfigLoader.unknownKeys(n, Set.of("enabled", "states", "food", "saturation", "relief", "relief-at-most", "message"), w);
        return new HardshipConfig.Spoils(n.bool("enabled", true), states(n, "states", Set.of(WorldState.BLIGHT)), n.integer("food", 2, 0, 20),
                n.decimal("saturation", 2, 0, 20), n.duration("relief", 60), n.duration("relief-at-most", 300), message(n, "message"));
    }

    private static HardshipConfig.SpecialFood specialFood(YamlNode root, List<String> w) {
        YamlNode n = section(root, BLIGHTED, "special-food");
        ConfigLoader.unknownKeys(n, Set.of("enabled", "chance", "surge-multiplier", "relief", "item"), w);
        return new HardshipConfig.SpecialFood(n.bool("enabled", true), share(n, "chance", 0.12), n.decimal("surge-multiplier", 2, 0, 100),
                n.duration("relief", 180), item(n.child("item"), w, Set.of(), HardshipConfig.SpecialFood.MARKER));
    }

    private static List<Trait> traits(YamlNode node, List<Trait> fallback) {
        if (!node.has("traits")) return fallback;
        List<Trait> out = new ArrayList<>();
        for (String t : node.strings("traits")) {
            Trait trait = parse(Trait.class, t);
            if (trait == null) node.problem("traits", "contains " + t + ", which is not a trait (" + names(Trait.class) + ")");
            else out.add(trait);
        }
        return List.copyOf(out);
    }

    // --- champions/<id>.yaml -------------------------------------------------------------------

    private static Champion champion(String id, YamlNode root, List<String> w) {
        ConfigLoader.unknownKeys(root, Set.of("enabled", "name", "mob", "color", "weight", "health", "damage", "ranged-damage", "speed",
                "knockback-resistance", "scale", "follow-range", "totems", "abilities", "phases", "equipment", "weapons", "weapon-chance", "bossbar", "arrival", "defeat", "leave"), w);
        if (!root.has("mob")) root.problem("mob", "is required, for example mob: \"minecraft:zombie\"");
        if (!root.has("health")) root.problem("health", "is required, for example health: 80");
        Color color = parse(Color.class, root.choice("color", "red", ConfigLoader.BOSSBAR_COLORS));
        double damage = root.decimal("damage", 6, 0, 1_000);

        List<Phase> phases = new ArrayList<>();
        for (YamlNode p : root.mappings("phases")) {
            ConfigLoader.unknownKeys(p, Set.of("below", "message", "abilities"), w);
            phases.add(new Phase(share(p, "below", 1), message(p, "message"), abilities(p.child("abilities"))));
        }
        for (int i = 1; i < phases.size(); i++) {
            if (phases.get(i).below() >= phases.get(i - 1).below()) root.problem("phases", "must be ordered from the highest below: to the lowest");
        }

        Map<String, ItemSpec> equipment = new LinkedHashMap<>();
        YamlNode e = root.child("equipment");
        for (Object key : e.raw().keySet()) {
            String slot = String.valueOf(key);
            if (!SLOTS.contains(slot)) {
                e.problem(slot, "is not a slot (" + String.join(", ", SLOTS) + ")");
                continue;
            }
            equipment.put(slot, e.get(slot) instanceof Map<?, ?> ? item(e.child(slot), w, Set.of(), "")
                    : plain(id(e.string(slot, "minecraft:air"))));
        }

        List<Weapon> weapons = new ArrayList<>();
        YamlNode ws = root.child("weapons");
        for (Object key : ws.raw().keySet()) weapons.add(weapon(ws, String.valueOf(key), w));
        YamlNode b = root.child("bossbar");
        ConfigLoader.unknownKeys(b, Set.of("range"), w);
        return new Champion(id, root.bool("enabled", true), root.string("name", id), id(root.string("mob", "minecraft:zombie")), color,
                root.decimal("weight", 1, 0, 1_000), root.decimal("health", 80, 1, 1_024), damage, root.decimal("ranged-damage", damage, 0, 1_000),
                root.decimal("speed", 1, 0.1, 5), root.decimal("knockback-resistance", 0.5, 0, 1), root.decimal("scale", 1, 0.1, 5),
                root.decimal("follow-range", 64, 1, 128), root.integer("totems", 1, 0, 100), abilities(root.child("abilities")), List.copyOf(phases), Collections.unmodifiableMap(equipment),
                List.copyOf(weapons), chances(root, "weapon-chance"),
                b.decimal("range", 64, 0, 256),
                message(root, "arrival"), message(root, "defeat"), message(root, "leave"));
    }

    private static Weapon weapon(YamlNode weapons, String id, List<String> w) {
        if (!CHAMPION_ID.matcher(id).matches()) weapons.problem(id, "must only have lowercase letters, digits and _");
        YamlNode n = weapons.child(id);
        ItemSpec item = item(n, w, Set.of("weight", "locked", "merge", "lightning"), Weapon.marker(id));
        Lightning lightning = null;
        if (n.has("lightning")) {
            YamlNode l = n.child("lightning");
            ConfigLoader.unknownKeys(l, Set.of("cooldown", "creepers"), w);
            lightning = new Lightning(l.duration("cooldown", 3.0), l.decimal("creepers", 32, 0, 64));
            if (!item.id().equals("minecraft:trident")) n.problem("lightning", "only works on a minecraft:trident");
        }
        return new Weapon(id, item, n.decimal("weight", 1, 0, 1_000), n.bool("locked", false), levels(n.child("merge")), lightning);
    }

    private static List<AbilityConfig> abilities(YamlNode node) {
        List<AbilityConfig> out = new ArrayList<>();
        for (Object key : node.raw().keySet()) {
            String id = String.valueOf(key);
            AbilityType type = AbilityType.parse(id).orElse(null);
            if (type == null) {
                node.problem(id, "is not an ability (" + String.join(", ", AbilityType.ids()) + ")");
                continue;
            }
            YamlNode n = node.child(id);
            for (Object k : n.raw().keySet()) {
                if (!type.params().containsKey(String.valueOf(k))) {
                    n.problem(String.valueOf(k), "is not a setting of " + type.id() + " (" + String.join(", ", type.params().keySet()) + ")");
                }
            }
            Map<String, Object> settings = new LinkedHashMap<>();
            for (AbilityType.Param p : type.params().values()) {
                if (p.fallback() == null && !n.has(p.key())) {
                    n.problem(p.key(), "is required");
                    continue;
                }
                settings.put(p.key(), switch (p.kind()) {
                    case NUMBER -> n.decimal(p.key(), (Double) p.fallback(), p.min(), p.max());
                    case DURATION -> n.duration(p.key(), (Double) p.fallback());
                    case CHANCE -> share(n, p.key(), (Double) p.fallback());
                    case FLAG -> n.bool(p.key(), (Boolean) p.fallback());
                    case TEXT -> id(n.string(p.key(), String.valueOf(p.fallback())));
                });
            }
            out.add(new AbilityConfig(type, Collections.unmodifiableMap(settings)));
        }
        return List.copyOf(out);
    }

    // --- loot.yaml -----------------------------------------------------------------------------

    private static Loot loot(YamlNode root, List<String> w) {
        ConfigLoader.unknownKeys(root, Set.of("golden-apples", "rare-drops", "bonus-drops", "scourge-loot", "farm-damping"), w);
        YamlNode g = root.child("golden-apples");
        ConfigLoader.unknownKeys(g, Set.of("enabled", "chance", "leaves"), w);
        GoldenApples apples = new GoldenApples(g.bool("enabled", root.has("golden-apples")), share(g, "chance", 0.1),
                g.has("leaves") ? ids(g, "leaves") : Set.of("minecraft:oak_leaves", "minecraft:dark_oak_leaves"));

        YamlNode r = root.child("rare-drops");
        ConfigLoader.unknownKeys(r, rareKeys(), w);
        Map<WorldState, Double> rare = new EnumMap<>(WorldState.class);
        if (r.bool("enabled", true)) {
            for (WorldState s : hardshipStates(r)) rare.put(s, r.decimal(s.id(), 1, 1, 100));
        }
        YamlNode b = root.child("bonus-drops");
        ConfigLoader.unknownKeys(b, Set.of("enabled", "chance", "pool"), w);
        Map<WorldState, Double> bonus = b.bool("enabled", true) && b.has("chance") ? chances(b, "chance") : Map.of();

        YamlNode c = root.child("scourge-loot");
        ConfigLoader.unknownKeys(c, Set.of("rolls", "pool"), w);
        YamlNode d = root.child("farm-damping");
        ConfigLoader.unknownKeys(d, Set.of("enabled", "window", "full-value-kills", "no-value-kills"), w);
        int full = d.integer("full-value-kills", 25, 0, 100_000), none = d.integer("no-value-kills", 60, 1, 100_000);
        if (none <= full) d.problem("no-value-kills", "must be more than full-value-kills (" + full + ")");
        return new Loot(apples, rare, bonus, pool(b, w), new ChampionLoot(c.integer("rolls", 2, 0, 64), pool(c, w)),
                new Damping(d.bool("enabled", true), d.duration("window", 600), full, none));
    }

    private static List<PoolEntry> pool(YamlNode parent, List<String> w) {
        List<PoolEntry> out = new ArrayList<>();
        for (YamlNode n : parent.mappings("pool")) {
            WorldState from = WorldState.FAMINE_1;
            if (n.has("from")) {
                from = WorldState.parse(n.string("from", "")).orElse(null);
                if (from == null || !STATES.contains(from)) {
                    n.problem("from", "must be one of " + stateNames());
                    from = WorldState.FAMINE_1;
                }
            }
            out.add(new PoolEntry(n.decimal("weight", 1, 0, 1_000_000), from, item(n, w, Set.of("weight", "from"), "")));
        }
        return List.copyOf(out);
    }

    // --- bounties.yaml -------------------------------------------------------------------------

    private static Bounties bounties(YamlNode root, List<String> w, Set<String> champions) {
        ConfigLoader.unknownKeys(root, Set.of("enabled", "completed", "rotation", "drawn", "bounties"), w);
        Map<String, Bounty> out = new LinkedHashMap<>();
        YamlNode list = root.child("bounties");
        for (Object key : list.raw().keySet()) {
            String id = String.valueOf(key);
            YamlNode n = list.child(id);
            if (!CHAMPION_ID.matcher(id).matches()) list.problem(id, "may only use lowercase letters, digits and _");
            ConfigLoader.unknownKeys(n, Set.of("enabled", "name", "description", "objective", "rotates", "deathless", "count", "scourge", "order", "states", "rewards"), w);
            if (!n.bool("enabled", true)) continue;
            Objective objective = null;
            if (n.has("objective")) objective = parse(Objective.class, n.string("objective", ""));
            if (objective == null) {
                n.problem("objective", "must be one of " + names(Objective.class));
                continue;
            }
            String champion = n.string("scourge", "");
            if (!champion.isEmpty() && !champions.contains(champion)) {
                w.add(n.at("scourge") + ": there is no Scourge " + champion + ", so this bounty cannot be completed");
            }
            List<ItemSpec> rewards = new ArrayList<>();
            for (YamlNode r : n.mappings("rewards")) rewards.add(item(r, w, Set.of(), ""));
            out.put(id, new Bounty(id, n.string("name", id), n.string("description", ""), objective, n.bool("rotates", false), n.bool("deathless", false),
                    n.integer("count", 1, 1, 100_000), champion, n.integer("order", 0, 0, 100), states(n, "states", new LinkedHashSet<>(STATES)), List.copyOf(rewards)));
        }
        YamlNode drawn = root.has("drawn") ? root : new YamlNode(shipped(BOUNTIES), "", new ArrayList<>());
        return new Bounties(root.bool("enabled", true), root.integer("rotation", 3, 0, 1_000), Collections.unmodifiableMap(out), message(root, "completed"),
                message(drawn, "drawn"));
    }

    // --- shared --------------------------------------------------------------------------------

    private static final Set<String> ITEM_KEYS =
            Set.of("item", "count", "name", "lore", "enchantments", "enchant-with-levels", "worn", "reach");

    private static ItemSpec item(YamlNode n, List<String> w, Set<String> otherKeys, String marker) {
        Set<String> known = new LinkedHashSet<>(ITEM_KEYS);
        known.addAll(otherKeys);
        ConfigLoader.unknownKeys(n, known, w);
        if (!n.has("item")) n.problem("item", "is required, for example item: \"minecraft:diamond\"");
        int[] count = range(n, "count", 1, 64 * 36);
        int[] levels = range(n, "enchant-with-levels", 0, 100);
        return new ItemSpec(id(n.string("item", "minecraft:air")), count[0], count[1], n.string("name", ""), n.strings("lore"),
                levels(n.child("enchantments")), levels[0], levels[1], n.bool("worn", false), n.decimal("reach", 0, 0, 16), marker);
    }

    /** Levels by enchantment. Minecraft has names for them up to X. */
    private static Map<String, Integer> levels(YamlNode e) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Object key : e.raw().keySet()) out.put(id(String.valueOf(key)), e.integer(String.valueOf(key), 1, 1, 10));
        return Collections.unmodifiableMap(out);
    }

    private static ItemSpec plain(String id) {
        return new ItemSpec(id, 1, 1, "", List.of(), Map.of(), 0, 0, false, 0, "");
    }

    /** {@code 3} or {@code "2-5"}. */
    private static int[] range(YamlNode n, String key, int fallback, int max) {
        if (!n.has(key)) return new int[] {fallback, fallback};
        Matcher m = RANGE.matcher(String.valueOf(n.get(key)));
        if (m.matches()) {
            int from = Integer.parseInt(m.group(1)), to = m.group(2) == null ? from : Integer.parseInt(m.group(2));
            if (from >= 1 && from <= to && to <= max) return new int[] {from, to};
        }
        n.problem(key, "must be a whole number or a range such as 2-5, from 1 to " + max + " (got " + n.get(key) + ")");
        return new int[] {fallback, fallback};
    }

    /** A percentage; {@code fallback} when absent or wrong. */
    private static double share(YamlNode n, String key, double fallback) {
        if (!n.has(key)) return fallback;
        double p = n.chance(key);
        return p < 0 ? fallback : p;
    }

    /** One percentage for every hardship state, or a mapping by state. */
    private static Map<WorldState, Double> chances(YamlNode n, String key) {
        Map<WorldState, Double> out = new EnumMap<>(WorldState.class);
        if (n.get(key) instanceof Map<?, ?>) {
            YamlNode c = n.child(key);
            for (WorldState s : hardshipStates(c)) out.put(s, share(c, s.id(), 0));
        } else {
            double p = share(n, key, 0);
            for (WorldState s : STATES) out.put(s, p);
        }
        return out;
    }

    /** The states that are keys of {@code node}; others are reported ({@code enabled} is not a state). */
    private static List<WorldState> hardshipStates(YamlNode node) {
        List<WorldState> out = new ArrayList<>();
        for (Object key : node.raw().keySet()) {
            String k = String.valueOf(key);
            if (k.equals("enabled")) continue;
            WorldState s = WorldState.parse(k).orElse(null);
            if (s == null || !STATES.contains(s)) node.problem(k, "is not a state of hardship (" + stateNames() + ")");
            else out.add(s);
        }
        return out;
    }

    private static Set<WorldState> states(YamlNode n, String key, Set<WorldState> fallback) {
        if (!n.has(key)) return fallback;
        Set<WorldState> out = EnumSet.noneOf(WorldState.class);
        for (String text : n.strings(key)) {
            WorldState s = WorldState.parse(text).orElse(null);
            if (s == null || !STATES.contains(s)) n.problem(key, "contains " + text + ", which is not a state of hardship (" + stateNames() + ")");
            else out.add(s);
        }
        return Collections.unmodifiableSet(out);
    }

    private static Set<String> ids(YamlNode n, String key) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : n.strings(key)) out.add(id(s));
        return Collections.unmodifiableSet(out);
    }

    private static MessageVariant message(YamlNode n, String key) {
        List<MessageVariant> variants = ConfigLoader.variants(n, key);
        return variants.isEmpty() ? MessageVariant.EMPTY : variants.get(0);
    }

    /** With {@code minecraft:} when no namespace is written. */
    private static String id(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        return t.indexOf(':') < 0 ? "minecraft:" + t : t;
    }

    private static Set<String> rareKeys() {
        Set<String> out = new LinkedHashSet<>(List.of("enabled"));
        // Other states are reported as problems, not as unknown settings.
        for (WorldState s : WorldState.values()) out.add(s.id());
        return out;
    }

    private static String stateNames() {
        return String.join(", ", STATES.stream().map(WorldState::id).toList());
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String text) {
        for (E e : type.getEnumConstants()) if (e.name().equalsIgnoreCase(text.trim().replace('-', '_'))) return e;
        return null;
    }

    private static <E extends Enum<E>> String names(Class<E> type) {
        List<String> out = new ArrayList<>();
        for (E e : type.getEnumConstants()) out.add(e.name().toLowerCase(Locale.ROOT));
        return String.join(", ", out);
    }
}
