package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.ItemSpec;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * One of the mod's mobs, as each loader provides it. What it does is decided in {@link ChampionBrain};
 * Minecraft's own AI keeps moving it. Everything except {@link #id}, {@link #gone} and {@link #every}
 * is only used on the thread that owns the mob, and only sees what that thread owns.
 */
public interface MobBody {
    UUID id();
    /** The species, such as {@code minecraft:zombie}. */
    String mob();
    /** The dimension it is in. */
    String world();
    double x();
    double y();
    double z();
    /** Dead, removed or unloaded. Safe on any thread. */
    boolean gone();
    double health();
    double maxHealth();
    void heal(double amount);
    boolean inWater();
    boolean onGround();
    /** Living players in survival or adventure mode within {@code range} blocks, nearest first. */
    List<Foe> foes(double range);
    boolean sees(Foe foe);
    /** Makes it hostile to this player. */
    void attack(Foe foe);
    /** Gets out of a boat or minecart. */
    void leaveVehicle();
    /** Replaces its movement, in blocks per tick. */
    void push(double x, double y, double z);
    /** Moves it there if it fits. */
    boolean teleport(double x, double y, double z);
    /** Fires an arrow at a player, turned sideways by some degrees. */
    void shoot(Foe foe, double sideways);
    /** Its outline is gone for that time, too. */
    void invisible(int ticks);
    /** Players nearby hear it. */
    void sound(String id, double volume, double pitch);
    void particles(String id, double x, double y, double z, int count, double spread);
    /** Another of its species close by, where it can see; null if there is no room. */
    MobBody copy(MobProfile profile);
    void drop(List<ItemSpec> items);
    /** Whether it holds a Totem of Undying. */
    boolean hasTotem();
    void giveTotem();
    boolean hasTarget();
    void remove();
    /** Runs {@code task} every {@code ticks} on the thread that owns the mob, until it returns false or the mob is gone. */
    void every(int ticks, BooleanSupplier task);
}
