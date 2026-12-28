package com.feastandfamine.common.hardship;

import java.util.UUID;

/** A player in a fight. Only used on the thread that owns them. */
public interface Foe {
    UUID id();
    String name();
    double x();
    double y();
    double z();
    /** Direction they face, in degrees as Minecraft counts them. */
    double yaw();
    boolean inWater();
    int food();
    /** An attack by {@code by}, reduced by armour as any other. */
    void hurt(double amount, MobBody by);
    /** @param level 1 for the first level */
    void effect(String id, int level, int ticks);
    void ignite(int seconds);
    /** Replaces their movement, in blocks per tick. */
    void push(double x, double y, double z);
    /** Moves them there if they fit. */
    boolean teleport(double x, double y, double z);
}
