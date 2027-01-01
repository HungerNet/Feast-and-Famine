package com.feastandfamine.common.hardship;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.HardshipConfig.AbilityConfig;
import com.feastandfamine.common.config.HardshipConfig.BlightedMob;
import com.feastandfamine.common.config.HardshipConfig.Bounty;
import com.feastandfamine.common.config.HardshipConfig.Champion;
import com.feastandfamine.common.config.HardshipConfig.Phase;
import com.feastandfamine.common.config.HardshipConfig.PoolEntry;
import com.feastandfamine.common.config.HardshipConfig.Weapon;
import com.feastandfamine.common.config.HardshipConfig.Trait;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.gameplay.Relief;
import com.feastandfamine.common.hardship.HardshipPlatform.Kind;
import com.feastandfamine.common.hardship.HardshipPlatform.Place;
import com.feastandfamine.common.hardship.HardshipPlatform.Spot;
import com.feastandfamine.common.persistence.AtomicJsonFile;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPublisher;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * What a famine sets loose: Blighted Creatures, the Blight's champion, surges, midnight, better loot
 * and bounties. It reads the world's state and never influences how the state changes.
 *
 * <p>Methods without a note run on the engine's thread. Those marked <i>any thread</i> are called by
 * the loaders' hooks on the thread that owns the mob or player.
 */
public final class Hardship implements EngineListener {

    public record Result(boolean ok, String message) {
        static Result ok(String m) { return new Result(true, m); }
        static Result no(String m) { return new Result(false, m); }
    }

    private static final double NEAR_CHAMPION = 64;
    private static final int RETRY_TICKS = 600;
    private static final String SURGE_BAR = "surge", HUNT_BAR = "hunt";

    private final WorldEngine engine;
    private final WorldDisplay<?> display;
    private final WebhookPublisher webhooks;
    private final HardshipPlatform platform;
    private final Logger logger;
    private final RandomGenerator random;
    private final AtomicJsonFile file, bountyFile;

    private volatile HardshipView view = HardshipView.NONE;
    private volatile boolean started;
    private final Players players = new Players();
    private final FarmDamping damping = new FarmDamping(System::currentTimeMillis);
    private final Roster roster;
    private final SpawnDirector spawns;
    private final LootDirector loot;
    private final Stormcaller storm = new Stormcaller(System::currentTimeMillis);
    private final Surges surges = new Surges();
    private final ChampionPlan plan = new ChampionPlan();
    private final NightSky night;
    private final Map<String, WorldDisplay.Bar> bars = new ConcurrentHashMap<>();
    private final Map<MobBody, Set<String>> early = new ConcurrentHashMap<>();
    private BountyBoard bounties = new BountyBoard();
    /** The Blight that runs or ran last, and the rotating bounties it has. */
    private long blight = -1;
    private final Set<String> drawn = new LinkedHashSet<>();
    private boolean announceDrawn;
    /** Counts famines, from the first stage until Balance returns; a bounty can be completed once in each. */
    private long hardship;
    private long tick;

    public Hardship(WorldEngine engine, Path stateDir, WorldDisplay<?> display, WebhookPublisher webhooks, HardshipPlatform platform,
                    Logger logger, RandomGenerator random) {
        this.engine = engine;
        this.display = display;
        this.webhooks = webhooks;
        this.platform = platform;
        this.logger = logger;
        this.random = random;
        this.file = new AtomicJsonFile(stateDir, "hardship.json");
        this.bountyFile = new AtomicJsonFile(stateDir, "bounties.json");
        this.night = new NightSky(platform);
        roster = new Roster(() -> view, () -> random, new Events());
        spawns = new SpawnDirector(() -> view, () -> random, roster, players, platform);
        loot = new LootDirector(() -> view, () -> random, damping);
        display.extraBars(() -> bars);
    }

    // --- lifecycle -----------------------------------------------------------------------------------

    public void start() {
        load();
        publish();
        report();
        // A Blight that began before this version did not draw any.
        if (engine.currentState() == WorldState.BLIGHT && blight != visit()) drawBounties();
        started = true;
        // Mobs that were loaded with the world, before its state was known.
        early.forEach((body, tags) -> body.every(1, () -> {
            roster.loaded(body, tags);
            return false;
        }));
        early.clear();
    }

    public void tick() {
        if (!started) return;
        tick++;
        HardshipConfig config = config();
        night.tick(engine.currentState() == WorldState.BLIGHT && config.hardship().enabled() && config.hardship().night().enabled(),
                config.hardship().night());
        if (tick % 20 != 0) return;
        players.second(platform.players());
        roster.prune();
        if (config.champions().values().stream().flatMap(c -> c.weapons().stream()).anyMatch(w -> w.lightning() != null && w.lightning().creepers() > 0)) platform.lure();
        surge(surges.second(config.hardship().surge(), config.hardship().enabled(), engine.currentState(), active(), engine.stateAgeTicks(),
                engine.pending().isPresent(), random));
        if (surges.running()) surgeBar();
        champion();
        hunt();
        if (announceDrawn) announceBounties();
        if (tick % 200 == 0) save();
        if (tick % 1_200 == 0) damping.prune(config.loot().damping());
        if (bounties.takeChanged()) saveBounties();
    }

