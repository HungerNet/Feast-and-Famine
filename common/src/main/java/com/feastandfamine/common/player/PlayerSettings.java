package com.feastandfamine.common.player;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.persistence.AtomicJsonFile;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Per-player preferences, stored in {@code <world>/feastandfamine/players.json} and written
 * atomically on every change. Only values a player chose are stored, so changing a default in
 * {@code settings.yaml} still applies to everyone who never chose. Server thread only.
 */
public final class PlayerSettings {

    public static final String FILE_NAME = "players.json";
    public static final int FORMAT = 1;

    private record Entry(String name, Map<PlayerSetting, Boolean> values) {}

    private final AtomicJsonFile file;
    private final Supplier<Settings.PlayerDefaults> defaults;
    private final Logger logger;
    private final Map<UUID, Entry> players = new HashMap<>();

    public PlayerSettings(Path dir, Supplier<Settings.PlayerDefaults> defaults, Logger logger) {
        this.file = new AtomicJsonFile(dir, FILE_NAME);
        this.defaults = defaults;
        this.logger = logger;
    }

    public void load() {
        AtomicJsonFile.LoadResult<Map<UUID, Entry>> r = file.load(PlayerSettings::read);
        if (r.problem() != null) logger.error("Player settings: " + r.problem());
        players.clear();
        if (r.value() != null) players.putAll(r.value());
    }

    /** What the player gets: their own choice, else the server default. */
    public boolean effective(UUID player, PlayerSetting setting) {
        return chosen(player, setting).orElseGet(() -> setting.defaultValue(defaults.get()));
    }

    public Optional<Boolean> chosen(UUID player, PlayerSetting setting) {
        if (player == null) return Optional.empty();
        Entry e = players.get(player);
        return e == null ? Optional.empty() : Optional.ofNullable(e.values().get(setting));
    }

    /** Stores a choice and saves the file. Returns false if saving failed (the choice still applies). */
    public boolean set(UUID player, String name, PlayerSetting setting, boolean value) {
        Entry old = players.get(player);
        Map<PlayerSetting, Boolean> values = new EnumMap<>(PlayerSetting.class);
        if (old != null) values.putAll(old.values());
        values.put(setting, value);
        players.put(player, new Entry(name, values));
        try {
            file.save(toJson());
            return true;
        } catch (IOException e) {
            logger.error("Could not save " + file.file() + ": " + e.getMessage());
            return false;
        }
    }

    public Path path() { return file.file(); }

    private JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        JsonObject all = new JsonObject();
        for (Map.Entry<UUID, Entry> e : players.entrySet()) {
            JsonObject p = new JsonObject();
            p.addProperty("name", e.getValue().name());
            for (Map.Entry<PlayerSetting, Boolean> v : e.getValue().values().entrySet()) {
                p.addProperty(v.getKey().key(), v.getValue());
            }
            all.add(e.getKey().toString(), p);
        }
        root.add("players", all);
        return root;
    }

    private static Map<UUID, Entry> read(JsonObject root) throws IOException {
        JsonElement format = root.get("format");
        if (format == null || !format.isJsonPrimitive() || format.getAsLong() != FORMAT) throw new IOException("unsupported format " + format);
        JsonElement all = root.get("players");
        if (all == null || !all.isJsonObject()) throw new IOException("players must be an object");
        Map<UUID, Entry> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : all.getAsJsonObject().entrySet()) {
            UUID id;
            try {
                id = UUID.fromString(e.getKey());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (!e.getValue().isJsonObject()) continue;
            JsonObject p = e.getValue().getAsJsonObject();
            Map<PlayerSetting, Boolean> values = new EnumMap<>(PlayerSetting.class);
            for (PlayerSetting s : PlayerSetting.values()) {
                JsonElement v = p.get(s.key());
                if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) values.put(s, v.getAsBoolean());
            }
            JsonElement name = p.get("name");
            out.put(id, new Entry(name != null && name.isJsonPrimitive() ? name.getAsString() : "", values));
        }
        return out;
    }
}
