package com.feastandfamine.common;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;

import java.util.function.BooleanSupplier;

/**
 * The {@link Logger} used on every loader. Writes through Log4j (provided by the server) as logger
 * {@value Logger#NAME}. The vanilla/Fabric console layout has no logger column, so with
 * {@code embedLoggerName} the name is written into the message as {@code [FeastAndFamine] msg};
 * Paper's layout prints it itself (same as HungerBridge's {@code BridgeLogger}).
 *
 * <p>Debug lines are written at INFO, and only while {@code debugEnabled} reports true (so
 * they are visible without changing Log4j configuration, as HungerBridge does with its custom level).
 */
public final class FafLogger implements Logger {

    private final org.apache.logging.log4j.Logger target = LogManager.getLogger(NAME);
    private final String prefix;
    private final BooleanSupplier debugEnabled;

    public FafLogger(boolean embedLoggerName, BooleanSupplier debugEnabled) {
        this.prefix = embedLoggerName ? "[" + NAME + "] " : "";
        this.debugEnabled = debugEnabled;
    }

    @Override
    public void log(String level, String message) {
        String text = prefix + message;
        switch (level) {
            case "DEBUG" -> {
                if (debugEnabled.getAsBoolean()) target.log(Level.INFO, prefix + "[debug] " + message);
            }
            case "WARN" -> target.log(Level.WARN, text);
            case "ERROR" -> target.log(Level.ERROR, text);
            default -> target.log(Level.INFO, text);
        }
    }
}
