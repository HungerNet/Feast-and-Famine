package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.AbilityConfig;

import java.util.ArrayList;
import java.util.List;

/** What each {@link com.feastandfamine.common.config.AbilityType} does. */
final class Abilities {

    private Abilities() {}

    /** The upward speed (blocks per tick) that carries a player {@code height} blocks up. */
    static double launchSpeed(double height) {
        double low = 0, high = 10;
        for (int i = 0; i < 40; i++) {
            double speed = (low + high) / 2, y = 0;
            for (double v = speed; v > 0; v = (v - 0.08) * 0.98) y += v;
            if (y < height) low = speed;
            else high = speed;
        }
        return high;
    }

    /** {@code speed} blocks per tick from (x, z) towards (tx, tz), as {dx, dz}. */
    private static double[] towards(double x, double z, double tx, double tz, double speed) {
        double dx = tx - x, dz = tz - z, length = Math.sqrt(dx * dx + dz * dz);
        return length < 1e-3 ? new double[] {0, 0} : new double[] {dx / length * speed, dz / length * speed};
    }

    static final class OnHitEffect extends Ability {
        OnHitEffect(AbilityConfig c) { super(c); }

        @Override
        void onHit(ChampionBrain brain, Foe victim) {
            victim.effect(config.text("effect"), (int) config.number("level"), config.ticks("duration"));
        }
    }

    static final class Devour extends Ability {
        Devour(AbilityConfig c) { super(c); }

        @Override
        void onHit(ChampionBrain brain, Foe victim) {
            MobBody body = brain.body();
            if (victim.food() > config.number("food-at-most") || body.health() >= body.maxHealth()) return;
            body.heal(config.number("heals"));
            body.sound("minecraft:entity.generic.eat", 1, 0.5);
            body.particles("minecraft:happy_villager", body.x(), body.y() + 1.5, body.z(), 8, 0.4);
        }
    }

    static final class Leap extends Ability {
        Leap(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance >= config.number("min-range") && distance <= config.number("max-range")
                    && brain.body().onGround() && brain.body().sees(target);
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            brain.body().sound("minecraft:entity.ravager.roar", 0.6, 1.5);
            brain.body().particles("minecraft:cloud", brain.body().x(), brain.body().y() + 0.1, brain.body().z(), 6, 0.4);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            MobBody b = brain.body();
            double distance = brain.distance(target);
            double[] d = towards(b.x(), b.z(), target.x(), target.z(), Math.min(1.6, 0.3 + distance * 0.09));
            b.push(d[0], Math.min(0.9, 0.42 + Math.max(0, target.y() - b.y()) * 0.1), d[1]);
            return false;
        }
    }

    static final class Volley extends Ability {
        Volley(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range") && brain.body().sees(target);
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            MobBody b = brain.body();
            b.sound("minecraft:item.crossbow.loading_middle", 1.4, 0.7);
            b.particles("minecraft:crit", b.x(), b.y() + 1.6, b.z(), 6, 0.3);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            int arrows = (int) config.number("arrows");
            for (int i = 0; i < arrows; i++) brain.body().shoot(target, (i - (arrows - 1) / 2.0) * config.number("spread"));
            brain.body().sound("minecraft:entity.arrow.shoot", 1.4, 0.7);
            return false;
        }
    }

    static final class Backstep extends Ability {
        Backstep(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range") && brain.body().onGround();
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            MobBody b = brain.body();
            double[] d = towards(target.x(), target.z(), b.x(), b.z(), 0.9);
            b.push(d[0], 0.4, d[1]);
            b.particles("minecraft:cloud", b.x(), b.y() + 0.1, b.z(), 8, 0.3);
            return false;
        }
    }

    static final class BlinkStrike extends Ability {
        private double[] spot;

        BlinkStrike(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range") && distance > 3;
        }

