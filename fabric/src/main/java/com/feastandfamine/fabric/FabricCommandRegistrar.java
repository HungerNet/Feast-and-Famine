package com.feastandfamine.fabric;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.state.WorldState;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Brigadier tree for {@code /feastandfamine} and {@code /faf}. Each branch is hidden from players
 * below its configured operator level, and {@link FafCommandHandler} checks again when it runs
 * (so a reload that raises a level applies immediately). All logic lives in the handler.
 *
 * <pre>
 * /faf [help]
 * /faf state [query]
 * /faf state set &lt;state&gt; [tier]
 * /faf state next [query] | set &lt;state&gt; | roll | clear
 * /faf settings [&lt;setting&gt; [true|false]]
 * /faf info | reload | debug [evaluate|webhook]
 * </pre>
 */
final class FabricCommandRegistrar {

    private FabricCommandRegistrar() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<FafCommandHandler.Context> context,
                         Runnable onSettingChanged, String name) {
        var root = Commands.literal(name).executes(ctx -> run(context, ctx.getSource(), "help"));
        root.then(Commands.literal("help").executes(ctx -> run(context, ctx.getSource(), "help")));

        var state = Commands.literal("state")
                .requires(src -> allowed(context, src, "state-query") || allowed(context, src, "state-set")
                        || allowed(context, src, "state-next"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "query"));
        state.then(Commands.literal("query").requires(src -> allowed(context, src, "state-query"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "query")));
        state.then(withState(Commands.literal("set").requires(src -> allowed(context, src, "state-set"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "set")), context, true, "state", "set"));

        var next = Commands.literal("next").requires(src -> allowed(context, src, "state-next"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "next", "query"));
        next.then(Commands.literal("query").executes(ctx -> run(context, ctx.getSource(), "state", "next", "query")));
        next.then(withState(Commands.literal("set").executes(ctx -> run(context, ctx.getSource(), "state", "next", "set")),
                context, false, "state", "next", "set"));
        next.then(Commands.literal("roll").executes(ctx -> run(context, ctx.getSource(), "state", "next", "roll")));
        next.then(Commands.literal("clear").executes(ctx -> run(context, ctx.getSource(), "state", "next", "clear")));
        state.then(next);
        root.then(state);

        SuggestionProvider<CommandSourceStack> settingKeys = (ctx, builder) -> SharedSuggestionProvider.suggest(settingKeys(), builder);
        root.then(Commands.literal("settings").requires(src -> allowed(context, src, "settings"))
                .executes(ctx -> run(context, ctx.getSource(), "settings"))
                .then(Commands.argument("setting", StringArgumentType.word()).suggests(settingKeys)
                        .executes(ctx -> run(context, ctx.getSource(), "settings", StringArgumentType.getString(ctx, "setting")))
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    int result = run(context, ctx.getSource(), "settings", StringArgumentType.getString(ctx, "setting"),
                                            Boolean.toString(BoolArgumentType.getBool(ctx, "value")));
                                    onSettingChanged.run();
                                    return result;
                                }))));

        root.then(Commands.literal("info").requires(src -> allowed(context, src, "info"))
                .executes(ctx -> run(context, ctx.getSource(), "info")));
        root.then(Commands.literal("reload").requires(src -> allowed(context, src, "reload"))
                .executes(ctx -> run(context, ctx.getSource(), "reload")));

        var debug = Commands.literal("debug").requires(src -> allowed(context, src, "debug"))
                .executes(ctx -> run(context, ctx.getSource(), "debug"));
        debug.then(Commands.literal("evaluate").executes(ctx -> run(context, ctx.getSource(), "debug", "evaluate")));
        debug.then(Commands.literal("webhook").executes(ctx -> run(context, ctx.getSource(), "debug", "webhook")));
        root.then(debug);

        dispatcher.register(root);
    }

    /**
     * Adds {@code <state>} (and, with {@code withTier}, {@code [tier]}) below a literal, running
     * the handler with {@code prefix}.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> withState(LiteralArgumentBuilder<CommandSourceStack> literal,
                                                                        Supplier<FafCommandHandler.Context> context,
                                                                        boolean withTier, String... prefix) {
        RequiredArgumentBuilder<CommandSourceStack, String> stateArg = Commands.argument("state", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(stateIds(), builder))
                .executes(ctx -> run(context, ctx.getSource(), args(prefix, StringArgumentType.getString(ctx, "state"))));
        if (withTier) {
            stateArg.then(Commands.argument("tier", StringArgumentType.word())
                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(tierRefs(context, ctx), builder))
                    .executes(ctx -> run(context, ctx.getSource(),
                            args(prefix, StringArgumentType.getString(ctx, "state"), StringArgumentType.getString(ctx, "tier")))));
        }
        return literal.then(stateArg);
    }

    private static String[] args(String[] prefix, String... more) {
        String[] out = new String[prefix.length + more.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(more, 0, out, prefix.length, more.length);
        return out;
    }

    private static boolean allowed(Supplier<FafCommandHandler.Context> context, CommandSourceStack source, String node) {
        FafCommandHandler.Context ctx = context.get();
        return ctx != null && FafCommandHandler.allowed(ctx.engine(), sender(source), node);
    }

    private static int run(Supplier<FafCommandHandler.Context> context, CommandSourceStack source, String... args) {
        FafCommandHandler.Context ctx = context.get();
        if (ctx == null) {
            source.sendFailure(Component.literal("Feast and Famine is not running"));
            return 0;
        }
        for (FafMessage message : FafCommandHandler.handle(ctx, sender(source), args)) {
            source.sendSuccess(() -> FabricMessages.render(message), false);
        }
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
                // Like HungerBridge: sources without an entity (console, RCON, command blocks) are the server.
                return source.getEntity() == null;
            }

            @Override
            public boolean hasPermissionLevel(int level) {
                return FabricCompat.hasPermissionLevel(source, level);
            }

            @Override
            public UUID playerId() {
                return source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
            }
        };
    }

    private static List<String> stateIds() {
        List<String> ids = new ArrayList<>();
        for (WorldState s : WorldState.values()) ids.add(s.id());
        return ids;
    }

    /** Tier ids of the state typed before the tier argument (Balance and Plenty; none for the rest). */
    private static List<String> tierRefs(Supplier<FafCommandHandler.Context> context, CommandContext<CommandSourceStack> ctx) {
        List<String> refs = new ArrayList<>();
        FafCommandHandler.Context c = context.get();
        if (c == null) return refs;
        Optional<WorldState> state = WorldState.parse(StringArgumentType.getString(ctx, "state"));
        if (state.isEmpty()) return refs;
        StateDefinition def = c.engine().config().state(state.get());
        for (Tier t : def.tiers()) refs.add(t.id());
        return refs;
    }

    private static List<String> settingKeys() {
        List<String> keys = new ArrayList<>();
        for (PlayerSetting s : PlayerSetting.values()) keys.add(s.key());
        return keys;
    }
}
