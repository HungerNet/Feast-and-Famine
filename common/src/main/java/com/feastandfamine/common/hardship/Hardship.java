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
import com.feastandfamine.common.hardship.HardshipPlatform.Kind;
import com.feastandfamine.common.hardship.HardshipPlatform.Place;
import com.feastandfamine.common.hardship.HardshipPlatform.Spot;
import com.feastandfamine.common.persistence.AtomicJsonFile;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPublisher;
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
    /** Share of its health a champion gets for each further player near the spawn. */
    public static final double HEALTH_PER_PLAYER = 0.3;
    private static final int RETRY_TICKS = 600;
    private static final String SURGE_BAR = "surge";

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
        if (tick % 1_200 == 0) damping.prune(config.loot().damping());
        if (bounties.takeChanged()) saveBounties();
    }

    public void stop() {
        if (!started) return;
        started = false;
        save();
        saveBounties();
        bars.clear();
    }

    @Override
    public void onStateEntered(StateChange change) {
        WorldState to = change.to();
        if (to.famineStage() > 0 && change.from().famineStage() == 0) hardship++;
        if (surges.running() && !config().hardship().surge().states().contains(to)) surge(surges.end(config().hardship().surge(), active()));
        publish();
        if (to == WorldState.BLIGHT) drawChampion();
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

    // --- the champion of a Blight --------------------------------------------------------------------

    private void drawChampion() {
        HardshipConfig.ChampionPlan p = config().hardship().champion();
        boolean comes = config().hardship().enabled() && p.enabled() && random.nextDouble() < p.chance();
        Champion c = comes ? pick() : null;
        plan.begin(visit(), c == null ? null : c.id(), p.after().sampleTicks(random, 20));
    }

    private Champion pick() {
        List<Champion> possible = new ArrayList<>();
        double total = 0;
        for (Champion c : config().champions().values()) {
            if (!c.enabled() || c.weight() <= 0 || !platform.known(Kind.MOB, c.mob())) continue;
            possible.add(c);
            total += c.weight();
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
        if (c == null || !c.enabled()) return;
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
                });
            }
        }
        if (age < plan.at || plan.placing || tick < plan.notBefore) return;
        plan.placing = true;
        long visit = plan.visit;
        Place spawn = platform.spawn();
        int fighters = Math.max(1, Math.min(6, (int) players.active().stream()
                .filter(p -> p.world().equals(spawn.world()) && Math.hypot(p.x() - spawn.x(), p.z() - spawn.z()) <= NEAR_CHAMPION).count()));
        platform.place(null, c.mob(), SpawnDirector.championProfile(c, 1 + HEALTH_PER_PLAYER * (fighters - 1), Tags.blight(visit)), 0, 12, body -> {
            if (body != null) roster.champion(body, c, false, visit);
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
        plan.came = true;
        save();
        Map<String, String> values = Map.of("scourge", c.name() + "&r");
        display.announce(c.arrival(), values, null);
        webhooks.hardship("faf_scourge_appeared", c.arrival(), values, o -> o.add("scourge", describe(c)));
        logger.info("The Scourge " + c.id() + " has appeared at the world spawn");
    }

    /** {@code /faf scourge}: what is known about this Blight's champion. */
    public List<String> championStatus() {
        List<String> out = new ArrayList<>();
        if (!blight()) {
            out.add("There is no Blight, so there is no Scourge.");
        } else if (plan.visit != visit() || plan.champion == null) {
            out.add("This Blight has no Scourge.");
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
            plan.begin(visit(), null, 0);
            save();
            return Result.ok("This Blight will have no Scourge.");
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
        Champion c = pick();
        return c == null ? Result.no("No Scourge is enabled in advanced/scourges/.") : decide(c);
    }

    private Result cannotChange() {
        if (!config().hardship().enabled()) return Result.no("Hardship is turned off in hardship.yaml.");
        if (engine.currentState() != WorldState.BLIGHT) return Result.no("Scourges only come with a Blight, and there is none. /faf scourge spawn calls one at any time.");
        if (plan.visit == visit() && (plan.came || plan.placing)) {
            return Result.no("This Blight already had its Scourge: " + championName(plan.champion) + ". /faf scourge spawn calls another one.");
        }
        return null;
    }

    private Result decide(Champion c) {
        long age = engine.stateAgeTicks(), warning = Math.round(config().hardship().champion().warningSeconds() * 20);
        // Everyone gets the whole warning, also about a champion that was changed at the last moment.
        boolean planned = plan.visit == visit() && plan.champion != null && !plan.warned;
        plan.begin(visit(), c.id(), Math.max(planned ? plan.at : 0, age + warning));
        save();
        return Result.ok(championName(c.id()) + " will appear at the world spawn in " + Units.describeSeconds((plan.at - age) / 20.0) + ".");
    }

    /** Calls one at once near a player (null: at the world spawn). It stays in any state, until it is defeated. */
    public Result summon(String id, UUID near) {
        Champion c = config().champions().get(id);
        if (c == null) return Result.no("There is no Scourge " + id + " (" + String.join(", ", championIds()) + ").");
        if (!platform.known(Kind.MOB, c.mob())) return Result.no("This Minecraft version has no " + c.mob() + ".");
        platform.place(near, c.mob(), SpawnDirector.championProfile(c, 1, Tags.SUMMONED), near == null ? 0 : 4, 12, body -> {
            if (body == null) logger.warn("The Scourge " + id + " could not be called: there is no room, or another plugin or the peaceful difficulty prevents it");
            else roster.champion(body, c, true, -1);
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
            boolean blighted = death.tags().contains(Tags.BLIGHTED);
            if (blighted || view.surge()) platform.runGlobal(() -> credit(death.player(), blighted, null));
        }
        return loot.ordinary(death);
    }

    // --- bounties ------------------------------------------------------------------------------------

    private void credit(UUID player, boolean blighted, String champion) {
        for (Bounty b : bounties.kill(config().bounties(), player, engine.currentState(), hardship, blighted, champion, surges.running() ? surges.number : -1)) {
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
    }

    public record BountyLine(String name, String description, int progress, int count, boolean done, List<String> rewards) {}

    public List<BountyLine> bounties(UUID player) {
        List<BountyLine> out = new ArrayList<>();
        if (!config().bounties().enabled()) return out;
        for (Bounty b : config().bounties().bounties().values()) {
            out.add(new BountyLine(DisplayText.strip(DisplayText.colorize(b.name())), DisplayText.strip(DisplayText.colorize(b.description())),
                    bounties.progress(player, b), b.count(), hardship > 0 && bounties.done(player, b, hardship), b.rewards().stream().map(ItemSpec::describe).toList()));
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
                    com.google.gson.JsonArray names = new com.google.gson.JsonArray();
                    contributors.values().forEach(names::add);
                    o.add("players", names);
                    o.addProperty("weapon", weapon == null ? null : DisplayText.strip(DisplayText.colorize(weapon.name())));
                });
                for (UUID id : contributors.keySet()) credit(id, false, c.id());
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
        if (blight() && v.config().hardship().champion().enabled()) out.add("a Scourge");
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
            return true;
        });
        if (r.problem() != null) logger.warn(r.problem());
        AtomicJsonFile.LoadResult<BountyBoard> b = bountyFile.load(BountyBoard::fromJson);
        if (b.problem() != null) logger.warn(b.problem());
        if (b.value() != null) bounties = b.value();
    }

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
        o.add("surge", s);
        o.add("champion", c);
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
