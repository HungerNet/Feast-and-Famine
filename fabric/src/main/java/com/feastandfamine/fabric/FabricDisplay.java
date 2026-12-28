package com.feastandfamine.fabric;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.Sound;
import com.feastandfamine.common.display.Announcement;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.player.PlayerSettings;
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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shows {@link WorldDisplay}'s messages and boss bars with vanilla packets. Server thread only. */
final class FabricDisplay extends WorldDisplay<ServerPlayer> {

    private final MinecraftServer server;
    private final Logger logger;
    private final Set<String> warnedSounds = new HashSet<>();
    private final Map<String, ServerBossEvent> bossbars = new HashMap<>();

    FabricDisplay(MinecraftServer server, WorldEngine engine, PlayerSettings players, Logger logger) {
        super(engine, players);
        this.server = server;
        this.logger = logger;
    }

    @Override
    protected Collection<ServerPlayer> onlinePlayers() {
        return new ArrayList<>(server.getPlayerList().getPlayers());
    }

    @Override
    protected UUID id(ServerPlayer player) {
        return player.getUUID();
    }

    @Override
    protected String name(ServerPlayer player) {
        return player.getName().getString();
    }

    @Override
    protected void configApplied() {
        warnedSounds.clear();
    }

    @Override
    protected void send(ServerPlayer player, Announcement a, Settings.Display display) {
        if (!a.chat().isEmpty()) player.sendSystemMessage(Component.literal(a.chat()));
        if (a.hasTitle()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(display.fadeInTicks(), display.stayTicks(), display.fadeOutTicks()));
            // Always sent, so a title without a subtitle does not show the previous one.
            player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(a.subtitle())));
            // The client only shows a subtitle together with a title packet.
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(a.title())));
        }
        if (!a.actionbar().isEmpty()) player.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(a.actionbar())));
        if (a.sound().isSet()) playSound(player, a.sound());
    }

    private void playSound(ServerPlayer player, Sound sound) {
        Holder<SoundEvent> holder = FabricCompat.sound(sound.id());
        if (holder == null) {
            if (warnedSounds.add(sound.id())) logger.warn("states: '" + sound.id() + "' is not a valid sound id; it is not played");
            return;
        }
        player.connection.send(new ClientboundSoundPacket(holder, SoundSource.MASTER, player.getX(), player.getY(), player.getZ(),
                sound.volume(), sound.pitch(), player.getRandom().nextLong()));
    }

    // --- boss bar ---------------------------------------------------------------------------------

    /** {@link ServerBossEvent} itself only sends what changed. */
    @Override
    protected void showBossbar(String key, BossbarView view, List<ServerPlayer> viewers) {
        Component name = Component.literal(view.title());
        BossEvent.BossBarColor color = BossEvent.BossBarColor.valueOf(view.color().toUpperCase(Locale.ROOT));
        BossEvent.BossBarOverlay overlay = BossEvent.BossBarOverlay.valueOf(view.overlay().toUpperCase(Locale.ROOT));
        ServerBossEvent bossbar = bossbars.computeIfAbsent(key, k -> FabricCompat.newBossEvent(name, color, overlay));
        bossbar.setName(name);
        bossbar.setColor(color);
        bossbar.setOverlay(overlay);
        bossbar.setProgress(view.progress());

        Set<ServerPlayer> wanted = new HashSet<>(viewers);
        for (ServerPlayer shown : new ArrayList<>(bossbar.getPlayers())) {
            if (!wanted.contains(shown)) bossbar.removePlayer(shown);
        }
        for (ServerPlayer player : wanted) {
            if (!bossbar.getPlayers().contains(player)) bossbar.addPlayer(player);
        }
    }

    @Override
    protected void hideBossbar(String key) {
        ServerBossEvent bossbar = bossbars.remove(key);
        if (bossbar != null) bossbar.removeAllPlayers();
    }
}
