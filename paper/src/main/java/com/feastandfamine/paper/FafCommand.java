package com.feastandfamine.paper;

import com.feastandfamine.common.command.CommandSender;
import com.feastandfamine.common.command.FafCommandHandler;
import com.feastandfamine.common.message.FafMessage;
import com.feastandfamine.common.runtime.FafRuntime;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.CommandMinecart;

import java.util.List;
import java.util.UUID;

/**
 * {@code /feastandfamine} ({@code /faf}). All behaviour lives in {@link FafCommandHandler}. On
 * Folia a player's command runs on their region, so it is handed to the global region, which owns
 * the world state.
 */
final class FafCommand implements TabExecutor {

    /** Vanilla's operator level of command blocks. */
    private static final int COMMAND_BLOCK_LEVEL = 2;

    private final FafRuntime runtime;
    private final PlatformScheduler scheduler;

    FafCommand(FafRuntime runtime, PlatformScheduler scheduler) {
        this.runtime = runtime;
        this.scheduler = scheduler;
    }

    @Override
    public boolean onCommand(org.bukkit.command.CommandSender sender, Command command, String label, String[] args) {
        scheduler.runGlobal(() -> {
            for (FafMessage message : FafCommandHandler.handle(runtime.commandContext(), sender(sender), args)) {
                sender.sendMessage(PaperMessages.render(message));
            }
            if (args.length >= 3 && args[0].equalsIgnoreCase("settings")) runtime.playerSettingChanged();
        });
        return true;
    }

    @Override
    public List<String> onTabComplete(org.bukkit.command.CommandSender sender, Command command, String label, String[] args) {
        return FafCommandHandler.complete(runtime.commandContext(), sender(sender), args);
    }

    static CommandSender sender(org.bukkit.command.CommandSender sender) {
        boolean console = sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender;
        return new CommandSender() {
            @Override
            public String name() {
                return console ? "Server" : sender.getName();
            }

            @Override
            public boolean isConsole() {
                return console;
            }

            @Override
            public boolean hasPermissionLevel(int level) {
                // Bukkit does not expose vanilla operator levels: a player is an operator or not.
                if (sender instanceof BlockCommandSender || sender instanceof CommandMinecart) return level <= COMMAND_BLOCK_LEVEL;
                return sender.isOp();
            }

            @Override
            public boolean hasPermission(String node, int level) {
                if (level <= 0) return true;
                if (sender instanceof BlockCommandSender || sender instanceof CommandMinecart) return hasPermissionLevel(level);
                return sender.hasPermission("feastandfamine." + node);
            }

            @Override
            public UUID findPlayer(String name) {
                Player player = Bukkit.getPlayerExact(name);
                return player == null ? null : player.getUniqueId();
            }

            @Override
            public UUID playerId() {
                return sender instanceof Player player ? player.getUniqueId() : null;
            }
        };
    }
}