    public void stop() {
        if (!started) return;
        started = false;
        save();
        saveBounties();
        bars.clear();
        Relief.clear();
    }

    @Override
    public void onStateEntered(StateChange change) {
        WorldState to = change.to();
        if (to.famineStage() > 0 && change.from().famineStage() == 0) hardship++;
        if (surges.running() && !config().hardship().surge().states().contains(to)) surge(surges.end(config().hardship().surge(), active()));
        publish();
        if (change.from() == WorldState.BLIGHT && to != WorldState.BLIGHT && config().hardship().enabled()) {
            for (Spot p : platform.players()) bounties.survived(config().bounties(), p.id(), hardship, blight, drawn).forEach(b -> completed(p.id(), b));
        }
        if (to == WorldState.BLIGHT) {
            drawChampion();
            drawBounties();
        }
        save();
    }

    @Override
    public void onConfigApplied() {
        if (!started) return;
        publish();
        report();
    }

    private HardshipConfig config() { return engine.config().hardship(); }
    private long active() { return engine.snapshot() == null ? 0 : engine.snapshot().totalActiveTicks; }
    /** Identifies the state's current visit. */
    private long visit() { return engine.snapshot() == null ? -1 : engine.snapshot().stateEnteredTick; }

    private void publish() {
        view = HardshipView.of(config(), engine.currentState(), visit(), surges.running());
    }

    /** Names everything in the configuration that this Minecraft version does not have. */
    private void report() {
        HardshipConfig c = config();
        Set<String> out = new LinkedHashSet<>();
        for (Champion champion : c.champions().values()) {
            if (!champion.enabled()) continue;
            String where = "advanced/scourges/" + champion.id() + ".yaml";
            check(out, where, Kind.MOB, champion.mob());
            for (ItemSpec i : champion.equipment().values()) check(out, where, i);
            for (Weapon weapon : champion.weapons()) check(out, where, weapon.item());
            List<AbilityConfig> abilities = new ArrayList<>(champion.abilities());
            for (Phase p : champion.phases()) abilities.addAll(p.abilities());
            for (AbilityConfig a : abilities) if (a.settings().containsKey("effect")) check(out, where, Kind.EFFECT, a.text("effect"));
        }
        for (String mob : c.blighted().mobs().keySet()) check(out, "advanced/blighted.yaml", Kind.MOB, mob);
        if (c.blighted().food().enabled()) check(out, "advanced/blighted.yaml", c.blighted().food().item());
        for (String leaves : c.loot().goldenApples().leaves()) check(out, "loot.yaml", Kind.BLOCK, leaves);
        for (PoolEntry e : c.loot().pool()) check(out, "loot.yaml", e.item());
        for (PoolEntry e : c.loot().champion().pool()) check(out, "loot.yaml", e.item());
        for (Bounty b : c.bounties().bounties().values()) for (ItemSpec i : b.rewards()) check(out, "advanced/bounties.yaml", i);
        for (String line : out) logger.warn(line);
    }

    private void check(Set<String> out, String where, ItemSpec item) {
        check(out, where, Kind.ITEM, item.id());
        for (String e : item.enchantments().keySet()) check(out, where, Kind.ENCHANTMENT, e);
    }

    private void check(Set<String> out, String where, Kind kind, String id) {
        if (!platform.known(kind, id)) out.add(where + ": this Minecraft version has no " + kind.name().toLowerCase() + " " + id + "; it is left out");
    }

    // --- the champions of a Blight --------------------------------------------------------------------

    private void drawChampion() {
        HardshipConfig.ChampionPlan p = config().hardship().champion();
        boolean comes = config().hardship().enabled() && p.enabled() && random.nextDouble() < p.chance();
        Champion c = comes ? pick(Set.of()) : null;
        plan.begin(visit(), c == null ? null : c.id(), p.after().sampleTicks(random, 20));
    }

    /** @param without not one of these, unless there is no other */
    private Champion pick(Set<String> without) {
        List<Champion> possible = new ArrayList<>();
        double total = 0;
        for (Champion c : config().champions().values()) {
            if (!c.enabled() || c.weight() <= 0 || !platform.known(Kind.MOB, c.mob())) continue;
            possible.add(c);
            total += c.weight();
        }
        if (!without.isEmpty() && possible.stream().anyMatch(c -> !without.contains(c.id()))) {
            possible.removeIf(c -> without.contains(c.id()));
            total = possible.stream().mapToDouble(Champion::weight).sum();
        }
        double draw = random.nextDouble() * total;
        for (Champion c : possible) if ((draw -= c.weight()) < 0) return c;
        return possible.isEmpty() ? null : possible.get(possible.size() - 1);
    }

    private boolean blight() { return engine.currentState() == WorldState.BLIGHT && config().hardship().enabled(); }

