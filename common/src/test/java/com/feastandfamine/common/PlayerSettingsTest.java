package com.feastandfamine.common;

import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.player.PlayerSetting;
import com.feastandfamine.common.player.PlayerSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PlayerSettingsTest {

    static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void onlyExplicitChoicesAreStoredSoDefaultsStillApply(@TempDir Path dir) throws Exception {
        AtomicReference<Settings.PlayerDefaults> defaults = new AtomicReference<>(new Settings.PlayerDefaults(true, true, true));
        PlayerSettings players = new PlayerSettings(dir, defaults::get, Logger.NOOP);
        players.load();
        assertTrue(players.effective(STEVE, PlayerSetting.ACTIONBAR));
        assertEquals(Optional.empty(), players.chosen(STEVE, PlayerSetting.ACTIONBAR));

        assertTrue(players.set(STEVE, "Steve", PlayerSetting.ACTIONBAR, false));
        assertFalse(players.effective(STEVE, PlayerSetting.ACTIONBAR));
        assertTrue(players.effective(ALEX, PlayerSetting.ACTIONBAR));

        // The owner changes a default: those who never chose follow it, Steve keeps his choice.
        defaults.set(new Settings.PlayerDefaults(false, true, false));
        assertFalse(players.effective(STEVE, PlayerSetting.JOIN_MESSAGES));
        assertFalse(players.effective(ALEX, PlayerSetting.BOSSBAR));
        assertFalse(players.effective(STEVE, PlayerSetting.ACTIONBAR));

        PlayerSettings reloaded = new PlayerSettings(dir, defaults::get, Logger.NOOP);
        reloaded.load();
        assertEquals(Optional.of(false), reloaded.chosen(STEVE, PlayerSetting.ACTIONBAR));
        assertEquals(Optional.empty(), reloaded.chosen(STEVE, PlayerSetting.JOIN_MESSAGES));
        String json = Files.readString(dir.resolve(PlayerSettings.FILE_NAME));
        assertTrue(json.contains("\"Steve\""), json);
        assertFalse(json.contains("join-messages"), "unchosen settings are not written: " + json);
    }

    @Test
    void settingKeysParseLeniently() {
        assertEquals(Optional.of(PlayerSetting.JOIN_MESSAGES), PlayerSetting.parse("join-messages"));
        assertEquals(Optional.of(PlayerSetting.JOIN_MESSAGES), PlayerSetting.parse("JOIN_MESSAGES"));
        assertEquals(Optional.of(PlayerSetting.ACTIONBAR), PlayerSetting.parse(" actionbar "));
        assertEquals(Optional.empty(), PlayerSetting.parse("sounds"));
    }

    @Test
    void aCorruptFileIsKeptAsideAndEveryoneGetsDefaults(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(PlayerSettings.FILE_NAME), "{ nope");
        PlayerSettings players = new PlayerSettings(dir, () -> new Settings.PlayerDefaults(true, false, true), Logger.NOOP);
        players.load();
        assertFalse(players.effective(STEVE, PlayerSetting.ACTIONBAR));
        assertTrue(players.set(STEVE, "Steve", PlayerSetting.ACTIONBAR, true));
        try (var files = Files.list(dir)) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("players.json.corrupt-")).count());
        }
    }
}
