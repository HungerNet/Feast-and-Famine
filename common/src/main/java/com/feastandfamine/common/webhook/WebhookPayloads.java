package com.feastandfamine.common.webhook;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.engine.Transition;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.UUID;

/**
 * Builds webhook bodies. The shape follows HungerCore's {@code WebhookClient.send(event, **ctx)}:
 * one JSON object with an {@code event} name plus context fields. Receivers must ignore fields
 * they do not know; new fields may be added without changing {@link #SCHEMA_VERSION}.
 */
public final class WebhookPayloads {

    public static final int SCHEMA_VERSION = 1;
    public static final String STATE_CHANGED = "faf_state_changed";
    public static final String WEBHOOK_TEST = "faf_webhook_test";

    /** Server facts supplied by the platform. */
    public interface ServerInfo {
        String minecraftVersion();
        String modVersion();
        int playersOnline();
    }

    private WebhookPayloads() {}

    public static JsonObject stateChanged(WorldStateEngine engine, Transition t, String serverId, ServerInfo info) {
        JsonObject o = base(STATE_CHANGED, t.eventId(), serverId, t.at());
        o.add("state", state(engine.config(), t.to(), engine.famineStageCount()));
        o.add("previous_state", state(engine.config(), t.from(), engine.famineStageCount()));
        o.addProperty("direction", t.to().ordinal() > t.from().ordinal() ? "worsened" : "improved");
        o.addProperty("cause", t.cause().id());
        o.addProperty("actor", t.actor());

        JsonObject roll = new JsonObject();
        roll.addProperty("index", t.rollIndex());
        roll.addProperty("rolls_in_previous_state", t.rollsInPreviousState());
        GeneratedConfig generated = engine.generated();
        roll.addProperty("interval_seconds", generated == null ? null : generated.rollIntervalSeconds());
        long ticks = engine.ticksUntilNextRoll();
        roll.addProperty("next_roll_in_seconds", ticks < 0 ? null : ticks / GeneratedConfig.TICKS_PER_SECOND);
        roll.addProperty("scheduler_active", engine.schedulerActive());
        o.add("roll", roll);

        o.add("effects", effects(engine.config().state(t.to()).effects()));
        o.add("server", server(info));
        o.add("generated_config", generated(generated));
        return o;
    }

    public static JsonObject webhookTest(WorldStateEngine engine, String actor, String serverId, ServerInfo info) {
        JsonObject o = base(WEBHOOK_TEST, UUID.randomUUID().toString(), serverId, Instant.now());
        o.add("state", state(engine.config(), engine.currentState(), engine.famineStageCount()));
        o.addProperty("actor", actor);
        o.add("server", server(info));
        return o;
    }

    private static JsonObject base(String event, String eventId, String serverId, Instant at) {
        JsonObject o = new JsonObject();
        o.addProperty("event", event);
        o.addProperty("schema_version", SCHEMA_VERSION);
        o.addProperty("event_id", eventId);
        o.addProperty("faf_id", serverId == null || serverId.isEmpty() ? null : serverId);
        o.addProperty("timestamp", at.toString());
        return o;
    }

    static JsonObject state(FafConfig config, WorldState s, int famineStageCount) {
        JsonObject o = new JsonObject();
        o.addProperty("id", s.id());
        o.addProperty("name", config.state(s).displayName());
        o.addProperty("famine_stage", s.displayStage(famineStageCount));
        o.addProperty("is_famine", s.isFamine());
        return o;
    }

    private static JsonObject effects(FafConfig.Effects e) {
        JsonObject o = new JsonObject();
        o.addProperty("exhaustion_multiplier", e.exhaustionMultiplier());
        o.addProperty("hunger_drain_per_minute", e.hungerDrainPerMinute());
        o.addProperty("nutrition_multiplier", e.nutritionMultiplier());
        o.addProperty("saturation_multiplier", e.saturationMultiplier());
        o.addProperty("regeneration_multiplier", e.regenerationMultiplier());
        JsonArray potions = new JsonArray();
        for (FafConfig.PotionEffect p : e.potionEffects()) {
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

    private static JsonObject generated(GeneratedConfig g) {
        JsonObject o = new JsonObject();
        o.addProperty("loaded", g != null);
        o.addProperty("generator_version", g == null ? null : g.generatorVersion());
        o.addProperty("sha256", g == null ? null : g.sha256());
        return o;
    }
}