    /** Every second: warns, and brings it. */
    private void champion() {
        if (!blight() || plan.visit != visit() || plan.champion == null || plan.came) return;
        Champion c = config().champions().get(plan.champion);
        if (c == null || !c.enabled()) {
            plan.next(null, 0); // taken out of the configuration
            return;
        }
        long age = engine.stateAgeTicks(), warning = Math.round(config().hardship().champion().warningSeconds() * 20);
        if (!plan.warned && age >= plan.at - warning) {
            plan.warned = true;
            plan.at = Math.max(plan.at, age);
            save();
            if (warning > 0) {
                Map<String, String> values = new HashMap<>(Map.of("scourge", c.name() + "&r", "time", Units.describeSeconds((plan.at - age) / 20.0)));
                display.announce(config().hardship().champion().ready(), values, null);
                webhooks.hardship("faf_scourge_warning", config().hardship().champion().ready(), values, o -> {
                    o.add("scourge", describe(c));
                    o.addProperty("seconds_left", (plan.at - age) / 20);
                    o.addProperty("number", plan.number + 1);
                });
            }
        }
        if (age < plan.at || plan.placing || tick < plan.notBefore) return;
        plan.placing = true;
        long visit = plan.visit;
        Place spawn = platform.spawn();
        int fighters = Math.max(1, Math.min(6, (int) players.active().stream()
                .filter(p -> p.world().equals(spawn.world()) && Math.hypot(p.x() - spawn.x(), p.z() - spawn.z()) <= NEAR_CHAMPION).count()));
        double health = (1 + config().hardship().champion().healthPerPlayer() * (fighters - 1)) * (1 + config().hardship().hunt().stronger() * plan.number);
        MobProfile profile = SpawnDirector.championProfile(c, health, Tags.blight(visit), Tags.order(plan.number + 1));
        platform.place(null, c.mob(), profile, 0, 12, body -> {
            if (body != null) roster.champion(body, c, profile.tags());
            platform.runGlobal(() -> arrived(c, visit, body != null, spawn));
        });
    }

    private void arrived(Champion c, long visit, boolean here, Place spawn) {
        if (plan.visit != visit) return; // the Blight ended meanwhile; the champion notices by itself
        plan.placing = false;
        if (!here) {
            plan.notBefore = tick + RETRY_TICKS;
            if (!plan.complained) {
                logger.warn("The Scourge " + c.id() + " could not appear at the world spawn (" + Math.round(spawn.x()) + " " + Math.round(spawn.y())
                        + " " + Math.round(spawn.z()) + "): there is no room, or another " + "plugin or the peaceful difficulty prevents it. Trying again every 30 seconds.");
            }
            plan.complained = true;
            return;
        }
        plan.arrived();
        save();
        Map<String, String> values = Map.of("scourge", c.name() + "&r");
        display.announce(c.arrival(), values, null);
        webhooks.hardship("faf_scourge_appeared", c.arrival(), values, o -> {
            o.add("scourge", describe(c));
            o.addProperty("number", plan.number);
        });
        logger.info("The Scourge " + c.id() + " has appeared at the world spawn");
    }

    // --- the hunt for the next one -------------------------------------------------------------------

    private boolean hunting() {
        HardshipConfig.Hunt h = config().hardship().hunt();
        return blight() && h.enabled() && config().hardship().champion().enabled() && plan.visit == visit() && !plan.none && !plan.underWay()
                && plan.number < h.maxScourges();
    }

    /** Blighted Creatures the next one takes in all, with who is playing now. */
    private int needed() {
        HardshipConfig.Hunt h = config().hardship().hunt();
        return h.kills() + h.killsPerPlayer() * Math.max(0, players.active().size() - 1);
    }

    private int huntLeft() { return Math.max(1, (int) Math.ceil((1 - plan.hunted) * needed() - 1e-6)); }

    /** Every second. */
    private void hunt() {
        if (!hunting()) {
            bars.remove(HUNT_BAR);
            return;
        }
        HardshipConfig.Hunt h = config().hardship().hunt();
        Map<String, String> values = Map.of("left", String.valueOf(huntLeft()));
        if (!plan.told) {
            plan.told = true;
            save();
            display.announce(h.start(), values, null);
        }
        if (!h.bossbarText().isEmpty()) {
            bars.put(HUNT_BAR, new WorldDisplay.Bar(new BossbarView(DisplayText.colorize(h.bossbarText().replace("{left}", values.get("left"))), h.bossbarColor(),
                    "progress", (float) Math.min(1, plan.hunted)), null, true));
        }
    }

    /** A share, so that what was reached is not lost when somebody joins. */
    private void hunted(double worth) {
        if (!hunting()) return;
        plan.hunted += worth / needed();
        if (plan.hunted < 1 - 1e-6) return;
        Champion c = pick(plan.before);
        if (c == null) plan.none = true;
        else plan.next(c.id(), engine.stateAgeTicks() + Math.round(config().hardship().champion().warningSeconds() * 20));
        save();
        hunt();
    }

