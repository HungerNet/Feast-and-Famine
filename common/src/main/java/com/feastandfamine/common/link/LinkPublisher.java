package com.feastandfamine.common.link;

import com.feastandfamine.common.Logger;
import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.engine.EngineListener;
import com.feastandfamine.common.engine.StateChange;
import com.feastandfamine.common.engine.TierChange;
import com.feastandfamine.common.engine.TransitionWarning;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The optional link to a website: sends {@link LinkSnapshot} to {@code POST
 * <api-url>/minecraft/bridge/feast-and-famine} with the token from {@link LinkToken}. Without a
 * token it does nothing at all: no thread, no request.
 *
 * <p>Snapshots are built on the server thread, at once after a change and otherwise once a minute.
 * They are sent by one daemon thread, which also repeats the latest one when an empty server is
 * paused and does not tick, and says that it is. Only the latest matters, so nothing is queued or retried in between.
 *
 * <p>Redirects are not followed: the token only ever goes to the configured address.
 */
public final class LinkPublisher implements EngineListener {

    public static final String PATH = "/minecraft/bridge/feast-and-famine";
    static final int REFRESH_TICKS = 1_200;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** A refused token does not get better on its own, but it may be created again. */
    private static final Duration AFTER_REFUSAL = Duration.ofMinutes(10);
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private record Outgoing(URI url, String token, String body, boolean paused) {
        /** The same, from a server that has stopped ticking since. */
        Outgoing asPaused(long ageSeconds) {
            JsonObject now = GSON.fromJson(body, JsonObject.class);
            if (now.get("world") instanceof JsonObject world) {
                world.addProperty("age_seconds", ageSeconds);
                world.addProperty("paused", true);
            }
            return new Outgoing(url, token, GSON.toJson(now), true);
        }
    }

    private final WorldEngine engine;
    private final Supplier<LinkSnapshot.Server> server;
    private final LinkToken file;
    private final Logger logger;
    private final long repeatMillis;

    private String token;
    private ScheduledExecutorService sender;
    private volatile HttpClient http;
    private int ticks;
    private boolean changed;
    private boolean surge;
    private List<String> champions = List.of();

    private final AtomicBoolean queued = new AtomicBoolean();
    private final AtomicReference<Outgoing> latest = new AtomicReference<>();
    private volatile long lastAttempt;
    private volatile Instant refusedUntil = Instant.MIN;
    private volatile String problem;
    private volatile String connectedTo;
    private volatile Instant lastSent;

    public LinkPublisher(WorldEngine engine, Supplier<LinkSnapshot.Server> server, Logger logger) {
        this(engine, server, logger, 60_000);
    }

    /** @param repeatMillis how often the latest snapshot is sent again when there is no newer one */
    public LinkPublisher(WorldEngine engine, Supplier<LinkSnapshot.Server> server, Logger logger, long repeatMillis) {
        this.engine = engine;
        this.server = server;
        this.logger = logger;
        this.repeatMillis = repeatMillis;
        this.file = new LinkToken(engine.configDir());
    }

    // --- server thread -------------------------------------------------------------------------

    /** Reads the token; call once the engine has started. */
    public void start() {
        try {
            token = file.read();
        } catch (IOException e) {
            problem = message(e);
            logger.warn("Link: " + problem);
        }
        if (token != null) open();
    }

    public void tick() {
        if (token == null) return;
        ticks++;
        Outgoing last = latest.get();
        if (last != null && last.paused()) changed = true; // it goes on
        if (ticks % 20 == 0) {
            LinkSnapshot.Server now = server.get();
            if (now.surge() != surge || !now.champions().equals(champions)) changed = true;
        }
        if (changed || ticks >= REFRESH_TICKS) publish();
    }

    @Override public void onStateEntered(StateChange change) { changed(); }
    @Override public void onTierChanged(TierChange change) { changed(); }
    @Override public void onTransitionWarning(TransitionWarning warning) { changed(); }
    @Override public void onPendingCancelled(WorldState target, String actor) { changed(); }
    @Override public void onConfigApplied() { changed(); }

    private void changed() {
        changed = true;
        // From the console of a paused server: the next tick may be hours away.
        if (token != null && sender != null && engine.standsStill()) publish();
    }

    private void publish() {
        changed = false;
        ticks = 0;
        // Built-in values are not what the owner configured, so the website keeps the last ones it has.
        if (!engine.isStarted() || engine.usingFallbackConfig()) return;
        LinkSnapshot.Server now = server.get();
        surge = now.surge();
        champions = now.champions();
        latest.set(new Outgoing(URI.create(engine.config().link().apiUrl() + PATH), token, GSON.toJson(LinkSnapshot.build(engine, now)), engine.standsStill()));
        sendSoon();
    }

