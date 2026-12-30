package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Weapon;

import java.util.HashMap;
import java.util.Map;

/**
 * What an anvil makes of a champion's weapon in its first slot. Minecraft would cut enchantments down
 * to their usual maximum. Beyond keeping them, two of the same weapon can be combined, and a locked
 * one only ever has its own enchantments.
 */
public final class WeaponAnvil {

    /** An anvil refuses 40 levels and more. */
    static final int MAX_COST = 39;

    /**
     * One slot. {@code marker}: which unique weapon it is, or null.
     *
     * @param damage     durability that is used up
     * @param durability in all
     */
    public record Slot(String marker, Map<String, Integer> enchantments, int damage, int durability) {}

    /** @param cost levels; 0: what Minecraft asks for */
    public record Result(Map<String, Integer> enchantments, int damage, int cost) {
        /** Nothing comes out. */
        public static final Result NOTHING = new Result(Map.of(), 0, 0);
    }

    private WeaponAnvil() {}

    /**
     * @param weapon  what {@code left} is; null when the configuration no longer has it
     * @param right   null when that slot is empty
     * @param vanilla what Minecraft makes of them, or null for nothing
     * @return what comes out: made from {@code vanilla}, or with a {@link Result#cost} from {@code left}; null: leave it as it is
     */
    public static Result combine(Weapon weapon, Slot left, Slot right, Slot vanilla) {
        if (weapon != null && right != null && left.marker().equals(right.marker())) return same(weapon, left, right, vanilla);
        if (vanilla == null) return null;
        if (weapon != null && weapon.locked()) {
            // Repairing is fine, and so is a new name. Anything else would only waste what is in the second slot.
            if (right != null && vanilla.damage() >= left.damage()) return Result.NOTHING;
            return new Result(left.enchantments(), vanilla.damage(), 0);
        }
        Map<String, Integer> kept = new HashMap<>(vanilla.enchantments());
        left.enchantments().forEach((e, level) -> kept.computeIfPresent(e, (k, now) -> Math.max(now, level)));
        return kept.equals(vanilla.enchantments()) ? null : new Result(kept, vanilla.damage(), 0);
    }

    private static Result same(Weapon weapon, Slot left, Slot right, Slot vanilla) {
        Map<String, Integer> out = new HashMap<>(left.enchantments());
        // What players added to the second one, as far as Minecraft lets it go with the first one's.
        if (vanilla != null && !weapon.locked()) vanilla.enchantments().forEach((e, level) -> out.merge(e, level, Math::max));
        for (String e : weapon.item().enchantments().keySet()) {
            int level = Math.max(left.enchantments().getOrDefault(e, 0), right.enchantments().getOrDefault(e, 0));
            if (level > 0) out.put(e, level);
        }
        int highest = 0;
        boolean raised = false;
        for (Map.Entry<String, Integer> m : weapon.merge().entrySet()) {
            int a = left.enchantments().getOrDefault(m.getKey(), 0), b = right.enchantments().getOrDefault(m.getKey(), 0);
            if (a == b && a > 0 && a < m.getValue()) {
                out.put(m.getKey(), a + 1);
                raised = true;
            }
            highest = Math.max(highest, out.getOrDefault(m.getKey(), 0));
        }
        // As Minecraft repairs one item with another: what is left of both, and 12% more.
        int rest = left.durability() - left.damage() + right.durability() - right.damage() + left.durability() * 12 / 100;
        int damage = Math.min(left.damage(), Math.max(0, left.durability() - rest));
        if (!raised && damage == left.damage() && out.equals(left.enchantments())) return Result.NOTHING;
        return new Result(out, damage, Math.min(MAX_COST, 10 + 3 * highest));
    }
}