    /** {@code /faf scourge}: what is known about this Blight's champion. */
    public List<String> championStatus() {
        List<String> out = new ArrayList<>();
        if (!blight()) {
            out.add("There is no Blight, so there is no Scourge.");
        } else if (plan.visit != visit() || plan.champion == null) {
            out.add(plan.number == 0 ? "This Blight has no Scourge." : "The next Scourge has not been drawn yet.");
        } else {
            String name = championName(plan.champion);
            if (!plan.came) {
                long left = plan.at - engine.stateAgeTicks();
                out.add(name + (left > 0 ? " will appear at the world spawn in " + Units.describeSeconds(left / 20.0) + " of active time; "
                        + (plan.warned ? "players know." : "players do not know yet.") : " is trying to appear at the world spawn."));
            } else if (plan.defeated) {
                out.add(name + " has been defeated.");
            } else {
                ChampionBrain brain = roster.ofBlight(plan.visit);
                out.add(name + (brain == null ? " has appeared, but nobody is near it (its chunk is not loaded) or it is gone." : " is here: " + brain.place() + "."));
            }
        }
        if (hunting()) out.add("Hunt: " + huntLeft() + " more Blighted Creature(s) draw out the next one. " + plan.number + " of "
                + config().hardship().hunt().maxScourges() + " came in this Blight.");
        for (ChampionBrain b : roster.champions()) if (b.summoned()) out.add("Called by an admin: " + championName(b.champion().id()) + ", " + b.place() + ".");
        return out;
    }

    private String championName(String id) {
        Champion c = config().champions().get(id);
        return c == null ? id : DisplayText.strip(DisplayText.colorize(c.name()));
    }

    /** @param id a champion, or {@code none} */
    public Result setChampion(String id) {
        Result refused = cannotChange();
        if (refused != null) return refused;
        if (id.equals("none")) {
            plan.next(null, 0);
            plan.none = true;
            save();
            return Result.ok("This Blight will have no " + (plan.number > 0 ? "other " : "") + "Scourge.");
        }
        Champion c = config().champions().get(id);
        if (c == null) return Result.no("There is no Scourge " + id + " (" + String.join(", ", championIds()) + ").");
        if (!platform.known(Kind.MOB, c.mob())) return Result.no("This Minecraft version has no " + c.mob() + ".");
        if (!c.enabled()) return Result.no(championName(id) + " is turned off in advanced/scourges/" + id + ".yaml.");
        return decide(c);
    }

    public Result rollChampion() {
        Result refused = cannotChange();
        if (refused != null) return refused;
        Champion c = pick(plan.before);
        return c == null ? Result.no("No Scourge is enabled in advanced/scourges/.") : decide(c);
    }

    private Result cannotChange() {
        if (!config().hardship().enabled()) return Result.no("Hardship is turned off in hardship.yaml.");
        if (engine.currentState() != WorldState.BLIGHT) return Result.no("Scourges only come with a Blight, and there is none. /faf scourge spawn calls one at any time.");
        if (plan.visit != visit()) plan.begin(visit(), null, 0);
        if (plan.underWay() && (plan.came || plan.placing)) {
            return Result.no("This Blight's Scourge is already here: " + championName(plan.champion) + ". /faf scourge spawn calls another one.");
        }
        return null;
    }

    private Result decide(Champion c) {
        long age = engine.stateAgeTicks(), warning = Math.round(config().hardship().champion().warningSeconds() * 20);
        // Everyone gets the whole warning, also about a champion that was changed at the last moment.
        boolean planned = plan.underWay() && !plan.warned;
        plan.none = false;
        plan.next(c.id(), Math.max(planned ? plan.at : 0, age + warning));
        save();
        return Result.ok(championName(c.id()) + " will appear at the world spawn in " + Units.describeSeconds((plan.at - age) / 20.0) + ".");
    }

    /** Calls one at once near a player (null: at the world spawn). It stays in any state, until it is defeated. */
    public Result summon(String id, UUID near) {
        Champion c = config().champions().get(id);
        if (c == null) return Result.no("There is no Scourge " + id + " (" + String.join(", ", championIds()) + ").");
        if (!platform.known(Kind.MOB, c.mob())) return Result.no("This Minecraft version has no " + c.mob() + ".");
        MobProfile profile = SpawnDirector.championProfile(c, 1, Tags.SUMMONED);
        platform.place(near, c.mob(), profile, near == null ? 0 : 4, 12, body -> {
            if (body == null) logger.warn("The Scourge " + id + " could not be called: there is no room, or another plugin or the peaceful difficulty prevents it");
            else roster.champion(body, c, profile.tags());
        });
        return Result.ok("Calling " + championName(id) + ". It stays until it is defeated.");
    }

    public Result giveWeapon(String id, UUID to, String name) {
        Weapon weapon = config().weapon(id);
        if (weapon == null) return Result.no("There is no weapon " + id + " (" + String.join(", ", weaponIds()) + ").");
        platform.give(to, List.of(weapon.item().roll(random)), left -> {
            if (!left.isEmpty()) logger.warn("The weapon " + id + " did not fit into " + name + "'s inventory");
        });
        return Result.ok(name + " receives " + DisplayText.strip(DisplayText.colorize(weapon.item().name())) + ".");
    }

