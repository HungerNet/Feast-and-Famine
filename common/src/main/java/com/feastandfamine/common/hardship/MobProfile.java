package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.ItemSpec;

import java.util.Map;
import java.util.Set;

/**
 * How one of the mod's mobs differs from its species.
 *
 * @param name                formatted; {@code {mob}} is the species. "" leaves the mob unnamed
 * @param health              maximum health, or 0 to use {@code healthFactor}
 * @param damage              attack damage, or 0 to use {@code damageFactor}
 * @param speedFactor         multiplies its movement speed
 * @param knockbackResistance 0 to 1, or -1 to keep its own
 * @param fireproof           immune to fire, lava and daylight
 * @param stays               does not despawn when players are far away
 * @param followRange         blocks from which it hunts players, or 0 to keep its own
 * @param glow                chat color of its outline, or null for none
 * @param equipment           by slot; never dropped
 */
public record MobProfile(String name, double health, double healthFactor, double damage, double damageFactor, double speedFactor,
                         double scale, double knockbackResistance, boolean fireproof, boolean stays,
                         double followRange, String glow,
                         Map<String, ItemSpec> equipment, Set<String> tags) {

    /** Nothing special. */
    public static final MobProfile ORDINARY = new MobProfile("", 0, 1, 0, 1, 1, 1, -1, false, false, 0, null, Map.of(), Set.of());
}