        /** The place is fixed when the warning begins, so stepping away works. */
        @Override
        void warn(ChampionBrain brain, Foe target) {
            if (spot == null) {
                double yaw = Math.toRadians(target.yaw());
                spot = new double[] {target.x() + Math.sin(yaw) * 1.5, target.y(), target.z() - Math.cos(yaw) * 1.5};
                brain.body().sound("minecraft:entity.enderman.teleport", 1.2, 0.5);
            }
            brain.body().particles("minecraft:reverse_portal", spot[0], spot[1] + 1, spot[2], 20, 0.3);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            double[] at = spot;
            spot = null;
            if (at == null || !brain.body().teleport(at[0], at[1], at[2])) return false;
            brain.body().sound("minecraft:entity.enderman.teleport", 1, 0.9);
            if (brain.distance(target) <= 2.5) target.hurt(brain.champion().damage(), brain.body());
            return false;
        }
    }

    static final class SwapPlaces extends Ability {
        private boolean used;

        SwapPlaces(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return !used && brain.healthShare() <= config.number("below-health") && distance <= config.number("range") && distance > 2;
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            brain.body().sound("minecraft:block.portal.trigger", 0.5, 2);
            brain.body().particles("minecraft:portal", target.x(), target.y() + 1, target.z(), 20, 0.5);
            brain.body().particles("minecraft:portal", brain.body().x(), brain.body().y() + 1, brain.body().z(), 20, 0.5);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            used = true;
            MobBody b = brain.body();
            double x = b.x(), y = b.y(), z = b.z(), tx = target.x(), ty = target.y(), tz = target.z();
            if (target.teleport(x, y, z)) b.teleport(tx, ty, tz);
            b.sound("minecraft:entity.enderman.teleport", 1, 1.2);
            return false;
        }
    }

    static final class Pull extends Ability {
        Pull(AbilityConfig c) { super(c); }

        private List<Foe> caught(ChampionBrain brain) {
            boolean water = config.flag("in-water");
            return brain.body().foes(config.number("range")).stream().filter(f -> !water || f.inWater()).toList();
        }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return !caught(brain).isEmpty();
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            brain.body().sound(config.flag("in-water") ? "minecraft:entity.elder_guardian.ambient" : "minecraft:entity.breeze.inhale", 1.4, 0.7);
            swirl(brain);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            return true;
        }

        @Override
        boolean run(ChampionBrain brain, Foe target, int ticks) {
            MobBody b = brain.body();
            swirl(brain);
            boolean over = ticks >= config.ticks("duration");
            for (Foe f : caught(brain)) {
                double distance = brain.distance(f);
                if (over && config.flag("burst")) {
                    double[] d = towards(b.x(), b.z(), f.x(), f.z(), 1.3 * config.number("strength"));
                    f.push(d[0], 0.55, d[1]);
                } else if (distance > 2) {
                    double[] d = towards(f.x(), f.z(), b.x(), b.z(), 0.3 * config.number("strength"));
                    f.push(d[0], Math.max(-0.3, Math.min(0.3, (b.y() - f.y()) * 0.1)), d[1]);
                }
            }
            if (over && config.flag("burst")) b.sound("minecraft:entity.breeze.wind_burst", 1.5, 0.7);
            return !over;
        }