    public List<String> weaponIds() { return config().weaponIds(); }

    /** The weapon an item is marked as, or null. Safe on any thread. */
    public Weapon weapon(String marker) { return marker == null ? null : view.config().marked(marker); }

    /** Lightning where such tridents land. */
    public Stormcaller storm() { return storm; }

    /** From how far creepers notice someone who holds this; 0: as usual. Safe on any thread. */
    public double lures(String marker, int channeling) {
        Weapon w = weapon(marker);
        return w == null || w.lightning() == null || channeling < Stormcaller.CHAINS_ON ? 0 : w.lightning().creepers();
    }

    public List<String> championIds() { return List.copyOf(config().champions().keySet()); }

    private JsonObject describe(Champion c) {
        JsonObject o = new JsonObject();
        o.addProperty("id", c.id());
        o.addProperty("name", championName(c.id()));
        o.addProperty("color", c.color().bossbar());
        return o;
    }

    /** Names of the champions that are in the world now, for players: a drawn one that has not come is not among them. */
    public List<String> championsHere() {
        return roster.champions().stream().map(b -> championName(b.champion().id())).sorted().toList();
    }

    // --- surges --------------------------------------------------------------------------------------

    private void surge(Surges.Change change) {
        if (change == Surges.Change.NONE) return;
        HardshipConfig.Surge s = config().hardship().surge();
        boolean begins = change == Surges.Change.STARTED;
        publish();
        save();
        display.announce(begins ? s.start() : s.end(), Map.of(), null);
        if (!begins) bars.remove(SURGE_BAR);
        webhooks.hardship(begins ? "faf_surge_started" : "faf_surge_ended", begins ? s.start() : s.end(), Map.of(), o -> { });
        logger.info(begins ? "A Blight Surge begins" : "The Blight Surge is over");
    }

    private void surgeBar() {
        HardshipConfig.Surge s = config().hardship().surge();
        float left = Math.max(0, Math.min(1, (surges.endsAt - active()) / (float) Math.max(1, surges.lengthTicks)));
        bars.put(SURGE_BAR, new WorldDisplay.Bar(new BossbarView(DisplayText.colorize(s.bossbarText()), s.bossbarColor(), "progress", left), null, true));
    }

    public String surgeStatus() {
        return surges.running() ? "A surge is running for another " + Units.describeSeconds(Math.max(0, surges.endsAt - active()) / 20.0) + "."
                : "No surge is running.";
    }

    public Result startSurge() {
        HardshipConfig.Surge s = config().hardship().surge();
        if (surges.running()) return Result.no("A surge is already running.");
        if (!config().hardship().enabled() || !s.enabled()) return Result.no("Surges are turned off in hardship.yaml.");
        if (!s.states().contains(engine.currentState())) return Result.no("A surge cannot run in " + engine.displayName(engine.currentState()) + " (hardship.yaml surge.states).");
        surge(surges.start(s, active(), random));
        return Result.ok("The surge begins.");
    }

    public Result stopSurge() {
        if (!surges.running()) return Result.no("No surge is running.");
        surge(surges.end(config().hardship().surge(), active()));
        return Result.ok("The surge is over.");
    }

    // --- hooks: any thread ---------------------------------------------------------------------------

    public HardshipView view() { return view; }
    public SpawnDirector spawns() { return spawns; }
    public LootDirector loot() { return loot; }

    /** One of the mod's mobs (see {@link Tags#ours}) was loaded. On its thread. */
    public void loaded(MobBody body, Collection<String> tags) {
        if (started) roster.loaded(body, Set.copyOf(tags));
        else early.put(body, Set.copyOf(tags));
    }

    /**
     * One of the mod's mobs is about to lose health.
     *
     * @param by    the player who did it, or null
     * @param melee they struck it themselves
     * @return how much of {@code amount} counts, before armour; negative: it is a copy, and breaks
     */
    public double mobHurt(UUID mob, Collection<String> tags, Foe by, boolean melee, double amount) {
        if (by != null) players.fought(by.id());
        if (tags.contains(Tags.DECOY)) return by == null ? 0 : -1;
        if (by != null && melee && Tags.has(tags, Trait.ASHEN)) by.ignite(3);
        ChampionBrain brain = roster.brain(mob);
        return brain == null ? amount : brain.hurt(by == null ? null : by.id(), by == null ? null : by.name(), amount);
    }

    /** One of the mod's mobs hits a player. Returns the damage, before armour. */
    public double playerHurt(UUID mob, String species, Collection<String> tags, boolean projectile, Foe victim, double amount) {
        players.fought(victim.id());
        if (tags.contains(Tags.DECOY)) return amount * 0.25;
        ChampionBrain brain = roster.brain(mob);
        if (brain != null) {
            brain.hit(victim);
            return projectile ? brain.champion().rangedDamage() : amount;
        }
        if (!tags.contains(Tags.BLIGHTED)) return amount;
        if (Tags.has(tags, Trait.RAVENOUS)) victim.effect("minecraft:hunger", 2, 160);
        BlightedMob m = view.config().blighted().mobs().get(species);
        return projectile && m != null ? amount * m.damage() : amount;
    }

