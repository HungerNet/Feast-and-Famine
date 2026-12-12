package com.feastandfamine.common.command;

import java.util.UUID;

/** Who runs a {@code /faf} command, as seen by {@link FafCommandHandler}. */
public interface CommandSender {

    /** Player name, or "Server" for the console. */
    String name();

    /** The server console (or another non-player source such as a command block or RCON). */
    boolean isConsole();

    /** Whether the sender has at least vanilla operator level {@code level} (1-4). */
    boolean hasPermissionLevel(int level);

    /** The player's UUID, or null when the sender is not a player. */
    default UUID playerId() {
        return null;
    }
}
