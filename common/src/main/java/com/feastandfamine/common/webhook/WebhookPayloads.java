package com.feastandfamine.common.webhook;

import com.feastandfamine.common.config.Effects;
import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.display.DisplayText;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Builds webhook bodies (schema 3). The shape follows HungerCore's {@code WebhookClient.send(event,
 * **ctx)}: one JSON object with an {@code event} name plus context fields. Every event carries a
 * {@code world} block: the state, its tier (Balance and Plenty, else null), its age and whether a
 * change is pending.
 *
 * <p>Like the game, webhooks never reveal chances, timers or a pending destination: Discord is as
 * uncertain as the players are. Receivers must ignore fields they do not know.
 */
public final class WebhookPayloads {

    public static final int SCHEMA_VERSION = 3;
    public static final String STATE_CHANGED = "faf_state_changed";
    public static final String TIER_CHANGED = "faf_tier_changed";
    public static final String TRANSITION_WARNING = "faf_transition_warning";
    public static final String WEBHOOK_TEST = "faf_webhook_test";

    /** Server facts supplied by the platform. */
    public interface ServerInfo {
        String minecraftVersion();
        String modVersion();
        int playersOnline();
    }

    private WebhookPayloads() {}

    public static JsonObject stateChanged(WorldEngine engine, StateChange c, String serverId, ServerInfo info) {
        JsonObject o = base(STATE_CHANGED, c.eventId(), serverId, c.at(), engine);
        o.add("previous_state", state(engine.config(), c.from()));
        o.addProperty("previous_state_lasted_seconds", c.previousStateAgeTicks() / 20);
        o.addProperty("direction", c.to().ordinal() > c.from().ordinal() ? "worsened" : "improved");
        o.addProperty("cause", c.cause().id());
        o.addProperty("actor", c.actor());
        o.addProperty("message", text(engine, c.arrival(), c.from()));
        o.add("effects", effects(engine.config().state(c.to()).effects()));
        o.add("server", server(info));
        return o;
    }

    public static JsonObject tierChanged(WorldEngine engine, TierChange c, String serverId, ServerInfo info) {
        JsonObject o = base(TIER_CHANGED, c.eventId(), serverId, c.at(), engine);
        StateDefinition def = engine.config().state(c.state());
        o.add("previous_tier", def.tier(c.fromTier()).map(WebhookPayloads::tier).orElse(null));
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

    static JsonObject hardship(WorldEngine engine, String event, MessageVariant message, Map<String, String> extra, Consumer<JsonObject> fields,
                               String serverId, ServerInfo info) {
        JsonObject o = base(event, UUID.randomUUID().toString(), serverId, Instant.now(), engine);
        String text = null;
        if (message != null) {
            Map<String, String> values = DisplayText.values(engine, null, null);
            values.putAll(extra);
            text = message.primaryText();
            // plain() leaves the player out of a greeting; here the names are the news.
            text = DisplayText.plain(text.replace("{player}", extra.getOrDefault("player", "")), values);
        }
        o.addProperty("message", text == null || text.isEmpty() ? null : text);
        fields.accept(o);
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
        o.add("tier", engine.currentTier().isPresent() ? tier(engine.currentTier().get()) : JsonNull.INSTANCE);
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

    static JsonObject tier(Tier t) {
        JsonObject o = new JsonObject();
        o.addProperty("id", t.id());
        o.addProperty("name", t.name());
        o.addProperty("number", t.number());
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