    /** A hostile mob died. Returns what it leaves in addition to its own drops. */
    public LootDirector.Drops died(LootDirector.Death death) {
        if (death.tags().contains(Tags.DECOY)) return LootDirector.Drops.NONE;
        ChampionBrain brain = roster.brain(death.mobId());
        if (brain != null) return new LootDirector.Drops(brain.died(), 0);
        if (LootDirector.counts(death) && Tags.championId(death.tags()) == null) {
            double worth = loot.worth(death);
            boolean blighted = death.tags().contains(Tags.BLIGHTED);
            if (blighted || view.surge()) {
                String trait = Tags.trait(death.tags());
                platform.runGlobal(() -> {
                    credit(death.player(), blighted, trait, null, 0);
                    if (!blighted || worth <= 0) return;
                    hunted(worth);
                    spoils(death.player());
                });
            }
            return loot.ordinary(death, worth);
        }
        return LootDirector.Drops.NONE;
    }

    /** Defeating a Blighted Creature feeds, and keeps the state's hunger away for a while. */
    private void spoils(UUID player) {
        HardshipConfig.Spoils s = config().blighted().spoils();
        if (!s.enabled() || !s.states().contains(engine.currentState())) return;
        if (s.food() > 0 || s.saturation() > 0) platform.feed(player, s.food(), s.saturation());
        if (s.relief() > 0) relieved(player, Relief.grant(player, s.relief(), s.reliefAtMost()));
    }

    private void relieved(UUID player, double seconds) {
        display.announce(config().blighted().spoils().message(), Map.of("time", Units.describeSeconds(Math.round(seconds))), Set.of(player));
    }

    /** A player is about to eat an item with this marker. It counts as eaten under what this grants. On their thread. */
    public void eats(UUID player, String marker) {
        HardshipConfig.Blighted b = view.config().blighted();
        if (!HardshipConfig.SpecialFood.MARKER.equals(marker) || !b.food().enabled() || !b.spoils().states().contains(view.state())) return;
        // At least for the bite itself.
        double seconds = Relief.grant(player, Math.max(1, b.food().relief()), Math.max(b.food().relief(), Math.max(1, b.spoils().reliefAtMost())));
        platform.runGlobal(() -> relieved(player, seconds));
    }

    /** On any thread. */
    public void playerDied(UUID player) { platform.runGlobal(() -> bounties.died(config().bounties(), player)); }

    // --- bounties ------------------------------------------------------------------------------------

    /** The rotating bounties that are there now. */
    private Set<String> drawn() { return blight() && blight == visit() ? drawn : Set.of(); }

    private void drawBounties() {
        blight = visit();
        drawn.clear();
        if (!config().hardship().enabled() || !config().bounties().enabled()) return;
        List<Bounty> possible = new ArrayList<>(config().bounties().bounties().values().stream().filter(b -> b.rotates() && possible(b)).toList());
        while (!possible.isEmpty() && drawn.size() < config().bounties().rotation()) drawn.add(possible.remove(random.nextInt(possible.size())).id());
        announceDrawn = !drawn.isEmpty();
        save();
    }

    /** Whether a Blight can have what this one asks for. */
    private boolean possible(Bounty b) {
        HardshipConfig.Hardship h = config().hardship();
        int most = !h.champion().enabled() ? 0 : h.hunt().enabled() ? h.hunt().maxScourges() : h.champion().chance() > 0 ? 1 : 0;
        return b.states().contains(WorldState.BLIGHT) && switch (b.objective()) {
            case KILL_SCOURGES -> most >= Math.max(1, b.order()) && (b.champion().isEmpty() || config().champion(b.champion()).filter(Champion::enabled).isPresent());
            case KILL_DIFFERENT_SCOURGES -> most >= b.count();
            case SURGE_KILLS, KILL_IN_DIFFERENT_SURGES -> h.surge().enabled() && h.surge().states().contains(WorldState.BLIGHT) && h.surge().chancePerMinute() > 0;
            default -> config().blighted().enabled() && h.rates(WorldState.BLIGHT).blighted() > 0;
        };
    }

    private void announceBounties() {
        announceDrawn = false;
        List<String> names = config().bounties().bounties().values().stream().filter(b -> drawn().contains(b.id())).map(b -> b.name() + "&r").toList();
        if (!names.isEmpty()) display.announce(config().bounties().drawn(), Map.of("bounties", String.join("&7, &f", names)), null);
    }

    private void credit(UUID player, boolean blighted, String trait, String champion, int order) {
        BountyBoard.Kill kill = new BountyBoard.Kill(engine.currentState(), hardship, visit(), drawn(), blighted, trait, champion, order,
                surges.running() ? surges.number : -1);
        bounties.kill(config().bounties(), player, kill).forEach(b -> completed(player, b));
    }

