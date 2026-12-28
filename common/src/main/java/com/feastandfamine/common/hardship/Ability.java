package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.AbilityConfig;

/**
 * One ability of one champion. It rests for its cooldown, then waits until {@link #wants} says the
 * moment is right, warns players, and acts. A champion does one thing at a time, except for
 * {@link #background} abilities.
 */
abstract class Ability {

    final AbilityConfig config;
    private int cooldown;

    Ability(AbilityConfig config) {
        this.config = config;
    }

    static Ability of(AbilityConfig c) {
        return switch (c.type()) {
            case ON_HIT_EFFECT -> new Abilities.OnHitEffect(c);
            case DEVOUR -> new Abilities.Devour(c);
            case LEAP -> new Abilities.Leap(c);
            case VOLLEY -> new Abilities.Volley(c);
            case BACKSTEP -> new Abilities.Backstep(c);
            case BLINK_STRIKE -> new Abilities.BlinkStrike(c);
            case SWAP_PLACES -> new Abilities.SwapPlaces(c);
            case PULL -> new Abilities.Pull(c);
            case DASH -> new Abilities.Dash(c);
            case UPDRAFT -> new Abilities.Updraft(c);
            case CURSE -> new Abilities.Curse(c);
            case INVISIBILITY -> new Abilities.Invisibility(c);
            case DECOYS -> new Abilities.Decoys(c);
        };
    }

    /** Whether it can begin now; {@code distance} is to the target. */
    boolean wants(ChampionBrain brain, Foe target, double distance) { return false; }
    /** The champion hit a player, in melee or with a projectile. */
    void onHit(ChampionBrain brain, Foe victim) {}
    /** Tells players what is coming: called when the warning begins and every quarter second during it. */
    void warn(ChampionBrain brain, Foe target) {}
    /** Acts. Returns true when it goes on ({@link #run}). */
    boolean begin(ChampionBrain brain, Foe target) { return false; }
    /** Goes on; {@code ticks} since it began. Returns false when it is over. */
    boolean run(ChampionBrain brain, Foe target, int ticks) { return false; }
    /** Runs next to the champion's other abilities. */
    boolean background() { return false; }

    int warningTicks() { return config.settings().containsKey("warning") ? config.ticks("warning") : 0; }

    final void rest() { cooldown = config.settings().containsKey("cooldown") ? config.ticks("cooldown") : 0; }
    /** The first use comes a little earlier than the cooldown, so a fight does not begin with everything at once. */
    final void restAtStart(double share) { rest(); cooldown = (int) (cooldown * share); }
    final void rested(int ticks) { cooldown = Math.max(0, cooldown - ticks); }
    final boolean ready() { return cooldown <= 0; }
}
