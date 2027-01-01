package com.feastandfamine.common.share;

import com.feastandfamine.common.balance.WorldForecast;
import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What other mods on the server can read (format 1): the configuration in use and, like a player
 * in the game, the state of the world now.
 *
 * <p>Averages and windows are in it, because the owner can publish them; the next change is not. The
 * chance of a change, where it leads, when the world evaluates next and a drawn champion that was
 * not announced are left out here, so that nobody shows them by mistake.
 */
public final class WorldSnapshot {

    public static final int FORMAT = 1;

    private WorldSnapshot() {}

    /** The server's software, and what is in the world now. */
    public record Server(String platform, String minecraftVersion, String modVersion, boolean surge, List<String> scourges) {}

    public static JsonObject build(WorldEngine engine, Server server) {
        FafConfig config = engine.config();
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("mod_version", server.modVersion());
        o.addProperty("minecraft_version", server.minecraftVersion());
        o.addProperty("platform", server.platform());
        JsonArray states = new JsonArray();
        for (WorldState s : WorldState.values()) {
            JsonObject state = new JsonObject();
            state.addProperty("id", s.id());
            state.addProperty("name", plain(config.displayName(s)));
            states.add(state);
        }
        o.add("states", states);
        o.add("timings", timings(config));
        o.add("drops", drops(config));
        o.add("creatures", creatures(config.hardship()));
        o.add("world", world(engine, server));
        return o;
    }

    // --- timings -------------------------------------------------------------------------------

    private static JsonObject timings(FafConfig config) {
        WorldForecast forecast = config.forecast();
        boolean moves = config.settings().evaluationsEnabled();
        JsonObject o = new JsonObject();
        JsonArray states = new JsonArray();
        for (WorldState s : WorldState.values()) {
            Balancing b = config.balancing(s);
            boolean ends = moves && !forecast.endless().contains(s);
            JsonObject state = new JsonObject();
            state.addProperty("id", s.id());
            state.add("average_seconds", ends ? number(forecast.states().get(s).visitSeconds()) : JsonNull.INSTANCE);
            state.add("reconsiders", ends ? range(b.evaluation()) : JsonNull.INSTANCE);
            JsonArray tiers = new JsonArray();
            StateDefinition definition = config.state(s);
            if (b.tiers() != null) {
                for (int n = 1; n <= Tier.COUNT; n++) {
                    JsonObject tier = new JsonObject();
                    tier.addProperty("name", definition.tier(n).map(t -> plain(t.name())).orElse(Tier.IDS.get(n - 1)));
                    tier.add("from_seconds", number(b.tiers().startTicks(n) / (double) Timing.TICKS_PER_SECOND));
                    tiers.add(tier);
                }
            }
            state.add("tiers", tiers);
            states.add(state);
        }
        o.add("states", states);
        o.add("blights_per_day", moves && forecast.endless().isEmpty() ? number(forecast.blightsPerDay()) : JsonNull.INSTANCE);
        o.add("warning", config.settings().warningsEnabled() ? range(config.settings().warningDelay()) : JsonNull.INSTANCE);

        HardshipConfig.Hardship h = config.hardship().hardship();
        JsonObject champion = null, surge = null;
        if (championsCome(config)) {
            champion = new JsonObject();
            champion.add("appears_after", range(h.champion().after()));
            champion.add("warning_seconds", number(h.champion().warningSeconds()));
        }
        if (surges(h)) {
            surge = new JsonObject();
            surge.add("states", ids(h.surge().states()));
            surge.add("quiet_seconds", number(h.surge().quietSeconds()));
            surge.add("duration", range(h.surge().duration()));
            surge.add("cooldown_seconds", number(h.surge().cooldownSeconds()));
        }
        o.add("champion", orNull(champion));
        o.add("surge", orNull(surge));
        o.addProperty("endless_night", h.enabled() && h.night().enabled());
        return o;
    }

    // --- drops ---------------------------------------------------------------------------------

