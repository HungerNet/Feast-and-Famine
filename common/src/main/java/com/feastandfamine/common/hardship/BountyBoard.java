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
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Everyone's progress on the bounties, and rewards they have not received yet. Engine thread. */
final class BountyBoard {

    /** One item of a completed bounty that waits for its player. */
    record Owed(String bounty, int item) {}

    private static final class Player {
        final Map<String, Integer> progress = new LinkedHashMap<>();
        /** The different ones that count: champions, traits or surges. */
        final Map<String, TreeSet<String>> champions = new LinkedHashMap<>();
        /** Bounty to where it was completed ({@link #scope}). */
        final Map<String, Long> done = new LinkedHashMap<>();
        final Map<String, Long> surge = new HashMap<>();
        /** Bounty to the Blight its progress is from. */
        final Map<String, Long> blight = new HashMap<>();
        final List<Owed> owed = new ArrayList<>();
        boolean giving;
    }

    private final Map<UUID, Player> players = new HashMap<>();
    private boolean changed;

    /**
     * A hostile mob that a player defeated.
     *
     * @param visit    the state's current visit
     * @param drawn    the rotating bounties that are there now
     * @param trait    what a Blighted Creature could do besides, or null
     * @param champion the champion it was, or null
     * @param order    which one of its Blight that was, or 0
     * @param surge    number of the surge that is running, or -1
     */
    record Kill(WorldState state, long hardship, long visit, Set<String> drawn, boolean blighted, String trait, String champion, int order, long surge) {}

    /** Returns the bounties this completed. */
    List<Bounty> kill(Bounties config, UUID id, Kill k) {
        List<Bounty> completed = new ArrayList<>();
        if (!config.enabled()) return completed;
        for (Bounty b : config.bounties().values()) {
            if (!b.states().contains(k.state()) || b.rotates() && !k.drawn().contains(b.id())) continue;
            boolean counts = switch (b.objective()) {
                case KILL_BLIGHTED, SURVIVE_BLIGHT -> k.blighted();
                case KILL_DIFFERENT_TRAITS -> k.blighted() && k.trait() != null;
                case KILL_SCOURGES, KILL_DIFFERENT_SCOURGES -> k.champion() != null && (b.champion().isEmpty() || b.champion().equals(k.champion()))
                        && (b.order() == 0 || b.order() == k.order());
                case SURGE_KILLS -> k.surge() >= 0;
                case KILL_IN_DIFFERENT_SURGES -> k.blighted() && k.surge() >= 0;
            };
            if (!counts) continue;
            Player p = players.computeIfAbsent(id, x -> new Player());
            if (done(p, b, k.hardship(), k.visit())) continue;
            if (perBlight(b) && !Long.valueOf(k.visit()).equals(p.blight.put(b.id(), k.visit()))) forget(p, b);
            int now;
            if (b.objective().different()) {
                TreeSet<String> set = p.champions.computeIfAbsent(b.id(), x -> new TreeSet<>());
                set.add(switch (b.objective()) {
                    case KILL_DIFFERENT_TRAITS -> k.trait();
                    case KILL_IN_DIFFERENT_SURGES -> String.valueOf(k.surge());
                    default -> k.champion();
                });
                now = set.size();
            } else {
                if (b.objective() == Objective.SURGE_KILLS && !Long.valueOf(k.surge()).equals(p.surge.put(b.id(), k.surge()))) p.progress.remove(b.id());
                now = p.progress.merge(b.id(), 1, (had, one) -> Math.min(b.count(), had + one));
            }
            changed = true;
            if (now < b.count() || b.objective() == Objective.SURVIVE_BLIGHT) continue;
            complete(p, b, k.hardship(), k.visit());
            completed.add(b);
        }
        return completed;
    }

    /** A Blight is over and this player is here. Returns the bounties this completed. */
    List<Bounty> survived(Bounties config, UUID id, long hardship, long visit, Set<String> drawn) {
        List<Bounty> completed = new ArrayList<>();
        Player p = players.get(id);
        if (!config.enabled() || p == null) return completed;
        for (Bounty b : config.bounties().values()) {
            if (b.objective() != Objective.SURVIVE_BLIGHT || b.rotates() && !drawn.contains(b.id()) || done(p, b, hardship, visit)
                    || progress(id, b, visit) < b.count()) continue;
            complete(p, b, hardship, visit);
            completed.add(b);
        }
        return completed;
    }

    /** A player died. */
    void died(Bounties config, UUID id) {
        Player p = players.get(id);
        if (p == null) return;
        for (Bounty b : config.bounties().values()) {
            if (!b.deathless() || p.progress.getOrDefault(b.id(), 0) == 0 && !p.champions.containsKey(b.id())) continue;
            forget(p, b);
            changed = true;
        }
    }

    private void complete(Player p, Bounty b, long hardship, long visit) {
        forget(p, b);
        p.done.put(b.id(), scope(b, hardship, visit));
        for (int i = 0; i < b.rewards().size(); i++) p.owed.add(new Owed(b.id(), i));
        changed = true;
    }

    private static void forget(Player p, Bounty b) {
        p.progress.remove(b.id());
        p.champions.remove(b.id());
    }

    /** Whether progress starts over in every Blight. */
    private static boolean perBlight(Bounty b) { return b.rotates() || b.objective() == Objective.SURVIVE_BLIGHT; }

    /** Within what it can be completed once: a hardship, or a Blight, which has a negative number here. */
    private static long scope(Bounty b, long hardship, long visit) { return b.rotates() ? -2 - visit : hardship; }

    private static boolean done(Player p, Bounty b, long hardship, long visit) {
        return p.done.getOrDefault(b.id(), -1L) == scope(b, hardship, visit);
    }

    boolean done(UUID id, Bounty b, long hardship, long visit) {
        Player p = players.get(id);
        return p != null && done(p, b, hardship, visit);
    }

    int progress(UUID id, Bounty b, long visit) {
        Player p = players.get(id);
        if (p == null || perBlight(b) && p.blight.getOrDefault(b.id(), -1L) != visit) return 0;
        return b.objective().different() ? p.champions.getOrDefault(b.id(), new TreeSet<>()).size() : p.progress.getOrDefault(b.id(), 0);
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
            JsonObject o = new JsonObject(), progress = new JsonObject(), champions = new JsonObject(), done = new JsonObject(), surge = new JsonObject(), blight = new JsonObject();
            p.progress.forEach(progress::addProperty);
            p.surge.forEach(surge::addProperty);
            p.blight.forEach(blight::addProperty);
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
            o.add("blight", blight);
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
            // Files up to 1.0-dev.17 do not have it.
            if (o.has("blight")) o.getAsJsonObject("blight").entrySet().forEach(x -> p.blight.put(x.getKey(), x.getValue().getAsLong()));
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
