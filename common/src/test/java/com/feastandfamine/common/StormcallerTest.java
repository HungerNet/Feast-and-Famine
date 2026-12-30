package com.feastandfamine.common;

import com.feastandfamine.common.config.HardshipConfig.Lightning;
import com.feastandfamine.common.hardship.Stormcaller;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StormcallerTest {

    static final Lightning LIGHTNING = new Lightning(3, 32);

    final Sky sky = new Sky();
    final UUID thrower = UUID.randomUUID();
    long now = 1_000_000;
    final Stormcaller storm = new Stormcaller(() -> now);

    static final class One implements Stormcaller.Creature {
        final UUID id = UUID.randomUUID();
        final double x;
        final boolean enemy;
        boolean outside = true, hidden;
        int charged;
        final List<Double> hits = new ArrayList<>();

        One(double x, boolean enemy) { this.x = x; this.enemy = enemy; }

        @Override public UUID id() { return id; }
        @Override public double x() { return x; }
        @Override public double y() { return 64; }
        @Override public double z() { return 0; }
        @Override public double height() { return 1.8; }
        @Override public boolean enemy() { return enemy; }
        @Override public boolean underSky() { return outside; }
        @Override public void strike(double damage, boolean again) { hits.add(damage); }
        @Override public void charge() { charged++; }
    }

    static final class Sky implements Stormcaller.Storm {
        boolean rain = true, thunder = true, open = true;
        final List<One> all = new ArrayList<>();
        final List<Double> bolts = new ArrayList<>();
        final List<Runnable> waiting = new ArrayList<>();

        One add(double x, boolean enemy) {
            One o = new One(x, enemy);
            all.add(o);
            return o;
        }

        void run() {
            for (int i = 0; i < 20 && !waiting.isEmpty(); i++) {
                List<Runnable> due = List.copyOf(waiting);
                waiting.clear();
                due.forEach(Runnable::run);
            }
        }

        @Override public boolean raining() { return rain; }
        @Override public boolean thundering() { return thunder; }
        @Override public boolean underSky(double x, double y, double z) { return open; }
        @Override public List<Stormcaller.Creature> near(double x, double y, double z, double range) {
            return all.stream().filter(o -> Math.abs(o.x - x) <= range).map(o -> (Stormcaller.Creature) o).toList();
        }
        @Override public boolean clear(double x, double y, double z, double tx, double ty, double tz) {
            return all.stream().noneMatch(o -> o.x == tx && o.hidden);
        }
        @Override public void bolt(double x, double y, double z) { bolts.add(x); }
        @Override public void spark(double x, double y, double z, double tx, double ty, double tz) {}
        @Override public void later(int ticks, double x, double y, double z, Runnable task) { waiting.add(task); }
    }

    boolean land(int level) {
        now += 10_000;
        boolean came = storm.landed(sky, thrower, LIGHTNING, level, 0, 64, 0, null);
        sky.run();
        return came;
    }

    @Test
    void itNeedsRainAndTheOpenSky() {
        sky.thunder = false;
        assertTrue(land(2));
        assertEquals(List.of(0.0), sky.bolts, "on the ground, too");
        sky.rain = false;
        assertFalse(land(2));
        sky.rain = true;
        sky.open = false;
        assertFalse(land(2));
    }

    @Test
    void itRestsBetweenStrikes() {
        assertTrue(storm.landed(sky, thrower, LIGHTNING, 2, 0, 64, 0, null));
        now += 2_999;
        assertFalse(storm.landed(sky, thrower, LIGHTNING, 2, 0, 64, 0, null));
        assertTrue(storm.landed(sky, UUID.randomUUID(), LIGHTNING, 2, 0, 64, 0, null), "each player's own");
        now += 1;
        assertTrue(storm.landed(sky, thrower, LIGHTNING, 2, 0, 64, 0, null));
    }

    @Test
    void levelTwoJumpsToTheTwoNearestAndOnlyInAThunderstorm() {
        One a = sky.add(4, true), b = sky.add(-5, true), third = sky.add(5.5, true), pet = sky.add(3.5, false);
        sky.thunder = false;
        land(2);
        assertEquals(List.of(), a.hits);
        sky.thunder = true;
        land(2);
        assertEquals(List.of(4.0), a.hits);
        assertEquals(List.of(4.0), b.hits);
        assertEquals(List.of(), third.hits);
        assertEquals(List.of(), pet.hits);
        assertEquals(2, sky.bolts.size(), "sparks, not bolts");
    }

    @Test
    void levelThreeGoesFromOneToTheNextAndGetsWeaker() {
        List<One> row = new ArrayList<>();
        for (int i = 1; i <= 8; i++) row.add(sky.add(i * 7, true));
        land(3);
        assertEquals(List.of(4.0), row.get(0).hits);
        assertEquals(List.of(3.0), row.get(1).hits);
        assertEquals(List.of(2.0), row.get(2).hits);
        assertEquals(List.of(1.0), row.get(3).hits);
        assertEquals(List.of(1.0), row.get(4).hits);
        assertEquals(List.of(), row.get(5).hits, "five at most");
        assertEquals(List.of(0.0, 7.0, 14.0, 21.0, 28.0, 35.0), sky.bolts);
        assertEquals(1, row.get(0).charged);
    }

    @Test
    void nobodyIsChosenTwiceButABoltNearbyStillHurts() {
        One a = sky.add(5, true), b = sky.add(7, true), villager = sky.add(6, false);
        land(3);
        assertEquals(List.of(0.0, 5.0, 7.0), sky.bolts.stream().sorted().toList());
        assertEquals(2, a.hits.size(), "its own bolt and the other one's");
        assertEquals(2, b.hits.size());
        assertEquals(List.of(), villager.hits);
    }

    @Test
    void wallsAndRoofsProtect() {
        One roof = sky.add(4, true), wall = sky.add(5, true);
        roof.outside = false;
        wall.hidden = true;
        land(3);
        assertEquals(List.of(0.0), sky.bolts);
        assertEquals(List.of(), roof.hits);
        assertEquals(List.of(), wall.hits);
    }
}