    private static JsonObject drops(FafConfig config) {
        HardshipConfig hardship = config.hardship();
        HardshipConfig.Hardship h = hardship.hardship();
        HardshipConfig.Loot loot = hardship.loot();
        JsonObject o = new JsonObject();
        JsonArray states = new JsonArray();
        for (WorldState s : WorldState.values()) {
            JsonObject state = new JsonObject();
            state.addProperty("id", s.id());
            state.add("rare_multiplier", number(loot.rareMultiplier(s)));
            state.add("bonus_chance", number(loot.bonusChance(s)));
            state.add("blighted", number(hardship.blighted().enabled() ? h.rates(s).blighted() : 0));
            state.add("illusioners", number(h.rates(s).illusioners()));
            states.add(state);
        }
        o.add("states", states);
        JsonObject surge = null;
        if (surges(h)) {
            surge = new JsonObject();
            surge.add("rare_multiplier", number(h.surge().rareDrops()));
            surge.add("bonus_multiplier", number(h.surge().bonusDrops()));
            surge.add("blighted_multiplier", number(h.surge().blighted()));
        }
        o.add("surge", orNull(surge));
        o.add("blighted_bonus_multiplier", number(hardship.blighted().enabled() ? hardship.blighted().bonusLoot() : 1));
        o.add("pool", pool(loot.pool()));
        o.add("golden_apple_chance", loot.goldenApples().enabled() ? number(loot.goldenApples().chance()) : JsonNull.INSTANCE);

        o.add("champion_chance", championsCome(config) ? number(h.champion().chance()) : JsonNull.INSTANCE);
        JsonArray champions = new JsonArray();
        if (h.enabled()) {
            for (HardshipConfig.Champion c : hardship.champions().values()) {
                if (!c.enabled()) continue;
                JsonObject champion = new JsonObject();
                champion.addProperty("id", c.id());
                champion.addProperty("name", plain(c.name()));
                champion.addProperty("color", c.color().bossbar());
                champion.add("weight", number(c.weight()));
                JsonArray weapons = new JsonArray();
                for (HardshipConfig.Weapon w : c.weapons()) weapons.add(weapon(w));
                champion.add("weapons", weapons);
                // A Blight is where a champion comes on its own; other states only matter to /faf champion spawn.
                champion.add("weapon_chance", number(c.weaponChance(WorldState.BLIGHT)));
                champions.add(champion);
            }
        }
        o.add("champions", champions);
        HardshipConfig.Hunt hunt = h.hunt();
        JsonObject later = null;
        if (h.enabled() && h.champion().enabled() && hunt.enabled()) {
            later = new JsonObject();
            later.addProperty("max_champions", hunt.maxScourges());
            later.addProperty("kills", hunt.kills());
            later.addProperty("kills_per_player", hunt.killsPerPlayer());
            later.add("stronger", number(hunt.stronger()));
            later.add("weapon_chance", number(hunt.weaponChance()));
            later.addProperty("more_rolls", hunt.moreLoot());
        }
        o.add("hunt", orNull(later));
        o.addProperty("champion_rolls", loot.champion().rolls());
        o.add("champion_pool", pool(loot.champion().pool()));

        JsonArray bounties = new JsonArray();
        if (hardship.bounties().enabled()) {
            for (HardshipConfig.Bounty b : hardship.bounties().bounties().values()) {
                JsonObject bounty = new JsonObject();
                bounty.addProperty("id", b.id());
                bounty.addProperty("name", plain(b.name()));
                bounty.addProperty("description", plain(b.description()));
                JsonArray rewards = new JsonArray();
                for (ItemSpec reward : b.rewards()) rewards.add(item(reward));
                bounty.add("rewards", rewards);
                bounty.addProperty("rotates", b.rotates());
                bounties.add(bounty);
            }
        }
        o.add("bounties", bounties);
        o.addProperty("bounty_rotation", hardship.bounties().rotation());
        HardshipConfig.SpecialFood food = hardship.blighted().food();
        JsonObject special = null;
        if (h.enabled() && hardship.blighted().enabled() && food.enabled()) {
            special = new JsonObject();
            special.addProperty("name", plain(food.item().name() == null || food.item().name().isEmpty() ? food.item().describe() : food.item().name()));
            special.add("chance", number(food.chance()));
            special.add("relief_seconds", number(food.relief()));
        }
        o.add("special_food", orNull(special));

        JsonObject farming = null;
        HardshipConfig.Damping d = loot.damping();
        if (d.enabled()) {
            farming = new JsonObject();
            farming.add("window_seconds", number(d.windowSeconds()));
            farming.addProperty("full_kills", d.full());
            farming.addProperty("no_kills", d.none());
        }
        o.add("farming", orNull(farming));
        return o;
    }

