package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.AbilityType;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.AbilityConfig;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.Phase;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * One living champion: whom it fights, when it uses which ability, and what keeps the fight fair.
 * It acts through {@link MobBody}, so it behaves the same on every loader. Used only on the thread
 * that owns the mob.
 */
final class ChampionBrain {

    /** What the rest of the mod learns about it. Called on the mob's thread. */
    interface Events {
        HardshipView view();
        /** Tells players about it: the whole server, or only those nearby. */
        void say(ChampionBrain brain, MessageVariant message, boolean everyone);
        /** Shows its health to players nearby; null hides it. */
        void bossbar(ChampionBrain brain, BossbarView view);
        void defeated(ChampionBrain brain, WorldState state, Map<UUID, String> contributors, List<ItemSpec> loot, ItemSpec weapon);
        void gone(ChampionBrain brain);
    }

    static final int THINK_TICKS = 5;
    /** One hit removes at most this share of its health. */
    static final double MAX_HIT = 0.2;
    /** Share of its health a player must have dealt to get credit. */
    static final double CREDIT = 0.1;
    /** Share of its health that players must have dealt for its weapon to drop. */
    static final double WEAPON_CREDIT = 0.5;
    private static final int PEACE_TICKS = 30 * 20;
    private static final int OUT_OF_REACH_TICKS = 8 * 20;
    /** How long a fight may go on after the Blight has ended. */
    private static final int GRACE_TICKS = 3 * 60 * 20;

    private final Champion champion;
    private final MobBody body;
    private final boolean summoned;
    private final int order;
    private final double tough;
    private final RandomGenerator random;
    private final Events events;
    private final long visit;

    private final Map<UUID, Double> damage = new LinkedHashMap<>();
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final List<Ability> abilities = new ArrayList<>();
    private final List<MobBody> decoys = new ArrayList<>();
    private final Map<Ability, Integer> background = new LinkedHashMap<>();
    private Ability acting;
    private int warning, actingTicks;
    private int phase = -1;
    private Foe target;
    private int sinceFight = PEACE_TICKS, unwelcome, outOfReach;
    private double closest = Double.MAX_VALUE;
    private long thoughts;
    private WorldState state;
    private int spareTotems;
    private volatile String place = "";
    private boolean over;

    /**
     * @param tags where it came from ({@link Tags})
     */
    ChampionBrain(Champion champion, MobBody body, Set<String> tags, RandomGenerator random, Events events) {
        this.champion = champion;
        this.body = body;
        this.summoned = tags.contains(Tags.SUMMONED);
        this.visit = Tags.blight(tags);
        this.order = Tags.order(tags);
        this.tough = Tags.tough(tags);
        this.spareTotems = Math.max(0, champion.totems() - 1);
        this.random = random;
        this.events = events;
        this.state = events.view().state();
        for (AbilityConfig c : champion.abilities()) add(c);
        updatePhase(false);
    }

    private void add(AbilityConfig c) {
        Ability a = Ability.of(c);
        a.restAtStart(0.3 + random.nextDouble() * 0.4);
        abilities.add(a);
    }

    Champion champion() { return champion; }
    MobBody body() { return body; }
    /** An admin called it, so it stays in any state. */
    boolean summoned() { return summoned; }
    /** The Blight it belongs to: the active tick at which that began. */
    long visit() { return visit; }
    /** Which one of its Blight it is, from 1; 0: none. */
    int order() { return order; }
    /** Where it is, for admins. */
    String place() { return place; }
    RandomGenerator random() { return random; }
    double healthShare() { return body.health() / Math.max(1, body.maxHealth()); }
    boolean fighting() { return sinceFight < PEACE_TICKS; }

