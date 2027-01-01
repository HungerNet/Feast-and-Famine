package com.feastandfamine.common.hardship;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The champions of the Blight that is running: one at a time. The first is decided when the Blight
 * begins; a hunt draws out the others. Saved, so a restart changes nothing.
 */
final class ChampionPlan {
    /** The active tick at which this Blight began; identifies it. -1: no Blight has been planned. */
    long visit = -1;
    /** The one that comes, is here or was the last; null: none yet. */
    String champion;
    /** The age of the Blight, in ticks, at which it appears. */
    long at;
    boolean warned, came, defeated;
    /** An admin wants none in this Blight. */
    boolean none;
    /** Those that came, and how many. */
    final Set<String> before = new LinkedHashSet<>();
    int number;
    /** How far the hunt for the next one is, from 0 to 1, and whether players know of it. */
    double hunted;
    boolean told;

    // Not saved:
    boolean placing;
    long notBefore;
    boolean complained;

    void begin(long visit, String champion, long at) {
        this.visit = visit;
        none = false;
        before.clear();
        number = 0;
        next(champion, at);
    }

    void next(String champion, long at) {
        this.champion = champion;
        this.at = at;
        warned = came = defeated = placing = complained = told = false;
        notBefore = 0;
        hunted = 0;
    }

    void arrived() {
        came = true;
        before.add(champion);
        number++;
    }

    /** Whether the one that was decided has not been defeated yet, wherever it is. */
    boolean underWay() { return champion != null && !defeated; }
}
