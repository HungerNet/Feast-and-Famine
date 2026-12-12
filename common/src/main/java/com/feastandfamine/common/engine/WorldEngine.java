package com.feastandfamine.common.engine;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.StateMessages;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.display.MessagePicker;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.persistence.StateStore;
import com.feastandfamine.common.state.WorldState;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.random.RandomGenerator;

/**
 * Owns the world. All methods are called on the server thread.
 *
 * <pre>
 * tick ─► wait for the next evaluation elapses ─► evaluate (fresh random draw, now)
 *           stays  ─► phase = min(phase + 1, last) ─► draw the next wait ─► phase message
 *           change ─► save pending change ─► transition warning ─► delay ─► enter the new state
 * </pre>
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
    private final RandomGenerator random;
    private final MessagePicker picker;
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();

    private FafConfig config = ConfigLoader.defaults();
    /** True while running on built-in defaults because the folder could not be loaded at startup. */
    private boolean fallbackConfig = true;
    private PersistedState state;
    private long ticksSinceSave;
    private boolean started;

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
            config = ConfigLoader.load(configDir);
            fallbackConfig = false;
        } catch (IOException | ConfigException e) {
            logger.error("The configuration in " + configDir + " could not be used. The world holds still (no evaluations) "
                    + "until it is fixed and /faf reload succeeds:");
            problems(e).forEach(p -> logger.error("  " + p));
            config = ConfigLoader.defaults();
            fallbackConfig = true;
        }
        config.warnings().forEach(w -> logger.warn(w));

        StateStore.LoadResult loaded = store.load();
        if (loaded.note() != null) logger.warn(loaded.note());
        if (loaded.problem() != null) logger.error("Saved world: " + loaded.problem());
        if (loaded.state() != null) {
            state = loaded.state();
            resolvePhase();
            logger.info("Resumed " + describeWorld() + (loaded.source() == com.feastandfamine.common.persistence.AtomicJsonFile.LoadResult.Source.BACKUP
                    ? " from the backup file" : ""));
        } else {
            WorldState initial = config.settings().initialState();
            state = PersistedState.fresh(initial, config.state(initial).phase(0).id(), now());
            logger.info("No saved world; starting in " + describeWorld());
        }
        started = true;
        save();
        notifyConfigApplied();
    }

    /** Called once per server tick. */
    public void tick() {
        if (!started) return;
        state.totalActiveTicks++;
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

    public void stop() {
        if (!started) return;
        save();
        started = false;
    }

    // --- operations -----------------------------------------------------------------------------

    /**
     * {@code /faf state set <state> [phase]}: changes immediately, without a warning. Any state
     * is allowed (an admin override). Setting the current state with a phase moves within the
     * state and keeps its age. A pending change is cancelled.
     */
    public Result setState(WorldState target, String phaseRef, String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        StateDefinition def = config.state(target);
        int index = 0;
        if (phaseRef != null) {
            Optional<Integer> found = def.findPhase(phaseRef);
            if (found.isEmpty()) return Result.fail(def.name() + " has no phase '" + phaseRef + "' (phases: " + phaseList(def) + ")");
            index = found.get();
        }
        List<String> notes = new ArrayList<>();
        PersistedState.Pending pending = state.pending;
        if (target == state.state) {
            if (phaseRef == null) {
                return Result.fail("The world is already in " + def.name() + ". To move to another of its phases: /faf state set "
                        + target.id() + " <phase>");
            }
            if (index == state.phaseIndex && pending == null) {
                return Result.fail("The world is already in " + def.name() + ", phase " + def.phase(index).name());
            }
            if (pending != null) {
                state.pending = null;
                notes.add("The pending change to " + name(pending.target) + " was cancelled");
            }
            int from = state.phaseIndex;
            setPhase(index);
            scheduleWait();
            save();
            if (pending != null) notifyPendingCancelled(pending.target, actor);
            if (from != index) firePhase(from, index, false, false, Cause.ADMIN_SET, actor);
            return Result.ok(def.name() + " moved to phase " + def.phase(index).name() + "; its age is kept ("
                    + Units.describeSeconds(stateAgeTicks() / 20.0) + ")", notes);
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
        enterState(target, index, Cause.ADMIN_SET, actor);
        return Result.ok("Changed from " + name(from) + " to " + def.name() + ", phase " + def.phase(index).name(), notes);
    }

    /**
     * {@code /faf state next set <state> [phase]}: decides the next state now. Players are warned
     * and the change follows after the warning delay. Replaces an existing pending change.
     */
    public Result setPending(WorldState target, String phaseRef, String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        StateDefinition def = config.state(target);
        if (target == state.state) {
            return Result.fail("The world is already in " + def.name() + "; to change its phase use /faf state set "
                    + target.id() + " <phase>");
        }
        int index = 0;
        if (phaseRef != null) {
            Optional<Integer> found = def.findPhase(phaseRef);
            if (found.isEmpty()) return Result.fail(def.name() + " has no phase '" + phaseRef + "' (phases: " + phaseList(def) + ")");
            index = found.get();
        }
        List<String> notes = new ArrayList<>();
        if (state.pending != null) notes.add("Replaced the pending change to " + name(state.pending.target));
        if (!state.state.canTransitionTo(target)) {
            notes.add(name(state.state) + " does not change to " + def.name() + " on its own; this is an admin override");
        }
        beginTransition(target, index, Cause.ADMIN_NEXT, actor);
        return Result.ok(pendingSummary(def.name(), index, def), notes);
    }

    /**
     * {@code /faf state next roll}: the world changes, and chooses where to by the current phase's
     * chances (given that it changes). The new state starts at its first phase.
     */
    public Result rollPending(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        if (state.pending != null) {
            return Result.fail("A change to " + name(state.pending.target) + " is already pending. Cancel it first: /faf state next clear");
        }
        WorldState target = Evaluator.chooseGivenChange(state.state, currentPhase(), random.nextDouble());
        StateDefinition def = config.state(target);
        String from = name(state.state) + " / " + currentPhase().name();
        beginTransition(target, 0, Cause.ADMIN_ROLL, actor);
        return Result.ok("Rolled " + def.name() + " from the chances of " + from + ". " + pendingSummary(def.name(), 0, def), List.of());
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

    /** {@code /faf debug evaluate}: runs a real evaluation now (it may well stay). */
    public Result evaluateNow(String actor) {
        if (!started) return Result.fail("Feast and Famine is not running");
        if (state.pending != null) return Result.fail("A change to " + name(state.pending.target) + " is already pending");
        Evaluation e = evaluate(actor);
        return new Result(true, e.stays() ? "Stayed in " + name(e.state()) : "Decided to change to " + name(e.target()),
                List.of(), e);
    }

    /** Re-reads the folder. All or nothing: if any file is invalid, nothing changes. */
    public ReloadResult reload() {
        FafConfig next;
        try {
            next = ConfigLoader.load(configDir);
        } catch (IOException | ConfigException e) {
            List<String> messages = problems(e);
            logger.warn("Reload failed; keeping the previous configuration:");
            messages.forEach(m -> logger.warn("  " + m));
            return new ReloadResult(false, messages);
        }
        config = next;
        fallbackConfig = false;
        picker.clear();
        resolvePhase();
        clampWait();
        save();
        config.warnings().forEach(w -> logger.warn(w));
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
    public StateMessages currentMessages() { return config.messages(currentState()); }
    public int currentPhaseIndex() { return state == null ? 0 : Math.min(state.phaseIndex, currentDefinition().lastPhaseIndex()); }
    public Phase currentPhase() { return currentDefinition().phase(currentPhaseIndex()); }
    public Effects currentEffects() { return currentDefinition().effects(); }
    public long stateAgeTicks() { return state == null ? 0 : state.stateAgeTicks(); }
    public long phaseAgeTicks() { return state == null ? 0 : Math.max(0, state.totalActiveTicks - state.phaseEnteredTick); }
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
        return currentDefinition().evaluationTiming(currentPhaseIndex());
    }

    /** A random line from the current phase's messages, or null (silent or none). */
    public MessageVariant pickCurrentPhaseMessage() {
        return pickPhase(currentState(), currentPhaseIndex());
    }

    /** A join message for the current state, or null. */
    public MessageVariant pickJoin() {
        return picker.pick("join:" + currentState().id(), currentMessages().join());
    }

    // --- internals ------------------------------------------------------------------------------

    private Evaluation evaluate(String actor) {
        StateDefinition def = currentDefinition();
        int index = currentPhaseIndex();
        Phase phase = def.phase(index);
        double u = random.nextDouble();
        WorldState target = Evaluator.choose(state.state, phase, u);
        Evaluation e = new Evaluation(state.evaluationCount, state.state, index, u, target, actor);
        state.evaluationCount++;
        state.lastEvaluationAt = now().toString();
        logger.debug("Evaluation #" + e.index() + " in " + def.name() + " / " + phase.name() + " (leave chance "
                + Units.describeChance(phase.leaveChance()) + ", draw " + String.format(java.util.Locale.ROOT, "%.4f", u) + ") -> "
                + (target == null ? "stays" : "changes to " + name(target)) + (actor == null ? "" : " [forced by " + actor + "]"));

        if (target == null) {
            state.evaluationsInState++;
            int next = Math.min(index + 1, def.lastPhaseIndex());
            if (next != index) setPhase(next);
            scheduleWait();
            save();
            notifyEvaluation(e);
            if (next != index) firePhase(index, next, false, false, Cause.EVALUATION, actor);
            else if (def.phase(next).repeat()) firePhase(index, next, false, true, Cause.EVALUATION, actor);
        } else {
            beginTransition(target, 0, Cause.EVALUATION, actor);
            notifyEvaluation(e);
        }
        return e;
    }

    /** Saves the decided change, then warns. Without warnings the change happens at once. */
    private void beginTransition(WorldState target, int phaseIndex, Cause cause, String actor) {
        StateDefinition targetDef = config.state(target);
        if (!config.settings().warningsEnabled()) {
            state.pending = null;
            enterState(target, phaseIndex, cause, actor);
            return;
        }
        StateDefinition def = currentDefinition();
        Timing delayTiming = def.warningDelay() != null ? def.warningDelay() : config.settings().warningDelay();
        PersistedState.Pending p = new PersistedState.Pending();
        p.target = target;
        p.phaseIndex = phaseIndex;
        p.phaseId = targetDef.phase(phaseIndex).id();
        p.delayTicks = delayTiming.sampleTicks(random, 0);
        p.elapsedTicks = 0;
        p.cause = cause.id();
        p.actor = actor;
        p.createdAt = now().toString();
        p.eventId = UUID.randomUUID().toString();
        state.pending = p;
        state.waitElapsedTicks = 0;
        state.waitTotalTicks = 0;
        save();
        logger.info("A change is coming: " + def.name() + " -> " + targetDef.name() + " in " + Units.describeSeconds(p.delayTicks / 20.0)
                + " (" + cause.id() + (actor == null ? "" : " by " + actor) + ")");

        StateMessages messages = currentMessages();
        MessageVariant message = picker.pick("warning:" + state.state.id() + ":" + target.id(), messages.warningsFor(target));
        if (message != null) message = message.withDefaultSound(messages.warningSound());
        TransitionWarning warning = new TransitionWarning(p.eventId, state.state, currentPhaseIndex(), target, p.delayTicks,
                cause, actor, message, now());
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
        StateDefinition targetDef = config.state(p.target);
        int index = targetDef.indexOfId(p.phaseId).orElse(Math.min(p.phaseIndex, targetDef.lastPhaseIndex()));
        enterState(p.target, index, Cause.fromId(p.cause), p.actor);
    }

    private void enterState(WorldState target, int phaseIndex, Cause cause, String actor) {
        WorldState from = state.state;
        long previousAge = state.stateAgeTicks();
        state.previousState = from;
        state.state = target;
        state.pending = null;
        state.stateEnteredTick = state.totalActiveTicks;
        state.stateEnteredAt = now().toString();
        state.evaluationsInState = 0;
        state.lastTransitionCause = cause.id();
        setPhase(phaseIndex);
        scheduleWait();
        save();
        logger.info("World state: " + from.defaultName() + " -> " + target.defaultName() + " (" + cause.id()
                + (actor == null ? "" : " by " + actor) + ", after " + Units.describeSeconds(previousAge / 20.0) + ")");

        MessageVariant arrival = picker.pick("arrival:" + target.id(), config.messages(target).arrival());
        StateChange change = new StateChange(UUID.randomUUID().toString(), from, target, currentPhaseIndex(), cause, actor,
                previousAge, arrival, now());
        for (EngineListener l : listeners) {
            try {
                l.onStateEntered(change);
            } catch (RuntimeException ex) {
                logger.error("State listener failed: " + ex);
            }
        }
        firePhase(-1, currentPhaseIndex(), true, false, cause, actor);
    }

    private void firePhase(int from, int to, boolean arrival, boolean repeat, Cause cause, String actor) {
        Phase phase = currentDefinition().phase(to);
        PhaseChange change = new PhaseChange(UUID.randomUUID().toString(), state.state, from, to, arrival, repeat,
                phase.silent(), cause, actor, pickPhase(state.state, to), now());
        if (!arrival) logger.info("Phase: " + currentDefinition().name() + " / " + phase.name() + (repeat ? " (again)" : ""));
        for (EngineListener l : listeners) {
            try {
                l.onPhaseEntered(change);
            } catch (RuntimeException ex) {
                logger.error("Phase listener failed: " + ex);
            }
        }
    }

    private MessageVariant pickPhase(WorldState s, int index) {
        Phase phase = config.state(s).phase(index);
        if (phase.silent()) return null;
        return picker.pick("phase:" + s.id() + ":" + phase.id(), config.messages(s).phase(phase.id()));
    }

    private void setPhase(int index) {
        StateDefinition def = currentDefinition();
        int clamped = Math.max(0, Math.min(index, def.lastPhaseIndex()));
        state.phaseIndex = clamped;
        state.phaseId = def.phase(clamped).id();
        state.phaseEnteredTick = state.totalActiveTicks;
    }

    /** Draws the wait until the next evaluation from the current phase's timing. */
    private void scheduleWait() {
        Timing timing = currentEvaluationTiming();
        state.waitElapsedTicks = 0;
        state.waitTotalTicks = timing.sampleTicks(random, MIN_WAIT_TICKS);
    }

    /** After a reload: keep the drawn wait, but inside the new timing window (no bursts). */
    private void clampWait() {
        if (state.waitTotalTicks <= 0) return;
        Timing timing = currentEvaluationTiming();
        long min = Math.max(MIN_WAIT_TICKS, timing.minTicks());
        long max = Math.max(min, timing.maxTicks());
        state.waitTotalTicks = Math.max(min, Math.min(max, state.waitTotalTicks));
    }

    /** Finds the saved phase in the (possibly changed) definition: by id, else the nearest index. */
    private void resolvePhase() {
        if (fallbackConfig) return; // keep the saved phase until a real configuration is loaded
        StateDefinition def = currentDefinition();
        int index = def.indexOfId(state.phaseId).orElse(Math.min(state.phaseIndex, def.lastPhaseIndex()));
        if (index != state.phaseIndex || !def.phase(index).id().equals(state.phaseId)) {
            logger.info("Phase '" + state.phaseId + "' (index " + state.phaseIndex + ") resolved to '" + def.phase(index).id()
                    + "' (index " + index + ") in the current configuration");
        }
        state.phaseIndex = index;
        state.phaseId = def.phase(index).id();
    }

    private String pendingSummary(String targetName, int phaseIndex, StateDefinition def) {
        PersistedState.Pending p = state.pending;
        if (p == null) {
            return "Changed to " + targetName + " immediately ("
                    + (config.settings().warningsEnabled() ? "the warning delay is 0s" : "transition warnings are disabled") + ")";
        }
        return targetName + " (phase " + def.phase(phaseIndex).name() + ") is pending: players have been warned, and the change comes in "
                + Units.describeSeconds(p.remainingTicks() / 20.0);
    }

    private String describeWorld() {
        StateDefinition def = currentDefinition();
        return def.name() + " / " + def.phase(currentPhaseIndex()).name() + " (age " + Units.describeSeconds(stateAgeTicks() / 20.0)
                + (state.pending != null ? ", change to " + name(state.pending.target) + " pending" : "") + ")";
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

    private static List<String> problems(Exception e) {
        if (e instanceof ConfigException ce) return ce.problems();
        return List.of(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }

    private static String phaseList(StateDefinition def) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < def.phases().size(); i++) parts.add(i + " " + def.phases().get(i).id());
        return String.join(", ", parts);
    }

    private String name(WorldState s) {
        return displayName(s);
    }

    private Instant now() {
        return clock.instant();
    }
}
