package com.feastandfamine.common.webhook;

import com.feastandfamine.api.FeastAndFamineApi;
import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.WebhookSettings;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.function.Consumer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sends HungerCore-compatible webhooks: {@code POST <url>} with a JSON body
 * {@code {"event": ..., ...}} and the header {@code x-webhook-token: <token>}, exactly what
 * {@code hungercore.webhook.WebhookClient} sends and {@code hungercore.webhook.WebhookServer}
 * authenticates.
 *
 * <p>Events: {@code faf_state_changed}, {@code faf_tier_changed} (Balance and Plenty aging; at
 * most two per visit), {@code faf_transition_warning}, {@code faf_surge_started}, {@code faf_surge_ended},
 * {@code faf_scourge_warning}, {@code faf_scourge_appeared}, {@code faf_scourge_defeated},
 * {@code faf_bounty_completed} and {@code faf_webhook_test}.
 *
 * <p>Bodies are built on the server thread. Every URL has its own queue and daemon thread, with
 * bounded retries, so an endpoint that does not answer delays only itself. A retry comes before
 * later events for the same URL, so they arrive in order. Delivery is at-least-once and best-effort; receivers can de-duplicate by {@code event_id}.
 */
public final class WebhookPublisher implements EngineListener {

    public static final String TOKEN_HEADER = "x-webhook-token";

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private final WorldEngine engine;
    private final WebhookPayloads.ServerInfo info;
    private final Logger logger;
    /** One queue per URL. Its thread ends after a while without deliveries. */
    private final Map<String, ExecutorService> queues = new ConcurrentHashMap<>();
    private final HttpClient http;

    private volatile WebhookSettings settings;
    private volatile boolean debug;
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicReference<String> lastResult = new AtomicReference<>("none yet");

    public WebhookPublisher(WorldEngine engine, WebhookPayloads.ServerInfo info, Logger logger) {
        this.engine = engine;
        this.info = info;
        this.logger = logger;
        // HTTP/1.1: the default h2c upgrade offer is rejected by uvicorn (HungerCore/HungerNet Bot).
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10)).build();
        applyConfig();
    }

    private static ExecutorService newQueue(String url) {
        ThreadPoolExecutor queue = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "FeastAndFamine-Webhooks");
            t.setDaemon(true);
            return t;
        });
        queue.allowCoreThreadTimeOut(true);
        return queue;
    }

    @Override
    public void onConfigApplied() {
        applyConfig();
    }

    private void applyConfig() {
        settings = engine.config().webhooks();
        debug = engine.config().debug();
    }

    @Override
    public void onStateEntered(StateChange change) {
        WebhookSettings s = settings;
        if (!wanted(s)) return;
        publish(WebhookPayloads.STATE_CHANGED, WebhookPayloads.stateChanged(engine, change, s.serverId(), info));
    }

    @Override
    public void onTierChanged(TierChange change) {
        WebhookSettings s = settings;
        if (!wanted(s)) return;
        publish(WebhookPayloads.TIER_CHANGED, WebhookPayloads.tierChanged(engine, change, s.serverId(), info));
    }

    @Override
    public void onTransitionWarning(TransitionWarning warning) {
        WebhookSettings s = settings;
        if (!wanted(s)) return;
        publish(WebhookPayloads.TRANSITION_WARNING, WebhookPayloads.transitionWarning(engine, warning, s.serverId(), info));
    }

    /**
     * Sends one of the hardship events ({@code faf_surge_*}, {@code faf_scourge_*}, {@code faf_bounty_completed}).
     *
     * @param values placeholders of {@code message} in addition to the usual ones
     * @param fields adds what is special about this event
     */
    public void hardship(String event, MessageVariant message, Map<String, String> values, Consumer<JsonObject> fields) {
        WebhookSettings s = settings;
        if (!wanted(s)) return;
        publish(event, WebhookPayloads.hardship(engine, event, message, values, fields, s.serverId(), info));
    }

    /** Whether anybody wants events: an endpoint, or another mod ({@link FeastAndFamineApi}). */
    private static boolean wanted(WebhookSettings s) {
        return s.enabled() || FeastAndFamineApi.heard();
    }

    /** Sends {@code faf_webhook_test}. Returns the number of endpoints and mods that get it. */
    public int sendTest(String actor) {
        WebhookSettings s = settings;
        if (!wanted(s)) return 0;
        return publish(WebhookPayloads.WEBHOOK_TEST, WebhookPayloads.webhookTest(engine, actor, s.serverId(), info));
    }

    /** Tells other mods, and queues {@code body} for every endpoint that accepts {@code event}; returns how many get it. */
    public int publish(String event, JsonObject body) {
        WebhookSettings s = settings;
        String json = GSON.toJson(body);
        int queued = FeastAndFamineApi.event(json, e -> logger.warn("Another mod failed on " + event + ": " + e));
        if (!s.enabled()) return queued;
        for (WebhookSettings.Endpoint endpoint : s.endpoints()) {
            if (!endpoint.accepts(event)) continue;
            queued++;
            queues.computeIfAbsent(endpoint.url(), WebhookPublisher::newQueue).execute(() -> deliver(endpoint, event, json, s));
        }
        return queued;
    }

    /** Runs on the endpoint's own thread, which waits between attempts so that nothing overtakes. */
    private void deliver(WebhookSettings.Endpoint endpoint, String event, String json, WebhookSettings s) {
        try {
            int attempt = 1;
            while (!attempt(endpoint, event, json, attempt, s)) {
                attempt++;
                TimeUnit.SECONDS.sleep(s.retryDelaySeconds());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the server stops
        }
    }

    /** {@code false} if it should be tried again. */
    private boolean attempt(WebhookSettings.Endpoint endpoint, String event, String json, int attempt,
                            WebhookSettings s) throws InterruptedException {
        String outcome;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.url()))
                    .timeout(Duration.ofSeconds(s.timeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header(TOKEN_HEADER, endpoint.token())
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                delivered.incrementAndGet();
                lastResult.set(event + " -> " + endpoint.url() + ": HTTP " + status);
                if (debug) logger.debug("Webhook " + event + " delivered to " + endpoint.url() + " (HTTP " + status + ")");
                return true;
            }
            outcome = "HTTP " + status;
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                // Client errors (bad token, bad payload) do not get better with retries.
                fail(endpoint, event, outcome, attempt, true);
                return true;
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        if (attempt >= s.maxAttempts()) {
            fail(endpoint, event, outcome, attempt, false);
            return true;
        }
        if (debug) logger.debug("Webhook " + event + " to " + endpoint.url() + " failed (" + outcome + "), retrying");
        return false;
    }

    private void fail(WebhookSettings.Endpoint endpoint, String event, String outcome, int attempts, boolean permanent) {
        failed.incrementAndGet();
        lastResult.set(event + " -> " + endpoint.url() + ": failed (" + outcome + ")");
        logger.warn("Webhook " + event + " to " + endpoint.url() + " failed after " + attempts + " attempt(s): " + outcome
                + (permanent ? " (not retried)" : ""));
    }

    public long deliveredCount() { return delivered.get(); }
    public long failedCount() { return failed.get(); }
    public String lastResult() { return lastResult.get(); }

    /** Lets queued deliveries finish for up to {@code waitMillis} in all, then stops. */
    public void close(long waitMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        queues.values().forEach(ExecutorService::shutdown);
        try {
            for (ExecutorService queue : queues.values()) {
                queue.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        queues.values().forEach(ExecutorService::shutdownNow);
    }
}
