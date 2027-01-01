package com.feastandfamine.common;

import com.feastandfamine.common.config.ItemSpec;
import com.feastandfamine.common.hardship.Foe;
import com.feastandfamine.common.hardship.HardshipPlatform;
import com.feastandfamine.common.hardship.MobBody;
import com.feastandfamine.common.hardship.MobProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A flat, empty world for hardship tests. */
class FakeHardship implements HardshipPlatform {

    final List<Spot> online = new ArrayList<>();
    final List<Body> placed = new ArrayList<>();
    final List<String> given = new ArrayList<>();
    boolean room = true, inventoryFull;
    long time = 6_000;

    @Override public List<Spot> players() { return online; }
    @Override public void runGlobal(Runnable task) { task.run(); }
    @Override public boolean known(Kind kind, String id) { return !id.contains("unknown"); }
    @Override public Place spawn() { return new Place("minecraft:overworld", 0, 64, 0); }
    @Override public long time() { return time; }
    @Override public void time(long total, boolean now) { time = total; }
    @Override public double tickMillis() { return 10; }
    int lured;
    @Override public void lure() { lured++; }

    final List<String> fed = new ArrayList<>();
    @Override public void feed(UUID player, int food, double saturation) { fed.add(food + " " + saturation); }

    @Override
    public void give(UUID player, List<ItemSpec> items, Consumer<List<Integer>> undelivered) {
        List<Integer> left = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (inventoryFull) left.add(i);
            else given.add(items.get(i).describe());
        }
        undelivered.accept(left);
    }

    @Override
    public void place(UUID player, String mob, MobProfile profile, double min, double max, Consumer<MobBody> result) {
        Body body = room ? new Body(mob, profile) : null;
        if (body != null) placed.add(body);
        result.accept(body);
    }

    /** Lets every mob act for {@code ticks}. */
    void act(int ticks) {
        for (int t = 1; t <= ticks; t++) for (Body b : List.copyOf(placed)) b.tick();
    }

    static final class Target implements Foe {
        final UUID id = UUID.randomUUID();
        double x, y = 64, z;
        double hurt;
        final List<String> effects = new ArrayList<>();
        double pushedUp;
        @Override public UUID id() { return id; }
        @Override public String name() { return "Steve"; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
        @Override public double yaw() { return 0; }
        @Override public boolean inWater() { return false; }
        @Override public int food() { return 3; }
        @Override public void hurt(double amount, MobBody by) { hurt += amount; }
        @Override public void effect(String e, int level, int ticks) { effects.add(e + " " + level); }
        @Override public void ignite(int seconds) { effects.add("fire"); }
        @Override public void push(double px, double py, double pz) { pushedUp = Math.max(pushedUp, py); }
        @Override public boolean teleport(double tx, double ty, double tz) { x = tx; y = ty; z = tz; return true; }
    }

    final class Body implements MobBody {
        final UUID id = UUID.randomUUID();
        final String mob;
        final MobProfile profile;
        double x, y = 64, z, health;
        boolean removed, totem, blind;
        int arrows;
        final List<Foe> foes = new ArrayList<>();
        final List<Body> copies = new ArrayList<>();
        final List<ItemSpec> dropped = new ArrayList<>();
        private record Task(int every, BooleanSupplier run) {}
        private final List<Task> tasks = new ArrayList<>();
        private int ticks;

        Body(String mob, MobProfile profile) {
            this.mob = mob;
            this.profile = profile;
            health = maxHealth();
            totem = profile.equipment().containsKey("offhand");
        }

        void tick() {
            ticks++;
            tasks.removeIf(t -> ticks % t.every() == 0 && (removed && !gone() || !t.run().getAsBoolean()));
        }

        @Override public UUID id() { return id; }
        @Override public String mob() { return mob; }
        @Override public String world() { return "minecraft:overworld"; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
        @Override public boolean gone() { return removed; }
        @Override public double health() { return health; }
        @Override public double maxHealth() { return profile.health() > 0 ? profile.health() : 20 * profile.healthFactor(); }
        @Override public void heal(double amount) { health = Math.min(maxHealth(), health + amount); }
        @Override public boolean inWater() { return false; }
        @Override public boolean onGround() { return true; }
        @Override public List<Foe> foes(double range) {
            return foes.stream().filter(f -> Math.hypot(f.x() - x, f.z() - z) <= range).toList();
        }
        @Override public boolean sees(Foe foe) { return !blind; }
        Foe attacked;
        @Override public void attack(Foe foe) { attacked = foe; }
        @Override public boolean hasTarget() { return attacked != null; }
        @Override public void leaveVehicle() {}
        @Override public void push(double px, double py, double pz) {}
        @Override public boolean teleport(double tx, double ty, double tz) { x = tx; y = ty; z = tz; return true; }
        @Override public void shoot(Foe foe, double sideways) { arrows++; }
        @Override public void invisible(int t) {}
        @Override public void sound(String s, double volume, double pitch) {}
        @Override public void particles(String p, double px, double py, double pz, int count, double spread) {}
        @Override public MobBody copy(MobProfile p) {
            Body b = new Body(mob, p);
            copies.add(b);
            placed.add(b);
            return b;
        }
        @Override public void drop(List<ItemSpec> items) { dropped.addAll(items); }
        @Override public boolean hasTotem() { return totem; }
        @Override public void giveTotem() { totem = true; }
        @Override public void remove() { removed = true; }
        @Override public void every(int t, BooleanSupplier task) { tasks.add(new Task(t, task)); }
    }
}
