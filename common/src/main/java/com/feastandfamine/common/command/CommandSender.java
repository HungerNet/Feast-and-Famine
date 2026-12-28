package com.feastandfamine.common.command;

import java.util.UUID;

/** Who runs a {@code /faf} command, as seen by {@link FafCommandHandler}. */
public interface CommandSender {

    /** Player name, or "Server" for the console. */
    String name();

    /**
     * The server itself: the console or RCON. Not a command block, which also has no player but
     * only operator level 2.
     */
    boolean isConsole();

    /** Whether the sender has at least vanilla operator level {@code level} (1-4). */
    boolean hasPermissionLevel(int level);

    /**
     * Whether the sender may use the command node {@code node}, which {@code settings.yaml} sets
     * to operator level {@code level}. Platforms with their own permission system (Paper) override this.
     */
    default boolean hasPermission(String node, int level) {
        return level <= 0 || hasPermissionLevel(level);
    }

    /** An online player by name, or null. */
    default UUID findPlayer(String name) {
        return null;
    }

    /** The player's UUID, or null when the sender is not a player. */
    default UUID playerId() {
        return null;
    }
}