    // --- creatures -----------------------------------------------------------------------------

    /** How strong the mod's mobs are. The numbers of {@code blighted} are multipliers of the species' own. */
    private static JsonObject creatures(HardshipConfig hardship) {
        JsonObject o = new JsonObject();
        HardshipConfig.Blighted b = hardship.blighted();
        JsonObject blighted = null;
        if (hardship.hardship().enabled() && b.enabled() && !b.mobs().isEmpty()) {
            blighted = new JsonObject();
            blighted.add("scale", number(b.scale()));
            blighted.add("follow_range", number(b.followRange()));
            JsonArray mobs = new JsonArray();
            b.mobs().forEach((id, m) -> {
                JsonObject mob = new JsonObject();
                mob.addProperty("id", id);
                mob.add("health", number(m.health()));
                mob.add("damage", number(m.damage()));
                mob.add("speed", number(m.speed()));
                JsonArray traits = new JsonArray();
                for (HardshipConfig.Trait t : m.traits()) traits.add(t.name().toLowerCase(Locale.ROOT));
                mob.add("traits", traits);
                mobs.add(mob);
            });
            blighted.add("mobs", mobs);
        }
        o.add("blighted", orNull(blighted));

        JsonArray champions = new JsonArray();
        if (hardship.hardship().enabled()) {
            for (HardshipConfig.Champion c : hardship.champions().values()) {
                if (!c.enabled()) continue;
                JsonObject champion = new JsonObject();
                champion.addProperty("id", c.id());
                champion.addProperty("name", plain(c.name()));
                champion.addProperty("color", c.color().bossbar());
                champion.addProperty("mob", c.mob());
                champion.add("health", number(c.health()));
                champion.add("health_per_player", number(hardship.hardship().champion().healthPerPlayer()));
                champion.add("damage", number(c.damage()));
                champion.add("ranged_damage", number(c.rangedDamage()));
                champion.add("speed", number(c.speed()));
                champion.add("knockback_resistance", number(c.knockbackResistance()));
                champion.add("scale", number(c.scale()));
                champion.add("follow_range", number(c.followRange()));
                champion.addProperty("totems", c.totems());
                champion.add("abilities", abilities(c.abilities()));
                JsonArray phases = new JsonArray();
                for (HardshipConfig.Phase p : c.phases()) {
                    JsonObject phase = new JsonObject();
                    phase.add("below", number(p.below()));
                    phase.add("abilities", abilities(p.abilities()));
                    phases.add(phase);
                }
                champion.add("phases", phases);
                champions.add(champion);
            }
        }
        o.add("champions", champions);
        return o;
    }

    /** Each with its settings: durations in seconds, chances from 0 to 1. */
    private static JsonArray abilities(List<HardshipConfig.AbilityConfig> abilities) {
        JsonArray out = new JsonArray();
        for (HardshipConfig.AbilityConfig a : abilities) {
            JsonObject settings = new JsonObject();
            for (String key : a.type().params().keySet()) {
                Object value = a.settings().get(key);
                String name = key.replace('-', '_');
                if (value instanceof Number n) settings.add(name, number(n.doubleValue()));
                else if (value instanceof Boolean flag) settings.addProperty(name, flag);
                else if (value != null) settings.addProperty(name, value.toString());
            }
            JsonObject ability = new JsonObject();
            ability.addProperty("type", a.type().id());
            ability.add("settings", settings);
            out.add(ability);
        }
        return out;
    }

