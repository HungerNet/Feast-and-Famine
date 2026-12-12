package com.feastandfamine.common.engine;

import com.feastandfamine.common.state.WorldState;

/**
 * One evaluation: the world reconsidered its state in {@code phaseIndex}.
 *
 * @param target the state it decided to change to, or null when it stays
 * @param draw   the uniform draw in [0, 1) compared against the phase's chances (debug only)
 * @param actor  who forced it (/faf debug evaluate), or null for a natural evaluation
 */
public record Evaluation(long index, WorldState state, int phaseIndex, double draw, WorldState target, String actor) {
    public boolean stays() {
        return target == null;
    }
}
