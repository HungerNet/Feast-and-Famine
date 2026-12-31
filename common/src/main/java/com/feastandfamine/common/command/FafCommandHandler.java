package com.feastandfamine.common.command;

import com.feastandfamine.common.balance.WorldForecast;
import com.feastandfamine.common.config.Balancing;
import com.feastandfamine.common.config.ConfigException;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.HardshipConfig;
import com.feastandfamine.common.config.LinkSettings;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.config.WebhookSettings;
import com.feastandfamine.common.engine.Evaluation;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.hardship.Hardship;
import com.feastandfamine.common.link.LinkPublisher;
import com.feastandfamine.common.link.LinkToken;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;
import com.feastandfamine.common.webhook.WebhookPublisher;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code /feastandfamine} ({@code /faf}) on every loader: the platform passes the arguments
 * and renders the returned {@link FafMessage}s (HungerBridge's {@code CommonCommandHandler}
 * pattern). Each subcommand checks its node's operator level from {@code settings.yaml}; the
 * console may run everything.
 *
 * <p>Output is audience-aware: players see the world as a story (state, tier, age); senders
 * with {@code state-next} also see what is pending and when the world next reconsiders. Chances
 * appear only in {@code /faf debug}.
 */
public final class FafCommandHandler {

    /** Not a permission: only the console may link, because the token must not end up in chat or a player's history. */
    public static final String LINK = "link";
    public static final List<String> LINK_COMMANDS = List.of("status", "setup", "send", "remove");

    /** One help entry: usage, permission node, description. */
    public record Usage(String usage, String node, String description) {}

    public static final List<Usage> USAGE = List.of(
            new Usage("/faf state query", "state-query", "the world's state and how long it has lasted"),
            new Usage("/faf state set <state> [tier]", "state-set", "change the state now (tier: Balance and Plenty)"),
            new Usage("/faf state next query", "state-next", "show the pending change, if any"),
            new Usage("/faf state next set <state>", "state-next", "decide the next state; players are warned first"),
            new Usage("/faf state next roll", "state-next", "let the world choose its next state now"),
            new Usage("/faf state next clear", "state-next", "cancel the pending change"),
            new Usage("/faf settings <setting> [true|false]", "settings", "your join messages, actionbar and boss bar"),
            new Usage("/faf info", "info", "what the current state does to hunger"),
            new Usage("/faf bounties [claim]", "bounties", "your bounties; claim: rewards that did not fit"),
            new Usage("/faf scourge [query]", "scourge", "this Blight's Scourge: who, when and where"),
            new Usage("/faf scourge set <scourge|none>", "scourge", "choose this Blight's Scourge"),
            new Usage("/faf scourge roll", "scourge", "draw this Blight's Scourge again"),
            new Usage("/faf scourge spawn <scourge> [player]", "scourge", "call one now, in any state"),
            new Usage("/faf scourge weapon <weapon> [player]", "scourge", "give a Scourge's weapon"),
            new Usage("/faf surge [query|start|stop]", "surge", "the Blight Surge"),
            new Usage("/faf reload", "reload", "reload the configuration folder"),
            new Usage("/faf balance [check]", "debug", "what the balancing adds up to; check: the files on disk"),
            new Usage("/faf debug [evaluate|webhook|hardship]", "debug", "internals; evaluate now; test webhook; hardship"),
            new Usage("/faf link [setup <token>|send|remove]", LINK, "show this configuration on the website (console only)"));

    /** Everything the handler needs from the running mod. */
    public record Context(WorldEngine engine, WebhookPublisher webhooks, PlayerSettings players, Hardship hardship,
                          LinkPublisher link, String modVersion) {}

    private FafCommandHandler() {}

