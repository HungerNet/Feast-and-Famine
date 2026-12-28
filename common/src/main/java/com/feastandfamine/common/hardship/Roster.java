package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.Limits;
import com.feastandfamine.common.state.WorldState;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/** Every champion and Blighted Creature that is loaded. Safe on any thread. */
public final class Roster {

    private record Creature(MobBody body, UUID near) {}

    private final Map<UUID, ChampionBrain> champions = new ConcurrentHashMap<>();
    private final Map<UUID, Creature> blighted = new ConcurrentHashMap<>();
    private final Supplier<HardshipView> view;
    private final Supplier<RandomGenerator> random;
    private final ChampionBrain.Events events;

    Roster(Supplier<HardshipView> view, Supplier<RandomGenerator> random, ChampionBrain.Events events) {
        this.view = view;
        this.random = random;
        this.events = events;
    }

    // --- champions -------------------------------------------------------------------------------

    Collection<ChampionBrain> champions() { return champions.values(); }
    ChampionBrain brain(UUID mob) { return champions.get(mob); }

    /** The champion of this Blight, if it is loaded. */
    ChampionBrain ofBlight(long visit) {
        for (ChampionBrain b : champions.values()) if (!b.summoned() && b.visit() == visit) return b;
        return null;
    }

    /** It is in the world now. On the mob's thread. */
    ChampionBrain champion(MobBody body, Champion champion, boolean summoned, long visit) {
        ChampionBrain brain = new ChampionBrain(champion, body, summoned, visit, random.get(), events);
        champions.put(body.id(), brain);
        body.every(ChampionBrain.THINK_TICKS, brain::think);
        return brain;
    }

    void forget(ChampionBrain brain) {
        champions.remove(brain.body().id(), brain);
    }

    // --- blighted creatures ------------------------------------------------------------------------

    boolean roomForBlighted(Limits limits, UUID near) {
        if (blighted.size() >= limits.blighted()) return false;
        if (near == null) return true;
        int count = 0;
        for (Creature c : blighted.values()) if (near.equals(c.near()) && ++count >= limits.blightedPerPlayer()) return false;
        return limits.blightedPerPlayer() > 0;
    }

    void blighted(MobBody body, UUID near) {
        blighted.put(body.id(), new Creature(body, near));
        body.every(30, () -> {
            HardshipView v = view.get();
            if (v.config().blighted().particles()) body.particles("minecraft:ash", body.x(), body.y() + 1, body.z(), 4, 0.35);
            // Its species would only notice players it can see; this one hunts.
            if (!body.hasTarget()) {
                List<Foe> prey = body.foes(v.config().blighted().followRange());
                if (!prey.isEmpty()) body.attack(prey.get(0));
            }
            return blighted.containsKey(body.id());
        });
    }

    int blighted() { return blighted.size(); }

    // --- both --------------------------------------------------------------------------------------

    /**
     * One of the mod's mobs was loaded with its chunk (or after a restart). A decoy without its
     * champion goes, and so does a champion whose Blight is over.
     */
    void loaded(MobBody body, Set<String> tags) {
        if (tags.contains(Tags.DECOY)) {
            body.remove();
            return;
        }
        if (tags.contains(Tags.BLIGHTED)) {
            if (!blighted.containsKey(body.id())) blighted(body, null);
            return;
        }
        String id = Tags.championId(tags);
        if (id == null || champions.containsKey(body.id())) return;
        HardshipView v = view.get();
        Champion champion = v.config().champions().get(id);
        boolean summoned = tags.contains(Tags.SUMMONED);
        long visit = Tags.blight(tags);
        if (champion == null || !summoned && (v.state() != WorldState.BLIGHT || v.visit() != visit)) {
            body.remove();
            return;
        }
        // Who fought it before is forgotten, so the fight starts over.
        body.heal(body.maxHealth());
        if (champion.totems() > 0) body.giveTotem();
        champion(body, champion, summoned, visit);
    }

    /** Drops what is gone. Engine thread, once a second. */
    void prune() {
        blighted.values().removeIf(c -> c.body().gone());
        for (ChampionBrain b : champions.values()) if (b.body().gone()) forget(b);
    }
}
