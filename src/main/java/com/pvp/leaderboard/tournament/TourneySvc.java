package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import com.pvp.leaderboard.service.PvpApi;
import com.pvp.leaderboard.service.socket.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.inject.*;
import javax.swing.*;
import net.runelite.api.Client;
import static com.pvp.leaderboard.util.JsonLenient.*;

@Singleton
public class TourneySvc
{
    private final SocketMgr socket;
    private final SocketBus bus;
    public final TfsSvc tfs;
    private final CopyOnWriteArrayList<TournamentEventListener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean started = false;
    /** The tournament whose standings the sub-tab is watching (re-subscribed on reconnect). */
    private volatile String subscribedTo;
    /** Its rows and tier labels from the last full frame and the deltas on it, and their {@code seq} (-1: none). */
    private List<StandingsRow> rows = Collections.emptyList();
    private List<String> labels = Collections.emptyList();
    private long seq = -1;
    /** A re-subscribe was sent since the last full frame. */
    private boolean resent;
    /** The PC clock and its elapsed-time counter, in ms. */
    private final LongSupplier wall, mono;
    /** The server's time minus the elapsed-time counter, from the last event list or state that carried it;
     *  {@code Long.MIN_VALUE} before one. */
    private volatile long offset = Long.MIN_VALUE;
    /** Reads a Team From Scratch event's board file: its id and the ETag held, to the file and its ETag. */
    private volatile BiFunction<String, String, CompletableFuture<PvpApi.Feed>> boards = (t, e) -> CompletableFuture.completedFuture(null);

    @Inject
    public TourneySvc(SocketMgr socket, SocketBus bus)
    {
        this(socket, bus, System::currentTimeMillis, () -> System.nanoTime() / 1_000_000L);
    }

    TourneySvc(SocketMgr socket, SocketBus bus, LongSupplier wall, LongSupplier mono)
    {
        this.socket = socket;
        this.bus = bus;
        this.wall = wall;
        this.mono = mono;
        tfs = new TfsSvc(socket, bus);
        tfs.now = this::nowMs;
        tfs.status = this::status;
    }

    /** The server's time in ms: the last {@code now} of an event list or state run on by the elapsed-time counter; the
     *  PC clock before the first. */
    public long nowMs()
    {
        long o = offset;
        return o == Long.MIN_VALUE ? wall.getAsLong() : mono.getAsLong() + o;
    }

