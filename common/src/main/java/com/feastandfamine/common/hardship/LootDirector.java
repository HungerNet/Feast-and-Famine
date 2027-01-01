package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.PoolEntry;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/** Decides what a defeated mob leaves in addition to its own drops. Safe on any thread. */
public final class LootDirector {

    /**
     * A hostile mob that died.
     *
     * @param player  who fought it shortly before (Minecraft's rule for rare drops), or null
     * @param looting level of the looting enchantment that applied
     */
    public record Death(UUID mobId, String mob, String world, double x, double y, double z, UUID player, String playerName,
                        int looting, Set<String> tags) {}

    /**
     * @param items           to drop where it died
     * @param equipmentFactor how much more often it drops what it wears: each piece is dropped once more with
     *                        (its own chance × this)
     */
    public record Drops(List<ItemSpec> items, double equipmentFactor) {
        public static final Drops NONE = new Drops(List.of(), 0);
    }

    /** A drop that is rare in Minecraft itself. */
    private record Rare(double chance, double perLooting, List<String> items) {}

    /** From the game's loot tables (the same in 1.21.1 to 26.4). */
    private static final Map<String, Rare> RARE = Map.of(
            "minecraft:zombie", new Rare(0.025, 0.01, List.of("minecraft:iron_ingot", "minecraft:carrot", "minecraft:potato")),
            "minecraft:husk", new Rare(0.025, 0.01, List.of("minecraft:iron_ingot", "minecraft:carrot", "minecraft:potato")),
            "minecraft:zombie_villager", new Rare(0.025, 0.01, List.of("minecraft:iron_ingot", "minecraft:carrot", "minecraft:potato")),
            "minecraft:drowned", new Rare(0.11, 0.02, List.of("minecraft:copper_ingot")),
            "minecraft:wither_skeleton", new Rare(0.025, 0.01, List.of("minecraft:wither_skeleton_skull")),
            "minecraft:zombified_piglin", new Rare(0.025, 0.01, List.of("minecraft:gold_ingot")),
            "minecraft:guardian", new Rare(0.025, 0.01, List.of("minecraft:cod", "minecraft:cod", "minecraft:salmon", "minecraft:pufferfish")),
            "minecraft:elder_guardian", new Rare(0.025, 0.01, List.of("minecraft:cod", "minecraft:cod", "minecraft:salmon", "minecraft:pufferfish")),
            "minecraft:shulker", new Rare(0.5, 0.0625, List.of("minecraft:shulker_shell")));

    /** One of these becomes many, so they give nothing extra. */
    private static final Set<String> SPLITTING = Set.of("minecraft:slime", "minecraft:magma_cube", "minecraft:silverfish");

    private final Supplier<HardshipView> view;
    private final Supplier<RandomGenerator> random;
    private final FarmDamping damping;

    LootDirector(Supplier<HardshipView> view, Supplier<RandomGenerator> random, FarmDamping damping) {
        this.view = view;
        this.random = random;
        this.damping = damping;
    }

    /** Whether this kill can be worth anything extra. */
    static boolean counts(Death death) {
        return death.player() != null && !death.tags().contains(Tags.ARTIFICIAL) && !death.tags().contains(Tags.DECOY);
    }

    /** What this kill is worth, from 1 to 0 for the ones on a farm. Counts it, so only asked once. */
    double worth(Death death) {
        HardshipView v = view.get();
        boolean blighted = death.tags().contains(Tags.BLIGHTED);
        if (!counts(death) || !blighted && (SPLITTING.contains(death.mob()) || v.rareDrops() <= 1 && v.bonusDrops() <= 0)) return 0;
        return damping.kill(v.config().loot().damping(), death.player(), death.world(), death.x(), death.z());
    }

    Drops ordinary(Death death, double worth) {
        HardshipView v = view.get();
        if (worth <= 0) return Drops.NONE;
        RandomGenerator r = random.get();
        List<ItemSpec> out = new ArrayList<>();

        // Vanilla has made its own roll; one more with (multiplier - 1) of its chance makes the
        // expected total exactly "multiplier" times vanilla's.
        double more = Math.max(0, v.rareDrops() - 1) * worth;
        Rare rare = RARE.get(death.mob());
        if (rare != null) {
            double expected = (rare.chance() + rare.perLooting() * death.looting()) * more;
            int times = (int) expected + (r.nextDouble() < expected - (int) expected ? 1 : 0);
            for (int i = 0; i < times; i++) out.add(item(rare.items().get(r.nextInt(rare.items().size()))));
        }
        double bonus = v.bonusDrops() * worth;
        if (death.tags().contains(Tags.BLIGHTED)) bonus *= v.config().blighted().bonusLoot();
        if (r.nextDouble() < bonus) {
            ItemSpec found = pick(v.config().loot().pool(), v.state(), r);
            if (found != null) out.add(found);
        }
        HardshipConfig.SpecialFood food = v.config().blighted().food();
        if (death.tags().contains(Tags.BLIGHTED) && food.enabled() && r.nextDouble() < food.chance() * worth * (v.surge() ? food.surge() : 1)) {
            out.add(food.item().roll(r));
        }
        return new Drops(out, more);
    }

    /** What a defeated champion leaves besides its weapon. */
    static List<ItemSpec> champion(HardshipView v, WorldState state, RandomGenerator r, int more) {
        List<ItemSpec> out = new ArrayList<>();
        for (int i = 0; i < v.config().loot().champion().rolls() + more; i++) {
            ItemSpec found = pick(v.config().loot().champion().pool(), state, r);
            if (found != null) out.add(found);
        }
        return out;
    }

    /** One of a champion's weapons, by weight. */
    public static ItemSpec weapon(Champion champion, RandomGenerator r) {
        return pick(champion.weapons().stream().map(w -> new PoolEntry(w.weight(), WorldState.FAMINE_1, w.item())).toList(), WorldState.BLIGHT, r);
    }

    /** One entry by weight from those that {@code state} can drop; null when there are none. */
    static ItemSpec pick(List<PoolEntry> pool, WorldState state, RandomGenerator r) {
        double total = 0;
        for (PoolEntry e : pool) if (state.famineStage() >= e.from().famineStage()) total += e.weight();
        if (total <= 0) return null;
        double draw = r.nextDouble() * total;
        ItemSpec last = null;
        for (PoolEntry e : pool) {
            if (state.famineStage() < e.from().famineStage() || e.weight() <= 0) continue;
            last = e.item();
            draw -= e.weight();
            if (draw < 0) break;
        }
        return last == null ? null : last.roll(r);
    }

    private static ItemSpec item(String id) {
        return new ItemSpec(id, 1, 1, "", List.of(), Map.of(), 0, 0, false, 0, "");
    }

    /** One of {@code count} apples from leaves: how many of them are golden. */
    public int goldenApples(String leaves, int count) {
        HardshipView v = view.get();
        double chance = v.goldenApples();
        if (chance <= 0 || !v.config().loot().goldenApples().leaves().contains(leaves)) return 0;
        int golden = 0;
        for (int i = 0; i < count; i++) if (random.get().nextDouble() < chance) golden++;
        return golden;
    }
}
