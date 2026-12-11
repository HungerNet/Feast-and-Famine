package com.feastandfamine.common;

/**
 * Feast and Famine's logging interface (HungerBridge's pattern): the Fabric mod uses
 * {@link FafLogger}; tests use lambdas or {@link #NOOP}.
 *
 * <p>{@link #debug} is for diagnostics that are only written when {@code debug: true} is set
 * in {@code settings.yaml}; the implementation decides whether to emit them.
 */
@FunctionalInterface
public interface Logger {

    /** Logger name of Feast and Famine's own messages. */
    String NAME = "FeastAndFamine";

    Logger NOOP = (level, message) -> {};

    void log(String level, String message);

    default void info(String message) { log("INFO", message); }

    default void warn(String message) { log("WARN", message); }

    default void error(String message) { log("ERROR", message); }

    default void debug(String message) { log("DEBUG", message); }
}
