package com.feastandfamine.common.engine;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigFolder;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.display.MessagePicker;
import com.feastandfamine.common.persistence.AtomicJsonFile;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.random.RandomGenerator;

/**
 * Owns the world. All methods are called on the thread that owns server-wide state: the server
 * thread, or the global region thread on Folia. Only {@link #config()} is safe from other threads.
 *
 * <pre>
 * tick ─► Balance/Plenty: the age reaches the start of the next tier ─► tier change (not while a change is pending)
 *      ─► the wait for the next evaluation elapses ─► evaluate (fresh random draw, now)
 *           holds  ─► held + 1 (the chance of change rises) ─► draw the next wait
 *           change ─► save the pending change ─► transition warning ─► delay ─► enter the new state, fresh
 * </pre>
 *
 * <p>A tier is a name for the state's age ({@code balancing.yaml tiers}), so it never moves at an
 * evaluation and never shows players when the world reconsiders.
 *
 * <p>The future is never stored: an outcome only exists once its evaluation has happened, and
 * the random source is seeded afresh on every start. A decided change is saved before its
 * warning is shown, so a warning is never sent for a change that does not come (unless an admin
 * cancels it). Every change is saved before listeners are notified.
 */
public final class WorldEngine {

    /** Outcome of a command-style operation. {@code notes} are extra lines for the sender. */
    public record Result(boolean ok, String message, List<String> notes, Evaluation evaluation) {
        static Result fail(String message) { return new Result(false, message, List.of(), null); }
        static Result ok(String message, List<String> notes) { return new Result(true, message, List.copyOf(notes), null); }
    }

    public record ReloadResult(boolean ok, List<String> messages) {}

    /** Evaluations are never closer than one second. */
    private static final long MIN_WAIT_TICKS = Timing.TICKS_PER_SECOND;

    private final Path configDir;
    private final StateStore store;
    private final Logger logger;
    private final Clock clock;
    /** Also read by other mods' threads, which go on while the server is paused. */
    private volatile Instant lastTick;
    private final RandomGenerator random;
    private final MessagePicker picker;
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();

    /** Immutable; volatile because Folia reads permission levels on region threads (tab completion). */
    private volatile FafConfig config = ConfigLoader.defaults();
    /** True while running on built-in defaults because the folder could not be loaded at startup. */
    private boolean fallbackConfig = true;
    /**
     * True for a new world whose configuration could not be loaded: {@code initial-state} is not
     * known yet, so {@link #state} only stands in for it and is not saved. The world begins with
     * the first successful load, or when an admin changes it.
     */
    private boolean unbegun;
    private PersistedState state;
    private long ticksSinceSave;
    private volatile boolean started;

    public WorldEngine(Path configDir, StateStore store, Logger logger, Clock clock) {
        this(configDir, store, logger, clock, new SplittableRandom(new SecureRandom().nextLong()));
    }

    public WorldEngine(Path configDir, StateStore store, Logger logger, Clock clock, RandomGenerator random) {
        this.configDir = configDir;
        this.store = store;
        this.logger = logger;
        this.clock = clock;
        this.random = random;
        this.picker = new MessagePicker(random);
    }

    public void addListener(EngineListener listener) {
        listeners.add(listener);
    }

    // --- lifecycle ------------------------------------------------------------------------------