    double distance(Foe foe) {
        double dx = foe.x() - body.x(), dy = foe.y() - body.y(), dz = foe.z() - body.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // --- every quarter second --------------------------------------------------------------------

    /** Returns false when it is gone. */
    boolean think() {
        if (over) return false;
        if (body.gone()) {
            finish();
            return false;
        }
        thoughts++;
        HardshipView view = events.view();
        if (view.state().famineStage() > 0) state = view.state();
        if (mustLeave(view)) {
            leave();
            return false;
        }
        place = String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f in %s, %.0f%% health", body.x(), body.y(), body.z(), body.world(), healthShare() * 100);
        body.leaveVehicle();
        chooseTarget();
        sinceFight = Math.min(PEACE_TICKS, sinceFight + THINK_TICKS);
        // Nobody wins by waiting: out of a fight, or while it cannot reach anyone, it recovers.
        if (!fighting() || outOfReach >= OUT_OF_REACH_TICKS) body.heal(body.maxHealth() * 0.0125);
        if (target != null) keepInReach();
        updatePhase(true);
        act();
        if (thoughts % 2 == 0) {
            events.bossbar(this, new BossbarView(DisplayText.colorize(champion.name()), champion.color().bossbar(), "notched_10",
                    (float) Math.max(0, Math.min(1, healthShare()))));
        }
        // Only the real one sheds ash; its copies do not.
        if (thoughts % 4 == 0) body.particles("minecraft:ash", body.x(), body.y() + 1.2, body.z(), 6, 0.4);
        return true;
    }

    private boolean mustLeave(HardshipView view) {
        if (summoned || view.config().hardship().enabled() && view.state() == WorldState.BLIGHT && view.visit() == visit) {
            unwelcome = 0;
            return false;
        }
        unwelcome += THINK_TICKS;
        return !fighting() || unwelcome >= GRACE_TICKS;
    }

    private void chooseTarget() {
        List<Foe> near = body.foes(champion.followRange());
        Foe next = null;
        for (Foe f : near) if (target != null && f.id().equals(target.id())) next = f;
        // Someone much closer takes over, so standing in front of a friend protects them.
        if (!near.isEmpty() && (next == null || distance(near.get(0)) < 4 && distance(next) > 10)) next = near.get(0);
        if (next == null || target == null || !next.id().equals(target.id())) {
            outOfReach = 0;
            closest = Double.MAX_VALUE;
        }
        target = next;
        if (target != null && thoughts % 4 == 1) body.attack(target);
    }

    /** A champion that gets nowhere for eight seconds appears next to its target: no pillar is safe. */
    private void keepInReach() {
        double distance = distance(target);
        boolean ranged = abilities.stream().anyMatch(a -> a.config.type() == AbilityType.VOLLEY) || body.mob().equals("minecraft:breeze");
        boolean fine = ranged ? body.sees(target) : distance < 3 || distance < closest - 1;
        if (fine) {
            closest = distance;
            outOfReach = 0;
            return;
        }
        outOfReach += THINK_TICKS;
        if (outOfReach < OUT_OF_REACH_TICKS || outOfReach % 40 != 0) return;
        for (int i = 0; i < 12; i++) {
            double angle = random.nextDouble() * Math.PI * 2, r = 2 + random.nextDouble() * 2;
            if (!body.teleport(target.x() + Math.cos(angle) * r, target.y() + random.nextInt(-1, 2), target.z() + Math.sin(angle) * r)) continue;
            body.sound("minecraft:entity.enderman.teleport", 1, 0.6);
            body.particles("minecraft:poof", body.x(), body.y() + 1, body.z(), 16, 0.4);
            outOfReach = 0;
            closest = distance(target);
            return;
        }
    }

    /** @param said whether players hear of it; not of the one it begins with */
    private void updatePhase(boolean said) {
        List<Phase> phases = champion.phases();
        int now = phase;
        while (now + 1 < phases.size() && healthShare() <= phases.get(now + 1).below()) now++;
        if (now == phase) return;
        phase = now;
        cancelActing();
        background.clear();
        abilities.clear();
        for (AbilityConfig c : champion.abilities()) add(c);
        for (AbilityConfig c : phases.get(now).abilities()) add(c);
        removeDecoys();
        if (!said) return;
        body.sound("minecraft:block.glass.break", 1.6, 0.6);
        events.say(this, phases.get(now).message(), false);
    }

    private void act() {
        for (Ability a : abilities) a.rested(THINK_TICKS);
        for (Ability a : abilities) {
            if (!a.background() || target == null) continue;
            Integer ticks = background.get(a);
            if (ticks != null) {
                if (a.run(this, target, ticks + THINK_TICKS)) background.put(a, ticks + THINK_TICKS);
                else {
                    background.remove(a);
                    a.rest();
                }
            } else if (a.ready() && a.wants(this, target, distance(target))) {
                if (a.begin(this, target)) background.put(a, 0);
                else a.rest();
            }
        }
        if (acting != null) {
            continueActing();
            return;
        }
        if (target == null) return;
        List<Ability> ready = new ArrayList<>();
        double distance = distance(target);
        for (Ability a : abilities) if (!a.background() && a.ready() && a.wants(this, target, distance)) ready.add(a);
        if (ready.isEmpty()) return;
        acting = ready.get(random.nextInt(ready.size()));
        warning = acting.warningTicks();
        actingTicks = -1;
        if (warning > 0) acting.warn(this, target);
        else continueActing();
    }

    private void continueActing() {
        if (target == null) {
            cancelActing();
            return;
        }
        if (warning > 0) {
            warning -= THINK_TICKS;
            if (warning > 0) {
                acting.warn(this, target);
                return;
            }
        }
        boolean more;
        if (actingTicks < 0) {
            actingTicks = 0;
            more = acting.begin(this, target);
        } else {
            actingTicks += THINK_TICKS;
            more = acting.run(this, target, actingTicks);
        }
        if (!more) cancelActing();
    }

    private void cancelActing() {
        if (acting != null) acting.rest();
        acting = null;
        warning = 0;
    }

    // --- decoys ----------------------------------------------------------------------------------

    MobBody addDecoy() {
        MobBody copy = body.copy(SpawnDirector.decoyProfile(champion));
        if (copy == null) return null;
        decoys.add(copy);
        copy.every(20, () -> {
            if (over || !decoys.contains(copy)) {
                copy.remove();
                return false;
            }
            List<Foe> near = copy.foes(champion.followRange());
            if (!near.isEmpty()) copy.attack(near.get(0));
            return true;
        });
        return copy;
    }

    void swapWith(MobBody copy) {
        double x = body.x(), y = body.y(), z = body.z();
        if (body.teleport(copy.x(), copy.y(), copy.z())) {
            copy.teleport(x, y, z);
            body.sound("minecraft:entity.illusioner.mirror_move", 0.8, 1.2);
        }
    }

    private void removeDecoys() {
        for (MobBody d : decoys) d.remove();
        decoys.clear();
    }

    // --- the fight -------------------------------------------------------------------------------

    /** It hit a player. */
    void hit(Foe victim) {
        sinceFight = 0;
        outOfReach = 0;
        for (Ability a : List.copyOf(abilities)) a.onHit(this, victim);
    }

    /** Something hurts it: returns how much of {@code amount} counts, and remembers who did it. */
    double hurt(UUID by, String name, double amount) {
        if (spareTotems > 0 && !body.hasTotem()) {
            spareTotems--;
            body.giveTotem();
        }
        double counts = Math.min(amount / tough, body.maxHealth() * MAX_HIT);
        if (by != null) {
            sinceFight = 0;
            names.put(by, name);
            damage.merge(by, Math.min(counts, body.health()), Double::sum);
        }
        return counts;
    }

    /** It died: returns what it leaves behind. */
    List<ItemSpec> died() {
        if (over) return List.of();
        double max = body.maxHealth(), byPlayers = 0;
        Map<UUID, String> credit = new LinkedHashMap<>();
        for (Map.Entry<UUID, Double> e : damage.entrySet()) {
            byPlayers += e.getValue();
            if (e.getValue() >= max * CREDIT) credit.put(e.getKey(), names.get(e.getKey()));
        }
        List<ItemSpec> loot = List.of();
        ItemSpec weapon = null;
        HardshipView view = events.view();
        if (!credit.isEmpty()) {
            HardshipConfig.Hunt hunt = view.config().hardship().hunt();
            int later = Math.max(0, order - 1);
            double chance = champion.weaponChance(state) * (later > 0 ? hunt.weaponChance() : 1);
            loot = new ArrayList<>(LootDirector.champion(view, state, random, later * hunt.moreLoot()));
            if (byPlayers >= max * WEAPON_CREDIT && random.nextDouble() < chance) weapon = LootDirector.weapon(champion, random);
            if (weapon != null) loot.add(weapon.roll(random));
        }
        finish();
        events.defeated(this, state, credit, loot, weapon);
        return loot;
    }

    /** Leaves without a trace. */
    void leave() {
        if (over) return;
        events.say(this, champion.leave(), true);
        body.particles("minecraft:poof", body.x(), body.y() + 1, body.z(), 24, 0.5);
        finish();
        body.remove();
    }

    private void finish() {
        if (over) return;
        over = true;
        removeDecoys();
        events.bossbar(this, null);
        events.gone(this);
    }

    /** "FafTester, Ada" for its messages. */
    static String names(Map<UUID, String> players) {
        return players.isEmpty() ? "-" : String.join(", ", players.values());
    }
}