    public void addListener(TournamentEventListener listener)
    {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(TournamentEventListener listener)
    {
        listeners.remove(listener);
    }

    public synchronized void start()
    {
        if (started) return;
        started = true;
        bus.register("tournament/list_response", this::handleList);
        bus.register("tournament/registered", this::handleRegistered);
        bus.register("tournament/withdrawn", this::handleWithdrawn);
        bus.register("tournament/state", this::handleState);
        bus.register("tournament/standings", this::handleStandings);
        bus.register("tournament/standings_delta", this::handleDelta);
        bus.register("tournament/match_assigned", this::handleMatchAssigned);
        bus.register("tournament/opponent_highlight", this::handleHighlight);
        bus.register("tournament/opponent_highlight_clear", this::handleHighlightClear);
        bus.register("tournament/bye", this::handleBye);
        bus.register("tournament/round_end_check", this::handleRoundEndCheck);
        bus.register("tournament/removed", this::handleRemoved);
        bus.register("tournament/cancelled", this::handleCancelled);
        bus.register("tournament/finished", this::handleFinished);
        bus.register("tournament/gear_check", this::handleGearCheck);
        bus.register("tournament/gear_ack", this::handleGearAck);
        bus.register("tournament/no_show_recorded", series(TournamentEventListener::onNoShowRecorded));
        bus.register("tournament/no_show_reported", series(TournamentEventListener::onNoShowReported));
        bus.register("tournament/here_recorded", series((l, tid, sid, at) -> l.onHereRecorded(tid, sid)));
        bus.register("tournament/opponent_here", series((l, tid, sid, at) -> l.onOpponentHere(tid, sid)));
        bus.register("tournament/reentered", this::handleReentered);
        bus.register("tournament/result_changed", this::handleResultChanged);
        bus.register("tournament/world_warning", this::handleWorldWarning);
        bus.register("error/tournament", this::handleError);
        socket.addResyncListener(this::onReconnect);
        tfs.start();
    }

    /** Team From Scratch's watcher, on this service's clock; its boxes with a button go to {@code hold}, its notices to
     *  {@code notices}, its price files are read with {@code fetch}, {@code opener} opens the side panel at an event once
     *  {@code busy} is false, and {@code odd} tells a world that is not a normal one. */
    public TfsWatch tfsWatch(Client client, IntUnaryOperator canon, TfsSvc.Hold hold,
        Consumer<Supplier<String[]>> notices, Function<String, CompletableFuture<JsonObject>> fetch, BooleanSupplier busy,
        Consumer<String> opener, IntPredicate odd)
    {
        tfs.hold = hold;
        tfs.notices = notices;
        tfs.fetch = fetch;
        tfs.busy = busy;
        tfs.opener = opener;
        TfsWatch w = new TfsWatch(client, canon, tfs, hold, odd);
        w.now = tfs.now;
        return w;
    }

    /** Team From Scratch boards are read with {@code fetch}. */
    public void boards(BiFunction<String, String, CompletableFuture<PvpApi.Feed>> fetch)
    {
        boards = fetch;
    }

    /** Event {@code tid}'s board file, sent with {@code etag}; {@code null} for no file. */
    public CompletableFuture<PvpApi.Feed> board(String tid, String etag)
    {
        return boards.apply(tid, etag);
    }

    /** Team From Scratch's gains for the +GP text go to {@code sink}. */
    public void gains(BiConsumer<String, Long> sink)
    {
        tfs.gains = sink;
    }

    private void onReconnect()
    {
        status();
        tfs.resend();
        String sub = subscribedTo;
        if (sub != null) subscribe(sub);
        // The sub-tab re-asks for the list it could not send while
        // the socket was down (SocketMgr.send drops without a socket).
        fire(TournamentEventListener::onConnected);
    }

    /** {@code true} while the socket is open: the sub-tab waits
     *  with "Connecting…" instead of sending frames the manager would drop,
     *  and re-asks from {@link TournamentEventListener#onConnected()}. */
    public boolean isConnected()
    {
        return socket.isConnected();
    }

    // ---- outbound ----
    private static JsonObject withId(String tournamentId)
    {
        var d = new JsonObject();
        d.addProperty("tournament_id", tournamentId);
        return d;
    }

    private static String tid(JsonObject d)
    {
        return optString(d, "tournament_id");
    }

    private static boolean blank(String s)
    {
        return s == null || s.trim().isEmpty();
    }

    public void list()
    {
        socket.send("tournament/list", caps(new JsonObject(), "tfs1", "tfs2"));
    }

    private static JsonArray caps()
    {
        var a = new JsonArray();
        a.add("gear1");
        return a;
    }

    private static JsonObject caps(JsonObject d, String... c)
    {
        var a = new JsonArray();
        for (String s : c) a.add(s);
        d.add("caps", a);
        return d;
    }

    public void register(String tournamentId, String region)
    {
        JsonObject d = withId(tournamentId);
        if (!blank(region)) d.addProperty("region", region);
        d.add("caps", caps());
        socket.send("tournament/register", d);
    }

    public void withdraw(String tournamentId)
    {
        socket.send("tournament/withdraw", withId(tournamentId));
    }

    public void status()
    {
        socket.send("tournament/status", caps(new JsonObject(), "gear1", "tfs1", "tfs2"));
    }

    public void subscribe(String tournamentId)
    {
        synchronized (this)
        {
            subscribedTo = tournamentId;
            seq = -1;
            resent = false;
        }
        sendSubscribe(tournamentId);
    }

    private void sendSubscribe(String tournamentId)
    {
        JsonObject d = withId(tournamentId);
        d.addProperty("deltas", 1);
        socket.send("tournament/subscribe", caps(d, "tfs1", "tfs2"));
    }

    public void unsubscribe(String tournamentId)
    {
        if (tournamentId.equals(subscribedTo)) subscribedTo = null;
        socket.send("tournament/unsubscribe", withId(tournamentId));
    }

    private static JsonObject inSeries(String tournamentId, String seriesId)
    {
        JsonObject d = withId(tournamentId);
        d.addProperty("series_id", seriesId);
        return d;
    }

    public void inCombat(String tournamentId, String seriesId)
    {
        socket.send("tournament/in_combat", inSeries(tournamentId, seriesId));
    }

    public void noShow(String tournamentId, String seriesId)
    {
        socket.send("tournament/no_show", inSeries(tournamentId, seriesId));
    }

    public void here(String tournamentId, String seriesId)
    {
        socket.send("tournament/here", inSeries(tournamentId, seriesId));
    }

    /** {@code tournament/world}: the world the player is in while the series is open. */
    public void world(String tournamentId, String seriesId, int world)
    {
        JsonObject d = inSeries(tournamentId, seriesId);
        d.addProperty("world", world);
        socket.send("tournament/world", d);
    }

    private static void putVerdict(JsonObject d, GearDiff diff, boolean ok)
    {
        d.addProperty("ok", ok);
        d.addProperty("build_ok", diff.buildOk);
        d.addProperty("missing", diff.missing.size());
        d.addProperty("extra", diff.extra.size());
        d.addProperty("spellbook_ok", diff.spellbookOk);
        JsonArray triples = diff.wireDiff();
        if (triples.size() > 0) d.add("diff", triples);
    }

    public void gearStatus(String tournamentId, String digest, GearDiff diff, String source, boolean ok)
    {
        if (blank(tournamentId) || blank(digest) || diff == null) return;
        JsonObject d = withId(tournamentId);
        d.addProperty("digest", digest);
        putVerdict(d, diff, ok);
        d.addProperty("source", blank(source) ? GearKit.SOURCE_CONTAINERS : source);
        socket.send("tournament/gear_status", d);
    }

    // ---- inbound ----
    private void handleList(JsonObject d)
    {
        clock(d);
        List<Tourney> rows = Tourney.listOf(optArray(d, "tournaments")), tfsRows = Tourney.listOf(optArray(d, "tfs"));
        fire(l -> l.onTournamentList(rows));
        fire(l -> l.onTfsList(tfsRows));
    }

    /** The service's time from {@code d}'s {@code now}, the server's epoch seconds, when it carries one. */
    private void clock(JsonObject d)
    {
        long now = optLong(d, "now", 0L);
        if (now > 0)
        {
            offset = now * 1000L - mono.getAsLong();
        }
    }

    private void handleRegistered(JsonObject d)
    {
        // the meeting rides beside the event on this push
        JsonObject o = optObject(d, "tournament");
        JsonObject meeting = optObject(d, "meeting");
        if (o != null && meeting != null && Tourney.meetingWorld(o) == null) o.add("meeting", meeting);
        // a late join or a re-entry names the round it plays from
        String join = optBool(d, "late", false) ? "late" : optBool(d, "reentry", false) ? "reenter" : null;
        int round = optInt(d, "round", 0);
        if (o != null && join != null && round > 0)
        {
            o.addProperty("my_join", join);
            o.addProperty("join_round", round);
        }
        Tourney t = Tourney.fromJson(o);
        if (t == null) return;
        String status = optString(optObject(d, "registration"), "status", "registered");
        fire(l -> l.onRegistered(t, status));
    }

    private void handleWithdrawn(JsonObject d)
    {
        String tid = tid(d);
        if (tid.isEmpty()) return;
        fire(l -> l.onWithdrawn(tid));
    }

    private void handleState(JsonObject d)
    {
        clock(d);
        List<Tourney> regs = Tourney.listOf(optArray(d, "registrations"));
        JsonObject a = optObject(d, "active");
        LiveTourney active = LiveTourney.fromJson(a);
        if (active != null && active.isRunning()) tfs.opening(active.tournamentId);
        fire(l -> l.onTournamentState(regs, active));
        JsonObject end = optObject(a, "round_end");
        if (active != null && end != null) roundEnd(active.tournamentId, end);
    }

    private void handleStandings(JsonObject d)
    {
        TourneyBoard s = TourneyBoard.fromJson(d);
        if (s == null) return;
        synchronized (this)
        {
            if (s.tournamentId.equals(subscribedTo))
            {
                rows = s.rows;
                labels = StandingsRow.tierLabels(d);
                seq = optLong(d, "seq", -1L);
                resent = false;
            }
        }
        fire(l -> l.onStandings(s));
    }

    /** A delta on the subscribed event's list: applied when its {@code base_seq} is the list's {@code seq}, else one
     *  re-subscribe until the next full frame. */
    private void handleDelta(JsonObject d)
    {
        String tid = tid(d);
        TourneyBoard s;
        synchronized (this)
        {
            if (!tid.equals(subscribedTo)) return;
            if (seq < 0 || optLong(d, "base_seq", -1L) != seq)
            {
                if (resent) return;
                resent = true;
                s = null;
            }
            else
            {
                rows = merge(rows, StandingsRow.fromArray(optArray(d, "rows"), labels), optArray(d, "removed"));
                seq = optLong(d, "seq", -1L);
                s = TourneyBoard.of(d, rows);
            }
        }
        if (s != null)
        {
            fire(l -> l.onStandings(s));
            return;
        }
        sendSubscribe(tid);
    }

    /** {@code rows} with {@code changed} put in by key and the {@code removed} keys taken out, in rank order;
     *  {@code rows} itself when there is neither. */
    private static List<StandingsRow> merge(List<StandingsRow> rows, List<StandingsRow> changed, JsonArray removed)
    {
        if (changed.isEmpty() && removed.size() == 0) return rows;
        Map<String, StandingsRow> byKey = new LinkedHashMap<>();
        for (StandingsRow r : rows) byKey.put(r.k, r);
        for (StandingsRow r : changed) byKey.put(r.k, r);
        for (JsonElement e : removed) byKey.remove(str(e));
        List<StandingsRow> out = new ArrayList<>(byKey.values());
        out.sort(Comparator.comparingInt(r -> r.rank));
        return out;
    }

    private void handleMatchAssigned(JsonObject d)
    {
        String tid = tid(d);
        MatchSeries s = MatchSeries.fromJson(d, tid, optLong(d, "deadline_at", 0L));
        if (s == null || tid.isEmpty())
        {
            return;
        }
        tfs.opening(tid);
        fire(l -> l.onMatchAssigned(s));
    }

    private void handleHighlight(JsonObject d)
    {
        String name = optString(d, "opponent_name");
        if (name.isEmpty()) return;
        String tid = tid(d);
        List<String> listed = MatchSeries.namesOf(d, "opponent_names");
        List<String> names = listed.isEmpty() ? Collections.singletonList(name) : listed;
        fire(l -> l.onOpponentHighlight(tid, name, names));
    }

    private void handleHighlightClear(JsonObject d)
    {
        String tid = tid(d);
        String sid = optString(d, "series_id", null);
        fire(l -> l.onOpponentHighlightClear(tid, sid));
    }

    private void handleBye(JsonObject d)
    {
        String tid = tid(d);
        int round = optInt(d, "round", 0);
        boolean noShow = "no_show".equals(optString(d, "reason"));
        tfs.opening(tid);
        fire(l -> l.onBye(tid, round, noShow));
    }

    private void handleRoundEndCheck(JsonObject d)
    {
        String tid = tid(d);
        if (!tid.isEmpty() && !optString(d, "series_id").isEmpty()) roundEnd(tid, d);
    }

    /** {@code onRoundEndCheck} from a {@code round_end_check} push or a state's {@code active.round_end}. */
    private void roundEnd(String tid, JsonObject d)
    {
        int round = optInt(d, "round", 0);
        String opp = optString(d, "opponent_name", "your opponent");
        long respondBy = optLong(d, "respond_by", 0L);
        String message = Tourney.textOf(d, "message");
        fire(l -> l.onRoundEndCheck(tid, round, opp, respondBy, message));
    }

    private void handleRemoved(JsonObject d)
    {
        String tid = tid(d);
        String status = optString(d, "status", "removed");
        String reason = optString(d, "reason");
        int round = optInt(d, "round", 0);
        fire(l -> l.onRemoved(tid, status, reason, round));
    }

    private void handleCancelled(JsonObject d)
    {
        String tid = tid(d);
        String reason = optString(d, "reason");
        fire(l -> l.onCancelled(tid, reason));
    }

    private void handleFinished(JsonObject d)
    {
        String tid = tid(d);
        JsonObject winners = optObject(d, "winners");
        List<StandingsRow> rows = StandingsRow.fromArray(optArray(d, "standings"), StandingsRow.tierLabels(d));
        fire(l -> l.onFinished(tid, winners, rows));
    }

    private void handleGearCheck(JsonObject d)
    {
        String tid = tid(d);
        if (tid.isEmpty()) return;
        int round = optInt(d, "round", 0);
        long until = optLong(d, "until", 0L);
        fire(l -> l.onGearCheck(tid, round, until));
    }

    private void handleGearAck(JsonObject d)
    {
        String tid = tid(d);
        if (tid.isEmpty()) return;
        boolean ok = optBool(d, "ok", false);
        fire(l -> l.onGearAck(tid, ok));
    }

    /** A listener callback for a push about one series. */
    private interface SeriesPush
    {
        void on(TournamentEventListener l, String tournamentId, String seriesId, long effectiveAtS);
    }

    /** The push's ids and {@code effective_at} (0 when missing) to {@code p}; dropped without both ids. */
    private Consumer<JsonObject> series(SeriesPush p)
    {
        return d ->
        {
            String tid = tid(d), sid = optString(d, "series_id");
            long at = optLong(d, "effective_at", 0L);
            if (!tid.isEmpty() && !sid.isEmpty()) fire(l -> p.on(l, tid, sid, at));
        };
    }

    private void handleReentered(JsonObject d)
    {
        String tid = tid(d);
        int round = optInt(d, "round", 0);
        if (!tid.isEmpty()) fire(l -> l.onReentered(tid, round));
    }

    private void handleResultChanged(JsonObject d)
    {
        String tid = tid(d), result = optString(d, "result"), winner = optString(d, "winner_name");
        int round = optInt(d, "round", 0);
        if (!tid.isEmpty()) fire(l -> l.onResultChanged(tid, round, result, winner));
    }

    /** The round's text and whether it offers I'm here; dropped without both ids or the text. */
    private void handleWorldWarning(JsonObject d)
    {
        String tid = tid(d), sid = optString(d, "series_id"), text = Tourney.textOf(d, "text");
        int round = optInt(d, "round", 0);
        boolean here = optBool(d, "here", false);
        if (!tid.isEmpty() && !sid.isEmpty() && text != null) fire(l -> l.onWorldWarning(tid, sid, round, text, here));
    }

    private void handleError(JsonObject d)
    {
        String code = optString(d, "code", "UNKNOWN");
        String message = optString(d, "message");
        String cmd = optString(d, "cmd");
        fire(l -> l.onTournamentError(code, message, cmd));
    }

    private void fire(Consumer<TournamentEventListener> fn)
    {
        SwingUtilities.invokeLater(() ->
        {
            for (TournamentEventListener l : listeners)
            {
                try
                {
                    fn.accept(l);
                }
                catch (Exception e)
                {
                }
            }
        });
    }
}
