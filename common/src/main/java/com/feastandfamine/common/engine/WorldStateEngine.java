package com.feastandfamine.common.engine;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.scheduler.RollScheduler;
import com.feastandfamine.common.state.WorldState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Owns the world state. All methods are called on the server thread.
 *
 * <ul>
 *   <li>{@link #start()} loads both configuration files and the persisted state.</li>
 *   <li>{@link #tick()} runs once per server tick: advances the active-time counters and,
 *       when the scheduler is active and a roll is due, processes exactly one roll.</li>
 *   <li>Every roll and every transition is saved before listeners are notified.</li>
 * </ul>
 *
 * The engine never computes balancing: rolls only look values up in {@link GeneratedConfig}.
 */
public final class WorldStateEngine {

    /** Outcome of a command-style operation, with a message for the caller. */
    public record Result(boolean ok, String message, Transition transition) {
        static Result fail(String message) { return new Result(false, message, null); }
    }

    public record ReloadResult(boolean ok, List<String> messages) {}

    private final Path configDir;
    private final StateStore store;
    private final Logger logger;
    private final Clock clock;
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();

    private FafConfig config = FafConfig.defaults();
    private GeneratedConfig generated;
    private PersistedState state;
    private long ticksSinceSave;
    private boolean started;

    public WorldStateEngine(Path configDir, StateStore store, Logger logger, Clock clock) {
        this.configDir = configDir;
        this.store = store;
        this.logger = logger;
        this.clock = clock;
    }

    public void addListener(EngineListener listener) {
        listeners.add(listener);
    }

    // --- lifecycle ------------------------------------------------------------------------------

    /** Loads configuration and state. Invalid configuration files fall back to defaults / an inactive scheduler. */
    public void start() {
        if (Files.exists(configDir.resolve(FafConfig.LEGACY_FILE_NAME))) {
            logger.warn(FafConfig.LEGACY_FILE_NAME + " is no longer read; configure settings.yaml, states.yaml, and webhooks.yaml");
        }
        try {
            FafConfig.seed(configDir, logger);
        } catch (IOException e) {
            logger.warn("Could not create the default " + FafConfig.FILE_NAME + ": " + e.getMessage());
        }
        try {
            generated = readGenerated();
            if (generated == null) {
                logger.warn(GeneratedConfig.FILE_NAME + " not found in " + configDir
                        + "; automatic rolls are inactive until config_generator.py writes it and /faf reload is run");
            } else {
                generated.warnings().forEach(w -> logger.warn(GeneratedConfig.FILE_NAME + ": " + w));
            }
        } catch (IOException | ConfigException e) {
            logger.error(GeneratedConfig.FILE_NAME + " could not be used; automatic rolls are inactive: " + e.getMessage());
            generated = null;
        }
        try {
            config = readConfig(famineStageCount());
        } catch (IOException | ConfigException e) {
            logger.error("Split configuration could not be used, running with neutral defaults: " + e.getMessage());
            config = FafConfig.defaults(famineStageCount());
        }
        config.warnings().forEach(w -> logger.warn("Split configuration: " + w));

        StateStore.LoadResult loaded = store.load();
        if (loaded.problem() != null) logger.error("Persisted state: " + loaded.problem());
        if (loaded.state() != null) {
            state = loaded.state();
            if (!isActiveState(state.state, famineStageCount())) {
                logger.warn("Persisted state " + state.state.id() + " is inactive for famine_stage_count "
                        + famineStageCount() + "; resetting the world to Balance");
                state.previousState = state.state;
                state.state = WorldState.BALANCE;
                state.rollsInState = 0;
                state.stateEnteredTick = state.totalActiveTicks;
                state.stateEnteredAt = now().toString();
                state.lastTransitionCause = "config";
            }
            logger.info("Resumed " + state.state.defaultName() + " (roll " + state.rollIndex + ", "
                    + state.ticksSinceLastRoll + " ticks into the current interval)"
                    + (loaded.source() == StateStore.LoadResult.Source.BACKUP ? " from the backup file" : ""));
        } else {
            WorldState initial = generated != null ? generated.initialState() : WorldState.BALANCE;
            state = PersistedState.fresh(initial, new SecureRandom().nextLong(), now());
            logger.info("No saved state; starting in " + initial.defaultName());
        }
        started = true;
        save();
        notifyConfigApplied();
    }

    /** Called once per server tick. */
    public void tick() {
        if (!started) return;
        state.totalActiveTicks++;
        if (schedulerActive()) {
            state.ticksSinceLastRoll++;
            if (RollScheduler.isDue(state.ticksSinceLastRoll, generated.rollIntervalTicks())) {
                processRoll(null);
            }
        }
        ticksSinceSave++;
        if (ticksSinceSave >= (long) config.autosaveSeconds() * GeneratedConfig.TICKS_PER_SECOND) save();
    }

    public void stop() {
        if (!started) return;
        save();
        started = false;
    }

    // --- operations -----------------------------------------------------------------------------

    /** {@code /faf state set}: only a valid transition from the current state is allowed. */
    public Result setState(WorldState target, String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        WorldState current = state.state;
        if (target == current) return Result.fail("The world is already in " + name(current));
        if (!current.canTransitionTo(target, famineStageCount()) || !isActiveState(target, famineStageCount())) {
            return Result.fail(name(current) + " cannot move to " + name(target) + " (allowed: " + allowed(current) + ")");
        }
        Transition t = transition(target, Transition.Cause.COMMAND, actor, state.rollIndex);
        return new Result(true, "Moved from " + name(current) + " to " + name(target), t);
    }

    /** {@code /faf state advance}: one step along the configured escalation path. */
    public Result advance(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        Optional<WorldState> next = state.state.escalation(famineStageCount());
        if (next.isEmpty()) return Result.fail(name(state.state) + " is the final stage; it can only return to " + name(WorldState.BALANCE));
        return setState(next.get(), actor);
    }

    /** {@code /faf debug roll}: processes the next roll now (restarting the roll timer). */
    public Optional<RollScheduler.RollOutcome> rollNow(String actor) {
        if (!started || generated == null) return Optional.empty();
        return Optional.of(processRoll(actor));
    }

    /** Re-reads both files. All or nothing: if either file is invalid nothing changes. */
    public ReloadResult reload() {
        List<String> messages = new ArrayList<>();
        GeneratedConfig newGenerated;
        try {
            newGenerated = readGenerated();
        } catch (IOException | ConfigException e) {
            messages.add(GeneratedConfig.FILE_NAME + ": " + e.getMessage());
            logger.warn("Reload failed; keeping the previous configuration. " + e.getMessage());
            return new ReloadResult(false, messages);
        }
        GeneratedConfig effectiveGenerated = newGenerated != null ? newGenerated : generated;
        int newStageCount = effectiveGenerated == null ? WorldState.DEFAULT_FAMINE_STAGES : effectiveGenerated.famineStageCount();
        if (state != null && !isActiveState(state.state, newStageCount)) {
            messages.add("Move the current state to Balance before reducing famine_stage_count");
            return new ReloadResult(false, messages);
        }
        FafConfig newConfig;
        try {
            newConfig = readConfig(newStageCount);
        } catch (IOException | ConfigException e) {
            messages.add("Split configuration: " + e.getMessage());
            logger.warn("Reload failed; keeping the previous configuration. " + e.getMessage());
            return new ReloadResult(false, messages);
        }
        config = newConfig;
        config.warnings().forEach(w -> messages.add("Split configuration: " + w));
        if (newGenerated != null) {
            generated = newGenerated;
            generated.warnings().forEach(w -> messages.add(GeneratedConfig.FILE_NAME + ": " + w));
        } else if (generated != null) {
            messages.add(GeneratedConfig.FILE_NAME + " is missing; keeping the previously loaded balancing data");
        } else {
            messages.add(GeneratedConfig.FILE_NAME + " is missing; automatic rolls stay inactive");
        }
        messages.forEach(m -> logger.warn(m));
        logger.info("Configuration reloaded");
        notifyConfigApplied();
        return new ReloadResult(true, messages);
    }

    // --- queries --------------------------------------------------------------------------------

    public boolean isStarted() { return started; }
    public FafConfig config() { return config; }
    public GeneratedConfig generated() { return generated; }
    public WorldState currentState() { return state == null ? WorldState.BALANCE : state.state; }
    public FafConfig.StateSettings currentSettings() { return config.state(currentState()); }
    public FafConfig.Effects currentEffects() { return currentSettings().effects(); }
    public PersistedState snapshot() { return state == null ? null : state.copy(); }
    public Path stateFile() { return store.file(); }

    /** Automatic rolls run: enabled in settings.yaml and generated_config.json is loaded. */
    public boolean schedulerActive() {
        return started && generated != null && config.schedulerEnabled();
    }

    /** Active ticks until the next roll, or -1 when the scheduler is inactive. */
    public long ticksUntilNextRoll() {
        if (!schedulerActive()) return -1;
        return Math.max(0, generated.rollIntervalTicks() - state.ticksSinceLastRoll);
    }

    /** Fraction of the current roll interval that has elapsed (0..1), or 1 when inactive. */
    public float rollProgress() {
        if (!schedulerActive()) return 1f;
        return Math.min(1f, (float) state.ticksSinceLastRoll / (float) generated.rollIntervalTicks());
    }

    public String displayName(WorldState s) { return config.state(s).displayName(); }
    public int displayStage(WorldState s) { return s.displayStage(famineStageCount()); }
    public List<WorldState> activeStates() {
        if (generated != null) return generated.activeStates();
        List<WorldState> states = new ArrayList<>();
        states.add(WorldState.PLENTY);
        states.add(WorldState.BALANCE);
        for (int stage = 1; stage <= WorldState.DEFAULT_FAMINE_STAGES; stage++) states.add(WorldState.famineStage(stage));
        states.add(WorldState.BLIGHT);
        return List.copyOf(states);
    }

    // --- internals ------------------------------------------------------------------------------

    private RollScheduler.RollOutcome processRoll(String actor) {
        long index = state.rollIndex;
        RollScheduler.RollOutcome outcome = RollScheduler.decide(generated, state.state, state.rollsInState, state.rngSeed, index);
        logger.debug("Roll " + index + " in " + state.state.id() + " (rolls in state " + state.rollsInState
                + ", step from_roll " + (outcome.step() == null ? "-" : outcome.step().fromRoll())
                + ", table " + (outcome.step() == null ? "{}" : outcome.step().transitions())
                + ", draw " + outcome.draw() + ") -> " + (outcome.changed() ? outcome.to().id() : "stay")
                + (actor == null ? "" : " [forced by " + actor + "]"));

        state.rollIndex = index + 1;
        state.ticksSinceLastRoll = 0;
        state.lastRollAt = now().toString();
        Transition t = null;
        if (outcome.changed()) {
            t = transition(outcome.to(), Transition.Cause.ROLL, actor, index);
        } else {
            state.rollsInState++;
            save();
        }
        for (EngineListener l : listeners) {
            try {
                l.onRoll(outcome);
            } catch (RuntimeException e) {
                logger.error("Roll listener failed: " + e);
            }
        }
        return outcome;
    }

    /** Applies a transition, saves, then notifies listeners. */
    private Transition transition(WorldState target, Transition.Cause cause, String actor, long rollIndex) {
        WorldState from = state.state;
        Transition t = Transition.of(from, target, cause, actor, rollIndex, state.rollsInState, now());
        state.previousState = from;
        state.state = target;
        state.rollsInState = 0;
        state.stateEnteredTick = state.totalActiveTicks;
        state.stateEnteredAt = t.at().toString();
        state.lastTransitionCause = cause.id();
        save();
        logger.info("World state: " + from.defaultName() + " -> " + target.defaultName() + " (" + cause.id()
                + (actor == null ? "" : " by " + actor) + ")");
        for (EngineListener l : listeners) {
            try {
                l.onTransition(t);
            } catch (RuntimeException e) {
                logger.error("Transition listener failed: " + e);
            }
        }
        return t;
    }

    /** Writes the state; a failure is logged and retried at the next save point. */
    private void save() {
        if (state == null) return;
        ticksSinceSave = 0;
        state.updatedAt = now().toString();
        try {
            store.save(state);
        } catch (IOException e) {
            logger.error("Could not save " + store.file() + ": " + e.getMessage());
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

    private FafConfig readConfig(int famineStageCount) throws IOException, ConfigException {
        return FafConfig.load(configDir, famineStageCount);
    }

    private GeneratedConfig readGenerated() throws IOException, ConfigException {
        Path file = configDir.resolve(GeneratedConfig.FILE_NAME);
        if (!Files.exists(file)) return null;
        return GeneratedConfig.load(file);
    }

    private String name(WorldState s) {
        return displayName(s);
    }

    private String allowed(WorldState s) {
        List<String> names = new ArrayList<>();
        for (WorldState t : s.successors(famineStageCount())) names.add(name(t));
        return String.join(", ", names);
    }

    public int famineStageCount() {
        return generated == null ? WorldState.DEFAULT_FAMINE_STAGES : generated.famineStageCount();
    }

    private static boolean isActiveState(WorldState state, int famineStageCount) {
        return !state.isFamine() || state.famineStage() <= famineStageCount;
    }

    private Instant now() {
        return clock.instant();
    }
}