    private static JsonArray pool(List<HardshipConfig.PoolEntry> entries) {
        JsonArray out = new JsonArray();
        for (HardshipConfig.PoolEntry e : entries) {
            if (e.weight() <= 0) continue;
            JsonObject o = new JsonObject();
            o.add("item", item(e.item()));
            o.add("weight", number(e.weight()));
            o.addProperty("from_state", e.from().id());
            out.add(o);
        }
        return out;
    }

    private static JsonObject weapon(HardshipConfig.Weapon w) {
        JsonObject o = item(w.item());
        o.add("weight", number(w.weight()));
        o.addProperty("locked", w.locked());
        o.add("merges", levels(w.merge()));
        o.addProperty("lightning", w.lightning() != null);
        return o;
    }

    private static JsonObject levels(Map<String, Integer> enchantments) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, Integer> e : new java.util.TreeMap<>(enchantments).entrySet()) o.addProperty(e.getKey(), e.getValue());
        return o;
    }

    private static JsonObject item(ItemSpec i) {
        JsonObject o = new JsonObject();
        o.addProperty("id", i.id());
        o.addProperty("min", i.minCount());
        o.addProperty("max", i.maxCount());
        String name = plain(i.name());
        o.addProperty("name", name.isEmpty() ? null : name);
        o.add("enchantments", levels(i.enchantments()));
        o.addProperty("min_levels", i.minLevels());
        o.addProperty("max_levels", i.maxLevels());
        o.addProperty("worn", i.worn());
        o.add("reach", number(i.reach()));
        return o;
    }

    // --- the world now -------------------------------------------------------------------------

    private static JsonObject world(WorldEngine engine, Server server) {
        JsonObject o = new JsonObject();
        o.addProperty("state", engine.currentState().id());
        o.addProperty("tier", engine.currentTier().map(t -> plain(t.name())).orElse(null));
        o.addProperty("age_seconds", engine.stateAgeTicks() / Timing.TICKS_PER_SECOND);
        // Players are warned of a decided change, but not told where it leads. Without warnings nobody knows.
        o.addProperty("change_coming", engine.pending().isPresent() && engine.config().settings().warningsEnabled());
        o.addProperty("surge", server.surge());
        JsonArray champions = new JsonArray();
        for (String name : server.scourges()) champions.add(plain(name));
        o.add("champions", champions);
        o.addProperty("paused", engine.standsStill());
        return o;
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Whether a Blight can bring a champion at all. */
    private static boolean championsCome(FafConfig config) {
        HardshipConfig.Hardship h = config.hardship().hardship();
        return h.enabled() && h.champion().enabled() && h.champion().chance() > 0
                && config.hardship().champions().values().stream().anyMatch(c -> c.enabled() && c.weight() > 0);
    }

    private static boolean surges(HardshipConfig.Hardship h) {
        return h.enabled() && h.surge().enabled() && h.surge().chancePerMinute() > 0 && !h.surge().states().isEmpty();
    }

    private static JsonObject range(Timing t) {
        JsonObject o = new JsonObject();
        o.add("min", number(t.minSeconds()));
        o.add("typical", number(t.typicalSeconds()));
        o.add("max", number(t.maxSeconds()));
        return o;
    }

    private static JsonArray ids(java.util.Set<WorldState> states) {
        JsonArray out = new JsonArray();
        for (WorldState s : WorldState.values()) if (states.contains(s)) out.add(s.id());
        return out;
    }

    /** Rounded, so a value that was worked out does not arrive as 5399.999999. */
    private static JsonElement number(double value) {
        if (!Double.isFinite(value)) return JsonNull.INSTANCE;
        return new com.google.gson.JsonPrimitive(Math.round(value * 1e6) / 1e6);
    }

    private static JsonElement orNull(JsonObject o) {
        return o == null ? JsonNull.INSTANCE : o;
    }

    private static String plain(String text) {
        return DisplayText.plain(text, Map.of());
    }
}
