package com.feastandfamine.common;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;

import java.util.function.BooleanSupplier;

/**
 * The {@link Logger} used by the mod. Writes through Log4j (provided by Minecraft) as logger
 * {@value Logger#NAME}. The vanilla/Fabric console layout has no logger column, so like
 * HungerBridge's {@code BridgeLogger(true)} the name is embedded as {@code [FeastAndFamine] msg}.
 *
 * <p>Debug lines are written at INFO, and only while {@code debugEnabled} reports true (so
 * they are visible without changing Log4j configuration, as HungerBridge does with its custom level).
 */
public final class FafLogger implements Logger {

    private final org.apache.logging.log4j.Logger target = LogManager.getLogger(NAME);
    private final BooleanSupplier debugEnabled;

    public FafLogger(BooleanSupplier debugEnabled) {
        this.debugEnabled = debugEnabled;
    }

    @Override
    public void log(String level, String message) {
        String text = "[" + NAME + "] " + message;
        switch (level) {
            case "DEBUG" -> {
                if (debugEnabled.getAsBoolean()) target.log(Level.INFO, "[" + NAME + "/debug] " + message);
            }
            case "WARN" -> target.log(Level.WARN, text);
            case "ERROR" -> target.log(Level.ERROR, text);
            default -> target.log(Level.INFO, text);
        }
    }
}