    /** Loads the configuration folder and the saved world. */
    public void start() {
        try {
            ConfigLoader.seed(configDir, logger);
        } catch (IOException e) {
            logger.warn("Could not create the default configuration files: " + e.getMessage());
        }
        try {
            List<String> featureProblems = new ArrayList<>();
            config = ConfigLoader.loadAtStartup(configDir, featureProblems);
            fallbackConfig = false;
            if (!featureProblems.isEmpty()) {
                logger.error("Some hardship files have problems. What they set up is off until they are fixed and /faf reload "
                        + "succeeds; the world runs on:");
                featureProblems.forEach(p -> logger.error("  " + p));
            }
        } catch (ConfigException e) {
            logger.error("The configuration in " + configDir + " could not be used. The world holds still (no evaluations) "
                    + "until it is fixed and /faf reload succeeds:");
            e.problems().forEach(p -> logger.error("  " + p));
            config = ConfigLoader.defaults();
            fallbackConfig = true;
        }
        config.warnings().forEach(logger::warn);

        StateStore.LoadResult loaded = store.load();
        if (loaded.note() != null) logger.warn(loaded.note());
        if (loaded.problem() != null) logger.error("Saved world: " + loaded.problem());
        if (loaded.state() != null) {
            state = loaded.state();
            logger.info("Resumed " + describeWorld() + (loaded.source() == AtomicJsonFile.LoadResult.Source.BACKUP
                    ? " from the backup file" : ""));
        } else {
            unbegun = fallbackConfig;
            state = PersistedState.fresh(config.settings().initialState(), now());
            logger.info(unbegun ? "No saved world; it begins in its initial-state once the configuration is fixed"
                    : "No saved world; starting in " + describeWorld());
        }
        started = true;
        lastTick = now();
        save();
        notifyConfigApplied();
    }

    /** Called once per server tick. */
    public void tick() {
        if (!started) return;
        lastTick = now();
        state.totalActiveTicks++;
        checkTierAge();
        if (state.pending != null) {
            state.pending.elapsedTicks++;
            if (state.pending.elapsedTicks >= state.pending.delayTicks) applyPending();
        } else if (evaluationsActive()) {
            if (state.waitTotalTicks <= 0) scheduleWait();
            state.waitElapsedTicks++;
            if (state.waitElapsedTicks >= state.waitTotalTicks) evaluate(null);
        }
        ticksSinceSave++;
        if (ticksSinceSave >= (long) config.settings().autosaveSeconds() * Timing.TICKS_PER_SECOND) save();
    }

    /** Whether the server does not tick: Minecraft pauses an empty one, and its console still takes commands. */
    public boolean standsStill() {
        return started && Duration.between(lastTick, now()).toSeconds() >= 5;
    }

    public void stop() {
        if (!started) return;
        save();
        started = false;
    }

    // --- operations -----------------------------------------------------------------------------

    /**
     * {@code /faf state set <state> [tier]}: changes immediately, without a warning. Any state is
     * allowed (an admin override). A tier (Balance and Plenty) makes the state as old as that tier:
     * its age becomes the age at which the tier begins, and its memory what a visit of that age has
     * typically held. Setting the current state with a tier moves it to that tier. A pending
     * change is cancelled.
     */
    public Result setState(WorldState target, String tierRef, String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        StateDefinition def = config.state(target);
        int tier = 1;
        if (tierRef != null) {
            if (!def.hasTiers()) {
                return Result.fail(def.name() + " has no tiers (only " + name(WorldState.BALANCE) + " and "
                        + name(WorldState.PLENTY) + " do); use /faf state set " + target.id());
            }
            Optional<Integer> found = Tier.find(def.tiers(), tierRef);
            if (found.isEmpty()) return Result.fail(def.name() + " has no tier '" + tierRef + "' (tiers: " + tierList(def) + ")");
            tier = found.get();
        }
        List<String> notes = new ArrayList<>();
        PersistedState.Pending pending = state.pending;
        if (target == state.state) {
            if (tierRef == null) {
                return Result.fail("The world is already in " + def.name()
                        + (def.hasTiers() ? ". To move it to another tier: /faf state set " + target.id() + " <tier>" : ""));
            }
            int from = currentTierNumber();
            if (tier == from && pending == null) {
                return Result.fail("The world is already in " + def.name() + ", " + def.tier(tier).orElseThrow().name());
            }
            if (pending != null) {
                state.pending = null;
                notes.add("The pending change to " + name(pending.target) + " was cancelled");
            }
            ageTo(tier);
            scheduleWait();
            save();
            if (pending != null) notifyPendingCancelled(pending.target, actor);
            if (from != tier) fireTier(from, tier, Cause.ADMIN_SET, actor);
            return Result.ok(def.name() + " moved to " + def.tier(tier).orElseThrow().name() + " (" + Tier.IDS.get(tier - 1)
                    + "); it is now as old as that tier begins (" + Units.describeSeconds(stateAgeTicks() / 20.0) + ")", notes);
        }
        if (pending != null) {
            state.pending = null;
            notes.add("The pending change to " + name(pending.target) + " was cancelled");
        }
        if (!state.state.canTransitionTo(target)) {
            notes.add(name(state.state) + " does not change to " + def.name() + " on its own; this is an admin override");
        }
        WorldState from = state.state;
        if (pending != null) notifyPendingCancelled(pending.target, actor);
        enterState(target, tier, Cause.ADMIN_SET, actor);
        return Result.ok("Changed from " + name(from) + " to " + def.name()
                + def.tier(tier).map(t -> ", " + t.name()).orElse(""), notes);
    }

