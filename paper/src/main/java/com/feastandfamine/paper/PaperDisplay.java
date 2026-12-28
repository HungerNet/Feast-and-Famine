package com.feastandfamine.paper;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.Sound;
import com.feastandfamine.common.display.Announcement;
import com.feastandfamine.common.display.BossbarView;
import com.feastandfamine.common.display.WorldDisplay;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.player.PlayerSettings;
import com.feastandfamine.paper.scheduler.PlatformScheduler;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.InvalidKeyException;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shows {@link WorldDisplay}'s messages and boss bar through Adventure. Bookkeeping stays on the
 * engine's thread; everything that touches a player runs on the thread that owns them.
 */
final class PaperDisplay extends WorldDisplay<Player> {

    /**
     * One player's boss bar and what it shows. Every player has their own {@link BossBar}, so on
     * Folia a bar is only ever touched by its player's region.
     */
    private record Shown(Player player, BossBar bar, BossbarView view) {}

    private final PlatformScheduler scheduler;
    private final Logger logger;
    private final Map<String, Map<UUID, Shown>> allBars = new HashMap<>();
    private final Set<String> warnedSounds = new HashSet<>();

    PaperDisplay(PlatformScheduler scheduler, WorldEngine engine, PlayerSettings players, Logger logger) {
        super(engine, players);
        this.scheduler = scheduler;
        this.logger = logger;
    }

    @Override
    protected Collection<? extends Player> onlinePlayers() {
        return List.copyOf(Bukkit.getOnlinePlayers());
    }

    @Override
    protected UUID id(Player player) {
        return player.getUniqueId();
    }

    @Override
    protected String name(Player player) {
        return player.getName();
    }

    @Override
    protected void configApplied() {
        warnedSounds.clear();
    }

    @Override
    protected void send(Player player, Announcement a, Settings.Display display) {
        Key sound = soundKey(a.sound());
        scheduler.runFor(player, () -> {
            if (!a.chat().isEmpty()) player.sendMessage(PaperMessages.text(a.chat()));
            if (a.hasTitle()) {
                player.showTitle(Title.title(PaperMessages.text(a.title()), PaperMessages.text(a.subtitle()),
                        Title.Times.times(ticks(display.fadeInTicks()), ticks(display.stayTicks()), ticks(display.fadeOutTicks()))));
            }
            if (!a.actionbar().isEmpty()) player.sendActionBar(PaperMessages.text(a.actionbar()));
            if (sound != null) {
                player.playSound(net.kyori.adventure.sound.Sound.sound(sound, net.kyori.adventure.sound.Sound.Source.MASTER,
                        a.sound().volume(), a.sound().pitch()));
            }
        });
    }

    private Key soundKey(Sound sound) {
        if (!sound.isSet()) return null;
        try {
            return Key.key(sound.id());
        } catch (InvalidKeyException e) {
            if (warnedSounds.add(sound.id())) logger.warn("states: '" + sound.id() + "' is not a valid sound id; it is not played");
            return null;
        }
    }

    private static Duration ticks(int ticks) {
        return Duration.ofMillis(ticks * 50L);
    }

    // --- boss bar ---------------------------------------------------------------------------------

    @Override
    protected void showBossbar(String key, BossbarView view, List<Player> viewers) {
        Map<UUID, Shown> bars = allBars.computeIfAbsent(key, k -> new HashMap<>());
        Set<UUID> wanted = new HashSet<>();
        for (Player player : viewers) {
            wanted.add(player.getUniqueId());
            Shown shown = bars.get(player.getUniqueId());
            if (shown == null || shown.player() != player) { // new, or the same person after a reconnect
                BossBar bar = BossBar.bossBar(PaperMessages.text(view.title()), view.progress(), color(view), overlay(view));
                bars.put(player.getUniqueId(), new Shown(player, bar, view));
                scheduler.runFor(player, () -> player.showBossBar(bar));
            } else if (!shown.view().equals(view)) {
                bars.put(player.getUniqueId(), new Shown(player, shown.bar(), view));
                scheduler.runFor(player, () -> {
                    shown.bar().name(PaperMessages.text(view.title()));
                    shown.bar().progress(view.progress());
                    shown.bar().color(color(view));
                    shown.bar().overlay(overlay(view));
                });
            }
        }
        for (UUID id : new ArrayList<>(bars.keySet())) {
            if (!wanted.contains(id)) hide(bars.remove(id));
        }
    }

    @Override
    protected void hideBossbar(String key) {
        Map<UUID, Shown> bars = allBars.remove(key);
        if (bars != null) bars.values().forEach(this::hide);
    }

    private void hide(Shown shown) {
        if (shown.player().isOnline()) scheduler.runFor(shown.player(), () -> shown.player().hideBossBar(shown.bar()));
    }

    private static BossBar.Color color(BossbarView view) {
        return BossBar.Color.valueOf(view.color().toUpperCase(Locale.ROOT));
    }

    private static BossBar.Overlay overlay(BossbarView view) {
        return BossBar.Overlay.valueOf(view.overlay().toUpperCase(Locale.ROOT));
    }
}
