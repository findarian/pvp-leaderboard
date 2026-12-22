package com.pvp.leaderboard.tournament;

import lombok.*;
import com.google.gson.*;
import com.pvp.leaderboard.service.socket.*;
import com.pvp.leaderboard.util.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import net.runelite.api.coords.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static java.lang.Math.*;

/** From Scratch over the socket: the player's own team frame ({@code tfs/team}); the lobby teams, the board and the
 *  last search answer of each event seen; the prices; and the counted frames, numbered from the team frame's
 *  {@code seq} and sent in bundles ({@code tfs/batch}) of one event's frames from the queue's head, at most 20 and
 *  3,500 characters: one every 5 s at most, a logout's queue and a death at once, and the start at a random point of
 *  the 10 s after it. A bundle goes when it carries a frame never sent, so the frames not yet acked go again with the
 *  next one; they also go again at a reconnect or a logout, 5 s after an ack naming a {@code conflict} (the frames
 *  from it on stay queued), and after a team frame below the head in flight that comes 5 s or more after its bundle.
 *  Nothing is queued from the event's end; with frames still waiting a minute after it, the team frame is asked for
 *  once. Uses are merged per pair into one frame of at most 100, queued before any
 *  other counted frame, at logout, and otherwise at most every 30 s. A start is taken once its outcome is "applied"
 *  or a team frame at or past its seq says started, and not taken otherwise. An ack's figures go on the held team
 *  frame when its seq is above that frame's. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class TfsSvc {
    /** Holds a box with {@code lines} and one {@code button}, which closes it and runs {@code press}. */
    public interface Hold {
        void hold(Supplier<String[]> lines, String button, Runnable press);
    }

    /** Sends a press's frame. */
    interface Out {
        void press(String cmd, JsonObject d);
    }

    public static final String LABEL = "Team From Scratch", SOLO = "From Scratch";
    static final String OVER = "You are over limit, deposit items";
    /** The start of the over box's line. */
    static final String OVER_BY = "Over the limit: ";
    /** The marked pick-ups show while in combat. */
    static final boolean MARKED_IN_COMBAT = false;
    static final long CV_MAX = 1_000_000_000_000_000L;
    static final int FRAMES = 20, CHARS = 3_500;
    /** The gap between bundles, between use frames, and the start's spread, in ms. */
    static final long BUNDLE_MS = 5_000L, USE_MS = 30_000L, SPREAD_MS = 10_000L;
    private final SocketMgr socket;
    private final SocketBus bus;
    /** The player's team frame of each event they play, and the last search answer of each event. */
    private final Map<String, JsonObject> teams = new ConcurrentHashMap<>(), found = new ConcurrentHashMap<>();
    /** The lobby teams and the board of each event seen. */
    private final Map<String, JsonArray> lobby = new ConcurrentHashMap<>(), boards = new ConcurrentHashMap<>();
    /** The number of each board, and what asks for an event again. */
    private final Map<String, Roster.Held> held = new ConcurrentHashMap<>();
    Consumer<String> again = eid -> { };
    private final Map<String, Long> seqs = new HashMap<>();
    /** The events whose start was sent: that frame's seq, then 0 once taken or -1 once not. */
    private final Map<String, Long> begun = new ConcurrentHashMap<>();
    /** The events whose team was said, those the side panel opened at since the login, and those whose team frame was
     *  asked for after their end. */
    private final Set<String> told = ConcurrentHashMap.newKeySet(), seen = ConcurrentHashMap.newKeySet(), asked = ConcurrentHashMap.newKeySet();
    private final Deque<JsonObject[]> queue = new ArrayDeque<>();
    /** The uses not yet sent: {from, to} to how many, and their event. */
    private final Map<List<Integer>, Integer> uses = new LinkedHashMap<>();
    private String useTid;
    /** When the last bundle went, and the time the next one's pace counts from (0: the next goes at once). */
    private long sentAt, lastAt, usedAt;
    /** The frames not yet acked go with the next bundle, new frames or not. */
    private boolean free;
    /** The start's bundle waits until then. */
    private long heldTo;
    /** The price version read or on its way, the logged-in name, the event the last hello named with no team frame
     *  held, and the event the side panel is to open at. */
    private volatile String priced = "", name = "", named = "", open;
    /** The price version whose parts are arriving, the parts in, their prices, and the version in use. */
    private int partsOf, have;
    private final Set<Integer> got = new HashSet<>();
    private final Map<Integer, Long> parts = new HashMap<>();
    LongSupplier now = System::currentTimeMillis;
    DoubleSupplier rnd = Math::random;
    public Consumer<Supplier<String[]>> notices = l -> {};
    public BooleanSupplier busy = () -> false;
    public Consumer<String> opener = t -> {};
    Out out = this::send;
    public final List<Runnable> changed = new CopyOnWriteArrayList<>();
    public Hold hold = (l, b, p) -> { };
    /** A gain for the +GP text: the teammate's name ({@code null} for the player's own) and its gp. */
    public BiConsumer<String, Long> gains = (n, g) -> { };
    /** The next team frame is the first since the socket was closed: no gain is read from it. */
    private volatile boolean fresh;
    final Map<Integer, Long> prices = new ConcurrentHashMap<>();
    /** The event of the player's own records, and in it: their counted units, charged units and counted units banked,
     *  their gate drops by item and tile, the charged pick-ups of those, and what each use not yet sent took off. */
    private String mine;
    private final Map<Integer, Integer> own = new HashMap<>(), chg = new HashMap<>(), dep = new HashMap<>(), marked = new HashMap<>();
    private final Map<String, Integer> gates = new HashMap<>();
    private final Map<List<Integer>, Long> cut = new HashMap<>();
    /** The player was out of the Wilderness or in Ferox, over, at the last tick. */
    private boolean prompted;
    /** The over box's lines as of the last tick (null: none), the newest box, and whether its Dismiss was pressed in
     *  this over. */
    private volatile String[] overBox;
    private volatile int overBoxes;
    private volatile boolean dismissed;

    void start() {
        bus.register("tfs/team", this::team);
        bus.register("tfs/ack", this::ack);
        bus.register("tfs/notice", d -> {
            if (!"over".equals(optString(d, "code")) && !optString(d, "text").isEmpty()) notice(optString(d, "eid"), optString(d, "text"));
        });
        bus.register("tfs/board", d -> keep(boards, d));
        bus.register("event/board", this::board);
        bus.register("scratch/teams", d -> keep(lobby, d));
        bus.register("scratch/found", d -> {
            found.put(optString(d, "eid"), d);
            changed();
        });
        bus.register("event/view", this::view);
        bus.register("hello", this::hello);
        for (String c : new String[]{"event/unregistered", "event/gone"}) bus.register(c, d -> left(optString(d, "eid")));
        bus.register("prices", this::prices);
        bus.register("error", d -> {
            if ("prices/get".equals(optString(d, "cmd"))) priced = "";
            if ("event/view".equals(optString(d, "cmd"))) for (var h : held.values()) h.refused();
        });
    }

    /** A reconnect: the team frame of the event being played is asked for, the prices again once that comes if they are
     *  not all in, and the frames not yet acked go at once, a held start too. */
    synchronized void resend() {
        String eid = active();
        if (!priced.equals("" + have)) priced = "";
        if (eid != null) socket.send("tfs/mine", id(eid));
        lastAt = heldTo = 0;
        free = true;
        pump();
    }

    private void send(String cmd, JsonObject d) {
        socket.send(cmd, d);
    }

    /** Leaves event {@code eid}. */
    public void leave(String eid) {
        out.press("event/unregister", id(eid));
    }

    /** Votes to kick teammate {@code target} off the team, or takes the vote back. */
    public void vote(String eid, String target, boolean on) {
        var d = id(eid);
        d.addProperty("target", target);
        d.addProperty("on", on);
        out.press("tfs/vote", d);
    }

    /** Joins lobby team {@code team} of {@code eid}. */
    public void join(String eid, int team) {
        var d = id(eid);
        d.addProperty("team", team);
        out.press("scratch/join_team", d);
    }

    /** Looks for players of {@code eid} whose name starts with {@code q}. */
    public void search(String eid, String q) {
        var d = id(eid);
        d.addProperty("q", q);
        out.press("scratch/search", d);
    }

    /** Queues {@code eid}'s start, its bundle held to a random point of the spread; the event's first one shows the zero
     *  box. */
    public synchronized void start(String eid) {
        lastAt = 0;
        heldTo = now.getAsLong() + (long) (rnd.getAsDouble() * SPREAD_MS);
        queue("tfs/started", id(eid), null, 0);
        if (begun.put(eid, seqs.get(eid)) == null) notice(eid, "EVENT HAS BEGUN, LEAVE FEROX NOW");
    }

    /** A player kill's fields for an entry: its time in seconds, its world and the killed player's tile. */
    public static JsonObject kill(long ts, int world, WorldPoint at) {
        var d = new JsonObject();
        d.addProperty("kill", ts);
        d.addProperty("kw", world);
        at(d, at);
        if (at != null) d.add("kat", d.remove("at"));
        return d;
    }

    /** Items gained, from a player kill {@code kill} ({@link #kill}; {@code null} for none), counted, or charged at once
     *  where one of the player's gate drops lay on tile {@code at} ({@code null} for none). */
    public synchronized void entry(String eid, String src, JsonArray items, JsonObject kill, boolean bank, WorldPoint at) {
        var d = id(eid);
        d.addProperty("src", src);
        d.add("items", items);
        if (kill != null) kill.entrySet().forEach(e -> d.add(e.getKey(), e.getValue()));
        if (bank) d.addProperty("bank", true);
        at(d, at);
        long v = val(items);
        records(eid);
        long c = sum(items, (id, q) -> {
            int m = at == null ? 0 : TfsWatch.take(gates, id + " " + at, q);
            TfsWatch.add(chg, id, m);
            TfsWatch.add(marked, id, m);
            TfsWatch.add(bank ? dep : own, id, q - m);
            return price(id) * m;
        });
        queue("tfs/entry", d, v, v - 2 * c);
    }

    /** Items dropped ({@code src} "drop") or dropped before the start ("gate", which moves no figure), on tile
     *  {@code at}; only counted units move the figures. */
    public synchronized void drop(String eid, String src, JsonArray items, WorldPoint at) {
        lost(eid, src, items, at, 0);
    }

    /** Items lost to the player's death on tile {@code at} of {@code world}; its bundle goes at once. */
    public synchronized void death(String eid, JsonArray items, WorldPoint at, int world) {
        lastAt = 0;
        lost(eid, "death", items, at, world);
    }

    private void lost(String eid, String src, JsonArray items, WorldPoint at, int world) {
        var d = id(eid);
        d.addProperty("src", src);
        d.add("items", items);
        at(d, at);
        if (world > 0) d.addProperty("w", world);
        boolean gate = "gate".equals(src);
        records(eid);
        long c = sum(items, (id, q) -> {
            if (gate) TfsWatch.add(gates, id + " " + at, q);
            return gate ? 0 : price(id) * lose(id, q);
        });
        queue("tfs/drop", d, gate ? 0 : val(items), -c);
    }

    /** {@code qty} of {@code item} sold on the Grand Exchange for {@code coins}, read as 0 to 2,147,483,647; the counted
     *  units' share of the coins less their price moves the figures. */
    public synchronized void sale(String eid, int item, long qty, long coins) {
        coins = max(0L, min(Integer.MAX_VALUE, coins));
        var d = id(eid);
        d.addProperty("item", item);
        d.addProperty("qty", qty);
        d.addProperty("coins", coins);
        long v = coins - price(item) * qty;
        records(eid);
        int n = lose(item, (int) qty);
        queue("tfs/sale", d, v, coins * n / qty - price(item) * n);
    }

    /** {@code qty} of {@code from} became {@code to}; 0 for used up. Nothing for the same id twice, or from the end. Only
     *  counted units move the figures. */
    public synchronized void use(String eid, int from, int to, int qty) {
        if (from == to || ended(eid)) return;
        useTid = eid;
        records(eid);
        int c = chg.getOrDefault(from, 0), n = lose(from, qty);
        if (to > 0) {
            TfsWatch.add(own, to, n);
            TfsWatch.add(chg, to, c - chg.getOrDefault(from, 0));
        }
        uses.merge(List.of(from, to), qty, Integer::sum);
        cut.merge(List.of(from, to), max(0L, price(from) - price(to)) * n, Long::sum);
    }

    /** Items {@code out} of the bank and {@code in}: a deposit gives the charge back first and banks the rest, a
     *  withdrawal is free up to what was banked and charged beyond it. */
    public synchronized void bank(String eid, JsonArray out, JsonArray in) {
        var d = id(eid);
        d.add("out", out);
        d.add("in", in);
        long o = val(out);
        records(eid);
        long back = sum(in, (id, q) -> {
            int r = TfsWatch.take(chg, id, q);
            cap(id);
            TfsWatch.take(own, id, q - r);
            TfsWatch.add(dep, id, q - r);
            return price(id) * r;
        });
        long charged = sum(out, (id, q) -> {
            int f = TfsWatch.take(dep, id, q);
            TfsWatch.add(own, id, f);
            TfsWatch.add(chg, id, q - f);
            return price(id) * (q - f);
        });
        queue("tfs/bank", d, o + val(in), back - charged);
    }

    /** The records of {@code eid}, new ones for another event. */
    private void records(String eid) {
        if (eid.equals(mine)) return;
        mine = eid;
        for (var m : List.of(own, chg, dep, marked, gates, cut)) m.clear();
    }

    /** {@code q} of {@code id} left the player: counted units first, then charged ones; how many were counted. */
    private int lose(int id, int q) {
        int n = TfsWatch.take(own, id, q);
        TfsWatch.take(chg, id, q - n);
        cap(id);
        return n;
    }

    /** The marked units of {@code id}, at most its charged ones. */
    private void cap(int id) {
        TfsWatch.take(marked, id, marked.getOrDefault(id, 0) - chg.getOrDefault(id, 0));
    }

    /** What {@code eid}'s queued bank and trade frames change its banked gp by. */
    private long banks(String eid) {
        return queued(eid, "tfs/bank") + queued(eid, "tfs/trade");
    }

    /** The banked gp with the own bank and trade frames not yet counted; below 0 while the team is over. */
    private synchronized long figure(String eid) {
        return optLong(team(eid), "bank", 0L) + banks(eid);
    }

    private synchronized boolean over(String eid) {
        return !ended(eid) && figure(eid) < 0 && eid.equals(mine) && chg.values().stream().anyMatch(q -> q > 0);
    }

    /** "Over the limit: " and each player's gp in the order they went over (the team frame's over_by, added up by
     *  name), taken down to how far over the team is now, the latest first; null while it is not over. */
    private String[] overLines(String eid) {
        long left = -figure(eid);
        var by = optArray(team(eid), "over_by");
        if (left <= 0 || by.size() == 0 || ended(eid) || other(eid)) return null;
        Map<String, Long> m = new LinkedHashMap<>();
        for (var e : by) if (e.isJsonObject()) m.merge(optString(e.getAsJsonObject(), "name"), optLong(e.getAsJsonObject(), "gp", 0L), Long::sum);
        long over = m.values().stream().mapToLong(Long::longValue).sum() - left;
        var names = new ArrayList<>(m.keySet());
        for (int i = names.size() - 1; i >= 0 && over > 0; i--) {
            long v = m.get(names.get(i)), c = min(v, over);
            m.put(names.get(i), v - c);
            over -= c;
        }
        var j = new StringJoiner(", ", OVER_BY, "");
        m.forEach((k, v) -> { if (v > 0) j.add(String.format(Locale.ROOT, "%s %,d gp", k, v)); });
        return new String[]{label(eid), j.toString()};
    }

    private boolean ended(String eid) {
        return ends(eid) > 0 && now.getAsLong() >= ends(eid);
    }

    /** {@code eid}'s play has opened, as its held team frame says, and not ended. */
    public boolean inPlay(String eid) {
        long from = optLong(team(eid), "play_from", 0L) * 1000L;
        return from > 0 && now.getAsLong() >= from && !ended(eid);
    }

    /** The gp box's border shows: the running event over, out of combat, 5 s on and 5 s off. */
    public synchronized boolean blink() {
        String eid = active();
        return eid != null && over(eid) && !busy.getAsBoolean() && now.getAsLong() / 5_000L % 2 == 0;
    }

    /** Each game tick, whether the player is out of the Wilderness or in Ferox: arriving there over, or going over
     *  there, shows the over drop-down, which goes once the team is not over. */
    public synchronized void safe(boolean there) {
        String eid = active();
        boolean o = there && eid != null && over(eid);
        if (o && !prompted) notices.accept(() -> over(eid) ? new String[]{label(eid), OVER} : null);
        prompted = o;
    }

    /** The player holds a gate drop of {@code item} in the event of their records. */
    public synchronized boolean gated(int item) {
        for (String k : gates.keySet()) if (k.startsWith(item + " ")) return true;
        return false;
    }

    /** The player's charged pick-ups of their own gate drops in the running event before its end, by item; none in
     *  combat unless {@code MARKED_IN_COMBAT}. */
    public synchronized Map<Integer, Integer> marked() {
        String eid = active();
        return eid != null && eid.equals(mine) && !ended(eid) && (MARKED_IN_COMBAT || !busy.getAsBoolean()) ? new HashMap<>(marked) : Map.of();
    }

    /** A trade: the items that came {@code in} and those that went {@code out}; {@code from}, the partner, is named
     *  only when they are on the player's team, and then no figure moves. */
    public void trade(String eid, String from, JsonArray in, JsonArray out) {
        var d = id(eid);
        String m = mate(from);
        if (m != null) d.addProperty("mate", m);
        d.add("in", in);
        d.add("out", out);
        long v = val(in) + val(out);
        queue("tfs/trade", d, v, m == null ? -v : 0);
    }

    /** {@code who}'s name as the player's team frame lists it, when they are on the player's team and not the player;
     *  {@code null} otherwise. */
    public String mate(String who) {
        String k = key(who);
        for (var e : optArray(team(active()), "members")) {
            String n = e.isJsonObject() ? optString(e.getAsJsonObject(), "name") : "";
            if (!k.isEmpty() && key(n).equals(k) && !k.equals(key(name))) return n;
        }
        return null;
    }

    /** {@code n} for comparing: lower case, with spaces, underscores and hyphens as one space. */
    static String key(String n) {
        return NameUtils.canonicalKey(n == null ? "" : n.replace('_', ' ').replace('-', ' '));
    }

    /** Each game tick: the side panel's opening once out of combat, the uses when due, the frame to send and the late
     *  ask. */
    public void tick() {
        if (!socket.isOpen()) fresh = true;
        String t = open;
        if (t != null && !busy.getAsBoolean()) {
            open = null;
            opener.accept(t);
        }
        if (now.getAsLong() - usedAt >= USE_MS) flush();
        pump();
        late();
        overBox();
    }

    /** A minute after the end of the event at the queue's head, with its frames still waiting, its team frame is asked
     *  for, once. */
    private synchronized void late() {
        var h = queue.peek();
        String eid = h == null ? null : optString(h[1], "eid");
        if (ends(eid) > 0 && now.getAsLong() >= ends(eid) + 60_000L && asked.add(eid)) socket.send("tfs/mine", id(eid));
    }

    /** The over box: one box for the running event while its team is over, showing the newest names and gone once it
     *  is not; its Dismiss closes it for the rest of that over. */
    private void overBox() {
        String eid = active();
        String[] l = eid == null ? null : overLines(eid);
        if (l == null) dismissed = false;
        boolean up = overBox != null;
        overBox = dismissed ? null : l;
        if (overBox == null || up) return;
        int n = ++overBoxes;
        hold.hold(() -> n == overBoxes ? overBox : null, "Dismiss", () -> {
            dismissed = true;
            overBox = null;
        });
    }

    /** {@code eid}'s end in ms; 0 without one. */
    private long ends(String eid) {
        return optLong(team(eid), "play_until", 0L) * 1000L;
    }

    /** The player logged out: the uses and the queue, the frames not yet acked and a held start too, go at once, and an
     *  event's next team frame is its first again. */
    public synchronized void logout() {
        lastAt = heldTo = 0;
        free = true;
        flush();
        pump();
        seen.clear();
    }

    /** The event the player plays, with a team; {@code null} for none. */
    public String active() {
        for (var t : teams.values()) if (optInt(t, "team", 0) > 0) return optString(t, "eid");
        return null;
    }

    public boolean started(String eid) {
        return begun.getOrDefault(eid, -1L) >= 0 || optBool(team(eid), "started", false);
    }

    /** The logged-in character is not on {@code eid}'s held team: another character of this install plays it. */
    public boolean other(String eid) {
        var f = team(eid);
        if (f == null || name.isEmpty()) return false;
        for (var e : optArray(f, "members")) if (e.isJsonObject() && key(optString(e.getAsJsonObject(), "name")).equals(key(name))) return false;
        return true;
    }

    /** The player's team frame of {@code eid}; {@code null} for none. */
    public JsonObject team(String eid) {
        return eid == null ? null : teams.get(eid);
    }

    /** {@code eid}'s team size is 1. */
    public boolean solo(String eid) {
        return optInt(team(eid), "size", 0) == 1;
    }

    /** The box title of {@code eid}. */
    public String label(String eid) {
        return solo(eid) ? SOLO : LABEL;
    }

    /** {@code eid}'s lobby teams, its board and the last search answer for it; {@code null} for none. */
    public JsonArray teamsOf(String eid) {
        return lobby.get(eid);
    }

    public JsonArray boardOf(String eid) {
        return boards.get(eid);
    }

    public JsonObject found(String eid) {
        return found.get(eid);
    }

    /** "Starts in m:ss" until {@code frame}'s play time; {@code null} from then on, or without one. */
    public static String startsIn(JsonObject frame, long nowMs) {
        long s = (optLong(frame, "play_from", 0L) * 1000L - nowMs + 999L) / 1000L;
        return s > 0 ? "Starts in " + s / 60 + ":" + s % 60 / 10 + s % 10 : null;
    }

    /** The running event's time to its end from its play time, "h:mm:ss" and "m:ss" under an hour; {@code null} before
     *  the play time, from the end, or without one. */
    public String clock() {
        String eid = active();
        long n = now.getAsLong(), e = ends(eid), s = (e - n + 999L) / 1000L, m = s % 3600 / 60;
        return e > 0 && s > 0 && n >= optLong(team(eid), "play_from", 0L) * 1000L
            ? (s < 3600 ? "" + m : s / 3600 + ":" + m / 10 + m % 10) + ":" + s % 60 / 10 + s % 10 : null;
    }

    /** A prepot's charge in {@code eid}: a use frame with {@code fee} and no uses, 10,000 gp off at once. */
    public void fee(String eid, String what) {
        var d = id(eid);
        d.add("items", new JsonArray());
        d.addProperty("fee", what);
        queue("tfs/use", d, -10_000L, -10_000L);
    }

    /** The player's gains: the server's figure and the entries it has not counted yet. */
    public long gained(String eid) {
        return optLong(optObject(team(eid), "me"), "gained", 0L) + queued(eid, "tfs/entry");
    }

    /** "You've gained: gp" (the player's gains), the total and the banked gp of the running event, with the frames not
     *  yet counted and the uses not yet sent, then the deposit line while over and the end line from the end;
     *  {@code null} without one. */
    public synchronized String[] figures() {
        String eid = active();
        if (eid == null || other(eid)) return null;
        JsonObject f = team(eid);
        long p = pending(eid), b = banks(eid);
        boolean solo = solo(eid);
        List<String> l = new ArrayList<>(List.of(gp("You've gained", gained(eid)),
            gp(solo ? "Total" : "Team " + optInt(f, "team", 0) + " total", optLong(f, "gp", 0L) + p - b),
            gp(solo ? "Banked gp" : "Banked gp anyone can withdraw", optLong(f, "bank", 0L) + b)));
        if (over(eid)) l.add("please deposit to below your teams gained gp");
        if (ended(eid)) l.add("Event over, nothing more counts");
        return l.toArray(new String[0]);
    }

    /** What {@code eid}'s queued frames and the uses not yet sent change its figures by. */
    private long pending(String eid) {
        long p = queued(eid, null);
        for (long c : cut.values()) p -= c;
        return p;
    }

    private static String gp(String who, long v) {
        return String.format(Locale.ROOT, "%s: %,d gp", who, v);
    }

    /** What {@code eid}'s queued frames change its figures by; only those sent as {@code cmd} unless it is null. */
    private synchronized long queued(String eid, String cmd) {
        long sum = 0;
        for (var f : queue) {
            if (eid.equals(optString(f[1], "eid")) && (cmd == null || cmd.equals(optString(f[0], "c")))) sum += optLong(f[0], "v", 0L);
        }
        return sum;
    }

    /** {@code item}'s price in the event's list; 0 without one. */
    public long price(int item) {
        return prices.getOrDefault(item, 0L);
    }

    /** {@code items} at the event's prices. */
    private long val(JsonArray items) {
        return sum(items, (id, q) -> price(id) * q);
    }

    /** {@code f} of each {@code [id, qty]} of {@code items}, summed. */
    private static long sum(JsonArray items, ToLongBiFunction<Integer, Integer> f) {
        long s = 0;
        for (var e : items) s += f.applyAsLong(e.getAsJsonArray().get(0).getAsInt(), e.getAsJsonArray().get(1).getAsInt());
        return s;
    }

    /** What a use took off at the event's prices, never below 0. */
    private long worth(Map.Entry<List<Integer>, Integer> u) {
        return max(0L, price(u.getKey().get(0)) - price(u.getKey().get(1))) * u.getValue();
    }

    private static JsonObject id(String eid) {
        var d = new JsonObject();
        d.addProperty("eid", eid);
        return d;
    }

    /** Tile {@code p} on {@code d} as {@code at: [x, y, plane]}; nothing for none. */
    private static void at(JsonObject d, WorldPoint p) {
        if (p == null) return;
        var a = new JsonArray();
        a.add(p.getX());
        a.add(p.getY());
        a.add(p.getPlane());
        d.add("at", a);
    }

    /** The uses not yet sent as one frame of up to 100. */
    private synchronized void flush() {
        if (uses.isEmpty()) return;
        var a = new JsonArray();
        long v = 0, c = 0;
        for (var i = uses.entrySet().iterator(); i.hasNext() && a.size() < 100; i.remove()) {
            var u = i.next();
            var t = new JsonArray();
            u.getKey().forEach(t::add);
            t.add(u.getValue());
            a.add(t);
            v += worth(u);
            c += cut.getOrDefault(u.getKey(), 0L);
            cut.remove(u.getKey());
        }
        usedAt = now.getAsLong();
        var d = id(useTid);
        d.add("items", a);
        queue("tfs/use", d, v, -c);
    }

    /** {@code d} as its event's next frame, after the uses not yet sent, then the next bundle if it is due (a use frame
     *  neither): {@code cv} is its value as shown (none for null), sent within {@code CV_MAX} either side of 0, and
     *  {@code delta} what it changes the shown figures by until it is counted. */
    private synchronized void queue(String cmd, JsonObject d, Long cv, long delta) {
        String eid = optString(d, "eid");
        if (ended(eid)) return;
        boolean use = "tfs/use".equals(cmd);
        if (!use) flush();
        d.addProperty("seq", seqs.merge(eid, 1L, Long::sum));
        d.addProperty("ts", now.getAsLong() / 1000L);
        if (cv != null) d.addProperty("cv", max(-CV_MAX, min(CV_MAX, cv)));
        var c = new JsonObject();
        c.addProperty("c", cmd);
        c.addProperty("v", delta);
        queue.add(new JsonObject[]{c, d});
        if (!use) pump();
    }

    /** The next bundle: from the queue's head, that event's frames in order, at most {@code FRAMES} and {@code CHARS}
     *  characters (the head alone may be more), {@code BUNDLE_MS} after the last (at once on a clock gone back) and not
     *  before a held start's time (at most the spread away), when it carries a frame never sent or the queue is free. */
    private synchronized void pump() {
        var head = queue.peek();
        long t = now.getAsLong();
        if (head == null || t < heldTo && heldTo - t <= SPREAD_MS || t >= lastAt && t - lastAt < BUNDLE_MS) return;
        String eid = optString(head[1], "eid");
        var b = id(eid);
        var a = new JsonArray();
        b.add("frames", a);
        List<JsonObject> went = new ArrayList<>();
        for (var f : queue) {
            if (!eid.equals(optString(f[1], "eid"))) continue;
            var x = f[1].deepCopy();
            x.remove("eid");
            x.add("c", f[0].get("c"));
            a.add(x);
            if (a.size() > 1 && b.toString().length() > CHARS) {
                a.remove(a.size() - 1);
                break;
            }
            went.add(f[0]);
            if (a.size() == FRAMES) break;
        }
        if (!free && went.stream().allMatch(c -> c.has("s")) || !socket.send("tfs/batch", b)) return;
        sentAt = lastAt = t;
        free = false;
        went.forEach(c -> c.addProperty("s", true));
    }

    /** A bundle's ack: every queued frame of its event at or below its seq, and below its {@code conflict} when it names
     *  one, leaves the queue, a start among them is taken as its own outcome says, and the figures go on the held team
     *  frame when the seq is above that frame's; with a {@code conflict}, the frames still queued go a pace later. Its
     *  gain goes to {@link #gains} as the player's own. */
    private synchronized void ack(JsonObject d) {
        String eid = optString(d, "eid");
        long seq = optLong(d, "seq", -1L), stop = optLong(d, "conflict", 0L);
        Map<Long, String> out = new HashMap<>();
        for (var e : optArray(d, "outcomes")) if (e.isJsonObject()) out.put(optLong(e.getAsJsonObject(), "seq", 0L), optString(e.getAsJsonObject(), "outcome"));
        out.putIfAbsent(seq, optString(d, "outcome"));
        for (Iterator<JsonObject[]> i = queue.iterator(); i.hasNext(); ) {
            var f = i.next();
            long s = optLong(f[1], "seq", 0L);
            if (!eid.equals(optString(f[1], "eid")) || s > seq || stop > 0 && s >= stop) continue;
            i.remove();
            String o = out.get(s);
            if ("tfs/started".equals(optString(f[0], "c")) && o != null && !"duplicate".equals(o)) begun.put(eid, "applied".equals(o) ? 0L : -1L);
        }
        var f = team(eid);
        long upto = stop > 0 ? stop - 1 : seq;
        if (f != null && d.has("me") && upto > optLong(f, "seq", 0L)) {
            f = f.deepCopy();
            for (String k : new String[]{"me", "gp", "bank"}) if (d.has(k)) f.add(k, d.get(k));
            f.addProperty("seq", upto);
            teams.put(eid, f);
        }
        gain(null, optLong(d, "gain", 0L), optLong(d, "gp", 0L));
        if (stop > 0) {
            free = true;
            lastAt = now.getAsLong();
        }
        pump();
        changed();
    }

    /** The player's team frame: kept, its seq taken as the event's last, frames it counts already dropped, a start it
     *  answers taken or not, its prices read; the first since the login of a started event says the team, each later
     *  one what the teammates gained since the one before. */
    private void team(JsonObject d) {
        String eid = optString(d, "eid");
        if (eid.isEmpty()) return;
        var was = teams.put(eid, d);
        long seq = optLong(d, "seq", 0L);
        synchronized (this) {
            seqs.merge(eid, seq, Math::max);
            queue.removeIf(f -> eid.equals(optString(f[1], "eid")) && optLong(f[1], "seq", 0L) <= seq);
            var h = queue.peek();
            if (h != null && eid.equals(optString(h[1], "eid")) && now.getAsLong() - sentAt >= BUNDLE_MS) free = true;
            Long s = begun.get(eid);
            if (s != null && s > 0 && seq >= s) begun.put(eid, optBool(d, "started", false) ? 0L : -1L);
        }
        ask(optInt(d, "price_v", 0));
        if (optInt(d, "team", 0) > 0 && !other(eid)) {
            if (told.add(eid) && started(eid) && !solo(eid)) notice(eid, "You're Team " + optInt(d, "team", 0));
            opening(eid);
            if (!fresh) rises(was, d);
            fresh = false;
        }
        pump();
        changed();
    }

    /** Each teammate's rise in the gp they looted, {@code lg}, from team frame {@code was} to {@code d}, as their gain. */
    private void rises(JsonObject was, JsonObject d) {
        for (var n : optArray(d, "members")) {
            for (var o : optArray(was, "members")) {
                JsonObject a = n.getAsJsonObject(), b = o.getAsJsonObject();
                String who = optString(a, "name");
                if (a.has("lg") && b.has("lg") && who.equals(optString(b, "name")) && !key(who).equals(key(name)))
                    gain(who, optLong(a, "lg", 0L) - optLong(b, "lg", 0L), optLong(d, "gp", 0L));
            }
        }
    }

    /** {@code gp} gained by {@code who} ({@code null} for the player) to {@link #gains}, when it is more than a fifth of
     *  the rest of the team's {@code total}. */
    private void gain(String who, long gp, long total) {
        if (gp > 0 && gp > (total - gp) / 5.0) gains.accept(who, gp);
    }

    /** The side panel opens at event {@code eid} on a tick out of combat, once per login. */
    void opening(String eid) {
        if (seen.add(eid)) open = eid;
    }

    /** {@code d}'s teams as {@code eid}'s in {@code m}. */
    private void keep(Map<String, JsonArray> m, JsonObject d) {
        m.put(optString(d, "eid"), optArray(d, "teams"));
        changed();
    }

    private Roster.Held held(String eid) {
        return held.computeIfAbsent(eid, e -> new Roster.Held());
    }

    /** A change of the board: each team it holds in place of its old one, from 0 all there are, the most gp first, then
     *  the lower team. */
    private void board(JsonObject d) {
        String eid = optString(d, "eid");
        int from = optInt(d, "from", 0), to = optInt(d, "v", 0);
        var h = held(eid);
        if (from == 0 ? h.whole(to) : h.change(from, to)) {
            if (from == 0) boards.remove(eid);
            var by = new HashMap<Integer, JsonObject>();
            for (var teams : List.of(boards.getOrDefault(eid, new JsonArray()), optArray(d, "set")))
                for (var t : teams) by.put(optInt(t.getAsJsonObject(), "team", 0), t.getAsJsonObject());
            var all = new JsonArray();
            by.values().stream().sorted(Comparator.comparingLong((JsonObject t) -> -optLong(t, "gp", 0L))
                .thenComparing(t -> optInt(t, "team", 0))).forEach(all::add);
            boards.put(eid, all);
        }
        if (h.ask()) again.accept(eid);
        changed();
    }

    /** Drops what is held of event {@code eid}'s teams and board. */
    void drop(String eid) {
        for (var m : List.of(lobby, boards, held)) m.remove(eid);
        changed();
    }

    /** An event view: a From Scratch event's teams and board are kept, and the player's team frame is asked for when the
     *  last hello named the event, it runs, the player is in it and no frame is held. */
    private void view(JsonObject d) {
        var c = optObject(d, "card");
        String eid = optString(c, "eid");
        if (!"scratch".equals(optString(c, "kind"))) return;
        if (d.has("teams")) lobby.put(eid, optArray(d, "teams"));
        if (d.has("board") && held(eid).whole(optInt(d, "board_v", 0))) boards.put(eid, optArray(d, "board"));
        if (held(eid).ask()) again.accept(eid);
        if (eid.equals(named) && team(eid) == null && optBool(d, "registered", false) && "running".equals(optString(c, "status"))) {
            named = "";
            socket.send("tfs/mine", id(eid));
        }
        changed();
    }

    /** The answer to a hello: the logged-in name; a held event it does not name is left, and one it names with no team
     *  frame held waits for its view. */
    private void hello(JsonObject d) {
        name = optString(d, "name");
        String eid = optString(d, "eid");
        for (String t : teams.keySet()) if (!t.equals(eid)) left(t);
        named = eid.isEmpty() || team(eid) != null ? "" : eid;
        changed();
    }

    /** Asks for price version {@code v} unless it was read or is on its way; a failed ask is made again at the next team
     *  frame. */
    private void ask(int v) {
        if (v <= 0 || priced.equals("" + v)) return;
        priced = "" + v;
        var d = new JsonObject();
        d.addProperty("v", v);
        if (!socket.send("prices/get", d)) priced = "";
    }

    /** A part of a price version; once every part is in, its prices are the event's. */
    private synchronized void prices(JsonObject d) {
        int v = optInt(d, "v", 0);
        if (v != partsOf) {
            partsOf = v;
            got.clear();
            parts.clear();
        }
        var items = optObject(d, "items");
        if (items != null) items.entrySet().forEach(e -> {
            try {
                parts.put(Integer.parseInt(e.getKey()), e.getValue().getAsLong());
            }
            catch (RuntimeException x) {
                // An entry that is not an item id and a price is skipped.
            }
        });
        got.add(optInt(d, "part", 1));
        if (got.size() < optInt(d, "parts", 1)) return;
        prices.keySet().retainAll(parts.keySet());
        prices.putAll(parts);
        priced = "" + v;
        have = v;
        got.clear();
        changed();
    }

    private void left(String eid) {
        teams.remove(eid);
        for (var s : List.of(begun.keySet(), told, seen)) s.remove(eid);
        synchronized (this) {
            queue.removeIf(f -> eid.equals(optString(f[1], "eid")));
            uses.clear();
            cut.clear();
        }
        changed();
    }

    /** A box with {@code text} under {@code eid}'s title. */
    void notice(String eid, String text) {
        String[] l = {label(eid), text};
        notices.accept(() -> l);
    }

    private void changed() {
        SwingUtilities.invokeLater(() -> changed.forEach(Runnable::run));
    }
}