    /**
     * {@code /faf state next set <state>}: decides the next state now. Players are warned and the
     * change follows after the warning delay. Replaces an existing pending change.
     */
    public Result setPending(WorldState target, String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        StateDefinition def = config.state(target);
        if (target == state.state) {
            return Result.fail("The world is already in " + def.name()
                    + (def.hasTiers() ? "; to change its tier use /faf state set " + target.id() + " <tier>" : ""));
        }
        List<String> notes = new ArrayList<>();
        if (state.pending != null) notes.add("Replaced the pending change to " + name(state.pending.target));
        if (!state.state.canTransitionTo(target)) {
            notes.add(name(state.state) + " does not change to " + def.name() + " on its own; this is an admin override");
        }
        beginTransition(target, Cause.ADMIN_NEXT, actor);
        return Result.ok(pendingSummary(def.name()), notes);
    }

    /**
     * {@code /faf state next roll}: the world changes, and chooses where to by the current state's
     * destination shares.
     */
    public Result rollPending(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        if (state.pending != null) {
            return Result.fail("A change to " + name(state.pending.target) + " is already pending. Cancel it first: /faf state next clear");
        }
        WorldState target = Evaluator.destination(state.state, currentBalancing(), random.nextDouble());
        String from = name(state.state);
        beginTransition(target, Cause.ADMIN_ROLL, actor);
        return Result.ok("Rolled " + name(target) + " from where " + from + " leads. " + pendingSummary(name(target)), List.of());
    }

    /** {@code /faf state next clear}: cancels a pending change (players already saw its warning). */
    public Result clearPending(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        PersistedState.Pending pending = state.pending;
        if (pending == null) return Result.fail("No change is pending");
        state.pending = null;
        scheduleWait();
        save();
        logger.info("Pending change to " + pending.target.defaultName() + " cancelled by " + actor);
        notifyPendingCancelled(pending.target, actor);
        return Result.ok("Cancelled the pending change to " + name(pending.target),
                List.of("Players already saw its warning; the world stays in " + name(state.state)));
    }

    /** {@code /faf debug evaluate}: runs a real evaluation now (it may well hold). */
    public Result evaluateNow(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        if (state.pending != null) return Result.fail("A change to " + name(state.pending.target) + " is already pending");
        Evaluation e = evaluate(actor);
        return new Result(true, e.holds() ? "Held in " + name(e.state()) : "Decided to change to " + name(e.target()),
                List.of(), e);
    }

    /** Re-reads the folder. All or nothing: if any file is invalid, nothing changes. */
    public ReloadResult reload() {
        FafConfig next;
        try {
            next = ConfigLoader.load(configDir);
        } catch (ConfigException e) {
            List<String> messages = e.problems();
            logger.warn("Reload failed; keeping the previous configuration:");
            messages.forEach(m -> logger.warn("  " + m));
            return new ReloadResult(false, messages);
        }
        config = next;
        fallbackConfig = false;
        try {
            List<String> restored = ConfigFolder.restore(configDir);
            if (!restored.isEmpty()) logger.info("Back to the default: " + String.join(", ", restored));
        } catch (IOException e) {
            logger.warn("Could not write the default configuration files: " + e.getMessage());
        }
        picker.clear();
        if (unbegun) {
            unbegun = false;
            state = PersistedState.fresh(config.settings().initialState(), now());
            logger.info("The world begins in " + describeWorld());
        }
        clampWait();
        save();
        config.warnings().forEach(logger::warn);
        logger.info("Configuration reloaded");
        notifyConfigApplied();
        return new ReloadResult(true, config.warnings());
    }