    private void completed(UUID player, Bounty b) {
        Map<String, String> values = Map.of("bounty", b.name() + "&r");
        display.announce(config().bounties().completed(), values, Set.of(player));
        Spot who = platform.players().stream().filter(p -> p.id().equals(player)).findFirst().orElse(null);
        webhooks.hardship("faf_bounty_completed", null, values, o -> {
            JsonObject bounty = new JsonObject();
            bounty.addProperty("id", b.id());
            bounty.addProperty("name", DisplayText.strip(DisplayText.colorize(b.name())));
            o.add("bounty", bounty);
            o.addProperty("player", who == null ? null : who.name());
        });
        saveBounties(); // before anything is handed out
        claim(player);
    }

    public record BountyLine(String name, String description, int progress, int count, boolean done, boolean thisBlight, List<String> rewards) {}

    public List<BountyLine> bounties(UUID player) {
        List<BountyLine> out = new ArrayList<>();
        if (!config().bounties().enabled()) return out;
        for (Bounty b : config().bounties().bounties().values()) {
            if (b.rotates() && !drawn().contains(b.id())) continue;
            out.add(new BountyLine(DisplayText.strip(DisplayText.colorize(b.name())), DisplayText.strip(DisplayText.colorize(b.description())),
                    bounties.progress(player, b, visit()), b.count(), hardship > 0 && bounties.done(player, b, hardship, visit()), b.rotates(), b.rewards().stream().map(ItemSpec::describe).toList()));
        }
        return out;
    }

    public int unclaimed(UUID player) { return bounties.owed(player); }

    /** Hands over what is waiting; what does not fit keeps waiting. Returns how many items are tried. */
    public int claim(UUID player) {
        List<BountyBoard.Owed> owed = bounties.beginGiving(player);
        if (owed.isEmpty()) return 0;
        List<BountyBoard.Owed> tried = new ArrayList<>();
        List<ItemSpec> items = new ArrayList<>();
        for (BountyBoard.Owed o : owed) {
            ItemSpec item = BountyBoard.item(config().bounties(), o);
            if (item == null) continue; // the bounty was changed since
            tried.add(o);
            items.add(item.roll(random));
        }
        platform.give(player, items, left -> {
            bounties.given(player, owed, left.stream().map(tried::get).toList());
            saveBounties();
        });
        return items.size();
    }

    // --- champions report ----------------------------------------------------------------------------

    private final class Events implements ChampionBrain.Events {
        @Override public HardshipView view() { return view; }

        @Override
        public void say(ChampionBrain brain, MessageVariant message, boolean everyone) {
            MobBody b = brain.body();
            Set<UUID> to = everyone ? null : players.within(b.world(), b.x(), b.y(), b.z(), NEAR_CHAMPION);
            platform.runGlobal(() -> display.announce(message, Map.of("scourge", brain.champion().name() + "&r"), to));
        }

        @Override
        public void bossbar(ChampionBrain brain, BossbarView bar) {
            MobBody b = brain.body();
            String key = b.id().toString();
            if (bar == null) bars.remove(key);
            else bars.put(key, new WorldDisplay.Bar(bar, players.within(b.world(), b.x(), b.y(), b.z(), brain.champion().bossbarRange()), false));
        }

        @Override
        public void defeated(ChampionBrain brain, WorldState state, Map<UUID, String> contributors, List<ItemSpec> loot, ItemSpec weapon) {
            Champion c = brain.champion();
            platform.runGlobal(() -> {
                if (!brain.summoned() && brain.visit() == plan.visit) {
                    plan.defeated = true;
                    save();
                }
                Map<String, String> values = Map.of("scourge", c.name() + "&r", "player", ChampionBrain.names(contributors),
                        "weapon", weapon == null ? "" : weapon.name() + "&r");
                display.announce(c.defeat(), values, null);
                webhooks.hardship("faf_scourge_defeated", c.defeat(), values, o -> {
                    o.add("scourge", describe(c));
                    JsonArray names = new JsonArray();
                    contributors.values().forEach(names::add);
                    o.add("players", names);
                    o.addProperty("weapon", weapon == null ? null : DisplayText.strip(DisplayText.colorize(weapon.name())));
                });
                for (UUID id : contributors.keySet()) credit(id, false, null, c.id(), brain.order());
            });
        }

        @Override
        public void gone(ChampionBrain brain) {
            bars.remove(brain.body().id().toString());
            roster.forget(brain);
        }
    }

    // --- status --------------------------------------------------------------------------------------

    /** What the state makes possible, in words, for {@code /faf info}; "" when nothing. */
    public String danger() {
        HardshipView v = view;
        List<String> out = new ArrayList<>();
        if (v.rates().blighted() > 0 && v.config().blighted().enabled()) out.add("Blighted Creatures");
        if (v.rates().illusioners() > 0) out.add("Illusioners");
        if (blight() && v.config().hardship().champion().enabled()) out.add(v.config().hardship().hunt().enabled() ? "Scourges" : "a Scourge");
        if (blight() && v.config().hardship().night().enabled()) out.add("endless night");
        if (v.rareDrops() > 1 || v.bonusDrops() > 0) out.add("better loot");
        if (v.goldenApples() > 0) out.add("golden apples among the leaves");
        return String.join(", ", out);
    }

