package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Blighted;
import com.feastandfamine.common.config.HardshipConfig.BlightedMob;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.Trait;
import com.feastandfamine.common.config.ItemSpec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Decides what becomes of a natural hostile spawn. New mobs only ever take the place of natural ones,
 * so light, peaceful mode, game rules and region protection keep working. Safe on any thread.
 */
public final class SpawnDirector {

    /** A hostile mob is about to appear by itself. */
    public record Spawn(String mob, String world, double x, double y, double z, boolean inWater) {}

    /**
     * What becomes of it.
     *
     * @param mob      another species takes its place; null: it stays what it is
     * @param profile  how it differs from its species; null: not at all
     * @param near     the player this one is counted for
     * @param extra    one more ordinary mob of the original species comes along
     */
    public record Decision(String mob, MobProfile profile, UUID near, boolean extra) {
        static final Decision KEEP = new Decision(null, null, null, false);
        public boolean keep() { return mob == null && profile == null && !extra; }
    }

    static final String ILLUSIONER = "minecraft:illusioner";
    private static final double SPAWN_RANGE = 128;
    /** Minecraft allows no more. */
    static final double MOST_HEALTH = 1_024;
    /** Ticks slower than this: no additional mobs. */
    private static final double BUSY_MILLIS = 45;

    private final Supplier<HardshipView> view;
    private final Supplier<RandomGenerator> random;
    private final Roster roster;
    private final Players players;
    private final HardshipPlatform platform;

    SpawnDirector(Supplier<HardshipView> view, Supplier<RandomGenerator> random, Roster roster, Players players,
                  HardshipPlatform platform) {
        this.view = view;
        this.random = random;
        this.roster = roster;
        this.players = players;
        this.platform = platform;
    }

    public Decision decide(Spawn spawn) {
        HardshipView v = view.get();
        if (!v.dangerous() || !v.config().hardship().worlds().contains(spawn.world())) return Decision.KEEP;
        RandomGenerator r = random.get();

        if (!spawn.inWater() && r.nextDouble() < v.rates().illusioners() && !spawn.mob().equals(ILLUSIONER)) {
            return new Decision(ILLUSIONER, illusioner(), null, false);
        }
        boolean extra = r.nextDouble() < v.companions() && platform.tickMillis() < BUSY_MILLIS;
        Blighted b = v.config().blighted();
        BlightedMob template = b.enabled() ? b.mobs().get(spawn.mob()) : null;
        if (template != null && r.nextDouble() < v.rates().blighted()) {
            HardshipPlatform.Spot near = players.nearest(spawn.world(), spawn.x(), spawn.y(), spawn.z(), SPAWN_RANGE);
            UUID player = near == null ? null : near.id();
            if (roster.roomForBlighted(v.config().hardship().limits(), player)) {
                return new Decision(null, blightedProfile(b, template, r), player, extra);
            }
        }
        return extra ? new Decision(null, null, null, true) : Decision.KEEP;
    }

    /** The mob that {@code decision} asked for is in the world. */
    public void arrived(Decision decision, MobBody body) {
        if (decision.profile() != null && decision.profile().tags().contains(Tags.BLIGHTED)) roster.blighted(body, decision.near());
    }

    // --- profiles ------------------------------------------------------------------------------

    /**
     * @param health how much more health than one player's fight needs
     * @param origin the tags that say where it came from
     */
    static MobProfile championProfile(Champion c, double health, String... origin) {
        double wanted = c.health() * health, has = Math.min(MOST_HEALTH, wanted);
        Set<String> tags = new java.util.HashSet<>(List.of(origin));
        tags.add(Tags.champion(c.id()));
        if (wanted > has) tags.add(Tags.tough(wanted / has));
        return new MobProfile(c.name(), has, 1, c.damage(), 1, c.speed(), c.scale(), c.knockbackResistance(), true, true,
                c.followRange(), c.color().glow, equipment(c), Set.copyOf(tags));
    }

    /** A copy of a champion: looks the same, breaks at a touch. */
    static MobProfile decoyProfile(Champion c) {
        return new MobProfile(c.name(), 1, 1, 1, 1, c.speed(), c.scale(), 0, true, true, c.followRange(), c.color().glow, equipment(c), Set.of(Tags.DECOY));
    }

    private static Map<String, ItemSpec> equipment(Champion c) {
        if (c.totems() <= 0) return c.equipment();
        Map<String, ItemSpec> out = new LinkedHashMap<>(c.equipment());
        out.put("offhand", new ItemSpec("minecraft:totem_of_undying", 1, 1, "", List.of(), Map.of(), 0, 0, false, 0, ""));
        return out;
    }

    /** An ordinary one. Its bow is part of its species; it never leads a patrol or joins a raid. */
    private static MobProfile illusioner() {
        ItemSpec bow = new ItemSpec("minecraft:bow", 1, 1, "", List.of(), Map.of(), 0, 0, false, 0, "");
        return new MobProfile("", 0, 1, 0, 1, 1, 1, -1, false, false, 0, null, Map.of("mainhand", bow), Set.of());
    }

    static MobProfile blightedProfile(Blighted b, BlightedMob m, RandomGenerator r) {
        Trait trait = m.traits().isEmpty() ? null : m.traits().get(r.nextInt(m.traits().size()));
        double speed = m.speed() * (trait == Trait.SWIFT ? 1.25 : trait == Trait.BULWARK ? 0.8 : 1);
        return new MobProfile(b.name(), 0, m.health(), 0, m.damage(), speed, b.scale(), trait == Trait.BULWARK ? 1 : -1,
                trait == Trait.ASHEN, false, b.followRange(), null, Map.of(), trait == null ? Set.of(Tags.BLIGHTED) : Set.of(Tags.BLIGHTED, Tags.trait(trait)));
    }
}