    // --- queries --------------------------------------------------------------------------------

    public boolean isStarted() { return started; }
    public FafConfig config() { return config; }
    public boolean usingFallbackConfig() { return fallbackConfig; }
    public WorldState currentState() { return state == null ? WorldState.BALANCE : state.state; }
    public StateDefinition currentDefinition() { return config.state(currentState()); }
    public Balancing currentBalancing() { return config.balancing(currentState()); }
    public Effects currentEffects() { return currentDefinition().effects(); }
    /** Evaluations the current state has held: its memory. Admin and debug use only. */
    public long evaluationsHeld() { return state == null ? 0 : state.evaluationsHeld; }
    /** The current tier (Balance and Plenty), or empty. It follows the state's age. */
    public Optional<Tier> currentTier() { return config.tier(currentState(), stateAgeTicks()); }
    /** The current tier number 1-3 (1 for states without tiers). */
    public int currentTierNumber() { return config.tierNumber(currentState(), stateAgeTicks()); }
    /** The age in ticks at which the current state enters its next tier, or -1 (no tiers, or tier_3). Admin use only. */
    public long nextTierAgeTicks() {
        if (!currentState().hasTiers() || currentTierNumber() >= Tier.COUNT) return -1;
        return config.tierStartTicks(currentState(), currentTierNumber() + 1);
    }
    /** The chance of change at the next evaluation. Admin and debug use only. */
    public double currentChance() { return currentBalancing().chance(evaluationsHeld()); }
    public long stateAgeTicks() { return state == null ? 0 : state.stateAgeTicks(); }
    public Optional<PersistedState.Pending> pending() { return state == null || state.pending == null ? Optional.empty() : Optional.of(state.pending.copy()); }
    public PersistedState snapshot() { return state == null ? null : state.copy(); }
    public Path stateFile() { return store.file(); }
    public Path configDir() { return configDir; }
    public String displayName(WorldState s) { return config.displayName(s); }

    /** Evaluations run: enabled in settings.yaml and the configuration loaded. */
    public boolean evaluationsActive() {
        return started && !fallbackConfig && config.settings().evaluationsEnabled();
    }

    /** Active ticks until the next evaluation, or -1 when none is scheduled (inactive or pending). Admin use only. */
    public long ticksUntilEvaluation() {
        if (!evaluationsActive() || state.pending != null || state.waitTotalTicks <= 0) return -1;
        return Math.max(0, state.waitTotalTicks - state.waitElapsedTicks);
    }

    /** The current timing window of evaluations (admin use only). */
    public Timing currentEvaluationTiming() {
        return currentBalancing().evaluation();
    }

    /** A join message for the current state, or null. */
    public MessageVariant pickJoin() {
        return picker.pick("join:" + currentState().id(), currentDefinition().join());
    }

    // --- internals ------------------------------------------------------------------------------

    private Evaluation evaluate(String actor) {
        WorldState current = state.state;
        long held = state.evaluationsHeld;
        Balancing balancing = currentBalancing();
        double chance = balancing.chance(held);
        double u = random.nextDouble();
        WorldState target = Evaluator.choose(current, balancing, held, u);
        Evaluation e = new Evaluation(state.evaluationCount, current, held, chance, u, target, actor);
        state.evaluationCount++;
        state.lastEvaluationAt = now().toString();
        logger.debug("Evaluation #" + e.index() + " in " + name(current) + " (held " + held + ", chance "
                + Units.describeChance(chance) + ", draw " + String.format(Locale.ROOT, "%.4f", u) + ") -> "
                + (target == null ? "holds" : "changes to " + name(target)) + (actor == null ? "" : " [forced by " + actor + "]"));

        if (target == null) {
            state.evaluationsHeld++;
            scheduleWait();
            save();
            notifyEvaluation(e);
        } else {
            beginTransition(target, Cause.EVALUATION, actor);
            notifyEvaluation(e);
        }
        return e;
    }

