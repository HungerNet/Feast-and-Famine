package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.Hardship;
import com.feastandfamine.common.config.HardshipConfig.Rates;
import com.feastandfamine.common.config.HardshipConfig.Surge;
import com.feastandfamine.common.state.WorldState;

/**
 * What the world makes possible at this moment, with a running surge already counted in. Immutable:
 * the engine's thread publishes a new one on every change, and any thread may read the latest.
 *
 * @param visit      the active tick at which the state began
 * @param rates      share of spawns, right now
 * @param companions share of natural hostile spawns that bring one more
 * @param rareDrops  multiplier of vanilla's rare drops
 * @param bonusDrops chance of an additional item per kill
 */
public record HardshipView(HardshipConfig config, WorldState state, long visit, boolean surge, Rates rates, double companions,
                           double rareDrops, double bonusDrops) {

    public static final HardshipView NONE = new HardshipView(HardshipConfig.OFF, WorldState.BALANCE, -1, false, Rates.NONE, 0, 1, 0);

    static HardshipView of(HardshipConfig config, WorldState state, long visit, boolean surging) {
        Hardship h = config.hardship();
        Rates r = h.rates(state);
        double rare = config.loot().rareMultiplier(state), bonus = config.loot().bonusChance(state), companions = 0;
        if (surging) {
            Surge s = h.surge();
            r = new Rates(r.blighted() * s.blighted(), r.illusioners());
            companions = s.companions();
            rare *= s.rareDrops();
            bonus *= s.bonusDrops();
        }
        return new HardshipView(config, state, visit, surging, r, companions, rare, bonus);
    }

    /** Whether natural spawns can become anything else now. */
    boolean dangerous() {
        return rates.blighted() > 0 || rates.illusioners() > 0 || companions > 0;
    }

    /** The chance that an apple from leaves is golden: only in Plenty. */
    public double goldenApples() {
        HardshipConfig.GoldenApples g = config.loot().goldenApples();
        return state == WorldState.PLENTY && g.enabled() ? g.chance() : 0;
    }
}
