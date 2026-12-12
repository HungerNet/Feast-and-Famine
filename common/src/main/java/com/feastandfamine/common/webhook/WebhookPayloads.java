package com.feastandfamine.common.webhook;

import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.engine.PhaseChange;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Builds webhook bodies (schema 2). The shape follows HungerCore's {@code WebhookClient.send(event,
 * **ctx)}: one JSON object with an {@code event} name plus context fields. Every event carries a
 * {@code world} block (state, phase, age, whether a change is pending).
 *
 * <p>Like the game, webhooks never reveal chances, timers or a pending destination: Discord is as
 * uncertain as the players are. Receivers must ignore fields they do not know.
 */
public final class WebhookPayloads {

    public static final int SCHEMA_VERSION = 2;
    public static final String STATE_CHANGED = "faf_state_changed";
    public static final String PHASE_CHANGED = "faf_phase_changed";
    public static final String TRANSITION_WARNING = "faf_transition_warning";
    public static final String WEBHOOK_TEST = "faf_webhook_test";

    /** Server facts supplied by the platform. */
    public interface ServerInfo {
        String minecraftVersion();
        String modVersion();
        int playersOnline();
    }

    private WebhookPayloads() {}

    /**
     * @param arrivalPhase the phase event that followed the state change (its message is the
     *                     line players saw), or null
     */
    public static JsonObject stateChanged(WorldEngine engine, StateChange c, PhaseChange arrivalPhase, String serverId,
                                          ServerInfo info) {
        JsonObject o = base(STATE_CHANGED, c.eventId(), serverId, c.at(), engine);
        o.add("previous_state", state(engine.config(), c.from()));
        o.addProperty("previous_state_lasted_seconds", c.previousStateAgeTicks() / 20);
        o.addProperty("direction", c.to().ordinal() > c.from().ordinal() ? "worsened" : "improved");
        o.addProperty("cause", c.cause().id());
        o.addProperty("actor", c.actor());
        o.addProperty("message", text(engine, c.arrival(), c.from()));
        o.addProperty("phase_message", arrivalPhase == null ? null : text(engine, arrivalPhase.message(), null));
        o.add("effects", effects(engine.config().state(c.to()).effects()));
        o.add("server", server(info));
        return o;
    }

    public static JsonObject phaseChanged(WorldEngine engine, PhaseChange c, String serverId, ServerInfo info) {
        JsonObject o = base(PHASE_CHANGED, c.eventId(), serverId, c.at(), engine);
        StateDefinition def = engine.config().state(c.state());
        o.add("previous_phase", c.fromPhase() < 0 ? null : phase(def, c.fromPhase()));
        o.addProperty("repeat", c.repeat());
        o.addProperty("silent", c.silent());
        o.addProperty("cause", c.cause().id());
        o.addProperty("actor", c.actor());
        o.addProperty("message", text(engine, c.message(), null));
        o.add("server", server(info));
        return o;
    }

    public static JsonObject transitionWarning(WorldEngine engine, TransitionWarning w, String serverId, ServerInfo info) {
        JsonObject o = base(TRANSITION_WARNING, w.eventId(), serverId, w.at(), engine);
        o.addProperty("cause", w.cause().id());
        o.addProperty("actor", w.actor());
        o.addProperty("message", text(engine, w.message(), null));
        o.add("server", server(info));
        return o;
    }

    public static JsonObject webhookTest(WorldEngine engine, String actor, String serverId, ServerInfo info) {
        JsonObject o = base(WEBHOOK_TEST, UUID.randomUUID().toString(), serverId, Instant.now(), engine);
        o.addProperty("actor", actor);
        o.add("server", server(info));
        return o;
    }

    private static JsonObject base(String event, String eventId, String serverId, Instant at, WorldEngine engine) {
        JsonObject o = new JsonObject();
        o.addProperty("event", event);
        o.addProperty("schema_version", SCHEMA_VERSION);
        o.addProperty("event_id", eventId);
        o.addProperty("faf_id", serverId == null || serverId.isEmpty() ? null : serverId);
        o.addProperty("timestamp", at.toString());
        o.add("world", world(engine));
        return o;
    }

    static JsonObject world(WorldEngine engine) {
        JsonObject o = new JsonObject();
        o.add("state", state(engine.config(), engine.currentState()));
        o.add("phase", phase(engine.currentDefinition(), engine.currentPhaseIndex()));
        o.addProperty("state_age_seconds", engine.stateAgeTicks() / 20);
        o.addProperty("pending", engine.pending().isPresent());
        return o;
    }

    static JsonObject state(FafConfig config, WorldState s) {
        JsonObject o = new JsonObject();
        o.addProperty("id", s.id());
        o.addProperty("name", config.state(s).name());
        o.addProperty("famine_stage", s.famineStage());
        o.addProperty("is_famine", s.isFamine());
        return o;
    }

    static JsonObject phase(StateDefinition def, int index) {
        Phase p = def.phase(index);
        JsonObject o = new JsonObject();
        o.addProperty("id", p.id());
        o.addProperty("name", p.name());
        o.addProperty("index", Math.min(index, def.lastPhaseIndex()));
        o.addProperty("count", def.phases().size());
        o.addProperty("is_final", index >= def.lastPhaseIndex());
        return o;
    }

    /** The message as plain text (no prefix, no colours), or null. */
    private static String text(WorldEngine engine, MessageVariant variant, WorldState previous) {
        if (variant == null) return null;
        Map<String, String> values = DisplayText.values(engine, previous, null);
        String plain = DisplayText.plain(variant.primaryText(), values);
        return plain.isEmpty() ? null : plain;
    }

    private static JsonObject effects(Effects e) {
        JsonObject o = new JsonObject();
        o.addProperty("exhaustion_multiplier", e.exhaustionMultiplier());
        o.addProperty("hunger_drain_per_minute", e.hungerDrainPerMinute());
        o.addProperty("nutrition_multiplier", e.nutritionMultiplier());
        o.addProperty("saturation_multiplier", e.saturationMultiplier());
        o.addProperty("regeneration_multiplier", e.regenerationMultiplier());
        JsonArray potions = new JsonArray();
        for (Effects.PotionEffect p : e.potionEffects()) {
            JsonObject po = new JsonObject();
            po.addProperty("effect", p.effect());
            po.addProperty("amplifier", p.amplifier());
            potions.add(po);
        }
        o.add("potion_effects", potions);
        return o;
    }

    private static JsonObject server(ServerInfo info) {
        JsonObject o = new JsonObject();
        o.addProperty("minecraft_version", info.minecraftVersion());
        o.addProperty("mod_version", info.modVersion());
        o.addProperty("players_online", info.playersOnline());
        return o;
    }
}