    /** Saves the decided change, then warns. Without warnings the change happens at once. */
    private void beginTransition(WorldState target, Cause cause, String actor) {
        if (!config.settings().warningsEnabled()) {
            state.pending = null;
            enterState(target, 1, cause, actor);
            return;
        }
        unbegun = false;
        PersistedState.Pending p = new PersistedState.Pending();
        p.target = target;
        p.delayTicks = config.settings().warningDelay().sampleTicks(random, 0);
        p.elapsedTicks = 0;
        p.cause = cause.id();
        p.actor = actor;
        p.createdAt = now().toString();
        p.eventId = UUID.randomUUID().toString();
        state.pending = p;
        state.waitElapsedTicks = 0;
        state.waitTotalTicks = 0;
        save();
        logger.info("A change is coming: " + name(state.state) + " -> " + name(target) + " in " + Units.describeSeconds(p.delayTicks / 20.0)
                + " (" + cause.id() + (actor == null ? "" : " by " + actor) + ")");

        StateDefinition def = currentDefinition();
        MessageVariant message = picker.pick("warning:" + state.state.id() + ":" + target.id(), def.warningsFor(target));
        if (message != null) message = message.withDefaultSound(def.warningSound());
        TransitionWarning warning = new TransitionWarning(p.eventId, state.state, target, p.delayTicks, cause, actor, message, now());
        for (EngineListener l : listeners) {
            try {
                l.onTransitionWarning(warning);
            } catch (RuntimeException ex) {
                logger.error("Warning listener failed: " + ex);
            }
        }
        if (p.delayTicks == 0) applyPending();
    }

    private void applyPending() {
        PersistedState.Pending p = state.pending;
        if (p == null) return;
        enterState(p.target, 1, Cause.fromId(p.cause), p.actor);
    }

    private void enterState(WorldState target, int tier, Cause cause, String actor) {
        WorldState from = state.state;
        long previousAge = state.stateAgeTicks();
        state.previousState = from;
        state.state = target;
        state.pending = null;
        state.stateEnteredAt = now().toString();
        ageTo(tier);
        state.lastTransitionCause = cause.id();
        scheduleWait();
        save();
        logger.info("World state: " + from.defaultName() + " -> " + target.defaultName() + " (" + cause.id()
                + (actor == null ? "" : " by " + actor) + ", after " + Units.describeSeconds(previousAge / 20.0) + ")");

        StateDefinition def = config.state(target);
        MessageVariant arrival = picker.pick("arrival:" + target.id(), def.arrival());
        MessageVariant tierMessage = def.tier(tier).map(t -> pickTier(target, t)).orElse(null);
        StateChange change = new StateChange(UUID.randomUUID().toString(), from, target, cause, actor, previousAge,
                arrival, tierMessage, now());
        for (EngineListener l : listeners) {
            try {
                l.onStateEntered(change);
            } catch (RuntimeException ex) {
                logger.error("State listener failed: " + ex);
            }
        }
    }

    /**
     * Makes the current state as old as tier {@code tier} begins (tier_1: brand new). Its memory
     * follows: the evaluations a visit of that age has typically held.
     */
    private void ageTo(int tier) {
        unbegun = false;
        long age = config.tierStartTicks(state.state, tier);
        state.stateEnteredTick = state.totalActiveTicks - age;
        state.evaluationsHeld = currentBalancing().typicalHeld(age);
    }

    /**
     * Balance and Plenty: on the tick the age reaches the start of the next tier, the tier
     * changes. Not while a change is pending (its warning is speaking, and the state is about to
     * end). A tier begins on one exact tick, so a restart never repeats or skips one; a reload
     * that moves the ages moves the tier silently.
     */
    private void checkTierAge() {
        if (state.pending != null || !state.state.hasTiers()) return;
        long age = state.stateAgeTicks();
        if (age <= 0) return;
        int now = config.tierNumber(state.state, age);
        int before = config.tierNumber(state.state, age - 1);
        if (now != before) fireTier(before, now, Cause.AGE, null);
    }

