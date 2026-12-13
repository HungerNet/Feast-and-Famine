package com.feastandfamine.common.engine;

import com.feastandfamine.common.state.WorldState;

/**
 * One evaluation: the world reconsidered its state after the state had held {@code held} times.
 *
 * @param chance the chance of change at this evaluation (debug only)
 * @param draw   the uniform draw in [0, 1) compared against it (debug only)
 * @param target the state it decided to change to, or null when it holds
 * @param actor  who forced it (/faf debug evaluate), or null for a natural evaluation
 */
public record Evaluation(long index, WorldState state, long held, double chance, double draw, WorldState target, String actor) {
    public boolean holds() {
        return target == null;
    }
}
