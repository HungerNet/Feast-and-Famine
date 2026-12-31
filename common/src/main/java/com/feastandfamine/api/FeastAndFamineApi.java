package com.feastandfamine.api;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What Feast and Famine tells other mods and plugins on the same server. Only types of the JDK are
 * used, so that it can be called by reflection, without a dependency on Feast and Famine:
 *
 * <pre>
 * Class&lt;?&gt; api = Class.forName("com.feastandfamine.api.FeastAndFamineApi", true, loaderOfFeastAndFamine);
 * String json = (String) api.getMethod("snapshot").invoke(null);
 * </pre>
 *
 * Listeners may be added before the server has started and stay when it stops. They are called on
 * the server's thread (Folia: the global region), so they must return quickly.
 */
public final class FeastAndFamineApi {

    private static final List<Runnable> CHANGES = new CopyOnWriteArrayList<>();
    private static final List<Consumer<String>> EVENTS = new CopyOnWriteArrayList<>();
    private static volatile Supplier<String> source = () -> null;

    private FeastAndFamineApi() {}

    /**
     * The configuration in use and the state of the world as a JSON object ({@code format} 1), or null while
     * there is none: the server is starting, or its configuration has not been loaded. What players are not
     * told is not in it either: chances, where a change leads, and a Scourge that was only drawn. Any thread may ask.
     */
    public static String snapshot() {
        return source.get();
    }

    /** Calls {@code listener} when {@link #snapshot} has changed, other than by the time that passes. Run the result to stop. */
    public static Runnable onChange(Runnable listener) {
        CHANGES.add(listener);
        return () -> CHANGES.remove(listener);
    }

    /** Calls {@code listener} with each event, as JSON like a webhook's body (see the README). Run the result to stop. */
    public static Runnable onEvent(Consumer<String> listener) {
        EVENTS.add(listener);
        return () -> EVENTS.remove(listener);
    }

    /** For Feast and Famine itself: where snapshots come from, null when the server stops. */
    public static void provide(Supplier<String> snapshots) {
        source = snapshots == null ? () -> null : snapshots;
    }

    /** For Feast and Famine itself. A listener that fails is left out this time, and the world goes on. */
    public static void changed(Consumer<RuntimeException> failed) {
        for (Runnable listener : CHANGES) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                failed.accept(e);
            }
        }
    }

    /** For Feast and Famine itself: how many listeners got {@code json}. */
    public static int event(String json, Consumer<RuntimeException> failed) {
        int told = 0;
        for (Consumer<String> listener : EVENTS) {
            try {
                listener.accept(json);
                told++;
            } catch (RuntimeException e) {
                failed.accept(e);
            }
        }
        return told;
    }

    /** For Feast and Famine itself: whether events are worth building. */
    public static boolean heard() {
        return !EVENTS.isEmpty();
    }
}
