package com.feastandfamine.common.display;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Everything players see, on every loader: arrivals, tier messages (Balance and Plenty aging),
 * transition warnings, join messages and the state boss bar. Text comes from
 * {@code advanced/states/<state>.yaml}; the channels allowed come from {@code settings.yaml display} and
 * each player's own {@code /faf settings}. A platform only delivers the result.
 *
 * <p>Runs on the engine's thread. On Folia the platform hands each delivery to the player's region.
 *
 * @param <P> the platform's player type
 */
public abstract class WorldDisplay<P> implements EngineListener {

    private final WorldEngine engine;
    private final PlayerSettings players;
    private final Map<UUID, Long> pendingJoins = new LinkedHashMap<>();
    private long tick;
    private Supplier<Map<String, Bar>> extraBars = Map::of;
    private Set<String> shownBars = Set.of();

    /**
     * One more boss bar.
     *
     * @param viewers  who sees it; null: everyone
     * @param optional players can turn it off with {@code /faf settings bossbar}
     */
    public record Bar(BossbarView view, Set<UUID> viewers, boolean optional) {}

    private static final String STATE_BAR = "state";

    protected WorldDisplay(WorldEngine engine, PlayerSettings players) {
        this.engine = engine;
        this.players = players;
    }

    // --- platform -------------------------------------------------------------------------------

    protected abstract Collection<? extends P> onlinePlayers();
    protected abstract UUID id(P player);
    protected abstract String name(P player);
    /** Shows {@code announcement} (never empty) to one player. */
    protected abstract void send(P player, Announcement announcement, Settings.Display display);
    /**
     * Makes the boss bar {@code key} look like {@code view} for exactly {@code viewers}, and removes it from
     * everyone else. Called every second and on every change, so it must only send differences.
     */
    protected abstract void showBossbar(String key, BossbarView view, List<P> viewers);
    protected abstract void hideBossbar(String key);
    /** The configuration changed: forget warnings already logged. */
    protected void configApplied() {}

    // --- engine events --------------------------------------------------------------------------

    @Override
    public final void onStateEntered(StateChange change) {
        if (change.arrival() != null) broadcast(change.arrival(), change.from(), Announcement.Channels.ALL);
        // The arrival owns the title and actionbar; tier_1's line only adds to chat.
        if (change.tierMessage() != null) broadcast(change.tierMessage(), change.from(), Announcement.Channels.CHAT_ONLY);
        refreshBossbar();
    }

    @Override
    public final void onTierChanged(TierChange change) {
        if (change.message() != null) broadcast(change.message(), previousState(), Announcement.Channels.ALL);
        refreshBossbar();
    }

    @Override
    public final void onTransitionWarning(TransitionWarning warning) {
        if (warning.message() != null) broadcast(warning.message(), previousState(), Announcement.Channels.ALL);
        refreshBossbar();
    }

    @Override
    public final void onPendingCancelled(WorldState target, String actor) {
        refreshBossbar();
    }

    @Override
    public final void onConfigApplied() {
        configApplied();
        refreshBossbar();
    }

    // --- lifecycle ------------------------------------------------------------------------------

    /** A player joined: greet them after {@code join.delay-ticks}. */
    public final void joined(UUID player) {
        refreshBossbar();
        Settings.Join join = engine.config().settings().join();
        if (join.enabled()) pendingJoins.put(player, tick + join.delayTicks());
    }

    public final void tick() {
        tick++;
        if (!pendingJoins.isEmpty()) greet();
        if (tick % 20 == 0) refreshBossbar();
        if (tick % 10 == 0) refreshExtraBars();
    }

    /** Applies a changed {@code /faf settings} choice right away. */
    public final void playerSettingChanged() {
        refreshBossbar();
    }

    public final void close() {
        hideBossbar(STATE_BAR);
        shownBars.forEach(this::hideBossbar);
        pendingJoins.clear();
    }

    // --- rendering ------------------------------------------------------------------------------

    private void greet() {
        List<UUID> due = new ArrayList<>();
        for (Iterator<Map.Entry<UUID, Long>> it = pendingJoins.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Long> join = it.next();
            if (join.getValue() > tick) continue;
            it.remove();
            due.add(join.getKey());
        }
        if (due.isEmpty() || !engine.config().settings().join().enabled()) return;
        for (P player : onlinePlayers()) {
            UUID id = id(player);
            if (!due.contains(id) || !players.effective(id, PlayerSetting.JOIN_MESSAGES)) continue;
            MessageVariant join = engine.pickJoin();
            if (join != null) show(player, join, previousState(), Announcement.Channels.ALL);
        }
    }

    /** Boss bars besides the state's, by key; asked twice a second. */
    public final void extraBars(Supplier<Map<String, Bar>> bars) {
        extraBars = bars;
    }

    private void refreshExtraBars() {
        Map<String, Bar> now = Map.copyOf(extraBars.get());
        for (String key : shownBars) if (!now.containsKey(key)) hideBossbar(key);
        now.forEach((key, bar) -> {
            List<P> viewers = new ArrayList<>();
            for (P player : onlinePlayers()) {
                UUID id = id(player);
                if ((bar.viewers() == null || bar.viewers().contains(id)) && (!bar.optional() || players.effective(id, PlayerSetting.BOSSBAR))) viewers.add(player);
            }
            showBossbar(key, bar.view(), viewers);
        });
        shownBars = now.keySet();
    }

    /**
     * Tells players about something that is not a change of the state.
     *
     * @param extra placeholders in addition to the usual ones
     * @param to    who is told; null: everyone
     */
    public final void announce(MessageVariant message, Map<String, String> extra, Set<UUID> to) {
        if (message == null) return;
        Settings.Display display = engine.config().settings().display();
        for (P player : onlinePlayers()) {
            if (to != null && !to.contains(id(player))) continue;
            Map<String, String> values = DisplayText.values(engine, previousState(), name(player));
            values.putAll(extra);
            Announcement a = Announcement.of(message, values, Announcement.Channels.ALL, display, players.effective(id(player), PlayerSetting.ACTIONBAR));
            if (!a.isEmpty()) send(player, a, display);
        }
    }

    private void broadcast(MessageVariant message, WorldState previous, Announcement.Channels channels) {
        for (P player : onlinePlayers()) show(player, message, previous, channels);
    }

    private void show(P player, MessageVariant message, WorldState previous, Announcement.Channels channels) {
        Settings.Display display = engine.config().settings().display();
        Announcement announcement = Announcement.of(message, DisplayText.values(engine, previous, name(player)), channels,
                display, players.effective(id(player), PlayerSetting.ACTIONBAR));
        if (!announcement.isEmpty()) send(player, announcement, display);
    }

    private void refreshBossbar() {
        if (!engine.config().settings().bossbar().enabled() || !engine.isStarted()) {
            hideBossbar(STATE_BAR);
            return;
        }
        List<P> viewers = new ArrayList<>();
        for (P player : onlinePlayers()) {
            if (players.effective(id(player), PlayerSetting.BOSSBAR)) viewers.add(player);
        }
        showBossbar(STATE_BAR, BossbarView.of(engine, previousState()), viewers);
    }

    private WorldState previousState() {
        PersistedState s = engine.snapshot();
        return s == null ? null : s.previousState;
    }
}
