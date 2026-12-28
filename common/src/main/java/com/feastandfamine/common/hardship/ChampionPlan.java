package com.feastandfamine.common.hardship;

/**
 * The champion of the Blight that is running: at most one. Decided when the Blight begins and
 * saved, so a restart changes nothing.
 */
final class ChampionPlan {
    /** The active tick at which this Blight began; identifies it. -1: no Blight has been planned. */
    long visit = -1;
    /** Its id; null: this Blight has none. */
    String champion;
    /** The age of the Blight, in ticks, at which it appears. */
    long at;
    boolean warned, came, defeated;

    // Not saved:
    boolean placing;
    long notBefore;
    boolean complained;

    void begin(long visit, String champion, long at) {
        this.visit = visit;
        this.champion = champion;
        this.at = at;
        warned = came = defeated = placing = complained = false;
        notBefore = 0;
    }
}