    private void fireTier(int from, int to, Cause cause, String actor) {
        StateDefinition def = currentDefinition();
        Tier tier = def.tier(to).orElseThrow();
        logger.info("Tier: " + def.name() + " is now " + tier.name() + " (" + tier.id() + ", age "
                + Units.describeSeconds(stateAgeTicks() / 20.0) + ")");
        TierChange change = new TierChange(UUID.randomUUID().toString(), state.state, from, to, cause, actor,
                pickTier(state.state, tier), now());
        for (EngineListener l : listeners) {
            try {
                l.onTierChanged(change);
            } catch (RuntimeException ex) {
                logger.error("Tier listener failed: " + ex);
            }
        }
    }

    private MessageVariant pickTier(WorldState s, Tier tier) {
        return picker.pick("tier:" + s.id() + ":" + tier.id(), tier.messages());
    }

    /** Draws the wait until the next evaluation from the current state's timing. */
    private void scheduleWait() {
        state.waitElapsedTicks = 0;
        state.waitTotalTicks = currentEvaluationTiming().sampleTicks(random, MIN_WAIT_TICKS);
    }

    /** After a reload: keep the drawn wait, but inside the new timing window (no bursts). */
    private void clampWait() {
        if (state.waitTotalTicks <= 0) return;
        Timing timing = currentEvaluationTiming();
        long min = Math.max(MIN_WAIT_TICKS, timing.minTicks());
        long max = Math.max(min, timing.maxTicks());
        state.waitTotalTicks = Math.max(min, Math.min(max, state.waitTotalTicks));
    }

    private String pendingSummary(String targetName) {
        PersistedState.Pending p = state.pending;
        if (p == null) {
            return "Changed to " + targetName + " immediately ("
                    + (config.settings().warningsEnabled() ? "the warning delay is 0s" : "transition warnings are disabled") + ")";
        }
        return targetName + " is pending: players have been warned, and the change comes in "
                + Units.describeSeconds(p.remainingTicks() / 20.0);
    }

    private String describeWorld() {
        StateDefinition def = currentDefinition();
        return def.name() + currentTier().map(t -> " / " + t.name()).orElse("")
                + " (age " + Units.describeSeconds(stateAgeTicks() / 20.0)
                + (state.pending != null ? ", change to " + name(state.pending.target) + " pending" : "") + ")";
    }

    /** Writes the state; a failure is logged and retried at the next save point. */
    private void save() {
        if (state == null || unbegun) return;
        ticksSinceSave = 0;
        state.updatedAt = now().toString();
        try {
            store.save(state);
        } catch (IOException e) {
            logger.error("Could not save " + store.file() + ": " + e.getMessage());
        }
    }

    private void notifyEvaluation(Evaluation e) {
        for (EngineListener l : listeners) {
            try {
                l.onEvaluation(e);
            } catch (RuntimeException ex) {
                logger.error("Evaluation listener failed: " + ex);
            }
        }
    }

    private void notifyPendingCancelled(WorldState target, String actor) {
        for (EngineListener l : listeners) {
            try {
                l.onPendingCancelled(target, actor);
            } catch (RuntimeException ex) {
                logger.error("Pending listener failed: " + ex);
            }
        }
    }

    private void notifyConfigApplied() {
        for (EngineListener l : listeners) {
            try {
                l.onConfigApplied();
            } catch (RuntimeException e) {
                logger.error("Config listener failed: " + e);
            }
        }
    }

    private static String tierList(StateDefinition def) {
        List<String> parts = new ArrayList<>();
        for (Tier t : def.tiers()) parts.add(t.id() + " " + t.name());
        return String.join(", ", parts);
    }

    private String name(WorldState s) {
        return displayName(s);
    }

    private Instant now() {
        return clock.instant();
    }
}
