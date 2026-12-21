package com.pvp.leaderboard.service.socket;

import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.util.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.regex.*;
import javax.annotation.*;
import javax.inject.*;
import lombok.extern.slf4j.*;
import okhttp3.*;
import static java.lang.Math.*;

/**
 * The Events socket: one connection while a player is logged in, the install id and the plugin version in its
 * headers, {@code hello} with the player's name after it opens and when the name changes, and reconnects with a
 * growing, jittered delay. {@link #send} drops a frame while no socket is open.
 */
@Slf4j
@Singleton
public final class SocketMgr {
    public static final int CLOSE_NORMAL = 1000;
    public static final int CLOSE_GOING_AWAY = 1001;
    /** The largest frame the plugin sends, in bytes. */
    public static final int MAX_FRAME = 4096;

    private static final Pattern INSTALL_ID = Pattern.compile(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    /** An open this long resets the retry ladder. */
    static final long STABLE_MS = 30_000L;
    /** The re-sync runs up to this long after an open. */
    static final long RESYNC_MS = 5_000L;
    /** Opens allowed within a minute before the next waits for a retry. */
    static final int OPEN_BURST = 5;

    private final OkHttpClient sharedHttp;
    private final SocketBus bus;
    private final ScheduledExecutorService scheduler;
    private final Gson gson;
    private final LongSupplier clock;
    private final DoubleSupplier random;

    private OkHttpClient pingingClient;
    private WebSocket activeSocket;
    private String activeId;
    private String activeName;
    private int retryAttempt;
    private long openedAtMs;
    private final ArrayDeque<Long> openTimes = new ArrayDeque<>();
    private ScheduledFuture<?> retryJob;
    private ScheduledFuture<?> resyncJob;
    private CompletableFuture<Void> draining;
    private final CopyOnWriteArrayList<Runnable> resyncHooks = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Runnable> stateHooks = new CopyOnWriteArrayList<>();

    @Inject
    public SocketMgr(OkHttpClient sharedHttp, SocketBus bus, ScheduledExecutorService scheduler, Gson gson) {
        this(sharedHttp, bus, scheduler, gson, System::currentTimeMillis, () -> ThreadLocalRandom.current().nextDouble());
    }

    SocketMgr(OkHttpClient sharedHttp, SocketBus bus, ScheduledExecutorService scheduler, Gson gson, LongSupplier clock,
              DoubleSupplier random) {
        this.sharedHttp = sharedHttp;
        this.bus = bus;
        this.scheduler = scheduler;
        this.gson = gson;
        this.clock = clock;
        this.random = random;
    }

    /** Connects with {@code installId}; with the socket already open for it, a new {@code name} is sent as
     *  {@code hello}. A malformed id opens nothing. */
    public synchronized void connect(String installId, String name) {
        if (installId == null || !INSTALL_ID.matcher(installId).matches()) {
            log.warn("SocketMgr: refusing to connect with a malformed install id");
            return;
        }
        String n = NameUtils.normalizeDisplayName(name);
        n = n.isEmpty() ? null : n;
        if (activeSocket != null) {
            if (installId.equals(activeId)) {
                boolean changed = n != null && !n.equals(activeName);
                if (changed) activeName = n;
                if (changed && openedAtMs > 0) hello(activeSocket);
                return;
            }
            closeLocked(CLOSE_NORMAL, "id_change");
        }
        activeId = installId;
        if (n != null) activeName = n;
        if (retryPending()) return;
        cancelRetry();
        openNowOrDeferLocked();
    }

    /** Closes the socket; nothing reconnects until the next {@link #connect}. */
    public synchronized void disconnect() {
        cancelRetry();
        if (resyncJob != null) {
            resyncJob.cancel(false);
            resyncJob = null;
        }
        if (activeSocket != null) closeLocked(CLOSE_GOING_AWAY, "client_logout");
        activeId = null;
        activeName = null;
    }

    public void shutdown() {
        disconnect();
    }

    /** Disconnects; done when the socket has closed, so the frames sent before it are out. */
    public synchronized Future<Void> drain() {
        CompletableFuture<Void> done = activeSocket == null ? CompletableFuture.completedFuture(null) : new CompletableFuture<>();
        draining = done;
        disconnect();
        return done;
    }

    /** Sends one frame: false while no socket is open, for an unlisted cmd or a frame over {@link #MAX_FRAME}. */
    public boolean send(String cmd, JsonObject data) {
        WebSocket snapshot;
        synchronized (this) {
            snapshot = activeSocket;
        }
        if (snapshot == null) {
            return false;
        }
        String wire;
        try {
            wire = SocketProtocol.encode(gson, cmd, data);
        }
        catch (IllegalArgumentException e) {
            log.warn("SocketMgr: refusing to send cmd={}", cmd);
            return false;
        }
        if (wire.getBytes(StandardCharsets.UTF_8).length > MAX_FRAME) {
            log.warn("SocketMgr: refusing to send cmd={} over {} bytes", cmd, MAX_FRAME);
            return false;
        }
        return snapshot.send(wire);
    }

    /** Whether a socket is open or opening. */
    public synchronized boolean isConnected() {
        return activeSocket != null;
    }

    /** Whether the socket is open. */
    public synchronized boolean isOpen() {
        return activeSocket != null && openedAtMs > 0;
    }

    /** {@code l} runs 0-5 s after each open, on the scheduler. */
    public void addResyncListener(Runnable l) {
        if (l != null) resyncHooks.add(l);
    }

    /** {@code l} runs when the socket opens or closes. */
    public void addStateListener(Runnable l) {
        if (l != null) stateHooks.add(l);
    }

    /** The wait before retry {@code attempt}: 1 s up to min(60 s, 2^attempt s), placed by {@code r} in 0-1. */
    static long retryDelayMs(int attempt, double r) {
        return between(1_000L, min(60_000L, 1_000L << min(max(1, attempt), 6)), r);
    }

    /** The wait after a refused connect: 30-90 s. */
    static long refusedDelayMs(double r) {
        return between(30_000L, 90_000L, r);
    }

    static long resyncMs(double r) {
        return between(0L, RESYNC_MS, r);
    }

    private static long between(long lo, long hi, double r) {
        if (hi <= lo) return lo;
        double c = Double.isNaN(r) ? 0.0 : max(0.0, min(1.0, r));
        return lo + round(c * (hi - lo));
    }

    private OkHttpClient pingingClient() {
        if (pingingClient == null) pingingClient = sharedHttp.newBuilder().pingInterval(30, TimeUnit.SECONDS).build();
        return pingingClient;
    }

    private void openLocked() {
        if (activeId == null) return;
        Request req = new Request.Builder()
            .url(PvpConsts.SOCKET_URL)
            .header("User-Agent", PvpConsts.USER_AGENT)
            .header("X-Install-Id", activeId)
            .header("X-Plugin-Version", PvpConsts.VERSION)
            .build();
        openTimes.addLast(clock.getAsLong());
        while (openTimes.size() > OPEN_BURST) openTimes.removeFirst();
        activeSocket = pingingClient().newWebSocket(req, new Listener());
    }

    private void openNowOrDeferLocked() {
        long now = clock.getAsLong();
        while (!openTimes.isEmpty() && now - openTimes.peekFirst() >= 60_000L) openTimes.removeFirst();
        if (openTimes.size() >= OPEN_BURST) {
            scheduleRetry(false);
            return;
        }
        openLocked();
    }

    private void hello(WebSocket ws) {
        if (activeName == null) return;
        var d = new JsonObject();
        d.addProperty("name", activeName);
        ws.send(SocketProtocol.encode(gson, "hello", d));
    }

    private void closeLocked(int code, String reason) {
        try {
            activeSocket.close(code, reason);
        }
        catch (Exception ignored) {
        }
        endLocked(activeSocket);
    }

    /** {@code ws} ended: false when it was not the current socket. */
    private boolean endLocked(WebSocket ws) {
        if (activeSocket != ws) return false;
        activeSocket = null;
        if (openedAtMs > 0L && clock.getAsLong() - openedAtMs >= STABLE_MS) retryAttempt = 0;
        openedAtMs = 0L;
        runAll(stateHooks);
        return true;
    }

    private void runAll(List<Runnable> hooks) {
        for (var l : hooks) {
            try {
                l.run();
            }
            catch (Exception e) {
            }
        }
    }

    private void scheduleResync(WebSocket opened) {
        if (resyncHooks.isEmpty()) return;
        long delay = resyncMs(random.getAsDouble());
        synchronized (this) {
            resyncJob = scheduler.schedule(() -> runResync(opened), delay, TimeUnit.MILLISECONDS);
        }
    }

    private void runResync(WebSocket opened) {
        synchronized (this) {
            if (activeSocket != opened) return;
        }
        runAll(resyncHooks);
    }

    private synchronized void cancelRetry() {
        if (retryJob != null) {
            retryJob.cancel(false);
            retryJob = null;
        }
    }

    private boolean retryPending() {
        return retryJob != null && !retryJob.isDone();
    }

    private synchronized void scheduleRetry(boolean refused) {
        if (activeId == null || retryPending()) return;
        long delay = refused ? refusedDelayMs(random.getAsDouble()) : retryDelayMs(++retryAttempt, random.getAsDouble());
        retryJob = scheduler.schedule(this::retryTick, delay, TimeUnit.MILLISECONDS);
    }

    private synchronized void retryTick() {
        retryJob = null;
        if (activeId == null || activeSocket != null) return;
        openLocked();
    }

    private void ended() {
        CompletableFuture<Void> d;
        synchronized (this) {
            d = draining;
            draining = null;
        }
        if (d != null) d.complete(null);
    }

    private final class Listener extends WebSocketListener {
        public void onOpen(WebSocket webSocket, Response response) {
            boolean current;
            synchronized (SocketMgr.this) {
                current = activeSocket == webSocket;
                if (current) {
                    openedAtMs = clock.getAsLong();
                    hello(webSocket);
                }
            }
            if (!current) return;
            runAll(stateHooks);
            scheduleResync(webSocket);
        }

        public void onMessage(WebSocket webSocket, String text) {
            var cmd = SocketProtocol.decode(gson, text);
            if (cmd == null) {
                return;
            }
            bus.fire(cmd.cmd, cmd.data);
        }

        public void onClosing(WebSocket webSocket, int code, String reason) {
            webSocket.close(code, reason);
        }

        public void onClosed(WebSocket webSocket, int code, String reason) {
            boolean current;
            synchronized (SocketMgr.this) {
                current = endLocked(webSocket);
            }
            ended();
            if (current) scheduleRetry(false);
        }

        public void onFailure(WebSocket webSocket, Throwable t, @Nullable Response response) {
            int status = response == null ? -1 : response.code();
            boolean current;
            synchronized (SocketMgr.this) {
                current = endLocked(webSocket);
            }
            if (response != null) response.close();
            ended();
            if (current) scheduleRetry(status == 403);
        }
    }
}