    public List<Map.Entry<String, String>> debug() {
        HardshipView v = view;
        List<Map.Entry<String, String>> out = new ArrayList<>();
        out.add(Map.entry("Hardship", v.config().hardship().enabled() ? "on, number " + hardship : "off"));
        out.add(Map.entry("Spawns", percent(v.rates().blighted()) + " Blighted, " + percent(v.rates().illusioners()) + " Illusioners, " + percent(v.companions()) + " companions"));
        out.add(Map.entry("Loot", "rare drops x" + v.rareDrops() + ", bonus " + percent(v.bonusDrops()) + ", golden apples " + percent(v.goldenApples())));
        out.add(Map.entry("Loaded", roster.blighted() + " Blighted, " + roster.champions().size() + " Scourge(s)"));
        out.add(Map.entry("Scourge", String.join(" ", championStatus())));
        out.add(Map.entry("Surge", surgeStatus()));
        out.add(Map.entry("Sky", night.describe()));
        out.add(Map.entry("Playing", players.active().size() + " of " + platform.players().size()));
        return out;
    }

    private static String percent(double share) { return Units.describeChance(share); }

    // --- saves ---------------------------------------------------------------------------------------

    private void load() {
        AtomicJsonFile.LoadResult<Boolean> r = file.load(o -> {
            hardship = o.get("hardship").getAsLong();
            JsonObject s = o.getAsJsonObject("surge"), c = o.getAsJsonObject("champion");
            surges.endsAt = s.get("ends_at").getAsLong();
            surges.lengthTicks = s.get("length").getAsLong();
            surges.restsUntil = s.get("rests_until").getAsLong();
            surges.number = s.get("number").getAsLong();
            plan.begin(c.get("visit").getAsLong(), c.get("id").isJsonNull() ? null : c.get("id").getAsString(), c.get("at").getAsLong());
            plan.warned = c.get("warned").getAsBoolean();
            plan.came = c.get("came").getAsBoolean();
            plan.defeated = c.get("defeated").getAsBoolean();
            // Files up to 1.0-dev.17 have only the one champion, and no bounties.
            if (c.has("number")) {
                plan.number = c.get("number").getAsInt();
                c.getAsJsonArray("before").forEach(e -> plan.before.add(e.getAsString()));
                plan.none = c.get("none").getAsBoolean();
                plan.hunted = c.get("hunted").getAsDouble();
                plan.told = c.get("told").getAsBoolean();
            } else if (plan.came) {
                plan.arrived();
            }
            if (o.has("bounties")) {
                JsonObject b = o.getAsJsonObject("bounties");
                blight = b.get("blight").getAsLong();
                b.getAsJsonArray("drawn").forEach(e -> drawn.add(e.getAsString()));
            }
            return true;
        });
        if (r.problem() != null) logger.warn(r.problem());
        AtomicJsonFile.LoadResult<BountyBoard> b = bountyFile.load(BountyBoard::fromJson);
        if (b.problem() != null) logger.warn(b.problem());
        if (b.value() != null) bounties = b.value();
    }

    private JsonObject saved;

    private void save() {
        JsonObject o = new JsonObject(), s = new JsonObject(), c = new JsonObject();
        o.addProperty("format", 1);
        o.addProperty("hardship", hardship);
        s.addProperty("ends_at", surges.endsAt);
        s.addProperty("length", surges.lengthTicks);
        s.addProperty("rests_until", surges.restsUntil);
        s.addProperty("number", surges.number);
        c.addProperty("visit", plan.visit);
        c.addProperty("id", plan.champion);
        c.addProperty("at", plan.at);
        c.addProperty("warned", plan.warned);
        c.addProperty("came", plan.came);
        c.addProperty("defeated", plan.defeated);
        JsonArray before = new JsonArray(), ids = new JsonArray();
        plan.before.forEach(before::add);
        drawn.forEach(ids::add);
        c.addProperty("number", plan.number);
        c.add("before", before);
        c.addProperty("none", plan.none);
        c.addProperty("hunted", plan.hunted);
        c.addProperty("told", plan.told);
        JsonObject b = new JsonObject();
        b.addProperty("blight", blight);
        b.add("drawn", ids);
        o.add("bounties", b);
        o.add("surge", s);
        o.add("champion", c);
        if (o.equals(saved)) return;
        saved = o;
        write(file, o);
    }

    private void saveBounties() { write(bountyFile, bounties.toJson()); }

    private void write(AtomicJsonFile to, JsonObject json) {
        try {
            to.save(json);
        } catch (IOException e) {
            logger.error("Could not save " + to.file().getFileName() + ": " + e.getMessage());
        }
    }
}
