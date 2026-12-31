package com.feastandfamine.fabric;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.config.ConfigLoader;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.runtime.FafRuntime;
import com.feastandfamine.common.state.WorldState;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Brigadier tree for {@code /feastandfamine} and {@code /faf}. Each branch is hidden from players
 * below its operator level in {@code settings.yaml} (looked up each time, so a reload applies),
 * and {@link FafCommandHandler} checks again when it runs. All logic lives in the handler.
 *
 * <pre>
 * /faf [help]
 * /faf state [query]
 * /faf state set &lt;state&gt; [tier]
 * /faf state next [query] | set &lt;state&gt; | roll | clear
 * /faf settings [&lt;setting&gt; [true|false]]
 * /faf bounties [claim]
 * /faf scourge [query] | set &lt;scourge|none&gt; | roll | spawn|weapon &lt;scourge&gt; [player]
 * /faf surge [query|start|stop]
 * /faf info | reload | balance [check] | debug [evaluate|webhook|hardship]
 * /faf config [edit &lt;file&gt;]
 * </pre>
 */
final class FabricCommandRegistrar {

    /** The console and {@code function-permission-level: 4}; command blocks have level 2. */
    private static final int OWNER_LEVEL = 4;

    /** For the time before the server has started (data pack functions are checked then). */
    private static final FafConfig DEFAULTS = ConfigLoader.defaults();

