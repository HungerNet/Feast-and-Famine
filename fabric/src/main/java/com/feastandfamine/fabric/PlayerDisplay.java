package com.feastandfamine.fabric;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.Sound;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.StateMessages;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.PhaseChange;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.persistence.PersistedState;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.common.state.WorldState;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Everything players see: arrivals, phase messages, transition warnings, join messages and the
 * state boss bar. Text comes from {@code messages/<state>.yaml}; the channels allowed come from
 * {@code settings.yaml display} and each player's own {@code /faf settings}. Server thread only.
 */
final class PlayerDisplay implements EngineListener {

    /** Which channels one message may use. */
    private record Channels(boolean chat, boolean actionbar, boolean titles, boolean sound) {
        static final Channels ALL = new Channels(true, true, true, true);
        static final Channels CHAT_ONLY = new Channels(true, false, false, false);
    }

    private final MinecraftServer server;
    private final WorldEngine engine;
    private final PlayerSettings players;
    private final Logger logger;
    private final Map<UUID, Long> pendingJoins = new LinkedHashMap<>();
    private final Set<String> warnedSounds = new HashSet<>();
    private ServerBossEvent bossbar;
    private long tick;

    PlayerDisplay(MinecraftServer server, WorldEngine engine, PlayerSettings players, Logger logger) {
        this.server = server;
        this.engine = engine;
        this.players = players;
        this.logger = logger;
    }

    // --- engine events ------------------------------------------------------------------------

    @Override
    public void onStateEntered(StateChange change) {
        if (change.arrival() != null) {
            broadcast(change.arrival(), change.from(), Channels.ALL);
        }
        refreshBossbar();
    }

    @Override
    public void onPhaseEntered(PhaseChange change) {
        if (change.message() != null) {
            // On arrival the state's own arrival message owns the title and actionbar; the first
            // phase adds its line to chat.
            broadcast(change.message(), previousState(), change.arrival() ? Channels.CHAT_ONLY : Channels.ALL);
        }
        refreshBossbar();
    }

    @Override
    public void onTransitionWarning(TransitionWarning warning) {
        if (warning.message() != null) broadcast(warning.message(), previousState(), Channels.ALL);
        refreshBossbar();
    }

    @Override
    public void onPendingCancelled(WorldState target, String actor) {
        refreshBossbar();
    }

    @Override
    public void onConfigApplied() {
        warnedSounds.clear();
        refreshBossbar();
    }

    void onJoin(ServerPlayer player) {
        refreshBossbar();
        Settings.Join join = engine.config().settings().join();
        if (join.enabled()) pendingJoins.put(player.getUUID(), tick + join.delayTicks());
    }

