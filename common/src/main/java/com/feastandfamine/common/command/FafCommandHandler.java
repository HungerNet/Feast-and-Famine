package com.feastandfamine.common.command;

import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.config.WebhookSettings;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * {@code /feastandfamine} ({@code /faf}) for the loader: the platform parses Brigadier arguments
 * and renders the returned {@link FafMessage}s (HungerBridge's {@code CommonCommandHandler}
 * pattern). Each subcommand checks its node's operator level from {@code settings.yaml}; the
 * console may run everything.
 *
 * <p>Output is audience-aware: players see the world as a story (state, phase, age); senders
 * with {@code state-next} also see what is pending and when the world next reconsiders.
 */
public final class FafCommandHandler {

    /** One help entry: usage, permission node, description. */
    public record Usage(String usage, String node, String description) {}

    public static final List<Usage> USAGE = List.of(
            new Usage("/faf state query", "state-query", "the world's state, phase and age"),
            new Usage("/faf state set <state> [phase]", "state-set", "change the state now (phase: name or 0-based index)"),
            new Usage("/faf state next query", "state-next", "show the pending change, if any"),
            new Usage("/faf state next set <state> [phase]", "state-next", "decide the next state; players are warned first"),
            new Usage("/faf state next roll", "state-next", "let the world choose its next state now"),
            new Usage("/faf state next clear", "state-next", "cancel the pending change"),
            new Usage("/faf settings <setting> [true|false]", "settings", "your join messages, actionbar and boss bar"),
            new Usage("/faf info", "info", "what the current state does to hunger"),
            new Usage("/faf reload", "reload", "reload the configuration folder"),
            new Usage("/faf debug [evaluate|webhook]", "debug", "internals; evaluate now; test webhook"));

    /** Everything the handler needs from the running mod. */
    public record Context(WorldEngine engine, WebhookPublisher webhooks, PlayerSettings players, String modVersion) {}

    private FafCommandHandler() {}

    /** Permission check used both here and by the platform's Brigadier {@code requires}. */
    public static boolean allowed(WorldEngine engine, CommandSender sender, String node) {
        if (sender.isConsole()) return true;
        int level = engine.config().settings().permissionLevel(node);
        return level <= 0 || sender.hasPermissionLevel(level);
    }