    private FabricCommandRegistrar() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<FafRuntime> runtime, String name) {
        var root = literal(name, runtime, "help");
        root.then(literal("help", runtime, "help"));

        IntSupplier query = level(runtime, "state-query");
        IntSupplier set = level(runtime, "state-set");
        IntSupplier next = level(runtime, "state-next");
        IntSupplier any = () -> Math.min(query.getAsInt(), Math.min(set.getAsInt(), next.getAsInt()));
        root.then(FabricCompat.require(literal("state", runtime, "state", "query"), any)
                .then(FabricCompat.require(literal("query", runtime, "state", "query"), query))
                .then(FabricCompat.require(withState(literal("set", runtime, "state", "set"), runtime, true, "state", "set"), set))
                .then(FabricCompat.require(literal("next", runtime, "state", "next", "query"), next)
                        .then(literal("query", runtime, "state", "next", "query"))
                        .then(withState(literal("set", runtime, "state", "next", "set"), runtime, false, "state", "next", "set"))
                        .then(literal("roll", runtime, "state", "next", "roll"))
                        .then(literal("clear", runtime, "state", "next", "clear"))));

        root.then(FabricCompat.require(literal("settings", runtime, "settings"), level(runtime, "settings"))
                .then(Commands.argument("setting", FabricCompat.wordArgument())
                        .suggests(FabricCompat.suggestions(ctx -> PlayerSetting.keys()))
                        .executes(ctx -> run(runtime, ctx.getSource(), "settings", FabricCompat.getWord(ctx, "setting")))
                        .then(Commands.argument("value", FabricCompat.wordArgument())
                                .suggests(FabricCompat.suggestions(ctx -> List.of("true", "false")))
                                .executes(ctx -> run(runtime, ctx.getSource(), "settings",
                                        FabricCompat.getWord(ctx, "setting"), FabricCompat.getWord(ctx, "value"))))));

        root.then(FabricCompat.require(literal("bounties", runtime, "bounties"), level(runtime, "bounties"))
                .then(literal("claim", runtime, "bounties", "claim")));
        var champion = FabricCompat.require(literal("scourge", runtime, "scourge", "query"), level(runtime, "scourge"));
        for (String command : FafCommandHandler.CHAMPION_COMMANDS) {
            var branch = literal(command, runtime, "scourge", command);
            champion.then(switch (command) {
                case "set" -> branch.then(championId(runtime, command));
                case "spawn", "weapon" -> branch.then(championId(runtime, command)
                        .then(Commands.argument("player", FabricCompat.wordArgument())
                                .suggests(FabricCompat.suggestions(ctx -> playerNames(ctx)))
                                .executes(ctx -> run(runtime, ctx.getSource(), "scourge", command,
                                        FabricCompat.getWord(ctx, "scourge"), FabricCompat.getWord(ctx, "player")))));
                default -> branch;
            });
        }
        root.then(champion);
        var surge = FabricCompat.require(literal("surge", runtime, "surge", "query"), level(runtime, "surge"));
        for (String command : FafCommandHandler.SURGE_COMMANDS) surge.then(literal(command, runtime, "surge", command));
        root.then(surge);

        root.then(FabricCompat.require(literal("info", runtime, "info"), level(runtime, "info")));
        root.then(FabricCompat.require(literal("reload", runtime, "reload"), level(runtime, "reload")));
        root.then(FabricCompat.require(literal("balance", runtime, "balance"), level(runtime, "debug"))
                .then(literal("check", runtime, "balance", "check")));
        root.then(FabricCompat.require(literal("debug", runtime, "debug"), level(runtime, "debug"))
                .then(literal("evaluate", runtime, "debug", "evaluate"))
                .then(literal("webhook", runtime, "debug", "webhook"))
                .then(literal("hardship", runtime, "debug", "hardship")));

        root.then(FabricCompat.require(literal("config", runtime, "config"), level(runtime, "reload"))
                .then(literal("edit", runtime, "config", "edit")
                        .then(Commands.argument("file", FabricCompat.lineArgument())
                                .suggests(FabricCompat.suggestions(ctx -> {
                                    FafRuntime faf = runtime.get();
                                    return faf == null ? List.of() : FafCommandHandler.editable(faf.commandContext());
                                }))
                                .executes(ctx -> run(runtime, ctx.getSource(), "config", "edit",
                                        FabricCompat.getWord(ctx, "file"))))));

        dispatcher.register(root);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> championId(Supplier<FafRuntime> runtime, String command) {
        return Commands.argument("scourge", FabricCompat.wordArgument())
                .suggests(FabricCompat.suggestions(ctx -> {
                    FafRuntime faf = runtime.get();
                    return faf == null ? List.of() : FafCommandHandler.championIds(faf.commandContext(), command);
                }))
                .executes(ctx -> run(runtime, ctx.getSource(), "scourge", command, FabricCompat.getWord(ctx, "scourge")));
    }

    private static List<String> playerNames(CommandContext<?> ctx) {
        return ctx.getSource() instanceof CommandSourceStack source ? List.of(source.getServer().getPlayerNames()) : List.of();
    }

    /** The operator level {@code settings.yaml} asks for {@code node}, now. */
    private static IntSupplier level(Supplier<FafRuntime> runtime, String node) {
        return () -> {
            FafRuntime faf = runtime.get();
            return (faf == null ? DEFAULTS : faf.engine().config()).settings().permissionLevel(node);
        };
    }

    /** A literal that runs the handler with {@code args}. */
    private static LiteralArgumentBuilder<CommandSourceStack> literal(String name, Supplier<FafRuntime> runtime, String... args) {
        return Commands.literal(name).executes(ctx -> run(runtime, ctx.getSource(), args));
    }

    /**
     * Adds {@code <state>} (and, with {@code withTier}, {@code [tier]}) below a literal, running
     * the handler with {@code prefix}.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> withState(LiteralArgumentBuilder<CommandSourceStack> literal,
                                                                        Supplier<FafRuntime> runtime,
                                                                        boolean withTier, String... prefix) {
        var state = Commands.argument("state", FabricCompat.wordArgument())
                .suggests(FabricCompat.suggestions(ctx -> WorldState.ids()))
                .executes(ctx -> run(runtime, ctx.getSource(), args(prefix, FabricCompat.getWord(ctx, "state"))));
        if (withTier) {
            state.then(Commands.argument("tier", FabricCompat.wordArgument())
                    .suggests(FabricCompat.suggestions(ctx -> FafCommandHandler.tierIds(FabricCompat.getWord(ctx, "state"))))
                    .executes(ctx -> run(runtime, ctx.getSource(),
                            args(prefix, FabricCompat.getWord(ctx, "state"), FabricCompat.getWord(ctx, "tier")))));
        }
        return literal.then(state);
    }

    private static String[] args(String[] prefix, String... more) {
        String[] out = new String[prefix.length + more.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(more, 0, out, prefix.length, more.length);
        return out;
    }

    private static int run(Supplier<FafRuntime> runtime, CommandSourceStack source, String... args) {
        FafRuntime faf = runtime.get();
        if (faf == null) {
            source.sendFailure(Component.literal("Feast and Famine is not running"));
            return 0;
        }
        for (FafMessage message : FafCommandHandler.handle(faf.commandContext(), sender(source), args)) {
            // Not sendSuccess: the sendCommandFeedback game rule would hide the answer from players.
            source.sendSystemMessage(FabricMessages.render(message));
        }
        if (args.length >= 3 && args[0].equals("settings")) faf.playerSettingChanged();
        return 1;
    }

    static CommandSender sender(CommandSourceStack source) {
        return new CommandSender() {
            @Override
            public String name() {
                return source.getTextName();
            }

            @Override
            public boolean isConsole() {
                // Command blocks and functions have no entity either, but not the console's permissions.
                return source.getEntity() == null && hasPermissionLevel(OWNER_LEVEL);
            }

            @Override
            public boolean hasPermissionLevel(int level) {
                return FabricCompat.hasPermissionLevel(source, level);
            }

            @Override
            public UUID findPlayer(String name) {
                ServerPlayer player = source.getServer().getPlayerList().getPlayerByName(name);
                return player == null ? null : player.getUUID();
            }

            @Override
            public UUID playerId() {
                return source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
            }
        };
    }
}
