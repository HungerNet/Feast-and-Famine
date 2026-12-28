package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Bounties;
import com.feastandfamine.common.config.HardshipConfig.Bounty;
import com.feastandfamine.common.config.HardshipConfig.Objective;
import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/** Everyone's progress on the bounties, and rewards they have not received yet. Engine thread. */
final class BountyBoard {

    /** One item of a completed bounty that waits for its player. */
    record Owed(String bounty, int item) {}

    private static final class Player {
        final Map<String, Integer> progress = new LinkedHashMap<>();
        final Map<String, TreeSet<String>> champions = new LinkedHashMap<>();
        /** Bounty to the hardship in which it was completed. */
        final Map<String, Long> done = new LinkedHashMap<>();
        final Map<String, Long> surge = new HashMap<>();
        final List<Owed> owed = new ArrayList<>();
        boolean giving;
    }

    private final Map<UUID, Player> players = new HashMap<>();
    private boolean changed;

    /**
     * A player defeated a hostile mob.
     *
     * @param champion the champion it was, or null
     * @param surge    number of the surge that is running, or -1
     * @return the bounties this completed
     */
    List<Bounty> kill(Bounties config, UUID id, WorldState state, long hardship, boolean blighted, String champion, long surge) {
        List<Bounty> completed = new ArrayList<>();
        if (!config.enabled()) return completed;
        for (Bounty b : config.bounties().values()) {
            if (!b.states().contains(state)) continue;
            boolean counts = switch (b.objective()) {
                case KILL_BLIGHTED -> blighted;
                case KILL_CHAMPIONS, KILL_DIFFERENT_CHAMPIONS -> champion != null && (b.champion().isEmpty() || b.champion().equals(champion));
                case SURGE_KILLS -> surge >= 0;
            };
            if (!counts) continue;
            Player p = players.computeIfAbsent(id, k -> new Player());
            if (done(p, b, hardship)) continue;
            int now;
            if (b.objective() == Objective.KILL_DIFFERENT_CHAMPIONS) {
                TreeSet<String> set = p.champions.computeIfAbsent(b.id(), k -> new TreeSet<>());
                set.add(champion);
                now = set.size();
            } else {
                if (b.objective() == Objective.SURGE_KILLS && !Long.valueOf(surge).equals(p.surge.put(b.id(), surge))) p.progress.remove(b.id());
                now = p.progress.merge(b.id(), 1, Integer::sum);
            }
            changed = true;
            if (now < b.count()) continue;
            p.progress.remove(b.id());
            p.champions.remove(b.id());
            p.done.put(b.id(), hardship);
            for (int i = 0; i < b.rewards().size(); i++) p.owed.add(new Owed(b.id(), i));
            completed.add(b);
        }
        return completed;
    }

    private static boolean done(Player p, Bounty b, long hardship) {
        return p.done.getOrDefault(b.id(), -1L) == hardship;
    }

    boolean done(UUID id, Bounty b, long hardship) {
        Player p = players.get(id);
        return p != null && done(p, b, hardship);
    }

    int progress(UUID id, Bounty b) {
        Player p = players.get(id);
        if (p == null) return 0;
        return b.objective() == Objective.KILL_DIFFERENT_CHAMPIONS ? p.champions.getOrDefault(b.id(), new TreeSet<>()).size()
                : p.progress.getOrDefault(b.id(), 0);
    }

    int owed(UUID id) {
        Player p = players.get(id);
        return p == null ? 0 : p.owed.size();
    }

    /** What to hand to this player now. Until {@link #given}, nothing is handed out twice. */
    List<Owed> beginGiving(UUID id) {
        Player p = players.get(id);
        if (p == null || p.giving || p.owed.isEmpty()) return List.of();
        p.giving = true;
        return List.copyOf(p.owed);
    }

    /** @param kept what did not reach the player */
    void given(UUID id, List<Owed> tried, List<Owed> kept) {
        Player p = players.get(id);
        if (p == null) return;
        p.giving = false;
        for (Owed o : tried) p.owed.remove(o);
        p.owed.addAll(0, kept);
        changed = true;
    }

    /** The item, or null when the bounty has changed since. */
    static ItemSpec item(Bounties config, Owed o) {
        Bounty b = config.bounties().get(o.bounty());
        return b == null || o.item() >= b.rewards().size() ? null : b.rewards().get(o.item());
    }

    /** Whether there is something new to save; asking resets it. */
    boolean takeChanged() {
        boolean c = changed;
        changed = false;
        return c;
    }

    // --- JSON --------------------------------------------------------------------------------------

    JsonObject toJson() {
        JsonObject root = new JsonObject(), all = new JsonObject();
        root.addProperty("format", 1);
        players.forEach((id, p) -> {
            JsonObject o = new JsonObject(), progress = new JsonObject(), champions = new JsonObject(), done = new JsonObject(), surge = new JsonObject();
            p.progress.forEach(progress::addProperty);
            p.surge.forEach(surge::addProperty);
            p.done.forEach(done::addProperty);
            p.champions.forEach((b, set) -> {
                JsonArray a = new JsonArray();
                set.forEach(a::add);
                champions.add(b, a);
            });
            JsonArray owed = new JsonArray();
            for (Owed w : p.owed) {
                JsonObject e = new JsonObject();
                e.addProperty("bounty", w.bounty());
                e.addProperty("item", w.item());
                owed.add(e);
            }
            o.add("progress", progress);
            o.add("surge", surge);
            o.add("champions", champions);
            o.add("done", done);
            o.add("owed", owed);
            all.add(id.toString(), o);
        });
        root.add("players", all);
        return root;
    }

    static BountyBoard fromJson(JsonObject root) {
        BountyBoard board = new BountyBoard();
        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("players").entrySet()) {
            JsonObject o = e.getValue().getAsJsonObject();
            Player p = new Player();
            o.getAsJsonObject("progress").entrySet().forEach(x -> p.progress.put(x.getKey(), x.getValue().getAsInt()));
            o.getAsJsonObject("surge").entrySet().forEach(x -> p.surge.put(x.getKey(), x.getValue().getAsLong()));
            o.getAsJsonObject("done").entrySet().forEach(x -> p.done.put(x.getKey(), x.getValue().getAsLong()));
            for (Map.Entry<String, JsonElement> c : o.getAsJsonObject("champions").entrySet()) {
                TreeSet<String> set = new TreeSet<>();
                c.getValue().getAsJsonArray().forEach(x -> set.add(x.getAsString()));
                p.champions.put(c.getKey(), set);
            }
            o.getAsJsonArray("owed").forEach(x -> p.owed.add(new Owed(x.getAsJsonObject().get("bounty").getAsString(),
                    x.getAsJsonObject().get("item").getAsInt())));
            board.players.put(UUID.fromString(e.getKey()), p);
        }
        return board;
    }
}
