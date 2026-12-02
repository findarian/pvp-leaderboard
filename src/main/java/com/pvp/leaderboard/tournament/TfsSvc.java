package com.pvp.leaderboard.tournament;

import lombok.*;
import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.service.socket.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import net.runelite.api.coords.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static java.lang.Math.*;

/** Team From Scratch over the socket: sign-up, leave and votes, the team frame of each event, and the counted frames,
 *  numbered from the server's {@code seq} and sent in bundles ({@code tfs/batch}) of one event's frames from the queue's
 *  head, at most 20 and 3,500 characters: one every 5 s at most (a team frame's {@code pace} sets the gaps), a logout's
 *  queue at once, and the start's at a random point of the pace's spread after it (10 s without one), the gate and the
 *  zero box going at once. A bundle goes when it carries a frame never sent, so the frames not yet acked go again
 *  with the next one; they also go again at a reconnect or a logout, a pace after an ack naming a {@code conflict} (the
 *  frames from it on stay queued), and after a team or state frame below the head in flight that comes a pace or more
 *  after its bundle. No timer sends a bundle again. Nothing is queued from the event's end; a minute after it, with
 *  frames still waiting, the status is asked for once. Uses are merged per pair into one frame of at most 100, queued
 *  before any other counted frame, at logout, and otherwise at most every 30 s. A start is taken once its outcome is
 *  "applied" or a team frame at or past its seq says started, and not taken otherwise. An ack's figures go on the held
 *  team frame when its seq is above that frame's. The server's warning is held until its button is pressed. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class TfsSvc
{
    /** Holds a box with {@code lines} and one {@code button}, which closes it and runs {@code press}. */
    public interface Hold
    {
        void hold(Supplier<String[]> lines, String button, Runnable press);
    }

    public static final String LABEL = "Team From Scratch";
    static final String[] OVER = {LABEL, "You are over limit, deposit items"};
    /** The start of the server's names notice, which the over box shows instead. */
    static final String OVER_BY = "Over the limit: ";
    /** The marked pick-ups show while in combat. */
    static final boolean MARKED_IN_COMBAT = false;
    static final long CV_MAX = 1_000_000_000_000_000L;
    static final int FRAMES = 20, CHARS = 3_500;
    private final SocketMgr socket;
    private final SocketBus bus;
    private final Map<String, JsonObject> teams = new ConcurrentHashMap<>();
    private final Map<String, Long> seqs = new HashMap<>();
    /** The events whose start was sent: that frame's seq, then 0 once taken or -1 once not. */
    private final Map<String, Long> begun = new ConcurrentHashMap<>();
    /** The events whose team was said, those the side panel opened at since the login, and those whose warning waits. */
    private final Set<String> told = ConcurrentHashMap.newKeySet(), seen = ConcurrentHashMap.newKeySet(),
        warned = ConcurrentHashMap.newKeySet();
    private final Deque<JsonObject[]> queue = new ArrayDeque<>();
    /** The uses not yet sent: {from, to} to how many, and their event. */
    private final Map<List<Integer>, Integer> uses = new LinkedHashMap<>();
    private String useTid;
    /** When the last bundle went, and the time the next one's pace counts from (0: the next goes at once). */
    private long sentAt, lastAt, usedAt;
    /** The frames not yet acked go with the next bundle, new frames or not. */
    private boolean free;
    /** The events whose status was asked for after their end. */
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    /** The pace: the gap between bundles, between use frames, and the start's spread, in ms. */
    private long bundleMs = 5_000L, useMs = 30_000L, spreadMs = 10_000L;
    /** The start's bundle waits until then. */
    private long heldTo;
    /** The price version read or on its way, and the event the side panel is to open at. */
    private volatile String priced = "", open;
    LongSupplier now = System::currentTimeMillis;
    DoubleSupplier rnd = Math::random;
    /** Asks the server for the player's events. */
    Runnable status = () -> { };
    public Consumer<Supplier<String[]>> notices = l -> {};
    public Function<String, CompletableFuture<JsonObject>> fetch;
    public BooleanSupplier busy = () -> false;
    public Consumer<String> opener = t -> {};
    public final List<Runnable> changed = new CopyOnWriteArrayList<>();
    public Hold hold = (l, b, p) -> { };
    /** A gain for the +GP text: the member's name ({@code null} for the player's own) and its gp. */
    public BiConsumer<String, Long> gains = (n, g) -> { };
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

    void start()
    {
        bus.register("tfs/team", d ->
        {
            var was = team(optString(d, "tournament_id"));
            team(d);
            if (!optBool(d, "other", false)) rises(was, d);
        });
        bus.register("tfs/warning", this::warning);
        bus.register("tfs/ack", this::ack);
        bus.register("tfs/left", d -> left(optString(d, "tournament_id")));
        for (String c : new String[]{"tfs/merged", "tfs/kicked", "tfs/notice"}) bus.register(c, d ->
        {
            String s = optString(d, "text");
            if (!s.startsWith(OVER_BY)) notice(s, null);
        });
        bus.register("tournament/state", d -> optArray(d, "tfs").forEach(e -> { if (e.isJsonObject()) team(e.getAsJsonObject()); }));
    }

    /** A reconnect: the frames not yet acked go at once, a held start too. */
    synchronized void resend()
    {
        lastAt = heldTo = 0;
        free = true;
        pump();
    }

    public void register(String tid)
    {
        socket.send("tfs/register", id(tid));
    }

    public void leave(String tid)
    {
        socket.send("tfs/leave", id(tid));
    }

    public void vote(String tid, String target, boolean on)
    {
        var d = id(tid);
        d.addProperty("target", target);
        d.addProperty("on", on);
        socket.send("tfs/vote", d);
    }

    /** Queues {@code tid}'s start, its bundle held to a random point of the spread; the event's first one shows the zero
     *  box. */
    public synchronized void start(String tid)
    {
        lastAt = 0;
        heldTo = now.getAsLong() + (long) (rnd.getAsDouble() * spreadMs);
        queue("tfs/started", id(tid), null, 0);
        if (begun.put(tid, seqs.get(tid)) == null) notice("EVENT HAS BEGUN, LEAVE FEROX NOW", null);
    }

    /** Items gained, counted, or charged at once where one of the player's gate drops lay on tile {@code at} ({@code null}
     *  for none). */
    public synchronized void entry(String tid, String src, JsonArray items, String victim, long kill, boolean bank, WorldPoint at)
    {
        var d = id(tid);
        d.addProperty("src", src);
        d.add("items", items);
        if (victim != null)
        {
            d.addProperty("victim", victim);
            d.addProperty("kill", kill);
        }
        if (bank) d.addProperty("bank", true);
        at(d, at);
        long v = val(items);
        mine(tid);
        long c = sum(items, (id, q) ->
        {
            int m = at == null ? 0 : TfsWatch.take(gates, id + " " + at, q);
            TfsWatch.add(chg, id, m);
            TfsWatch.add(marked, id, m);
            TfsWatch.add(bank ? dep : own, id, q - m);
            return price(id) * m;
        });
        queue("tfs/entry", d, v, v - 2 * c);
    }

    /** Items dropped ({@code src} "drop"), lost to a death ("death") or dropped before the start ("gate", which moves
     *  no figure), on tile {@code at}; only counted units move the figures. A drop while {@code busy} carries {@code cb}. */
    public synchronized void drop(String tid, String src, JsonArray items, WorldPoint at)
    {
        var d = id(tid);
        d.addProperty("src", src);
        d.add("items", items);
        at(d, at);
        if (!"death".equals(src) && busy.getAsBoolean()) d.addProperty("cb", true);
        boolean gate = "gate".equals(src);
        mine(tid);
        long c = sum(items, (id, q) ->
        {
            if (gate) TfsWatch.add(gates, id + " " + at, q);
            return gate ? 0 : price(id) * lose(id, q);
        });
        queue("tfs/drop", d, gate ? 0 : val(items), -c);
    }

    /** {@code qty} of {@code item} sold on the Grand Exchange for {@code coins}, read as 0 to 2,147,483,647; the counted
     *  units' share of the coins less their price moves the figures. */
    public synchronized void sale(String tid, int item, long qty, long coins)
    {
        coins = max(0L, min(Integer.MAX_VALUE, coins));
        var d = id(tid);
        d.addProperty("item", item);
        d.addProperty("qty", qty);
        d.addProperty("coins", coins);
        long v = coins - price(item) * qty;
        mine(tid);
        int n = lose(item, (int) qty);
        queue("tfs/sale", d, v, coins * n / qty - price(item) * n);
    }

    /** {@code qty} of {@code from} became {@code to}; 0 for used up. Nothing for the same id twice, or from the end. Only
     *  counted units move the figures. */
    public synchronized void use(String tid, int from, int to, int qty)
    {
        if (from == to || ended(tid)) return;
        useTid = tid;
        mine(tid);
        int c = chg.getOrDefault(from, 0), n = lose(from, qty);
        if (to > 0)
        {
            TfsWatch.add(own, to, n);
            TfsWatch.add(chg, to, c - chg.getOrDefault(from, 0));
        }
        uses.merge(List.of(from, to), qty, Integer::sum);
        cut.merge(List.of(from, to), max(0L, price(from) - price(to)) * n, Long::sum);
    }

    /** Items {@code out} of the bank and {@code in}: a deposit gives the charge back first and banks the rest, a
     *  withdrawal is free up to what was banked and charged beyond it. */
    public synchronized void bank(String tid, JsonArray out, JsonArray in)
    {
        var d = id(tid);
        d.add("out", out);
        d.add("in", in);
        long o = val(out);
        mine(tid);
        long back = sum(in, (id, q) ->
        {
            int r = TfsWatch.take(chg, id, q);
            cap(id);
            TfsWatch.take(own, id, q - r);
            TfsWatch.add(dep, id, q - r);
            return price(id) * r;
        });
        long charged = sum(out, (id, q) ->
        {
            int f = TfsWatch.take(dep, id, q);
            TfsWatch.add(own, id, f);
            TfsWatch.add(chg, id, q - f);
            return price(id) * (q - f);
        });
        queue("tfs/bank", d, o + val(in), back - charged);
    }

    /** The records of {@code tid}, new ones for another event. */
    private void mine(String tid)
    {
        if (tid.equals(mine)) return;
        mine = tid;
        for (var m : List.of(own, chg, dep, marked, gates, cut)) m.clear();
    }

    /** {@code q} of {@code id} left the player: counted units first, then charged ones; how many were counted. */
    private int lose(int id, int q)
    {
        int n = TfsWatch.take(own, id, q);
        TfsWatch.take(chg, id, q - n);
        cap(id);
        return n;
    }

    /** The marked units of {@code id}, at most its charged ones. */
    private void cap(int id)
    {
        TfsWatch.take(marked, id, marked.getOrDefault(id, 0) - chg.getOrDefault(id, 0));
    }

    /** {@code tid}'s team shows below 0 before its end while the player carries a charged item. */
    /** What {@code tid}'s queued bank and trade frames change its banked gp by. */
    private long banks(String tid)
    {
        return queued(tid, "tfs/bank") + queued(tid, "tfs/trade");
    }

    /** The figure the over rule reads: the banked gp where the frame has it, else the team total, with the own frames
     *  not yet counted; below 0 while the team is over. */
    private synchronized long figure(String tid)
    {
        var t = teamOf(team(tid));
        return t != null && t.has("bank") ? optLong(t, "bank", 0L) + banks(tid) : optLong(t, "total", 0L) + pending(tid);
    }

    private synchronized boolean over(String tid)
    {
        return !ended(tid) && figure(tid) < 0 && tid.equals(mine) && chg.values().stream().anyMatch(q -> q > 0);
    }

    /** "Over the limit: " and each player's gp in the order they went over (the team frame's over_by, added up by
     *  name), taken down to how far over the team is now, the latest first; null while it is not over. */
    private String[] overLines(String tid)
    {
        long left = -figure(tid);
        var by = optArray(teamOf(team(tid)), "over_by");
        if (left <= 0 || by.size() == 0 || ended(tid) || other(tid)) return null;
        Map<String, Long> m = new LinkedHashMap<>();
        for (var e : by)
        {
            var a = e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
            if (a.size() > 1) m.merge(a.get(0).getAsString(), a.get(1).getAsLong(), Long::sum);
        }
        long over = m.values().stream().mapToLong(Long::longValue).sum() - left;
        var names = new ArrayList<>(m.keySet());
        for (int i = names.size() - 1; i >= 0 && over > 0; i--)
        {
            long v = m.get(names.get(i)), c = min(v, over);
            m.put(names.get(i), v - c);
            over -= c;
        }
        var j = new StringJoiner(", ", OVER_BY, "");
        m.forEach((k, v) -> { if (v > 0) j.add(String.format(Locale.ROOT, "%s %,d gp", k, v)); });
        return new String[]{LABEL, j.toString()};
    }

    private boolean ended(String tid)
    {
        return ends(tid) > 0 && now.getAsLong() >= ends(tid);
    }

    /** The gp box's border shows: the running event over, out of combat, 5 s on and 5 s off. */
    public synchronized boolean blink()
    {
        String tid = active();
        return tid != null && over(tid) && !busy.getAsBoolean() && now.getAsLong() / 5_000L % 2 == 0;
    }

    /** Each game tick, whether the player is out of the Wilderness or in Ferox: arriving there over, or going over
     *  there, shows the over drop-down, which goes once the team is not over. */
    public synchronized void safe(boolean there)
    {
        String tid = active();
        boolean o = there && tid != null && over(tid);
        if (o && !prompted) notices.accept(() -> over(tid) ? OVER : null);
        prompted = o;
    }

    /** The player holds a gate drop of {@code item} in the event of their records. */
    public synchronized boolean gated(int item)
    {
        for (String k : gates.keySet()) if (k.startsWith(item + " ")) return true;
        return false;
    }

    /** The player's charged pick-ups of their own gate drops in the running event before its end, by item; none in
     *  combat unless {@code MARKED_IN_COMBAT}. */
    public synchronized Map<Integer, Integer> marked()
    {
        String tid = active();
        return tid != null && tid.equals(mine) && !ended(tid) && (MARKED_IN_COMBAT || !busy.getAsBoolean()) ? new HashMap<>(marked) : Map.of();
    }

    /** A trade with {@code from}: the items that came {@code in} and those that went {@code out}. */
    public void trade(String tid, String from, JsonArray in, JsonArray out)
    {
        var d = id(tid);
        d.addProperty("from", from);
        d.add("in", in);
        d.add("out", out);
        long v = val(in) + val(out);
        queue("tfs/trade", d, v, -v);
    }

    /** Each game tick: the side panel's opening once out of combat, the uses when due, the frame to send, the status
     *  ask after the end. */
    public void tick()
    {
        String t = open;
        if (t != null && !busy.getAsBoolean())
        {
            open = null;
            opener.accept(t);
        }
        if (now.getAsLong() - usedAt >= useMs) flush();
        pump();
        late();
        overBox();
    }

    /** The over box: one box for the running event while its team is over, showing the newest names and gone once it
     *  is not; its Dismiss closes it for the rest of that over. */
    private void overBox()
    {
        String tid = active();
        String[] l = tid == null ? null : overLines(tid);
        if (l == null) dismissed = false;
        boolean up = overBox != null;
        overBox = dismissed ? null : l;
        if (overBox == null || up) return;
        int n = ++overBoxes;
        hold.hold(() -> n == overBoxes ? overBox : null, "Dismiss", () ->
        {
            dismissed = true;
            overBox = null;
        });
    }

    /** A minute after the end of the event at the queue's head, with its frames still waiting, its status is asked for,
     *  once. */
    private synchronized void late()
    {
        var h = queue.peek();
        String tid = h == null ? null : optString(h[1], "tournament_id");
        if (ends(tid) > 0 && now.getAsLong() >= ends(tid) + 60_000L && asked.add(tid)) status.run();
    }

    /** {@code tid}'s end in ms; 0 without one. */
    private long ends(String tid)
    {
        return optLong(team(tid), "ends_at", 0L) * 1000L;
    }

    /** The player logged out: the uses and the queue, the frames not yet acked and a held start too, go at once, an
     *  event's next team frame is its first again, and the warnings' boxes are gone. */
    public synchronized void logout()
    {
        lastAt = heldTo = 0;
        free = true;
        flush();
        pump();
        seen.clear();
        warned.clear();
    }

    /** The running event the player is in with a team; {@code null} for none. */
    public String active()
    {
        for (var t : teams.values()) if (live(t)) return optString(t, "tournament_id");
        return null;
    }

    private static boolean live(JsonObject frame)
    {
        return "running".equals(optString(frame, "status")) && teamOf(frame) != null;
    }

    public boolean started(String tid)
    {
        return begun.getOrDefault(tid, -1L) >= 0 || optBool(team(tid), "started", false);
    }

    /** The event's held team frame says another character of this install plays it. */
    public boolean other(String tid)
    {
        return optBool(team(tid), "other", false);
    }

    public JsonObject team(String tid)
    {
        return tid == null ? null : teams.get(tid);
    }

    public static JsonObject teamOf(JsonObject frame)
    {
        return optObject(frame, "team");
    }

    /** "Starts in m:ss" until {@code frame}'s play time; {@code null} from then on, or without one. */
    public static String startsIn(JsonObject frame, long nowMs)
    {
        long s = (optLong(frame, "play_at", 0L) * 1000L - nowMs + 999L) / 1000L;
        return s > 0 ? "Starts in " + s / 60 + ":" + s % 60 / 10 + s % 10 : null;
    }

    /** The running event's time to its end from its play time, "h:mm:ss" and "m:ss" under an hour; {@code null} before
     *  the play time, from the end, or without one. */
    public String clock()
    {
        String tid = active();
        long n = now.getAsLong(), e = ends(tid), s = (e - n + 999L) / 1000L, m = s % 3600 / 60;
        return e > 0 && s > 0 && n >= optLong(team(tid), "play_at", 0L) * 1000L
            ? (s < 3600 ? "" + m : s / 3600 + ":" + m / 10 + m % 10) + ":" + s % 60 / 10 + s % 10 : null;
    }

    /** A prepot's charge in {@code tid}: a use frame with {@code fee} and no uses, 10,000 gp off at once. */
    public void fee(String tid, String what)
    {
        var d = id(tid);
        d.add("items", new JsonArray());
        d.addProperty("fee", what);
        queue("tfs/use", d, -10_000L, -10_000L);
    }

    /** The player's gains: the server's figure and the entries it has not counted yet. */
    public long gained(String tid)
    {
        return optLong(optObject(team(tid), "me"), "gained", 0L) + queued(tid, "tfs/entry");
    }

    /** "You've gained: gp" (the player's gains) and "Team n: gp" of the running event, with the frames not yet counted
     *  and the uses not yet sent, then the deposit line while over and the end line from the end; {@code null} without
     *  one. */
    public synchronized String[] figures()
    {
        String tid = active();
        if (tid == null || other(tid)) return null;
        JsonObject t = teamOf(team(tid));
        long p = pending(tid);
        long b = banks(tid);
        List<String> l = new ArrayList<>(List.of(gp("You've gained", gained(tid))));
        if (t.has("gp")) l.addAll(List.of(gp(optString(t, "name") + " total", optLong(t, "gp", 0L) + p - b),
            gp("Banked gp anyone can withdraw", optLong(t, "bank", 0L) + b)));
        else l.add(gp(optString(t, "name"), optLong(t, "total", 0L) + p));
        if (over(tid)) l.add("please deposit to below your teams gained gp");
        if (ended(tid)) l.add("Event over, nothing more counts");
        return l.toArray(new String[0]);
    }

    /** What {@code tid}'s queued frames and the uses not yet sent change its figures by. */
    private long pending(String tid)
    {
        long p = queued(tid, null);
        for (long c : cut.values()) p -= c;
        return p;
    }

    private static String gp(String who, long v)
    {
        return String.format(Locale.ROOT, "%s: %,d gp", who, v);
    }

    /** What {@code tid}'s queued frames change its figures by; only those sent as {@code cmd} unless it is null. */
    private synchronized long queued(String tid, String cmd)
    {
        long sum = 0;
        for (var f : queue)
        {
            if (tid.equals(optString(f[1], "tournament_id")) && (cmd == null || cmd.equals(optString(f[0], "c")))) sum += optLong(f[0], "v", 0L);
        }
        return sum;
    }

    /** {@code item}'s price in the event's files; 0 without one. */
    public long price(int item)
    {
        return prices.getOrDefault(item, 0L);
    }

    /** {@code items} at the event's prices. */
    private long val(JsonArray items)
    {
        return sum(items, (id, q) -> price(id) * q);
    }

    /** {@code f} of each {@code [id, qty]} of {@code items}, summed. */
    private static long sum(JsonArray items, ToLongBiFunction<Integer, Integer> f)
    {
        long s = 0;
        for (var e : items) s += f.applyAsLong(e.getAsJsonArray().get(0).getAsInt(), e.getAsJsonArray().get(1).getAsInt());
        return s;
    }

    /** What a use took off at the event's prices, never below 0. */
    private long worth(Map.Entry<List<Integer>, Integer> u)
    {
        return max(0L, price(u.getKey().get(0)) - price(u.getKey().get(1))) * u.getValue();
    }

    private static JsonObject id(String tid)
    {
        var d = new JsonObject();
        d.addProperty("tournament_id", tid);
        return d;
    }

    /** Tile {@code p} on {@code d} as {@code at: [x, y, plane]}; nothing for none. */
    private static void at(JsonObject d, WorldPoint p)
    {
        if (p == null) return;
        var a = new JsonArray();
        a.add(p.getX());
        a.add(p.getY());
        a.add(p.getPlane());
        d.add("at", a);
    }

    /** The uses not yet sent as one frame of up to 100. */
    private synchronized void flush()
    {
        if (uses.isEmpty()) return;
        var a = new JsonArray();
        long v = 0, c = 0;
        for (var i = uses.entrySet().iterator(); i.hasNext() && a.size() < 100; i.remove())
        {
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
    private synchronized void queue(String cmd, JsonObject d, Long cv, long delta)
    {
        String tid = optString(d, "tournament_id");
        if (ended(tid)) return;
        boolean use = "tfs/use".equals(cmd);
        if (!use) flush();
        d.addProperty("seq", seqs.merge(tid, 1L, Long::sum));
        d.addProperty("ts", now.getAsLong() / 1000L);
        if (cv != null) d.addProperty("cv", max(-CV_MAX, min(CV_MAX, cv)));
        var c = new JsonObject();
        c.addProperty("c", cmd);
        c.addProperty("v", delta);
        queue.add(new JsonObject[]{c, d});
        if (!use) pump();
    }

    /** The next bundle: from the queue's head, that event's frames in order, at most {@code FRAMES} and {@code CHARS}
     *  characters (the head alone may be more), {@code bundleMs} after the last (at once on a clock gone back) and not
     *  before a held start's time (at most the spread away), when it carries a frame never sent or the queue is free. */
    private synchronized void pump()
    {
        var head = queue.peek();
        long t = now.getAsLong();
        if (head == null || t < heldTo && heldTo - t <= spreadMs || t >= lastAt && t - lastAt < bundleMs) return;
        String tid = optString(head[1], "tournament_id");
        var b = id(tid);
        var a = new JsonArray();
        b.add("frames", a);
        List<JsonObject> went = new ArrayList<>();
        for (var f : queue)
        {
            if (!tid.equals(optString(f[1], "tournament_id"))) continue;
            var x = f[1].deepCopy();
            x.remove("tournament_id");
            x.add("c", f[0].get("c"));
            a.add(x);
            if (a.size() > 1 && b.toString().length() > CHARS)
            {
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

    /** A bundle's ack: every queued frame of its event at or below its seq leaves the queue, a start among them is taken
     *  as its own outcome says, the figures go on the held team frame when the seq is above that frame's, and the gain
     *  is the player's own +GP text; with a {@code conflict}, the frames still queued go a pace later. */
    private synchronized void ack(JsonObject d)
    {
        String tid = optString(d, "tournament_id");
        long seq = optLong(d, "seq", -1L);
        Map<Long, String> out = new HashMap<>();
        for (var e : optArray(d, "outcomes")) out.put(e.getAsJsonArray().get(0).getAsLong(), e.getAsJsonArray().get(1).getAsString());
        out.putIfAbsent(seq, optString(d, "outcome"));
        for (Iterator<JsonObject[]> i = queue.iterator(); i.hasNext(); )
        {
            var f = i.next();
            long s = optLong(f[1], "seq", 0L);
            if (!tid.equals(optString(f[1], "tournament_id")) || s > seq) continue;
            i.remove();
            String o = out.get(s);
            if ("tfs/started".equals(optString(f[0], "c")) && o != null && !"duplicate".equals(o)) begun.put(tid, "applied".equals(o) ? 0L : -1L);
        }
        var f = team(tid);
        if (f != null && d.has("me") && seq > optLong(f, "seq", 0L))
        {
            f = f.deepCopy();
            f.add("me", d.get("me"));
            var t = teamOf(f);
            if (t != null) t.addProperty("total", optLong(t, "total", 0L) + optLong(d, "team", 0L));
            if (t != null && t.has("gp"))
                for (String k : new String[]{"gp", "bank"}) t.addProperty(k, optLong(t, k, 0L) + optLong(d, k, 0L));
            f.addProperty("seq", seq);
            teams.put(tid, f);
        }
        gain(null, optLong(d, "gain", 0L), optLong(teamOf(team(tid)), "total", 0L));
        if (optLong(d, "conflict", 0L) > 0)
        {
            free = true;
            lastAt = now.getAsLong();
        }
        pump();
        changed();
    }

    private void team(JsonObject d)
    {
        String tid = optString(d, "tournament_id");
        if (tid.isEmpty()) return;
        teams.put(tid, d);
        long seq = optLong(d, "seq", 0L);
        synchronized (this)
        {
            var p = optObject(d, "pace");
            bundleMs = sec(p, "bundle_s", 5, 2, 30);
            useMs = sec(p, "use_s", 30, 10, 120);
            spreadMs = sec(p, "spread_s", 10, 0, 30);
            seqs.merge(tid, seq, Math::max);
            queue.removeIf(f -> tid.equals(optString(f[1], "tournament_id")) && optLong(f[1], "seq", 0L) <= seq);
            var h = queue.peek();
            if (h != null && tid.equals(optString(h[1], "tournament_id")) && now.getAsLong() - sentAt >= bundleMs) free = true;
            Long s = begun.get(tid);
            if (s != null && s > 0 && seq >= s) begun.put(tid, optBool(d, "started", false) ? 0L : -1L);
        }
        price(optObject(d, "price"));
        if (live(d) && !optBool(d, "other", false))
        {
            if (told.add(tid) && started(tid)) notice("You're " + optString(teamOf(d), "name"), null);
            opening(tid);
        }
        pump();
        changed();
    }

    /** {@code p}'s whole seconds at {@code k} in ms, held to {@code lo} to {@code hi}; {@code def} without a number. */
    private static long sec(JsonObject p, String k, long def, long lo, long hi)
    {
        return 1000L * max(lo, min(hi, optLong(p, k, def)));
    }

    /** The side panel opens at event {@code tid} on a tick out of combat, once per login. */
    void opening(String tid)
    {
        if (seen.add(tid)) open = tid;
    }

    /** Each teammate's rise in their running loot total {@code lg} from team frame {@code was} to {@code d}, as their
     *  gain. */
    private void rises(JsonObject was, JsonObject d)
    {
        long total = optLong(teamOf(d), "total", 0L);
        for (var n : optArray(teamOf(d), "members"))
        {
            for (var o : optArray(teamOf(was), "members"))
            {
                JsonObject a = n.getAsJsonObject(), b = o.getAsJsonObject();
                if (a.has("lg") && b.has("lg") && optString(a, "k").equals(optString(b, "k")) && !optBool(a, "me", false))
                    gain(optString(a, "name"), optLong(a, "lg", 0L) - optLong(b, "lg", 0L), total);
            }
        }
    }

    /** {@code gp} gained by {@code name} ({@code null} for the player) to {@link #gains} when it is more than a fifth of
     *  the team's total {@code total} less it (any gain when that is 0 or below). */
    private void gain(String name, long gp, long total)
    {
        if (gp > 0 && gp > (total - gp) / 5.0) gains.accept(name, gp);
    }

    /** The server's warning: its text in red until "confirm I understand", whose press tells the server; one box per
     *  event until then. */
    private void warning(JsonObject d)
    {
        String tid = optString(d, "tournament_id"), text = optString(d, "text");
        if (text.isEmpty() || !warned.add(tid)) return;
        String[] l = {LABEL, TfsWatch.RED + text};
        hold.hold(() -> l, "confirm I understand", () ->
        {
            warned.remove(tid);
            socket.send("tfs/warned", id(tid));
        });
    }

    /** Reads the price files of version {@code v} unless they were read or are on their way; a read that fails is
     *  made again at the next call. */
    private void price(JsonObject v)
    {
        String key = optLong(v, "base", 0L) + "/" + optLong(v, "week", 0L);
        if (v == null || fetch == null || key.equals(priced)) return;
        priced = key;
        fetch.apply(PvpConsts.SITE_URL + "/prices/base-" + optLong(v, "base", 0L) + ".json")
            .thenCombine(fetch.apply(PvpConsts.SITE_URL + "/prices/delta-" + optLong(v, "week", 0L) + ".json"), (b, w) ->
            {
                JsonObject p = optObject(b, "prices"), q = optObject(w, "prices");
                if (p == null || q == null) return null;
                Map<Integer, Long> m = new HashMap<>();
                for (var f : new JsonObject[]{p, q}) f.entrySet().forEach(e -> m.put(Integer.parseInt(e.getKey()), e.getValue().getAsLong()));
                return m;
            })
            .whenComplete((m, x) ->
            {
                if (m == null) priced = "";
                else prices.putAll(m);
            });
    }

    private void left(String tid)
    {
        teams.remove(tid);
        for (var s : List.of(begun.keySet(), told, seen)) s.remove(tid);
        synchronized (this)
        {
            queue.removeIf(f -> tid.equals(optString(f[1], "tournament_id")));
            uses.clear();
            cut.clear();
        }
        changed();
    }

    /** A box with {@code text}; with {@code overFor} only while that event's team is over. */
    void notice(String text, String overFor)
    {
        notices.accept(() -> overFor == null || optLong(teamOf(team(overFor)), "over", 0L) > 0 ? new String[]{LABEL, text} : null);
    }

    private void changed()
    {
        SwingUtilities.invokeLater(() -> changed.forEach(Runnable::run));
    }
}
