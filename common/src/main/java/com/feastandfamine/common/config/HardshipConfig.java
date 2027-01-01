package com.feastandfamine.common.config;

import com.feastandfamine.common.state.WorldState;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the world's hardship makes possible: {@code hardship.yaml}, {@code advanced/blighted.yaml},
 * {@code advanced/scourges/*.yaml}, {@code loot.yaml} and {@code advanced/bounties.yaml}, read by {@link HardshipLoader}.
 * Immutable. {@link #OFF} is a world without any of it.
 */
public record HardshipConfig(Hardship hardship, Blighted blighted, Map<String, Champion> champions, Loot loot, Bounties bounties) {

    public static final HardshipConfig OFF =
            new HardshipConfig(Hardship.OFF, Blighted.OFF, Map.of(), Loot.OFF, Bounties.OFF);

    public Optional<Champion> champion(String id) {
        return Optional.ofNullable(champions.get(id));
    }

    /** The weapon with this id, whichever champion leaves it, or null. */
    public Weapon weapon(String id) {
        for (Champion c : champions.values()) for (Weapon w : c.weapons()) if (w.id().equals(id)) return w;
        return null;
    }

    /** The weapon an item is marked as, or null. */
    public Weapon marked(String marker) {
        return marker != null && marker.startsWith("weapon:") ? weapon(marker.substring("weapon:".length())) : null;
    }

    /** Every champion's weapons. */
    public List<String> weaponIds() {
        return champions.values().stream().flatMap(c -> c.weapons().stream()).map(Weapon::id).toList();
    }

    // --- hardship.yaml -------------------------------------------------------------------------

    /** @param worlds dimension ids in which anything dangerous may appear */
    public record Hardship(boolean enabled, Set<String> worlds, Map<WorldState, Rates> states, ChampionPlan champion, Hunt hunt, Night night,
                           Surge surge, Limits limits) {
        static final Hardship OFF = new Hardship(false, Set.of(), Map.of(), ChampionPlan.OFF, Hunt.OFF, new Night(false, 20), Surge.OFF, new Limits(10, 60));

        public Rates rates(WorldState state) {
            return enabled ? states.getOrDefault(state, Rates.NONE) : Rates.NONE;
        }
    }

    /**
     * How dangerous one state is.
     *
     * @param blighted    share of natural hostile spawns that become Blighted
     * @param illusioners share of natural hostile spawns on land replaced by an Illusioner
     */
    public record Rates(double blighted, double illusioners) {
        public static final Rates NONE = new Rates(0, 0);
    }

    public record Limits(int blightedPerPlayer, int blighted) {}

    /**
     * The champion a Blight can bring by itself.
     *
     * @param chance         that a Blight brings one
     * @param after          how long after the Blight begins it appears
     * @param warningSeconds how long before that everyone is told; also for those of a hunt
     * @param healthPerPlayer share of its health that each further player nearby adds
     */
    public record ChampionPlan(boolean enabled, double chance, Timing after, double warningSeconds, double healthPerPlayer,
                               MessageVariant ready) {
        static final ChampionPlan OFF = new ChampionPlan(false, 0, new Timing(240, 360, 540), 120, 0, MessageVariant.EMPTY);
    }

    /**
     * Defeated Blighted Creatures draw out more champions, one after the other.
     *
     * @param maxScourges    in one Blight, with the one that came by itself
     * @param kills          for the next one
     * @param killsPerPlayer more for each further player
     * @param stronger       share of its health that the second has more; the third twice that
     * @param weaponChance   multiplies a later one's chance to leave a weapon
     * @param moreLoot       additional items from the second; from the third twice that
     */
    public record Hunt(boolean enabled, int maxScourges, int kills, int killsPerPlayer, double stronger, double weaponChance, int moreLoot,
                       String bossbarText, String bossbarColor, MessageVariant start) {
        static final Hunt OFF = new Hunt(false, 1, 1, 0, 0, 1, 0, "", "red", MessageVariant.EMPTY);
    }

    /** Midnight for as long as a Blight lasts. */
    public record Night(boolean enabled, double transitionSeconds) {}

    /**
     * Blight Surges.
     *
     * @param quietSeconds how long a state must have lasted before its first surge
     * @param companions   share of natural hostile spawns that bring one more of their kind
     */
    public record Surge(boolean enabled, Set<WorldState> states, double quietSeconds, double chancePerMinute, Timing duration,
                        double cooldownSeconds, double blighted, double rareDrops, double bonusDrops,
                        double companions, String bossbarText, String bossbarColor,
                        MessageVariant start, MessageVariant end) {
        static final Surge OFF = new Surge(false, Set.of(), 0, 0, new Timing(60, 60, 60), 0, 1, 1, 1, 0,
                "", "red", MessageVariant.EMPTY, MessageVariant.EMPTY);
    }

    // --- blighted.yaml -------------------------------------------------------------------------

    /** What a Blighted Creature may additionally do. */
    public enum Trait { RAVENOUS, ASHEN, SWIFT, BULWARK }

    /**
     * @param name      formatted name; {@code {mob}} is the species
     * @param followRange blocks from which it notices and hunts players
     * @param bonusLoot how much more often a Blighted Creature gives a bonus drop
     */
    public record Blighted(boolean enabled, String name, double scale, boolean particles, double followRange, double bonusLoot,
                           Spoils spoils, SpecialFood food, Map<String, BlightedMob> mobs) {
        static final Blighted OFF = new Blighted(false, "{mob}", 1, false, 64, 1,
                new Spoils(false, Set.of(), 0, 0, 0, 0, MessageVariant.EMPTY), new SpecialFood(false, 0, 1, 0, null), Map.of());
    }

    /**
     * What defeating one gives its player.
     *
     * @param states       where; also where the special food is more than food
     * @param relief       seconds without hunger penalties
     * @param reliefAtMost to which more kills can extend it
     */
    public record Spoils(boolean enabled, Set<WorldState> states, int food, double saturation, double relief, double reliefAtMost,
                         MessageVariant message) {}

    /** A food some of them carry. {@code surge} multiplies the chance in a surge; {@code item} is null when it is off. */
    public record SpecialFood(boolean enabled, double chance, double surge, double relief, ItemSpec item) {
        public static final String MARKER = "food:special";
    }

    /** The multipliers of one species; {@code traits}: one of them is chosen (none when empty). */
    public record BlightedMob(double health, double damage, double speed, List<Trait> traits) {}

    // --- champions/<id>.yaml -------------------------------------------------------------------

    /** A champion's color: its boss bar's, and the nearest one an outline can have. */
    public enum Color {
        PINK("light_purple"), BLUE("blue"), RED("red"), GREEN("green"), YELLOW("yellow"), PURPLE("dark_purple"), WHITE("white");

        /** Minecraft's name of the chat color its outline has. */
        public final String glow;

        Color(String glow) { this.glow = glow; }

        public String bossbar() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    /**
     * @param damage        melee damage (attack damage attribute)
     * @param rangedDamage  what its projectiles deal
     * @param totems        how many Totems of Undying it uses up before it can die
     * @param abilities     always available
     * @param phases        ordered by {@code below}, highest first; the lowest reached one adds its abilities
     * @param equipment     by slot: {@code mainhand offhand head chest legs feet}
     * @param weapons       it leaves one of them at most
     */
    public record Champion(String id, boolean enabled, String name, String mob, Color color, double weight, double health,
                           double damage, double rangedDamage, double speed, double knockbackResistance, double scale,
                           double followRange, int totems, List<AbilityConfig> abilities, List<Phase> phases, Map<String, ItemSpec> equipment,
                           List<Weapon> weapons, Map<WorldState, Double> weaponChance,
                           double bossbarRange, MessageVariant arrival, MessageVariant defeat, MessageVariant leave) {

        /** That it leaves one of its weapons. */
        public double weaponChance(WorldState state) { return weapons.isEmpty() ? 0 : weaponChance.getOrDefault(state, 0.0); }
    }

    /** @param settings one value for each of the type's parameters */
    public record AbilityConfig(AbilityType type, Map<String, Object> settings) {
        public double number(String key) { return ((Number) settings.get(key)).doubleValue(); }
        public boolean flag(String key) { return (Boolean) settings.get(key); }
        public String text(String key) { return (String) settings.get(key); }
        /** A duration in ticks. */
        public int ticks(String key) { return (int) Math.round(number(key) * 20); }
    }

    /** @param below share of health at which the phase begins */
    public record Phase(double below, MessageVariant message, List<AbilityConfig> abilities) {}

    /**
     * A champion's unique item.
     *
     * @param weight    how often it is the one that is left, relative to the champion's others
     * @param locked    it takes no enchantments besides its own
     * @param merge     two of them in an anvil raise these enchantments by a level, up to the given one
     * @param lightning what a trident calls where it lands, or null
     */
    public record Weapon(String id, ItemSpec item, double weight, boolean locked, Map<String, Integer> merge, Lightning lightning) {
        /** What the item is marked with. */
        public static String marker(String id) { return "weapon:" + id; }
    }

    /**
     * @param cooldownSeconds between two strikes of the same player
     * @param creepers        blocks from which creepers notice whoever holds one that chains on (Channeling III)
     */
    public record Lightning(double cooldownSeconds, double creepers) {}

    // --- loot.yaml -----------------------------------------------------------------------------

    /**
     * @param rareDrops multiplier of the drops that are already rare in Minecraft, by state
     * @param bonus     chance per kill of one item from {@code pool}, by state
     */
    public record Loot(GoldenApples goldenApples, Map<WorldState, Double> rareDrops, Map<WorldState, Double> bonus,
                       List<PoolEntry> pool, ChampionLoot champion, Damping damping) {
        static final Loot OFF = new Loot(new GoldenApples(false, 0, Set.of()), Map.of(), Map.of(), List.of(),
                new ChampionLoot(0, List.of()), new Damping(false, 600, 25, 60));

        public double rareMultiplier(WorldState state) { return rareDrops.getOrDefault(state, 1.0); }
        public double bonusChance(WorldState state) { return bonus.getOrDefault(state, 0.0); }
    }

    public record GoldenApples(boolean enabled, double chance, Set<String> leaves) {}

    /** @param from the mildest hardship that can drop it */
    public record PoolEntry(double weight, WorldState from, ItemSpec item) {}

    /** What every defeated champion leaves behind, besides its weapon. */
    public record ChampionLoot(int rolls, List<PoolEntry> pool) {}

    /** Kills by one player in one area count fully up to {@code full}, then ever less, and not at all from {@code none}. */
    public record Damping(boolean enabled, double windowSeconds, int full, int none) {}

    // --- bounties.yaml -------------------------------------------------------------------------

    public enum Objective {
        KILL_BLIGHTED, KILL_DIFFERENT_TRAITS, KILL_SCOURGES, KILL_DIFFERENT_SCOURGES, SURGE_KILLS, KILL_IN_DIFFERENT_SURGES, SURVIVE_BLIGHT;

        /** Counts different things instead of kills. */
        public boolean different() { return this == KILL_DIFFERENT_TRAITS || this == KILL_DIFFERENT_SCOURGES || this == KILL_IN_DIFFERENT_SURGES; }
    }

    /** @param rotation how many of the rotating ones are drawn for each Blight */
    public record Bounties(boolean enabled, int rotation, Map<String, Bounty> bounties, MessageVariant completed, MessageVariant drawn) {
        static final Bounties OFF = new Bounties(false, 0, Map.of(), MessageVariant.EMPTY, MessageVariant.EMPTY);
    }

    /**
     * @param rotates   only there in the Blights it is drawn for, and can be completed in each of them
     * @param deathless dying loses the progress
     * @param champion  only this champion counts, or "" for any
     * @param order     only the champion that came as this one in its Blight counts, or 0 for any
     * @param states   the states in which progress counts
     */
    public record Bounty(String id, String name, String description, Objective objective, boolean rotates, boolean deathless, int count,
                         String champion, int order, Set<WorldState> states, List<ItemSpec> rewards) {}
}