    void tick() {
        tick++;
        if (!pendingJoins.isEmpty()) {
            Iterator<Map.Entry<UUID, Long>> it = pendingJoins.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Long> due = it.next();
                if (due.getValue() > tick) continue;
                it.remove();
                ServerPlayer player = server.getPlayerList().getPlayer(due.getKey());
                if (player != null) showJoin(player);
            }
        }
        if (tick % 20 == 0) refreshBossbar();
    }

    /** Applies a changed {@code /faf settings} choice right away. */
    void onPlayerSettingChanged() {
        refreshBossbar();
    }

    void close() {
        if (bossbar != null) bossbar.removeAllPlayers();
        bossbar = null;
        pendingJoins.clear();
    }

    // --- join -------------------------------------------------------------------------------------

    private void showJoin(ServerPlayer player) {
        if (!engine.config().settings().join().enabled()) return;
        if (!players.effective(player.getUUID(), PlayerSetting.JOIN_MESSAGES)) return;
        MessageVariant join = engine.pickJoin();
        if (join == null) return;
        MessageVariant phase = engine.pickCurrentPhaseMessage();
        String phaseLine = phase == null ? null : !phase.chat().isEmpty() ? phase.chat() : phase.actionbar();
        Map<String, String> values = new HashMap<>(DisplayText.values(engine, previousState(), name(player)));
        if (phaseLine != null && !phaseLine.isEmpty()) values.put(DisplayText.PHASE_MESSAGE, phaseLine);
        show(player, join, values, Channels.ALL);
    }

    // --- rendering --------------------------------------------------------------------------------

    private void broadcast(MessageVariant message, WorldState previous, Channels channels) {
        for (ServerPlayer player : onlinePlayers()) {
            show(player, message, DisplayText.values(engine, previous, name(player)), channels);
        }
    }

    private void show(ServerPlayer player, MessageVariant message, Map<String, String> values, Channels channels) {
        Settings.Display d = engine.config().settings().display();
        boolean actionbarWanted = players.effective(player.getUUID(), PlayerSetting.ACTIONBAR);
        String chat = channels.chat() && d.chat() ? DisplayText.format(message.chat(), values) : "";
        String title = channels.titles() && d.titles() ? DisplayText.format(message.title(), values) : "";
        String subtitle = channels.titles() && d.titles() ? DisplayText.format(message.subtitle(), values) : "";
        String actionbar = channels.actionbar() && d.actionbar() && actionbarWanted ? DisplayText.format(message.actionbar(), values) : "";

        if (!chat.isEmpty()) player.sendSystemMessage(Component.literal(chat));
        if (!title.isEmpty() || !subtitle.isEmpty()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(d.fadeInTicks(), d.stayTicks(), d.fadeOutTicks()));
            if (!subtitle.isEmpty()) player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitle)));
            // The client only shows a subtitle together with a title packet.
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(title)));
        }
        if (!actionbar.isEmpty()) player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(actionbar)));
        if (channels.sound() && d.sounds() && message.sound().isSet()) playSound(player, message.sound());
    }

    private void playSound(ServerPlayer player, Sound sound) {
        Holder<SoundEvent> holder = FabricCompat.sound(sound.id());
        if (holder == null) {
            if (warnedSounds.add(sound.id())) logger.warn("messages: '" + sound.id() + "' is not a valid sound id; it is not played");
            return;
        }
        player.connection.send(new ClientboundSoundPacket(holder, SoundSource.MASTER, player.getX(), player.getY(), player.getZ(),
                sound.volume(), sound.pitch(), player.getRandom().nextLong()));
    }

    // --- boss bar ---------------------------------------------------------------------------------

    /** Applies the current state's style and progress, and keeps the bar's players in sync with who wants it. */
    private void refreshBossbar() {
        FafConfig config = engine.config();
        Settings.Bossbar settings = config.settings().bossbar();
        if (!settings.enabled() || !engine.isStarted()) {
            if (bossbar != null) bossbar.removeAllPlayers();
            return;
        }
        StateDefinition def = engine.currentDefinition();
        StateMessages messages = engine.currentMessages();
        boolean pending = engine.pending().isPresent();
        String template = pending && !messages.bossbarPending().isEmpty() ? messages.bossbarPending() : messages.bossbarText();
        Component name = Component.literal(DisplayText.format(template, DisplayText.values(engine, previousState(), "")));
        BossEvent.BossBarColor color = BossEvent.BossBarColor.valueOf(def.bossbarColor().toUpperCase(Locale.ROOT));
        BossEvent.BossBarOverlay overlay = BossEvent.BossBarOverlay.valueOf(def.bossbarOverlay().toUpperCase(Locale.ROOT));
        if (bossbar == null) bossbar = FabricCompat.newBossEvent(name, color, overlay);
        bossbar.setName(name);
        bossbar.setColor(color);
        bossbar.setOverlay(overlay);
        float progress = settings.showsPhase() ? (engine.currentPhaseIndex() + 1) / (float) def.phases().size() : 1f;
        bossbar.setProgress(Math.max(0f, Math.min(1f, progress)));

        Set<ServerPlayer> wanted = new HashSet<>();
        for (ServerPlayer player : onlinePlayers()) {
            if (players.effective(player.getUUID(), PlayerSetting.BOSSBAR)) wanted.add(player);
        }
        for (ServerPlayer shown : new ArrayList<>(bossbar.getPlayers())) {
            if (!wanted.contains(shown)) bossbar.removePlayer(shown);
        }
        for (ServerPlayer player : wanted) {
            if (!bossbar.getPlayers().contains(player)) bossbar.addPlayer(player);
        }
    }

    private WorldState previousState() {
        PersistedState s = engine.snapshot();
        return s == null ? null : s.previousState;
    }

    private List<ServerPlayer> onlinePlayers() {
        return new ArrayList<>(server.getPlayerList().getPlayers());
    }

    private static String name(ServerPlayer player) {
        return player.getName().getString();
    }
}
