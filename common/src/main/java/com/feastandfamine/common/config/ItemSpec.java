package com.feastandfamine.common.config;

import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * An item written in the configuration. Everything is plain vanilla data, so an item keeps working
 * without the mod.
 *
 * @param minCount     at least this many
 * @param maxCount     at most this many
 * @param name         formatted name, or "" for the item's own
 * @param lore         lines below the name
 * @param enchantments exact levels, by enchantment id; may be above Minecraft's usual maximum
 * @param minLevels    random enchanting as at a table with this many levels; 0 for none
 * @param maxLevels    at most this many levels
 * @param worn         true: some of its durability is used up
 * @param reach        extra attack and interaction reach in blocks
 * @param marker       identifies one of the mod's unique items ({@code champion:starved}), or ""
 */
public record ItemSpec(String id, int minCount, int maxCount, String name, List<String> lore, Map<String, Integer> enchantments,
                       int minLevels, int maxLevels, boolean worn, double reach, String marker) {

    public ItemSpec {
        lore = List.copyOf(lore);
        enchantments = Map.copyOf(enchantments);
    }

    /** This item with its random amounts decided. */
    public ItemSpec roll(RandomGenerator random) {
        int count = between(minCount, maxCount, random);
        int levels = between(minLevels, maxLevels, random);
        return new ItemSpec(id, count, count, name, lore, enchantments, levels, levels, worn, reach, marker);
    }

    private static int between(int min, int max, RandomGenerator random) {
        return min >= max ? min : random.nextInt(min, max + 1);
    }

    /** "3x diamond", for commands and logs. */
    public String describe() {
        String what = id.substring(id.indexOf(':') + 1).replace('_', ' ');
        return (minCount == maxCount ? minCount == 1 ? "" : minCount + "x " : minCount + "-" + maxCount + "x ") + what;
    }
}