    public static List<FafMessage> handle(Context ctx, CommandSender sender, String... args) {
        List<FafMessage> out = new ArrayList<>();
        try {
            String sub = args == null || args.length == 0 ? "help" : lower(args[0]);
            switch (sub) {
                case "help" -> help(ctx, sender, out);
                case "state" -> state(ctx, sender, args, out);
                case "settings" -> {
                    if (permitted(ctx, sender, "settings", "Settings", out)) settings(ctx, sender, args, out);
                }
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
                    usage(ctx, sender, out, "");
                }
            }
        } catch (RuntimeException e) {
            out.add(FafMessage.error("Command failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
        }
        return out;
    }

    private static void help(Context ctx, CommandSender sender, List<FafMessage> out) {
        out.add(FafMessage.header("Commands"));
        usage(ctx, sender, out, "");
        out.add(FafMessage.info("/faf is short for /feastandfamine"));
    }

    /** The usage lines (starting with {@code prefix}) the sender may run. */
    private static void usage(Context ctx, CommandSender sender, List<FafMessage> out, String prefix) {
        for (Usage u : USAGE) {
            if (!u.usage().startsWith(prefix) || !allowed(ctx.engine(), sender, u.node())) continue;
            out.add(FafMessage.usage(u.usage(), u.description()));
        }
    }

    // --- state ----------------------------------------------------------------------------------

    private static void state(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        String sub = args.length > 1 ? lower(args[1]) : "query";
        switch (sub) {
            case "query" -> {
                if (permitted(ctx, sender, "state-query", "The world", out)) query(ctx, sender, out);
            }
            case "set" -> {
                if (!permitted(ctx, sender, "state-set", "State not changed", out)) return;
                Optional<WorldState> target = target(args, 2, "/faf state set <state> [phase]", out);
                if (target.isEmpty()) return;
                result("State changed", "State not changed", engine.setState(target.get(), arg(args, 3), sender.name()), out);
            }
            case "next" -> {
                if (!permitted(ctx, sender, "state-next", "Next state", out)) return;
                next(ctx, sender, args, out);
            }
            default -> {
                out.add(FafMessage.header("State"));
                out.add(FafMessage.error("Unknown state command: " + args[1]));
                usage(ctx, sender, out, "/faf state");
            }
        }
    }

    private static void next(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        String sub = args.length > 2 ? lower(args[2]) : "query";
        switch (sub) {
            case "query" -> nextQuery(engine, out);
            case "set" -> {
                Optional<WorldState> target = target(args, 3, "/faf state next set <state> [phase]", out);
                if (target.isEmpty()) return;
                result("Next state set", "Next state not set", engine.setPending(target.get(), arg(args, 4), sender.name()), out);
            }
            case "roll" -> result("Next state rolled", "Next state not rolled", engine.rollPending(sender.name()), out);
            case "clear" -> result("Pending change cancelled", "Nothing cancelled", engine.clearPending(sender.name()), out);
            default -> {
                out.add(FafMessage.header("Next state"));
                out.add(FafMessage.error("Unknown command: " + args[2]));
                usage(ctx, sender, out, "/faf state next");
            }
        }
    }

    private static void query(Context ctx, CommandSender sender, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        out.add(FafMessage.header("The world"));
        if (!engine.isStarted()) {
            out.add(FafMessage.error("Feast and Famine is not running"));
            return;
        }
        StateDefinition def = engine.currentDefinition();
        int index = engine.currentPhaseIndex();
        out.add(FafMessage.detail("State", def.name()));
        out.add(FafMessage.detail("Phase", def.phase(index).name()));
        out.add(FafMessage.detail("Age", Units.describeSeconds(engine.stateAgeTicks() / 20.0)));
        Optional<PersistedState.Pending> pending = engine.pending();
        if (pending.isPresent()) out.add(FafMessage.warning("A change is imminent"));
        if (!allowed(engine, sender, "state-next")) return;

        // Admin details: never shown to players.
        out.add(FafMessage.detail("Phase index", index + " of " + def.phases().size() + " phases (0-" + def.lastPhaseIndex() + ")"
                + (index == def.lastPhaseIndex() ? ", final" : "")));
        pending.ifPresent(p -> out.add(FafMessage.detail("Pending", pendingText(engine, p))));
        out.add(FafMessage.detail("Next evaluation", nextEvaluation(engine)));
    }

    private static void nextQuery(WorldEngine engine, List<FafMessage> out) {
        out.add(FafMessage.header("Next state"));
        Optional<PersistedState.Pending> pending = engine.pending();
        if (pending.isEmpty()) {
            out.add(FafMessage.info("No change is pending. The world has not decided its next state; it will when it next evaluates."));
            out.add(FafMessage.usage("/faf state next set <state> [phase]", "decide it yourself (players are warned first)"));
            out.add(FafMessage.usage("/faf state next roll", "let the world choose now"));
            return;
        }
        PersistedState.Pending p = pending.get();
        StateDefinition target = engine.config().state(p.target);
        int phase = target.indexOfId(p.phaseId).orElse(Math.min(p.phaseIndex, target.lastPhaseIndex()));
        out.add(FafMessage.detail("Next state", target.name()));
        out.add(FafMessage.detail("Starting phase", target.phase(phase).name() + " (index " + phase + ")"));
        out.add(FafMessage.detail("Changes in", Units.describeSeconds(p.remainingTicks() / 20.0) + " of active time"));
        out.add(FafMessage.detail("Decided by", causeText(p.cause, p.actor)));
        out.add(FafMessage.info("Players have been warned that a change is coming; they were not told where to."));
        out.add(FafMessage.usage("/faf state next clear", "cancel it"));
    }

    private static Optional<WorldState> target(String[] args, int position, String usage, List<FafMessage> out) {
        if (args.length <= position) {
            out.add(FafMessage.header("Missing state"));
            out.add(FafMessage.error("Missing <state>"));
            out.add(FafMessage.usage(usage, ""));
            out.add(FafMessage.info("States: " + stateIds()));
            return Optional.empty();
        }
        Optional<WorldState> target = WorldState.parse(args[position]);
        if (target.isEmpty()) {
            out.add(FafMessage.header("Unknown state"));
            out.add(FafMessage.error("Unknown state: " + args[position]));
            out.add(FafMessage.info("States: " + stateIds()));
        }
        return target;
    }

    private static void result(String okTitle, String failTitle, WorldEngine.Result result, List<FafMessage> out) {
        out.add(FafMessage.header(result.ok() ? okTitle : failTitle));
        out.add(result.ok() ? FafMessage.success(result.message()) : FafMessage.error(result.message()));
        for (String note : result.notes()) out.add(FafMessage.info(note));
    }

    // --- settings -------------------------------------------------------------------------------

    private static void settings(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        out.add(FafMessage.header("Your settings"));
        if (sender.playerId() == null || ctx.players() == null) {
            out.add(FafMessage.error("Only players have settings"));
            return;
        }
        PlayerSettings players = ctx.players();
        if (args.length < 2) {
            for (PlayerSetting s : PlayerSetting.values()) out.add(settingLine(players, sender, s));
            out.add(FafMessage.usage("/faf settings <setting> [true|false]", "change one"));
            return;
        }
        Optional<PlayerSetting> setting = PlayerSetting.parse(args[1]);
        if (setting.isEmpty()) {
            out.add(FafMessage.error("Unknown setting: " + args[1]));
            List<String> keys = new ArrayList<>();
            for (PlayerSetting s : PlayerSetting.values()) keys.add(s.key());
            out.add(FafMessage.info("Settings: " + String.join(", ", keys)));
            return;
        }
        if (args.length < 3) {
            out.add(settingLine(players, sender, setting.get()));
            return;
        }
        Optional<Boolean> value = bool(args[2]);
        if (value.isEmpty()) {
            out.add(FafMessage.error("Use true or false (got " + args[2] + ")"));
            return;
        }
        boolean saved = players.set(sender.playerId(), sender.name(), setting.get(), value.get());
        out.add(FafMessage.success(setting.get().label() + " " + (value.get() ? "on" : "off") + ": " + setting.get().description()));
        if (!saved) out.add(FafMessage.warning("Your choice applies, but it could not be saved; see the server log"));
    }

    private static FafMessage settingLine(PlayerSettings players, CommandSender sender, PlayerSetting s) {
        boolean value = players.effective(sender.playerId(), s);
        boolean chosen = players.chosen(sender.playerId(), s).isPresent();
        return FafMessage.detail(s.label(), (value ? "on" : "off") + (chosen ? "" : " (server default)"));
    }

    // --- info / reload / debug -----------------------------------------------------------------

    private static void info(Context ctx, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        StateDefinition def = engine.currentDefinition();
        Effects e = def.effects();
        out.add(FafMessage.header("Info"));
        out.add(FafMessage.detail("Version", ctx.modVersion()));
        out.add(FafMessage.detail("State", def.name() + " · " + engine.currentPhase().name()));
        List<String> next = new ArrayList<>();
        for (WorldState t : engine.currentState().successors()) next.add(engine.displayName(t));
        out.add(FafMessage.detail("Can become", String.join(" or ", next)));
        out.add(FafMessage.detail("Exhaustion", "x" + num(e.exhaustionMultiplier())));
        out.add(FafMessage.detail("Hunger drain", num(e.hungerDrainPerMinute()) + " exhaustion/min"));
        out.add(FafMessage.detail("Nutrition", "x" + num(e.nutritionMultiplier())));
        out.add(FafMessage.detail("Saturation", "x" + num(e.saturationMultiplier())));
        out.add(FafMessage.detail("Regeneration", "x" + num(e.regenerationMultiplier())));
        if (!e.potionEffects().isEmpty()) {
            List<String> potions = new ArrayList<>();
            for (Effects.PotionEffect p : e.potionEffects()) potions.add(p.effect() + " " + (p.amplifier() + 1));
            out.add(FafMessage.detail("Effects", String.join(", ", potions)));
        }
    }

    private static void reload(Context ctx, List<FafMessage> out) {
        out.add(FafMessage.header("Reload"));
        WorldEngine.ReloadResult result = ctx.engine().reload();
        if (result.ok()) out.add(FafMessage.success("Configuration reloaded from " + ctx.engine().configDir().getFileName()));
        else out.add(FafMessage.error("Reload failed; the previous configuration is still active"));
        for (String m : result.messages()) out.add(result.ok() ? FafMessage.warning(m) : FafMessage.error(m));
    }

    private static void debug(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        String sub = args.length > 1 ? lower(args[1]) : "";
        switch (sub) {
            case "evaluate" -> {
                out.add(FafMessage.header("Debug evaluation"));
                Phase phase = engine.currentPhase();
                String where = engine.currentDefinition().name() + " / " + phase.name();
                String chances = chances(engine, phase);
                WorldEngine.Result r = engine.evaluateNow(sender.name());
                if (!r.ok()) {
                    out.add(FafMessage.error(r.message()));
                    return;
                }
                Evaluation e = r.evaluation();
                out.add(FafMessage.detail("Evaluation", "#" + e.index() + " in " + where));
                out.add(FafMessage.detail("Chances", chances));
                out.add(FafMessage.detail("Draw", String.format(Locale.ROOT, "%.4f", e.draw())));
                if (e.stays()) {
                    out.add(FafMessage.success("Stayed; the world is now in phase " + engine.currentPhase().name()));
                } else {
                    out.add(FafMessage.success("Decided to change to " + engine.displayName(e.target())
                            + (engine.pending().isPresent() ? "; players were warned" : "")));
                }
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
                usage(ctx, sender, out, "/faf debug");
            }
        }
    }

    private static void showDebug(Context ctx, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        PersistedState s = engine.snapshot();
        out.add(FafMessage.header("Debug"));
        if (s == null) {
            out.add(FafMessage.error("Feast and Famine is not running"));
            return;
        }
        StateDefinition def = engine.currentDefinition();
        int index = engine.currentPhaseIndex();
        Phase phase = def.phase(index);
        out.add(FafMessage.detail("State", s.state.id() + " / " + phase.id() + " (index " + index + " of 0-" + def.lastPhaseIndex()
                + "; previous " + (s.previousState == null ? "-" : s.previousState.id()) + ", cause " + s.lastTransitionCause + ")"));
        out.add(FafMessage.detail("Age", "state " + Units.describeSeconds(engine.stateAgeTicks() / 20.0) + ", phase "
                + Units.describeSeconds(engine.phaseAgeTicks() / 20.0)));
        Settings settings = engine.config().settings();
        out.add(FafMessage.detail("Evaluations", (engine.evaluationsActive() ? "on" : engine.usingFallbackConfig()
                ? "paused (the configuration failed to load)" : "off (settings.yaml world.evaluations)")
                + "; " + s.evaluationCount + " made, " + s.evaluationsInState + " survived in this state"));
        out.add(FafMessage.detail("Next evaluation", nextEvaluation(engine)));
        out.add(FafMessage.detail("Chances now", chances(engine, phase)));
        out.add(FafMessage.detail("Pending", engine.pending().map(p -> pendingText(engine, p)).orElse("none")));
        Timing delay = def.warningDelay() != null ? def.warningDelay() : settings.warningDelay();
        out.add(FafMessage.detail("Warnings", settings.warningsEnabled() ? "on, delay " + delay.describe() : "off"));
        out.add(FafMessage.detail("State file", engine.stateFile().toString()));
        out.add(FafMessage.detail("Config", engine.configDir().toString() + (engine.usingFallbackConfig() ? " (NOT LOADED: built-in defaults)" : "")));
        WebhookSettings w = engine.config().webhooks();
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

    private static String pendingText(WorldEngine engine, PersistedState.Pending p) {
        StateDefinition target = engine.config().state(p.target);
        int phase = target.indexOfId(p.phaseId).orElse(Math.min(p.phaseIndex, target.lastPhaseIndex()));
        return target.name() + " / " + target.phase(phase).name() + " in " + Units.describeSeconds(p.remainingTicks() / 20.0)
                + " (" + causeText(p.cause, p.actor) + ")";
    }

    private static String causeText(String cause, String actor) {
        String by = actor == null ? "" : " by " + actor;
        return switch (cause == null ? "" : cause) {
            case "admin-next" -> "set" + by;
            case "admin-roll" -> "rolled" + by;
            default -> "the world itself" + (actor == null ? "" : " (evaluation forced by " + actor + ")");
        };
    }

    private static String nextEvaluation(WorldEngine engine) {
        if (engine.pending().isPresent()) return "none while a change is pending";
        if (!engine.evaluationsActive()) {
            return engine.usingFallbackConfig() ? "paused (the configuration failed to load)" : "off (settings.yaml world.evaluations)";
        }
        long ticks = engine.ticksUntilEvaluation();
        String window = "window " + engine.currentEvaluationTiming().describe();
        return ticks < 0 ? "not yet scheduled (" + window + ")" : "in " + Units.describeSeconds(ticks / 20.0) + " (" + window + ")";
    }

    private static String chances(WorldEngine engine, Phase phase) {
        if (phase.chances().isEmpty()) return "none (stays)";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<WorldState, Double> e : phase.chances().entrySet()) {
            parts.add(engine.displayName(e.getKey()) + " " + Units.describeChance(e.getValue()));
        }
        return String.join(", ", parts) + " (stay " + Units.describeChance(Math.max(0, 1 - phase.leaveChance())) + ")";
    }

    private static String stateIds() {
        List<String> ids = new ArrayList<>();
        for (WorldState s : WorldState.values()) ids.add(s.id());
        return String.join(", ", ids);
    }

    private static String arg(String[] args, int index) {
        return args.length > index && !args[index].isBlank() ? args[index] : null;
    }

    private static Optional<Boolean> bool(String value) {
        return switch (lower(value)) {
            case "true", "on", "yes", "1" -> Optional.of(true);
            case "false", "off", "no", "0" -> Optional.of(false);
            default -> Optional.empty();
        };
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String num(double value) {
        if (value == Math.rint(value)) return Long.toString((long) value);
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "");
    }
}