        private void swirl(ChampionBrain brain) {
            brain.body().particles(config.flag("in-water") ? "minecraft:bubble" : "minecraft:cloud",
                    brain.body().x(), brain.body().y() + 0.8, brain.body().z(), 24, config.number("range") / 3);
        }
    }

    static final class Dash extends Ability {
        private boolean hit;

        Dash(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range") && distance > 3 && brain.body().sees(target)
                    && (!config.flag("in-water") || brain.body().inWater() && target.inWater());
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            brain.body().sound("minecraft:item.trident.riptide_1", 0.7, 0.6);
            brain.body().particles("minecraft:bubble", brain.body().x(), brain.body().y() + 1, brain.body().z(), 16, 0.5);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            hit = false;
            return true;
        }

        @Override
        boolean run(ChampionBrain brain, Foe target, int ticks) {
            MobBody b = brain.body();
            if (target == null) return false;
            if (!hit && brain.distance(target) <= 2.2) {
                hit = true;
                target.hurt(brain.champion().damage(), b);
                return false;
            }
            double[] d = towards(b.x(), b.z(), target.x(), target.z(), 1.1 * config.number("strength"));
            b.push(d[0], b.inWater() ? Math.max(-0.5, Math.min(0.5, (target.y() - b.y()) * 0.2)) : 0.1, d[1]);
            return ticks < 20;
        }
    }

    static final class Updraft extends Ability {
        Updraft(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range");
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            MobBody b = brain.body();
            b.sound("minecraft:entity.breeze.charge", 1.4, 0.6);
            b.particles("minecraft:cloud", b.x(), b.y() + 0.2, b.z(), 30, config.number("range") / 2);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            double speed = launchSpeed(config.number("height"));
            for (Foe f : brain.body().foes(config.number("range"))) f.push(0, speed, 0);
            brain.body().sound("minecraft:entity.breeze.wind_burst", 1.5, 0.9);
            return false;
        }
    }

    static final class Curse extends Ability {
        Curse(AbilityConfig c) { super(c); }

        @Override
        boolean wants(ChampionBrain brain, Foe target, double distance) {
            return distance <= config.number("range");
        }

        @Override
        void warn(ChampionBrain brain, Foe target) {
            MobBody b = brain.body();
            b.sound("minecraft:entity.illusioner.prepare_blindness", 1.6, 0.8);
            b.particles("minecraft:witch", b.x(), b.y() + 1, b.z(), 20, 0.8);
        }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            for (Foe f : brain.body().foes(config.number("range"))) {
                f.effect(config.text("effect"), (int) config.number("level"), config.ticks("duration"));
            }
            brain.body().sound("minecraft:entity.illusioner.cast_spell", 1.6, 0.8);
            return false;
        }
    }

    static final class Invisibility extends Ability {
        Invisibility(AbilityConfig c) { super(c); }

        @Override boolean background() { return true; }
        @Override boolean wants(ChampionBrain brain, Foe target, double distance) { return true; }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            brain.body().invisible(config.ticks("duration"));
            brain.body().sound("minecraft:entity.illusioner.mirror_move", 1.2, 0.9);
            return true;
        }

        @Override
        boolean run(ChampionBrain brain, Foe target, int ticks) {
            // The game draws its images around it, through walls. Its ash shows where it really is.
            MobBody b = brain.body();
            b.particles("minecraft:ash", b.x(), b.y() + 1, b.z(), 24, 0.3);
            b.particles("minecraft:white_ash", b.x(), b.y() + 1, b.z(), 12, 0.3);
            return ticks < config.ticks("duration");
        }
    }

    static final class Decoys extends Ability {
        private final List<MobBody> copies = new ArrayList<>();
        private int nextSwap;

        Decoys(AbilityConfig c) { super(c); }

        @Override boolean background() { return true; }
        @Override boolean wants(ChampionBrain brain, Foe target, double distance) { return true; }

        @Override
        boolean begin(ChampionBrain brain, Foe target) {
            copies.clear();
            for (int i = 0; i < (int) config.number("count"); i++) {
                MobBody copy = brain.addDecoy();
                if (copy != null) copies.add(copy);
            }
            brain.body().sound("minecraft:entity.illusioner.mirror_move", 1.6, 0.6);
            nextSwap = config.ticks("swap-every");
            return !copies.isEmpty();
        }

        @Override
        boolean run(ChampionBrain brain, Foe target, int ticks) {
            copies.removeIf(MobBody::gone);
            if (copies.isEmpty()) return false;
            if (ticks >= nextSwap) {
                // Never into a place from which it cannot fight.
                List<MobBody> open = target == null ? List.of() : copies.stream().filter(c -> c.sees(target)).toList();
                if (open.isEmpty()) return true;
                nextSwap = ticks + config.ticks("swap-every");
                brain.swapWith(open.get(brain.random().nextInt(open.size())));
            }
            return true;
        }
    }
}
