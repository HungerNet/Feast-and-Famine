package com.feastandfamine.fabric;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.Transition;
import com.feastandfamine.common.engine.WorldStateEngine;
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
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Everything players see: transition announcements and join notifications (chat, title,
 * subtitle, actionbar, sound) and the state boss bar. All text and switches come from
 * states.yaml, per state. Runs on the server thread.
 */
final class PlayerDisplay implements EngineListener {

    private final MinecraftServer server;
    private final WorldStateEngine engine;
    private final Logger logger;
    private final Map<UUID, Long> pendingJoins = new LinkedHashMap<>();
    private final Set<String> warnedSounds = new HashSet<>();
    private ServerBossEvent bossbar;
    private long tick;

    PlayerDisplay(MinecraftServer server, WorldStateEngine engine, Logger logger) {
        this.server = server;
        this.engine = engine;
        this.logger = logger;
    }

    // --- engine events ------------------------------------------------------------------------

    @Override
    public void onTransition(Transition t) {
        FafConfig config = engine.config();
        FafConfig.Announcements a = config.announcements();
        FafConfig.Lines lines = config.state(t.to()).announcement();
        for (ServerPlayer player : players()) {
            Map<String, String> values = DisplayText.values(engine, t.to(), t.from(), name(player));
            show(player, lines, values, a.chat(), a.actionbar(), a.title(), a.subtitle(), a.sound(),
                    a.fadeInTicks(), a.stayTicks(), a.fadeOutTicks());
        }
        refreshBossbar();
    }

    @Override
    public void onConfigApplied() {
        warnedSounds.clear();
        refreshBossbar();
    }

    void onJoin(ServerPlayer player) {
        if (bossbar != null && bossbarVisible()) bossbar.addPlayer(player);
        FafConfig.Join join = engine.config().join();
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

    void close() {
        if (bossbar != null) bossbar.removeAllPlayers();
        bossbar = null;
        pendingJoins.clear();
    }

    // --- join -------------------------------------------------------------------------------------

    private void showJoin(ServerPlayer player) {
        FafConfig config = engine.config();
        FafConfig.Join j = config.join();
        if (!j.enabled()) return;
        WorldState state = engine.currentState();
        FafConfig.Announcements a = config.announcements();
        Map<String, String> values = DisplayText.values(engine, state, null, name(player));
        show(player, config.state(state).join(), values, j.chat(), j.actionbar(), j.title(), j.subtitle(), j.sound(),
                a.fadeInTicks(), a.stayTicks(), a.fadeOutTicks());
    }

    // --- rendering --------------------------------------------------------------------------------

    private void show(ServerPlayer player, FafConfig.Lines lines, Map<String, String> values,
                      boolean chat, boolean actionbar, boolean title, boolean subtitle, boolean sound,
                      int fadeIn, int stay, int fadeOut) {
        String chatText = chat ? DisplayText.format(lines.chat(), values) : "";
        String titleText = title ? DisplayText.format(lines.title(), values) : "";
        String subtitleText = subtitle ? DisplayText.format(lines.subtitle(), values) : "";
        String actionbarText = actionbar ? DisplayText.format(lines.actionbar(), values) : "";

        if (!chatText.isEmpty()) player.sendSystemMessage(Component.literal(chatText));
        if (!titleText.isEmpty() || !subtitleText.isEmpty()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
            if (!subtitleText.isEmpty()) player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitleText)));
            // The client only shows a subtitle together with a title packet.
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(titleText)));
        }
        if (!actionbarText.isEmpty()) player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(actionbarText)));
        if (sound && lines.sound().isSet()) playSound(player, lines.sound());
    }

    private void playSound(ServerPlayer player, FafConfig.Sound sound) {
        Holder<SoundEvent> holder = FabricCompat.sound(sound.id());
        if (holder == null) {
            if (warnedSounds.add(sound.id())) logger.warn("states.yaml: '" + sound.id() + "' is not a valid sound id");
            return;
        }
        player.connection.send(new ClientboundSoundPacket(holder, SoundSource.MASTER, player.getX(), player.getY(), player.getZ(),
                sound.volume(), sound.pitch(), player.getRandom().nextLong()));
    }

    // --- boss bar ---------------------------------------------------------------------------------

    private boolean bossbarVisible() {
        return engine.config().bossbarEnabled() && engine.currentSettings().bossbar().enabled();
    }

    /** Applies the current state's style and progress, and keeps the bar's players in sync with who is online. */
    private void refreshBossbar() {
        if (!bossbarVisible()) {
            if (bossbar != null) bossbar.removeAllPlayers();
            return;
        }
        FafConfig.StateSettings settings = engine.currentSettings();
        Component name = Component.literal(DisplayText.format(settings.bossbar().text(),
                DisplayText.values(engine, engine.currentState(), null, "")));
        BossEvent.BossBarColor color = BossEvent.BossBarColor.valueOf(settings.bossbar().color().toUpperCase(Locale.ROOT));
        BossEvent.BossBarOverlay overlay = BossEvent.BossBarOverlay.valueOf(settings.bossbar().overlay().toUpperCase(Locale.ROOT));
        if (bossbar == null) bossbar = FabricCompat.newBossEvent(name, color, overlay);
        bossbar.setName(name);
        bossbar.setColor(color);
        bossbar.setOverlay(overlay);
        bossbar.setProgress(engine.config().bossbarShowsRollTimer() ? engine.rollProgress() : 1f);

        List<ServerPlayer> online = players();
        Set<ServerPlayer> onlineSet = new HashSet<>(online);
        for (ServerPlayer shown : new ArrayList<>(bossbar.getPlayers())) {
            if (!onlineSet.contains(shown)) bossbar.removePlayer(shown);
        }
        for (ServerPlayer player : online) {
            if (!bossbar.getPlayers().contains(player)) bossbar.addPlayer(player);
        }
    }

    private List<ServerPlayer> players() {
        return new ArrayList<>(server.getPlayerList().getPlayers());
    }

    private static String name(ServerPlayer player) {
        return player.getName().getString();
    }
}
