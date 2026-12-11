package com.feastandfamine.fabric;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.state.WorldState;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Brigadier tree for {@code /feastandfamine} and {@code /faf}. Each branch is hidden from players
 * below its configured operator level, and {@link FafCommandHandler} checks again when it runs
 * (so a reload that raises a level applies immediately). All logic lives in the handler.
 */
final class FabricCommandRegistrar {

    private FabricCommandRegistrar() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<FafCommandHandler.Context> context, String name) {
        var root = Commands.literal(name).executes(ctx -> run(context, ctx.getSource(), "help"));
        root.then(Commands.literal("help").executes(ctx -> run(context, ctx.getSource(), "help")));

        var state = Commands.literal("state")
            .requires(src -> allowed(context, src, "state") || allowed(context, src, "state-set")
                || allowed(context, src, "state-advance") || allowed(context, src, "state-roll"))
                .executes(ctx -> run(context, ctx.getSource(), "state"));
        state.then(Commands.literal("set")
                .requires(src -> allowed(context, src, "state-set"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "set"))
                .then(Commands.argument("state", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(stateIds(context), builder))
                        .executes(ctx -> run(context, ctx.getSource(), "state", "set", StringArgumentType.getString(ctx, "state")))));
        state.then(Commands.literal("advance")
                .requires(src -> allowed(context, src, "state-advance"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "advance")));
            state.then(Commands.literal("roll")
                .requires(src -> allowed(context, src, "state-roll"))
                .executes(ctx -> run(context, ctx.getSource(), "state", "roll")));
        root.then(state);

        root.then(Commands.literal("info").requires(src -> allowed(context, src, "info"))
                .executes(ctx -> run(context, ctx.getSource(), "info")));
        root.then(Commands.literal("reload").requires(src -> allowed(context, src, "reload"))
                .executes(ctx -> run(context, ctx.getSource(), "reload")));

        var debug = Commands.literal("debug").requires(src -> allowed(context, src, "debug"))
                .executes(ctx -> run(context, ctx.getSource(), "debug"));
        debug.then(Commands.literal("roll").executes(ctx -> run(context, ctx.getSource(), "debug", "roll")));
        debug.then(Commands.literal("webhook").executes(ctx -> run(context, ctx.getSource(), "debug", "webhook")));
        root.then(debug);

        dispatcher.register(root);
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
        };
    }

    private static List<String> stateIds(Supplier<FafCommandHandler.Context> context) {
        List<String> ids = new ArrayList<>();
        FafCommandHandler.Context current = context.get();
        if (current != null) for (WorldState s : current.engine().activeStates()) ids.add(s.id());
        return ids;
    }
}
