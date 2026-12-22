package com.feastandfamine.common.player;

import com.feastandfamine.common.config.Settings;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** A per-player preference, changed with {@code /faf settings <key> [true|false]}. */
public enum PlayerSetting {
    JOIN_MESSAGES("join-messages", "Join messages", "the world-state message when you join"),
    ACTIONBAR("actionbar", "Actionbar", "Feast and Famine text above your hotbar"),
    BOSSBAR("bossbar", "Boss bar", "the world-state boss bar");

    private final String key;
    private final String label;
    private final String description;

    PlayerSetting(String key, String label, String description) {
        this.key = key;
        this.label = label;
        this.description = description;
    }

    /** Command and file key, e.g. {@code join-messages}. */
    public String key() { return key; }
    public String label() { return label; }
    public String description() { return description; }

    /** The server's default from {@code settings.yaml} {@code player-defaults}. */
    public boolean defaultValue(Settings.PlayerDefaults defaults) {
        return switch (this) {
            case JOIN_MESSAGES -> defaults.joinMessages();
            case ACTIONBAR -> defaults.actionbar();
            case BOSSBAR -> defaults.bossbar();
        };
    }

    /** Every key, in display order. */
    public static List<String> keys() {
        return Arrays.stream(values()).map(PlayerSetting::key).toList();
    }

    public static Optional<PlayerSetting> parse(String value) {
        if (value == null) return Optional.empty();
        String k = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (PlayerSetting s : values()) {
            if (s.key.equals(k)) return Optional.of(s);
        }
        return Optional.empty();
    }
}