    /** Saves the token and sends at once. */
    public void setUp(String newToken) throws IOException {
        file.save(newToken);
        close(0);
        forget();
        token = newToken;
        open();
        publish();
    }

    /** Ends the link. False when there was none. */
    public boolean remove() throws IOException {
        boolean had = file.delete();
        close(0);
        forget();
        return had;
    }

    /** Sends the current values now, also after a refusal. */
    public void sendNow() {
        refusedUntil = Instant.MIN;
        publish();
    }

    private void forget() {
        token = null;
        latest.set(null);
        problem = null;
        connectedTo = null;
        lastSent = null;
        refusedUntil = Instant.MIN;
        lastAttempt = 0;
    }

    private void open() {
        // HTTP/1.1: the default h2c upgrade offer is rejected by uvicorn.
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        sender = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "FeastAndFamine-Link");
            t.setDaemon(true);
            return t;
        });
        long step = Math.max(1, repeatMillis / 4);
        sender.scheduleWithFixedDelay(() -> {
            Outgoing last = latest.get();
            boolean stopped = last != null && !last.paused() && engine.standsStill()
                    && latest.compareAndSet(last, last.asPaused(engine.stateAgeTicks() / Timing.TICKS_PER_SECOND));
            if (stopped || System.currentTimeMillis() - lastAttempt >= repeatMillis) send();
        }, step, step, TimeUnit.MILLISECONDS);
        changed = true;
    }

    /** Lets a request that is on its way finish for up to {@code waitMillis}. */
    public void close(long waitMillis) {
        if (sender == null) return;
        sender.shutdown();
        try {
            if (waitMillis > 0) sender.awaitTermination(waitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        sender.shutdownNow();
        http.shutdownNow();
        sender = null;
        http = null;
        queued.set(false);
    }

    // --- the link's own thread -----------------------------------------------------------------

    private void sendSoon() {
        if (!queued.compareAndSet(false, true)) return;
        try {
            sender.execute(() -> {
                queued.set(false);
                send();
            });
        } catch (RejectedExecutionException e) {
            queued.set(false);
        }
    }

    private void send() {
        Outgoing out = latest.get();
        HttpClient client = http;
        if (out == null || client == null || Instant.now().isBefore(refusedUntil)) return;
        lastAttempt = System.currentTimeMillis();
        try {
            HttpRequest request = HttpRequest.newBuilder(out.url())
                    .timeout(TIMEOUT)
                    .header("Authorization", "Bearer " + out.token())
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "FeastAndFamine")
                    .POST(HttpRequest.BodyPublishers.ofString(out.body(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject answer = json(response.body());
            int status = response.statusCode();
            Outgoing last = latest.get();
            if (last == null || !last.token().equals(out.token())) return; // unlinked meanwhile
            if (status / 100 == 2 && answer != null) {
                String name = text(answer, "server", "the website");
                if (connectedTo == null || problem != null) logger.info("Linked: the website shows this configuration as " + name);
                connectedTo = name;
                problem = null;
                lastSent = Instant.now();
                return;
            }
            if (status == 401 || status == 403) {
                refusedUntil = Instant.now().plus(AFTER_REFUSAL);
                failed("the token was refused. Create a new one and run: faf link setup <token>");
            } else if (status / 100 == 2) {
                failed("the answer is not from HungerNet's API; check api-url in link.yaml");
            } else {
                failed(text(answer, "message", "HTTP " + status));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the server stops, or the link ended
        } catch (IOException | RuntimeException e) {
            if (latest.get() != null && http == client) failed("the website cannot be reached (" + message(e) + ")");
        }
    }

    /** Logged once until it works again, not every minute. */
    private void failed(String why) {
        if (!why.equals(problem)) logger.warn("Link: " + why);
        problem = why;
    }

    private static JsonObject json(String body) {
        try {
            JsonElement parsed = GSON.fromJson(body, JsonElement.class);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static String text(JsonObject object, String name, String fallback) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    // --- status --------------------------------------------------------------------------------

    public boolean linked() { return token != null; }
    /** What went wrong last, or null. */
    public String problem() { return problem; }
    /** The server's name on the website once it has answered, or null. */
    public String connectedTo() { return connectedTo; }
    public Instant lastSent() { return lastSent; }
}
