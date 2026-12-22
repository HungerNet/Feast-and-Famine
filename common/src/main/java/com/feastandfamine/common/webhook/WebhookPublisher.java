package com.feastandfamine.common.webhook;

import com.feastandfamine.common.Logger;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sends HungerCore-compatible webhooks: {@code POST <url>} with a JSON body
 * {@code {"event": ..., ...}} and the header {@code x-webhook-token: <token>}, exactly what
 * {@code hungercore.webhook.WebhookClient} sends and {@code hungercore.webhook.WebhookServer}
 * (used by HungerNet Bot) authenticates.
 *
 * <p>Events: {@code faf_state_changed}, {@code faf_tier_changed} (Balance and Plenty aging; at
 * most two per visit), {@code faf_transition_warning} and {@code faf_webhook_test}.
 *
 * <p>Bodies are built on the server thread. Every URL has its own queue and daemon thread, with
 * bounded retries, so an endpoint that does not answer delays only itself. Delivery is
 * at-least-once and best-effort; receivers can de-duplicate by {@code event_id}.
 */
public final class WebhookPublisher implements EngineListener {

    public static final String TOKEN_HEADER = "x-webhook-token";

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private final WorldEngine engine;
    private final WebhookPayloads.ServerInfo info;
    private final Logger logger;
    /** One queue per URL. Its thread ends after a while without deliveries. */
    private final Map<String, ScheduledExecutorService> queues = new ConcurrentHashMap<>();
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

    private static ScheduledExecutorService newQueue(String url) {
        ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "FeastAndFamine-Webhooks");
            t.setDaemon(true);
            return t;
        });
        queue.setKeepAliveTime(30, TimeUnit.SECONDS);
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
        if (!s.enabled()) return;
        publish(WebhookPayloads.STATE_CHANGED, WebhookPayloads.stateChanged(engine, change, s.serverId(), info));
    }

    @Override
    public void onTierChanged(TierChange change) {
        WebhookSettings s = settings;
        if (!s.enabled()) return;
        publish(WebhookPayloads.TIER_CHANGED, WebhookPayloads.tierChanged(engine, change, s.serverId(), info));
    }

    @Override
    public void onTransitionWarning(TransitionWarning warning) {
        WebhookSettings s = settings;
        if (!s.enabled()) return;
        publish(WebhookPayloads.TRANSITION_WARNING, WebhookPayloads.transitionWarning(engine, warning, s.serverId(), info));
    }

    /** Sends {@code faf_webhook_test}. Returns the number of endpoints it was queued for. */
    public int sendTest(String actor) {
        WebhookSettings s = settings;
        if (!s.enabled()) return 0;
        return publish(WebhookPayloads.WEBHOOK_TEST, WebhookPayloads.webhookTest(engine, actor, s.serverId(), info));
    }

    /** Queues {@code body} for every endpoint that accepts {@code event}; returns how many. */
    public int publish(String event, JsonObject body) {
        WebhookSettings s = settings;
        String json = GSON.toJson(body);
        int queued = 0;
        for (WebhookSettings.Endpoint endpoint : s.endpoints()) {
            if (!endpoint.accepts(event)) continue;
            queued++;
            ScheduledExecutorService queue = queues.computeIfAbsent(endpoint.url(), WebhookPublisher::newQueue);
            queue.execute(() -> attempt(queue, endpoint, event, json, 1, s));
        }
        return queued;
    }

    private void attempt(ScheduledExecutorService queue, WebhookSettings.Endpoint endpoint, String event, String json,
                         int attempt, WebhookSettings s) {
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
                return;
            }
            outcome = "HTTP " + status;
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                // Client errors (bad token, bad payload) do not get better with retries.
                fail(endpoint, event, outcome, attempt, true);
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        if (attempt < s.maxAttempts() && !queue.isShutdown()) {
            if (debug) logger.debug("Webhook " + event + " to " + endpoint.url() + " failed (" + outcome + "), retrying");
            queue.schedule(() -> attempt(queue, endpoint, event, json, attempt + 1, s), s.retryDelaySeconds(), TimeUnit.SECONDS);
        } else {
            fail(endpoint, event, outcome, attempt, false);
        }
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
        queues.values().forEach(ScheduledExecutorService::shutdown);
        try {
            for (ScheduledExecutorService queue : queues.values()) {
                queue.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        queues.values().forEach(ScheduledExecutorService::shutdownNow);
    }
}
