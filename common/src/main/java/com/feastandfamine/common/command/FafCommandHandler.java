package com.feastandfamine.common.command;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.scheduler.RollScheduler;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * {@code /feastandfamine} ({@code /faf}) for the loader: the platform parses Brigadier arguments
 * and renders the returned {@link FafMessage}s (HungerBridge's {@code CommonCommandHandler} pattern).
 * Every subcommand is checked against its node's operator level from settings.yaml; the console
 * may run everything.
 */
public final class FafCommandHandler {

    public static final List<String> USAGE = List.of(
            "/faf state",
            "/faf state set <state>",
            "/faf state advance",
            "/faf state roll",
            "/faf info",
            "/faf reload",
            "/faf debug [roll|webhook]");

    /** Everything the handler needs from the running mod. */
    public record Context(WorldStateEngine engine, WebhookPublisher webhooks, String modVersion) {}

    private FafCommandHandler() {}

    /** Permission check used both here and by the platform's Brigadier {@code requires}. */
    public static boolean allowed(WorldStateEngine engine, CommandSender sender, String node) {
        if (sender.isConsole()) return true;
        int level = engine.config().permissionLevel(node);
        return level <= 0 || sender.hasPermissionLevel(level);
    }

    public static List<FafMessage> handle(Context ctx, CommandSender sender, String... args) {
        List<FafMessage> out = new ArrayList<>();
        try {
            String sub = args == null || args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "help" -> help(out);
                case "state" -> state(ctx, sender, args, out);
                case "info" -> {
                    if (permitted(ctx, sender, "info", "Info", out)) info(ctx, out);
                }
                case "reload" -> {
                    if (permitted(ctx, sender, "reload", "Reload", out)) reload(ctx, out);
                }
                case "debug" -> {
                    if (permitted(ctx, sender, "debug", "Debug", out)) debug(ctx, sender, args, out);
                }
                default -> {
                    out.add(FafMessage.header("Commands"));
                    out.add(FafMessage.error("Unknown command: " + args[0]));
                    USAGE.forEach(u -> out.add(FafMessage.usage(u)));
                }
            }
        } catch (RuntimeException e) {
            out.add(FafMessage.error("Command failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
        }
        return out;
    }

    private static void help(List<FafMessage> out) {
        out.add(FafMessage.header("Commands"));
        USAGE.forEach(u -> out.add(FafMessage.usage(u)));
        out.add(FafMessage.info("/faf is short for /feastandfamine"));
    }

    // --- state ----------------------------------------------------------------------------------

    private static void state(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldStateEngine engine = ctx.engine();
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "" -> {
                if (!permitted(ctx, sender, "state", "State", out)) return;
                showState(engine, out);
            }
            case "set" -> {
                if (!permitted(ctx, sender, "state-set", "State not changed", out)) return;
                if (args.length < 3) {
                    out.add(FafMessage.header("State not changed"));
                    out.add(FafMessage.error("Missing <state>"));
                    out.add(FafMessage.usage(USAGE.get(1)));
                    out.add(FafMessage.info("States: " + stateIds(engine)));
                    return;
                }
                Optional<WorldState> target = WorldState.parse(args[2]);
                if (target.isEmpty()) {
                    out.add(FafMessage.header("State not changed"));
                    out.add(FafMessage.error("Unknown state: " + args[2]));
                    out.add(FafMessage.info("States: " + stateIds(engine)));
                    return;
                }
                result(engine.setState(target.get(), sender.name()), out);
            }
            case "advance" -> {
                if (!permitted(ctx, sender, "state-advance", "State not changed", out)) return;
                result(engine.advance(sender.name()), out);
            }
            case "roll" -> {
                if (!permitted(ctx, sender, "state-roll", "State roll", out)) return;
                rollNow(ctx, sender, out, "State roll");
            }
            default -> {
                out.add(FafMessage.header("State"));
                out.add(FafMessage.error("Unknown state command: " + args[1]));
                USAGE.subList(0, 4).forEach(u -> out.add(FafMessage.usage(u)));
            }
        }
    }

    private static void result(WorldStateEngine.Result result, List<FafMessage> out) {
        out.add(FafMessage.header(result.ok() ? "State changed" : "State not changed"));
        out.add(result.ok() ? FafMessage.success(result.message()) : FafMessage.error(result.message()));
    }

    private static void showState(WorldStateEngine engine, List<FafMessage> out) {
        PersistedState s = engine.snapshot();
        out.add(FafMessage.header("State"));
        if (s == null) {
            out.add(FafMessage.error("Feast and Famine is not running"));
            return;
        }
        out.add(FafMessage.detail("Current", engine.displayName(s.state) + stageSuffix(engine, s.state)));
        if (s.previousState != null) out.add(FafMessage.detail("Previous", engine.displayName(s.previousState)));
        out.add(FafMessage.detail("In this state for", duration(s.totalActiveTicks - s.stateEnteredTick) + " of active time"));
        out.add(FafMessage.detail("Next roll", nextRoll(engine)));
    }

    // --- info / reload / debug -----------------------------------------------------------------

    private static void info(Context ctx, List<FafMessage> out) {
        WorldStateEngine engine = ctx.engine();
        WorldState state = engine.currentState();
        FafConfig.Effects e = engine.currentEffects();
        out.add(FafMessage.header("Info"));
        out.add(FafMessage.detail("Version", ctx.modVersion()));
        out.add(FafMessage.detail("State", engine.displayName(state) + " (" + state.id() + stageSuffix(engine, state) + ")"));
        List<String> next = new ArrayList<>();
        for (WorldState t : state.successors(engine.famineStageCount())) next.add(engine.displayName(t));
        out.add(FafMessage.detail("Can become", String.join(", ", next)));
        out.add(FafMessage.detail("Exhaustion", "x" + num(e.exhaustionMultiplier())));
        out.add(FafMessage.detail("Hunger drain", num(e.hungerDrainPerMinute()) + " exhaustion/min"));
        out.add(FafMessage.detail("Nutrition", "x" + num(e.nutritionMultiplier())));
        out.add(FafMessage.detail("Saturation", "x" + num(e.saturationMultiplier())));
        out.add(FafMessage.detail("Regeneration", "x" + num(e.regenerationMultiplier())));
        if (!e.potionEffects().isEmpty()) {
            List<String> potions = new ArrayList<>();
            for (FafConfig.PotionEffect p : e.potionEffects()) potions.add(p.effect() + " " + (p.amplifier() + 1));
            out.add(FafMessage.detail("Effects", String.join(", ", potions)));
        }
        GeneratedConfig g = engine.generated();
        out.add(FafMessage.detail("Rolls", g == null ? "inactive (no generated_config.json)"
                : "every " + duration(g.rollIntervalTicks()) + (engine.config().schedulerEnabled() ? "" : " (disabled in settings.yaml)")));
        out.add(FafMessage.detail("Next roll", nextRoll(engine)));
    }

    private static void reload(Context ctx, List<FafMessage> out) {
        out.add(FafMessage.header("Reload"));
        WorldStateEngine.ReloadResult result = ctx.engine().reload();
        if (result.ok()) out.add(FafMessage.success("settings.yaml, states.yaml, webhooks.yaml, and generated_config.json reloaded"));
        else out.add(FafMessage.error("Reload failed; the previous configuration is still active"));
        for (String m : result.messages()) out.add(result.ok() ? FafMessage.warning(m) : FafMessage.error(m));
    }

    private static void debug(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldStateEngine engine = ctx.engine();
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "roll" -> {
                rollNow(ctx, sender, out, "Debug roll");
            }
            case "webhook" -> {
                out.add(FafMessage.header("Debug webhook"));
                if (ctx.webhooks() == null || !engine.config().webhooks().enabled()) {
                    out.add(FafMessage.error("Webhooks are disabled in webhooks.yaml"));
                    return;
                }
                int queued = ctx.webhooks().sendTest(sender.name());
                if (queued == 0) out.add(FafMessage.warning("No usable endpoint accepts faf_webhook_test"));
                else out.add(FafMessage.success("faf_webhook_test queued for " + queued + " endpoint(s); see the server log"));
                out.add(FafMessage.detail("Last delivery", ctx.webhooks().lastResult()));
            }
            case "" -> showDebug(ctx, out);
            default -> {
                out.add(FafMessage.header("Debug"));
                out.add(FafMessage.error("Unknown debug command: " + args[1]));
                out.add(FafMessage.usage(USAGE.get(6)));
            }
        }
    }

    private static void rollNow(Context ctx, CommandSender sender, List<FafMessage> out, String title) {
        WorldStateEngine engine = ctx.engine();
        out.add(FafMessage.header(title));
        Optional<RollScheduler.RollOutcome> outcome = engine.rollNow(sender.name());
        if (outcome.isEmpty()) {
            out.add(FafMessage.error("No generated_config.json is loaded; there is nothing to roll"));
            return;
        }
        RollScheduler.RollOutcome r = outcome.get();
        out.add(FafMessage.detail("Roll", "#" + r.rollIndex() + " in " + engine.displayName(r.from())
                + " after " + r.rollsInStateBefore() + " roll(s) in state"));
        out.add(FafMessage.detail("Table", r.step() == null ? "none (stays)" : table(engine, r.step())));
        out.add(r.changed() ? FafMessage.success("Moved to " + engine.displayName(r.to()))
                : FafMessage.info("Stayed in " + engine.displayName(r.from())));
        out.add(FafMessage.detail("Next roll timer", "restarted"));
    }

    private static void showDebug(Context ctx, List<FafMessage> out) {
        WorldStateEngine engine = ctx.engine();
        PersistedState s = engine.snapshot();
        out.add(FafMessage.header("Debug"));
        if (s == null) {
            out.add(FafMessage.error("Feast and Famine is not running"));
            return;
        }
        GeneratedConfig g = engine.generated();
        out.add(FafMessage.detail("State", s.state.id() + " (previous " + (s.previousState == null ? "-" : s.previousState.id())
                + ", cause " + s.lastTransitionCause + ")"));
        out.add(FafMessage.detail("Rolls processed", Long.toString(s.rollIndex)));
        out.add(FafMessage.detail("Rolls in state", Long.toString(s.rollsInState)));
        out.add(FafMessage.detail("Scheduler", engine.schedulerActive() ? "active" : "inactive"
                + (g == null ? " (no generated_config.json)" : engine.config().schedulerEnabled() ? "" : " (scheduler.enabled: false)")));
        out.add(FafMessage.detail("Timer", s.ticksSinceLastRoll + (g == null ? " ticks" : " / " + g.rollIntervalTicks() + " ticks")));
        out.add(FafMessage.detail("Active ticks", Long.toString(s.totalActiveTicks)));
        out.add(FafMessage.detail("Last roll", s.lastRollAt == null ? "never" : s.lastRollAt));
        if (g != null) {
            GeneratedConfig.Step step = g.stepFor(s.state, s.rollsInState);
            out.add(FafMessage.detail("Next table", step == null ? "none (stays)" : "from_roll " + step.fromRoll() + ": " + table(engine, step)));
            out.add(FafMessage.detail("Generated", g.generatorName() + " " + g.generatorVersion() + " (" + g.generatedAt() + ")"));
            out.add(FafMessage.detail("SHA-256", g.sha256().substring(0, Math.min(16, g.sha256().length())) + "…"));
        }
        out.add(FafMessage.detail("State file", engine.stateFile().toString()));
        FafConfig.Webhooks w = engine.config().webhooks();
        out.add(FafMessage.detail("Webhooks", !w.enabled() ? "disabled" : w.endpoints().size() + " endpoint(s), faf_id " + w.serverId()));
        if (ctx.webhooks() != null && w.enabled()) {
            out.add(FafMessage.detail("Deliveries", ctx.webhooks().deliveredCount() + " ok, " + ctx.webhooks().failedCount() + " failed"));
            out.add(FafMessage.detail("Last delivery", ctx.webhooks().lastResult()));
        }
        out.add(FafMessage.detail("Debug logging", engine.config().debug() ? "on" : "off"));
    }

    // --- helpers --------------------------------------------------------------------------------

    private static boolean permitted(Context ctx, CommandSender sender, String node, String title, List<FafMessage> out) {
        if (allowed(ctx.engine(), sender, node)) return true;
        out.add(FafMessage.header(title));
        out.add(FafMessage.error("You do not have permission to use this command"));
        return false;
    }

    private static String nextRoll(WorldStateEngine engine) {
        long ticks = engine.ticksUntilNextRoll();
        if (ticks >= 0) return "in " + duration(ticks);
        if (engine.generated() == null) return "inactive (no generated_config.json)";
        return "inactive (scheduler.enabled: false)";
    }

    private static String table(WorldStateEngine engine, GeneratedConfig.Step step) {
        if (step.transitions().isEmpty()) return "stay";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<WorldState, Double> e : step.transitions().entrySet()) {
            parts.add(engine.displayName(e.getKey()) + " " + num(e.getValue() * 100) + "%");
        }
        return String.join(", ", parts);
    }

    private static String stateIds(WorldStateEngine engine) {
        List<String> ids = new ArrayList<>();
        for (WorldState s : engine.activeStates()) ids.add(s.id());
        return String.join(", ", ids);
    }

    private static String stageSuffix(WorldStateEngine engine, WorldState state) {
        return state.isFamine() || state == WorldState.BLIGHT ? ", stage " + engine.displayStage(state) : "";
    }

    /** Active-time duration from ticks (20 per second), e.g. "1h 5m" or "42s". */
    public static String duration(long ticks) {
        long seconds = Math.max(0, ticks) / GeneratedConfig.TICKS_PER_SECOND;
        long h = seconds / 3600, m = (seconds % 3600) / 60, sec = seconds % 60;
        if (h > 0) return h + "h " + m + "m";
        if (m > 0) return m + "m " + sec + "s";
        return sec + "s";
    }

    private static String num(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "");
    }
}
