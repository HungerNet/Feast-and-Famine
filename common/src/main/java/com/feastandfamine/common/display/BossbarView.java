package com.feastandfamine.common.display;

import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;

/**
 * What the state boss bar shows now.
 *
 * @param title    formatted text (section-sign colour codes)
 * @param color    one of {@code ConfigLoader.BOSSBAR_COLORS}
 * @param overlay  one of {@code ConfigLoader.BOSSBAR_OVERLAYS}
 * @param progress 0 to 1
 */
public record BossbarView(String title, String color, String overlay, float progress) {

    static BossbarView of(WorldEngine engine, WorldState previous) {
        StateDefinition def = engine.currentDefinition();
        String template = engine.pending().isPresent() && !def.bossbarPending().isEmpty() ? def.bossbarPending() : def.bossbarText();
        return new BossbarView(DisplayText.format(template, DisplayText.values(engine, previous, "")),
                def.bossbarColor(), def.bossbarOverlay(),
                engine.config().settings().bossbar().showsProgression() ? progression(engine) : 1f);
    }

    /** Balance and Plenty fill by age tier; a famine fills by severity; Blight is full. */
    private static float progression(WorldEngine engine) {
        WorldState s = engine.currentState();
        if (s.hasTiers()) return engine.currentTierNumber() / (float) Tier.COUNT;
        if (s.isFamine()) return s.famineStage() / 3f;
        return 1f;
    }
}