    /** Permission check used both here and by the platform's Brigadier {@code requires}. */
    public static boolean allowed(WorldEngine engine, CommandSender sender, String node) {
        if (sender.isConsole()) return true;
        if (node.equals(LINK)) return false;
        return sender.hasPermission(node, engine.config().settings().permissionLevel(node));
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
                case "bounties" -> {
                    if (permitted(ctx, sender, "bounties", "Bounties", out)) bounties(ctx, sender, args, out);
                }
                case "scourge" -> {
                    if (permitted(ctx, sender, "scourge", "Scourge", out)) champion(ctx, sender, args, out);
                }
                case "surge" -> {
                    if (permitted(ctx, sender, "surge", "Blight Surge", out)) surge(ctx, sender, args, out);
                }
                case "reload" -> {
                    if (permitted(ctx, sender, "reload", "Reload", out)) reload(ctx, out);
                }
                case "balance" -> {
                    if (permitted(ctx, sender, "debug", "Balancing", out)) balance(ctx, sender, args, out);
                }
                case "debug" -> {
                    if (permitted(ctx, sender, "debug", "Debug", out)) debug(ctx, sender, args, out);
                }
                case "link" -> {
                    if (sender.isConsole()) link(ctx, args, out);
                    else {
                        out.add(FafMessage.header("Link"));
                        out.add(FafMessage.error("Only the server console can use this command"));
                    }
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

    // --- tab completion ------------------------------------------------------------------------

    /**
     * Completions for the last of {@code args} (Bukkit's convention: it may be empty). Offers only
     * what the sender may run. Null: names of online players. Fabric completes through Brigadier with the same lists.
     */
    public static List<String> complete(Context ctx, CommandSender sender, String... args) {
        if (args.length == 0) return List.of();
        List<String> options = new ArrayList<>();
        String sub = lower(args[0]);
        String second = args.length > 1 ? lower(args[1]) : "";
        String third = args.length > 2 ? lower(args[2]) : "";
        boolean set = allowed(ctx.engine(), sender, "state-set"), next = allowed(ctx.engine(), sender, "state-next");
        boolean query = allowed(ctx.engine(), sender, "state-query");
        switch (args.length) {
            case 1 -> {
                options.add("help");
                if (query || set || next) options.add("state");
                for (String node : List.of("settings", "info", "bounties", "scourge", "surge", "reload", "debug")) {
                    if (allowed(ctx.engine(), sender, node)) options.add(node);
                }
                if (allowed(ctx.engine(), sender, "debug")) options.add("balance");
                if (allowed(ctx.engine(), sender, LINK)) options.add(LINK);
            }
            case 2 -> {
                if (sub.equals("state")) {
                    if (query) options.add("query");
                    if (set) options.add("set");
                    if (next) options.add("next");
                } else if (sub.equals("settings") && allowed(ctx.engine(), sender, "settings")) {
                    options.addAll(PlayerSetting.keys());
                } else if (sub.equals("debug") && allowed(ctx.engine(), sender, "debug")) {
                    options.addAll(List.of("evaluate", "webhook", "hardship"));
                } else if (sub.equals("bounties") && allowed(ctx.engine(), sender, "bounties")) {
                    options.add("claim");
                } else if (sub.equals("scourge") && allowed(ctx.engine(), sender, "scourge")) {
                    options.addAll(CHAMPION_COMMANDS);
                } else if (sub.equals("surge") && allowed(ctx.engine(), sender, "surge")) {
                    options.addAll(SURGE_COMMANDS);
                } else if (sub.equals("balance") && allowed(ctx.engine(), sender, "debug")) {
                    options.add("check");
                } else if (sub.equals(LINK) && allowed(ctx.engine(), sender, LINK)) {
                    options.addAll(LINK_COMMANDS);
                }
            }
            case 3 -> {
                if (sub.equals("state") && second.equals("set") && set) options.addAll(WorldState.ids());
                else if (sub.equals("state") && second.equals("next") && next) options.addAll(List.of("query", "set", "roll", "clear"));
                else if (sub.equals("settings") && allowed(ctx.engine(), sender, "settings")) options.addAll(List.of("true", "false"));
                else if (sub.equals("scourge") && allowed(ctx.engine(), sender, "scourge")) options.addAll(championIds(ctx, second));
            }
            case 4 -> {
                if (sub.equals("state") && second.equals("set") && set) options.addAll(tierIds(args[2]));
                else if (sub.equals("state") && second.equals("next") && third.equals("set") && next) options.addAll(WorldState.ids());
                else if (sub.equals("scourge") && (second.equals("spawn") || second.equals("weapon")) && allowed(ctx.engine(), sender, "scourge")) return null;
            }
            default -> { }
        }
        String typed = lower(args[args.length - 1]);
        return options.stream().filter(o -> o.startsWith(typed)).toList();
    }

    public static final List<String> CHAMPION_COMMANDS = List.of("query", "set", "roll", "spawn", "weapon");
    public static final List<String> SURGE_COMMANDS = List.of("query", "start", "stop");

    /** What can follow {@code /faf scourge <command>}. */
    public static List<String> championIds(Context ctx, String command) {
        if (ctx.hardship() == null) return List.of();
        List<String> out = new ArrayList<>(command.equals("set") || command.equals("spawn") ? ctx.hardship().championIds()
                : command.equals("weapon") ? ctx.hardship().weaponIds() : List.of());
        if (command.equals("set")) out.add("none");
        return out;
    }

    /** The tier ids of a state typed by an admin: three for Balance and Plenty, none otherwise. */
    public static List<String> tierIds(String state) {
        return WorldState.parse(state).filter(WorldState::hasTiers).map(s -> Tier.IDS).orElse(List.of());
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
                Optional<WorldState> target = target(args, 2, "/faf state set <state> [tier]", out);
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
                Optional<WorldState> target = target(args, 3, "/faf state next set <state>", out);
                if (target.isEmpty()) return;
                result("Next state set", "Next state not set", engine.setPending(target.get(), sender.name()), out);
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
        // "Balance · Restless": the tier reads as part of the state, not as a separate number.
        out.add(FafMessage.detail("State", def.name() + engine.currentTier().map(t -> " · " + t.name()).orElse("")));
        out.add(FafMessage.detail("Lasted", Units.describeSeconds(engine.stateAgeTicks() / 20.0)));
        if (engine.standsStill()) {
            out.add(FafMessage.warning("The server is paused because nobody is online, so time in the world stands still until somebody joins"));
        }
        Optional<PersistedState.Pending> pending = engine.pending();
        if (pending.isPresent()) out.add(FafMessage.warning("A change is imminent"));
        if (!allowed(engine, sender, "state-next")) return;

        // Admin details: never shown to players.
        out.add(FafMessage.detail("Held", engine.evaluationsHeld() + " evaluation(s)"));
        engine.currentTier().ifPresent(t -> out.add(FafMessage.detail("Tier", t.id() + nextTierText(engine))));
        pending.ifPresent(p -> out.add(FafMessage.detail("Pending", pendingText(engine, p))));
        out.add(FafMessage.detail("Next evaluation", nextEvaluation(engine)));
    }

    private static void nextQuery(WorldEngine engine, List<FafMessage> out) {
        out.add(FafMessage.header("Next state"));
        Optional<PersistedState.Pending> pending = engine.pending();
        if (pending.isEmpty()) {
            out.add(FafMessage.info("No change is pending. The world has not decided its next state; it will when it next evaluates."));
            out.add(FafMessage.usage("/faf state next set <state>", "decide it yourself (players are warned first)"));
            out.add(FafMessage.usage("/faf state next roll", "let the world choose now"));
            return;
        }
        PersistedState.Pending p = pending.get();
        out.add(FafMessage.detail("Next state", engine.displayName(p.target)));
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
            out.add(FafMessage.info("Settings: " + String.join(", ", PlayerSetting.keys())));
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

    // --- hardship -------------------------------------------------------------------------------

    private static void bounties(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        out.add(FafMessage.header("Bounties of the Blight"));
        if (sender.playerId() == null) {
            out.add(FafMessage.error("Only players have bounties"));
            return;
        }
        if (args.length > 1) {
            if (!lower(args[1]).equals("claim")) {
                out.add(FafMessage.error("Unknown bounties command: " + args[1]));
                return;
            }
            int waiting = ctx.hardship().claim(sender.playerId());
            out.add(waiting == 0 ? FafMessage.info("Nothing is waiting for you")
                    : FafMessage.success(waiting + " reward(s) waiting; you receive what fits into your inventory"));
            return;
        }
        List<Hardship.BountyLine> lines = ctx.hardship().bounties(sender.playerId());
        if (lines.isEmpty()) out.add(FafMessage.info("There are no bounties"));
        for (Hardship.BountyLine b : lines) {
            out.add(FafMessage.detail(b.name(), b.description() + (b.done() ? " · done" : " · " + b.progress() + "/" + b.count())
                    + " · " + String.join(", ", b.rewards())));
        }
        int waiting = ctx.hardship().unclaimed(sender.playerId());
        if (waiting > 0) out.add(FafMessage.usage("/faf bounties claim", waiting + " reward(s) did not fit into your inventory"));
    }

    private static void champion(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        Hardship h = ctx.hardship();
        out.add(FafMessage.header("Scourge"));
        String sub = args.length > 1 ? lower(args[1]) : "query";
        if (List.of("set", "spawn", "weapon").contains(sub) && args.length < 3) {
            out.add(FafMessage.error(sub.equals("weapon") ? "Missing <weapon>" : "Missing <scourge>"));
            out.add(FafMessage.info((sub.equals("weapon") ? "Weapons: " : "Scourges: ") + String.join(", ", championIds(ctx, sub))));
            return;
        }
        switch (sub) {
            case "query" -> h.championStatus().forEach(line -> out.add(FafMessage.info(line)));
            case "set" -> hardshipResult(h.setChampion(lower(args[2])), out);
            case "roll" -> hardshipResult(h.rollChampion(), out);
            case "spawn", "weapon" -> {
                UUID player = sender.playerId();
                String name = sender.name();
                if (args.length > 3) {
                    player = sender.findPlayer(args[3]);
                    name = args[3];
                    if (player == null) {
                        out.add(FafMessage.error("No player " + args[3] + " is online"));
                        return;
                    }
                }
                if (sub.equals("spawn")) hardshipResult(h.summon(lower(args[2]), player), out);
                else if (player == null) out.add(FafMessage.error("Name a player"));
                else hardshipResult(h.giveWeapon(lower(args[2]), player, name), out);
            }
            default -> {
                out.add(FafMessage.error("Unknown scourge command: " + args[1]));
                usage(ctx, sender, out, "/faf scourge");
            }
        }
    }

    private static void surge(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        out.add(FafMessage.header("Blight Surge"));
        switch (args.length > 1 ? lower(args[1]) : "query") {
            case "query" -> out.add(FafMessage.info(ctx.hardship().surgeStatus()));
            case "start" -> hardshipResult(ctx.hardship().startSurge(), out);
            case "stop" -> hardshipResult(ctx.hardship().stopSurge(), out);
            default -> {
                out.add(FafMessage.error("Unknown surge command: " + args[1]));
                usage(ctx, sender, out, "/faf surge");
            }
        }
    }

    private static void hardshipResult(Hardship.Result r, List<FafMessage> out) {
        out.add(r.ok() ? FafMessage.success(r.message()) : FafMessage.error(r.message()));
    }

    // --- info / reload / debug -----------------------------------------------------------------

    private static void info(Context ctx, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        StateDefinition def = engine.currentDefinition();
        Effects e = def.effects();
        out.add(FafMessage.header("Info"));
        out.add(FafMessage.detail("Version", ctx.modVersion()));
        out.add(FafMessage.detail("State", def.name() + engine.currentTier().map(t -> " · " + t.name()).orElse("")));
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
        if (ctx.hardship() != null && !ctx.hardship().danger().isEmpty()) out.add(FafMessage.detail("Expect", ctx.hardship().danger()));
    }

    private static void reload(Context ctx, List<FafMessage> out) {
        out.add(FafMessage.header("Reload"));
        WorldEngine.ReloadResult result = ctx.engine().reload();
        if (result.ok()) out.add(FafMessage.success("Configuration reloaded from " + ctx.engine().configDir().getFileName()));
        else out.add(FafMessage.error("Reload failed; the previous configuration is still active"));
        for (String m : result.messages()) out.add(result.ok() ? FafMessage.warning(m) : FafMessage.error(m));
    }

    /** {@code /faf balance}: what the active balancing means; {@code check}: the folder on disk, without applying it. */
    private static void balance(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        String sub = args.length > 1 ? lower(args[1]) : "";
        FafConfig config = ctx.engine().config();
        if (sub.equals("check")) {
            out.add(FafMessage.header("Balancing on disk"));
            try {
                config = ConfigLoader.load(ctx.engine().configDir());
            } catch (ConfigException e) {
                out.add(FafMessage.error("These files would be refused by /faf reload"));
                for (String problem : e.problems()) out.add(FafMessage.error(problem));
                return;
            }
            for (String warning : config.warnings()) out.add(FafMessage.warning(warning));
        } else if (sub.isEmpty()) {
            out.add(FafMessage.header("Balancing"));
        } else {
            out.add(FafMessage.header("Balancing"));
            out.add(FafMessage.error("Unknown balance command: " + args[1]));
            usage(ctx, sender, out, "/faf balance");
            return;
        }
        WorldForecast forecast = config.forecast();
        for (WorldState s : WorldState.values()) {
            WorldForecast.StateForecast f = forecast.states().get(s);
            if (forecast.endless().contains(s)) {
                out.add(FafMessage.detail(config.displayName(s), "never ends on its own"));
                continue;
            }
            String text = "about " + Units.describeSeconds(f.visitSeconds()) + " per visit";
            if (forecast.endless().isEmpty()) {
                text += ", " + percent(f.timeShare()) + " of the time, " + num(f.visitsPerDay()) + " visits a day";
            }
            if (f.tierShares() != null) {
                Balancing.TierAges ages = config.balancing(s).tiers();
                text += "; older at " + Units.describeSeconds(ages.tier2Seconds()) + " and " + Units.describeSeconds(ages.tier3Seconds())
                        + " (" + percent(f.tierShares()[0]) + " / " + percent(f.tierShares()[1]) + " / " + percent(f.tierShares()[2]) + ")";
            }
            out.add(FafMessage.detail(config.displayName(s), text));
        }
        if (forecast.endless().isEmpty()) {
            out.add(FafMessage.detail(config.displayName(WorldState.BLIGHT), num(forecast.blightsPerDay()) + " a day; "
                    + percent(forecast.famineToBlight()) + " of famines get that far"));
            HardshipConfig.Hardship h = config.hardship().hardship();
            if (h.enabled() && h.champion().enabled()) {
                out.add(FafMessage.detail("Scourges", num(forecast.blightsPerDay() * h.champion().chance()) + " a day, at most one per Blight"));
            }
        }
        out.add(FafMessage.info("Long-run averages in active server time, not a prediction. " + (config.balancingFromTargets()
                ? "Chances are worked out from the targets in balancing.yaml." : "Chances are used as written in balancing.yaml.")));
        if (!config.settings().evaluationsEnabled()) out.add(FafMessage.warning("Evaluations are off in settings.yaml, so the world does not change"));
        if (sub.equals("check")) out.add(FafMessage.info("Nothing was applied. /faf reload applies it."));
    }

    /** {@code /faf link}: the optional link to the website, for the console only. */
    private static void link(Context ctx, String[] args, List<FafMessage> out) {
        LinkPublisher link = ctx.link();
        out.add(FafMessage.header("Link"));
        try {
            switch (args.length > 1 ? lower(args[1]) : "status") {
                case "status" -> linkStatus(ctx, out);
                case "setup" -> {
                    if (args.length < 3) {
                        out.add(FafMessage.error("Missing <token>"));
                        out.add(FafMessage.info("Create one on admin.hungernet.dev under Hunger SMP > Feast & Famine"));
                    } else if (!LinkToken.isToken(args[2])) {
                        out.add(FafMessage.error("That is not a complete token. It starts with hnff_ and is shown once, when it is created."));
                    } else {
                        link.setUp(args[2]);
                        out.add(FafMessage.success("Saved the token"));
                        out.add(FafMessage.info("Connecting; the result is in the log in a moment, or run /faf link"));
                    }
                }
                case "send" -> {
                    if (!link.linked()) {
                        notLinked(out);
                        return;
                    }
                    link.sendNow();
                    out.add(FafMessage.success("Sending the configuration in use"));
                }
                case "remove" -> {
                    if (!link.remove()) {
                        out.add(FafMessage.info("This server was not linked"));
                        return;
                    }
                    out.add(FafMessage.success("The token is deleted from this server; nothing is sent any more"));
                    out.add(FafMessage.info("To take the values off the website too, unlink the server on admin.hungernet.dev"));
                }
                default -> {
                    out.add(FafMessage.error("Unknown link command: " + args[1]));
                    out.add(FafMessage.info("Commands: " + String.join(", ", LINK_COMMANDS)));
                }
            }
        } catch (IOException e) {
            out.add(FafMessage.error("The token could not be changed: " + e.getMessage()));
        }
    }

    private static void linkStatus(Context ctx, List<FafMessage> out) {
        LinkPublisher link = ctx.link();
        if (!link.linked()) {
            if (link.problem() != null) out.add(FafMessage.error(link.problem()));
            notLinked(out);
            return;
        }
        if (link.problem() != null) out.add(FafMessage.error(link.problem()));
        else if (link.connectedTo() != null) out.add(FafMessage.success("Linked as " + link.connectedTo()));
        else out.add(FafMessage.info("Connecting"));
        if (ctx.engine().usingFallbackConfig()) out.add(FafMessage.warning("Nothing is sent until the configuration loads"));
        Instant last = link.lastSent();
        if (last != null) out.add(FafMessage.detail("Last sent", Units.describeSeconds(Duration.between(last, Instant.now()).toSeconds()) + " ago"));
        LinkSettings share = ctx.engine().config().link();
        List<String> shared = new ArrayList<>();
        if (share.timings()) shared.add("timings");
        if (share.drops()) shared.add("drops");
        if (share.creatures()) shared.add("creatures");
        if (share.world()) shared.add("world");
        out.add(FafMessage.detail("Shares", (shared.isEmpty() ? "nothing" : String.join(", ", shared)) + " (link.yaml)"));
        out.add(FafMessage.detail("Address", share.apiUrl().toString()));
    }

    private static void notLinked(List<FafMessage> out) {
        out.add(FafMessage.info("This server is not linked, and nothing is sent. Create a token on admin.hungernet.dev under Hunger SMP > Feast & Famine."));
        out.add(FafMessage.usage("/faf link setup <token>", "link this server"));
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    private static void debug(Context ctx, CommandSender sender, String[] args, List<FafMessage> out) {
        WorldEngine engine = ctx.engine();
        String sub = args.length > 1 ? lower(args[1]) : "";
        switch (sub) {
            case "evaluate" -> {
                out.add(FafMessage.header("Debug evaluation"));
                WorldEngine.Result r = engine.evaluateNow(sender.name());
                if (!r.ok()) {
                    out.add(FafMessage.error(r.message()));
                    return;
                }
                Evaluation e = r.evaluation();
                out.add(FafMessage.detail("Evaluation", "#" + e.index() + " in " + engine.displayName(e.state())
                        + " after holding " + e.held() + " time(s)"));
                out.add(FafMessage.detail("Chance of change", Units.describeChance(e.chance())));
                out.add(FafMessage.detail("Draw", String.format(Locale.ROOT, "%.4f", e.draw())));
                if (e.holds()) {
                    out.add(FafMessage.success("Held; next chance " + Units.describeChance(engine.currentChance())
                            + " (holding never changes the tier: tiers follow age)"));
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
            case "hardship" -> {
                out.add(FafMessage.header("Hardship"));
                for (Map.Entry<String, String> e : ctx.hardship().debug()) out.add(FafMessage.detail(e.getKey(), e.getValue()));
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
        out.add(FafMessage.detail("State", s.state.id() + engine.currentTier().map(t -> " / " + t.id()).orElse("")
                + " (held " + s.evaluationsHeld + "; previous " + (s.previousState == null ? "-" : s.previousState.id())
                + ", cause " + s.lastTransitionCause + ")"));
        out.add(FafMessage.detail("Age", Units.describeSeconds(engine.stateAgeTicks() / 20.0)));
        Balancing.TierAges ages = engine.currentBalancing().tiers();
        if (ages != null) {
            out.add(FafMessage.detail("Tier ages", "tier_2 at " + Units.describeSeconds(ages.tier2Seconds())
                    + ", tier_3 at " + Units.describeSeconds(ages.tier3Seconds())));
        }
        Settings settings = engine.config().settings();
        out.add(FafMessage.detail("Evaluations", (engine.evaluationsActive() ? "on" : engine.usingFallbackConfig()
                ? "paused (the configuration failed to load)" : "off (settings.yaml world.evaluations)")
                + "; " + s.evaluationCount + " made in this world"));
        out.add(FafMessage.detail("Next evaluation", nextEvaluation(engine)));
        out.add(FafMessage.detail("Chance now", Units.describeChance(engine.currentChance()) + " (" + changeText(engine.currentBalancing()) + ")"));
        out.add(FafMessage.detail("Leads to", destinations(engine)));
        out.add(FafMessage.detail("Pending", engine.pending().map(p -> pendingText(engine, p)).orElse("none")));
        out.add(FafMessage.detail("Warnings", settings.warningsEnabled() ? "on, delay " + settings.warningDelay().describe() : "off"));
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
        return engine.displayName(p.target) + " in " + Units.describeSeconds(p.remainingTicks() / 20.0)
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

    /** ", tier_3 at 2h 31m of age (in 40m)" for Balance and Plenty before tier_3; "" otherwise. */
    private static String nextTierText(WorldEngine engine) {
        long at = engine.nextTierAgeTicks();
        if (at < 0) return "";
        String next = "tier_" + (engine.currentTierNumber() + 1);
        return ", " + next + " at " + Units.describeSeconds(at / 20.0) + " of age (in "
                + Units.describeSeconds(Math.max(0, at - engine.stateAgeTicks()) / 20.0) + ")";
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

    private static String changeText(Balancing b) {
        return "start " + Units.describeChance(b.start()) + ", +" + Units.describeChance(b.rise()) + " per hold, max "
                + Units.describeChance(b.max());
    }

    private static String destinations(WorldEngine engine) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<WorldState, Double> e : engine.currentBalancing().to().entrySet()) {
            parts.add(engine.displayName(e.getKey()) + " " + Units.describeChance(e.getValue()));
        }
        return parts.isEmpty() ? "nowhere" : String.join(", ", parts);
    }

    private static String stateIds() {
        return String.join(", ", WorldState.ids());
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
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("\\.?0+$", "");
    }
}
