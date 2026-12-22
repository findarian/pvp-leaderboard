package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import com.pvp.leaderboard.service.socket.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.regex.*;
import javax.inject.*;
import javax.swing.*;
import net.runelite.api.Client;
import static com.pvp.leaderboard.util.JsonLenient.*;

/**
 * Events over the socket: the list, the event shown in the side panel, the hosted event, the open game and the last
 * decision, the last round, standings and finish of each event, each event's card and kit, and the kit list, each as
 * the server last sent it; the requests the panel and the game make; the boxes at the top of the game view. Listeners
 * run on the Swing thread.
 */
@Singleton
public class TourneySvc {
    /** The box at the top of the game view. */
    public interface Boxes extends TfsSvc.Hold {
        /** {@code lines} for 20 s, the first the title; a {@code pairing} also closes when combat starts. */
        void show(boolean pairing, String... lines);

        /** {@code lines} for 20 s with {@code button}, which runs {@code press}, and {@code close}. */
        void alert(String button, String close, Runnable press, String... lines);

        /** Lines read when the box shows; none drops it. */
        void notice(Supplier<String[]> lines);

        /** A reminder's {@code lines}, read when the box shows (none drops it), for 20 s with "Register", which runs
         *  {@code register} (null: no such button), "Don't show this again", which runs {@code never}, and "Dismiss". */
        void remind(Runnable register, Runnable never, Supplier<String[]> lines);
    }

    static final String WRONG_KIT = "You do not have the right equipment, finish the fight with the right equipment "
        + "before the end of the round or you will be given a loss this round";
    static final String OTHER_EVENT = "You're in another event, would you like to unregister for that one to register for this one?";
    public static final String NAME_REFUSED = "Your name can't be used.";
    public static final String NOT_CONNECTED = "Not connected.", WAITING = "Waiting for the connection.";
    private static final Map<String, String> ERRORS = Map.ofEntries(
        Map.entry("not_found", "Event not found."),
        Map.entry("full", "The event is full."),
        Map.entry("closed", "Sign-ups are closed."),
        Map.entry("started", "The event has started."),
        Map.entry("name_taken", "Your name is already in this event."),
        Map.entry("banned", "You are banned from this event."),
        Map.entry("no_name", "Log in to register."),
        Map.entry("name_bad", NAME_REFUSED),
        Map.entry("name_reserved", NAME_REFUSED),
        Map.entry("host_limit", "You already host an event."),
        Map.entry("too_far", "Pick a start within 30 days."),
        Map.entry("not_allowed", "Not allowed."),
        Map.entry("puzzle_bad", "The check failed. Try again."),
        Map.entry("rate_limited", "Too many requests. Wait a moment."),
        Map.entry("bad_request", "The server refused the request."));
    private static final Map<String, String> DONE = Map.of("cancel", "Event cancelled.", "start_now", "Event started.",
        "end", "Event ended.", "remove", "Player removed.", "move", "Player moved.", "decide", "Game decided.",
        "paid", "Prize marked paid.", "ban", "Player banned.", "unban", "Player unbanned.");
    private static final Map<String, String> GONE = Map.of("cancelled", "The event was cancelled.",
        "ended", "The event has ended.", "removed", "You are no longer in this event.");
    private static final Set<String> CLOSED = Set.of("ended", "cancelled");
    private static final Pattern EID = Pattern.compile("[A-Za-z0-9]{10}");
    /** The regions' wire codes and names. */
    public static final String[] REGIONS = {"na-e", "na-w", "eu", "br", "oce", "other"},
        REGION_NAMES = {"NA East", "NA West", "EU", "Brazil", "OCE", "Other"};
    /** The most stored events with prizes to mark paid, and how long one is kept after its start. */
    static final int UNPAID_MAX = 10;
    static final long UNPAID_SEC = 30 * 86400L;
    /** How long a press waits for the server to answer hello. */
    private static final long WAIT_MS = 15_000L;
    /** The frames kept per event: the last of each. */
    private static final String[] KEPT = {"tournament/round", "tournament/standings", "tournament/finished"};
    /** What a view without players keeps of the one before it. */
    private static final String[] PAGE = {"rows", "line", "disputes", "banned"};

    public final TfsSvc tfs;
    private final SocketMgr socket;
    private final SocketBus bus;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, JsonObject> kept = new ConcurrentHashMap<>();
    /** Each event's last card, and its kit. */
    private final Map<String, JsonObject> cards = new ConcurrentHashMap<>();
    private final Map<String, GearSet> eventKits = new ConcurrentHashMap<>();
    /** Toyco's events still to start, each as the last hello named it or its later card. */
    private final Map<String, JsonObject> toyco = new ConcurrentHashMap<>();
    /** The PC's elapsed-time counter, and {@link #nowMs}. */
    LongSupplier mono = () -> System.nanoTime() / 1_000_000;
    volatile LongSupplier clock = System::currentTimeMillis;
    /** The ended events this install hosts with a prize not marked paid, oldest first. */
    private final Set<String> unpaid = new CopyOnWriteArraySet<>();
    private volatile Consumer<String> saveUnpaid = s -> { };
    private boolean started;
    private volatile Boxes boxes;
    private volatile boolean helloed;
    /** The server refused the player's name on the open socket. */
    private volatile boolean refused;
    /** The server answered hello on the open socket, with a refusal or not, {@code name_in_use} aside. */
    private volatile boolean answered;
    private volatile JsonObject list, view, hosted, match, decided;
    private volatile List<GearSet> kits = List.of();
    /** The kit list was asked for on the open socket. */
    private final AtomicBoolean kitsAsked = new AtomicBoolean();
    /** The arena list as the server sent it, and each of its items looked up. */
    private volatile JsonArray arenaList = new JsonArray();
    private final Map<Integer, ArenaItem> arena = new ConcurrentHashMap<>();
    /** The event shown in the panel, its code when found by one, the event this install is registered in, the game
     *  reported absent, and the last outcome to show. */
    private volatile String shown, shownCode, registered, absent, status = "";
    /** Each event's players. */
    private final Map<String, Roster> rosters = new ConcurrentHashMap<>();
    /** The shown event's page can be seen, and the open socket was told that a page can. */
    private volatile boolean onScreen, watched;
    /** When the shown event is asked for again; 0 while no ask waits. */
    private long askAt;
    private volatile String listSort, listQuery, region;
    private volatile Consumer<String> saveRegion = r -> { };
    /** The player's channel; null for none. */
    private volatile Stream stream;
    private volatile Consumer<String> saveStream = s -> { };
    /** The last host/create or event/register, sent again with a puzzle's answer. */
    private volatile String pendingCmd;
    /** A Join Private Event press waits for its card, to sign up with its code. */
    private volatile boolean joining;
    private volatile JsonObject pendingData;
    /** The puzzle being worked out; null for none. */
    private volatile CompletableFuture<String> solving;
    /** Whether the player is logged in. */
    public BooleanSupplier loggedIn = () -> true;
    /** The press that waits, made again once hello is answered (null: none), and until when it waits. */
    private Runnable waiting;
    private long waitsTill;

    @Inject
    public TourneySvc(SocketMgr socket, SocketBus bus) {
        this.socket = socket;
        this.bus = bus;
        tfs = new TfsSvc(socket, bus);
        tfs.now = this::nowMs;
        tfs.out = (cmd, d) -> press(cmd, d, () -> tfs.out.press(cmd, d));
        tfs.again = this::again;
    }

    /** Registers the handlers, once. */
    public synchronized void start() {
        if (started) return;
        started = true;
        handlers();
        tfs.start();
        socket.addResyncListener(tfs::resend);
        socket.addStateListener(() -> {
            if (!socket.isOpen()) {
                helloed = answered = false;
                kitsAsked.set(false);
                clearRefused();
                watched = false;
            }
            fire();
        });
    }

    /** The boxes go to {@code boxes}; From Scratch's watcher, whose boxes with a button go there too, which opens the
     *  panel at an event with {@code opener} while {@code busy} is false, and {@code odd} tells a world that is not a
     *  normal one. */
    public TfsWatch tfsWatch(Boxes boxes, Client client, IntUnaryOperator canon, BooleanSupplier busy, Consumer<String> opener,
                             IntPredicate odd) {
        this.boxes = boxes;
        tfs.hold = boxes;
        tfs.notices = boxes::notice;
        tfs.busy = busy;
        tfs.opener = opener;
        TfsWatch w = new TfsWatch(client, canon, tfs, boxes, odd);
        w.now = tfs.now;
        return w;
    }

    private void handlers() {
        bus.register("hello", this::hello);
        bus.register("error", this::error);
        bus.register("puzzle", this::puzzle);
        bus.register("events/list", d -> {
            for (String k : new String[]{"toyco", "events"}) for (var c : optArray(d, k)) card(c);
            list = d;
            fire();
        });
        bus.register("events/card", d -> {
            var card = optObject(d, "card");
            card(card);
            var v = new JsonObject();
            v.add("card", card);
            shown = optString(card, "eid");
            view = v;
            if (joining) {
                joining = false;
                register(shown, false);
            }
            fire();
        });
        bus.register("host/view", d -> {
            card(optObject(d, "card"));
            hosted = d;
            if (!"host/create".equals(pendingCmd)) {
                fire();
                return;
            }
            done("Event created.");
            show(optString(optObject(d, "card"), "eid"), null);
        });
        bus.register("host/none", d -> {
            hosted = null;
            fire();
        });
        bus.register("host/done", d -> {
            status = DONE.getOrDefault(optString(d, "did"), "Done.");
            send("host/mine");
            refresh(optString(d, "eid"));
        });
        bus.register("event/registered", d -> {
            registered = optString(d, "eid");
            done("Registered.");
            refresh(registered);
        });
        bus.register("event/unregistered", d -> {
            String eid = optString(d, "eid");
            if (eid.equals(registered)) registered = null;
            status = "Unregistered.";
            out(eid);
            refresh(eid);
        });
        bus.register("event/view", this::viewed);
        bus.register("event/roster", d -> {
            String eid = optString(d, "eid");
            if (roster(eid).change(d)) again(eid);
            fire();
        });
        bus.register("event/streamed", d -> {
            status = d.has("stream") ? "Channel saved." : "Channel removed.";
            refresh(optString(d, "eid"));
        });
        bus.register("event/started", d -> turned(optString(d, "eid"), optString(d, "eid").equals(registered)));
        bus.register("event/gone", d -> {
            String eid = optString(d, "eid"), why = optString(d, "why");
            boolean in = eid.equals(registered);
            if (in) leave();
            if (eid.equals(shown)) status = GONE.getOrDefault(why, "");
            if (why.equals("removed")) out(eid);
            turned(eid, in);
        });
        for (String cmd : KEPT) bus.register(cmd, d -> {
            String eid = optString(d, "eid");
            kept.put(cmd + "#" + eid, d);
            if (cmd.equals("tournament/standings") && match != null && eid.equals(optString(match, "eid"))) match = null;
            if (cmd.equals("tournament/finished")) {
                boolean mine = eid.equals(registered);
                if (mine) leave();
                if (!mine || eid.equals(shown)) ask(eid);
            }
            fire();
        });
        bus.register("tournament/match", d -> {
            match = d;
            absent = null;
            String title = titleOf(optString(d, "eid")), kit = optString(d, "kit");
            String world = "World " + optInt(d, "world", 0) + ", " + optString(d, "place");
            boxes.show(true, kit.isEmpty() ? new String[]{title, "Round " + optInt(d, "round", 0), "Opponent: " + optString(d, "opponent"), world}
                : new String[]{title, "Round " + optInt(d, "round", 0), "Opponent: " + optString(d, "opponent"), world, "Kit: " + kit});
            fire();
        });
        bus.register("tournament/bye", d -> {
            match = null;
            boxes.show(false, titleOf(optString(d, "eid")), "Round " + optInt(d, "round", 0),
                "You have a bye: " + points(optDouble(d, "points", 0)) + " points.");
            fire();
        });
        bus.register("tournament/decided", d -> {
            decided = d;
            boolean open = optBool(d, "open", false);
            if (match != null && optString(match, "sid").equals(optString(d, "sid")) && !open) match = null;
            if (open && "loss".equals(optString(d, "result"))) {
                String[] lines = {titleOf(optString(d, "eid")), WRONG_KIT};
                notice(() -> lines);
            }
            status = result(optString(d, "result")) + ": " + points(optDouble(d, "points", 0)) + " points.";
            fire();
        });
        bus.register("tournament/disputed", d -> {
            status = "A game is disputed. The host decides it.";
            refresh(optString(d, "eid"));
        });
        bus.register("tournament/notice", d -> {
            String eid = optString(d, "eid"), title = titleOf(eid), text = optString(d, "text"), sid = optString(d, "sid");
            String code = optString(d, "code");
            if ("absent".equals(code)) {
                absent = sid;
                boxes.alert("I'm here", "Dismiss", () -> here(sid), title, text);
            }
            else boxes.show(false, title, text);
            if ("removed".equals(code) && eid.equals(registered)) {
                leave();
                refresh(eid);
            }
            else fire();
        });
        bus.register("tournament/result_ok", d -> done("Result sent."));
        bus.register("tournament/no_show_ok", d -> done("No-show reported."));
        bus.register("tournament/here_ok", d -> {
            absent = null;
            done("Sent.");
        });
        bus.register("tournament/forfeit_ok", d -> {
            leave();
            done("You left the event.");
        });
        bus.register("kits", d -> {
            List<GearSet> out = new ArrayList<>();
            for (var k : optArray(d, "kits")) {
                var set = GearSet.fromJson(k);
                if (set != null) out.add(set);
            }
            kits = List.copyOf(out);
            arena.clear();
            arenaList = optArray(d, "arena");
            fire();
        });
    }

    private void hello(JsonObject d) {
        long now = optLong(d, "now", 0), at = mono.getAsLong();
        if (now > 0) clock = () -> now * 1000 + mono.getAsLong() - at;
        toyco.clear();
        for (var e : optArray(d, "toyco")) if (e.isJsonObject()) toyco.put(optString(e.getAsJsonObject(), "eid"), e.getAsJsonObject());
        helloed = answered = true;
        clearRefused();
        if (NOT_CONNECTED.equals(status)) status = "";
        String eid = optString(d, "eid", null);
        if (eid == null) leave();
        else registered = eid;
        send("host/mine");
        if (eid != null) ask(eid);
        String s = shown;
        if (s != null && !s.equals(eid)) ask(s);
        for (String e : unpaid) if (!e.equals(eid) && !e.equals(s)) ask(e);
        if (listSort != null) list(listSort, listQuery);
        release();
        fire();
    }

    /** An event view. Through one without players those held stay, with the last one's {@link #PAGE}; of a private event
     *  whose host the player is not, and which they are not in, neither does. */
    private void viewed(JsonObject d) {
        JsonObject card = optObject(d, "card"), me = optObject(d, "me"), was = view;
        card(card);
        String eid = optString(card, "eid");
        if (eid.equals(registered)) match = optObject(d, "match");
        if (d.has("rows")) kept.remove("tournament/standings#" + eid);
        if (d.has("round")) kept.put("tournament/round#" + eid, optObject(d, "round"));
        boolean listed = keepUnpaid(d) || unpaid.contains(eid);
        if (!eid.equals(shown)) {
            if (listed) fire();
            return;
        }
        if (roster(eid).view(d)) again(eid);
        if (!d.has("roster") && !d.has("names")) {
            if (optBool(card, "private", false) && !optBool(d, "host", false) && (me == null || "removed".equals(optString(me, "state"))))
                drop(eid);
            else if (was != null) for (String k : PAGE) if (was.has(k) && !d.has(k)) d.add(k, was.get(k));
        }
        view = d;
        fire();
    }

    /** The player is out of event {@code eid}: of a private one they do not host, only its card stays. */
    private void out(String eid) {
        var card = cards.get(eid);
        if (!optBool(card, "private", false) || eid.equals(optString(optObject(hosted, "card"), "eid"))) return;
        drop(eid);
        if (!eid.equals(shown)) return;
        var v = new JsonObject();
        v.add("card", card);
        view = v;
    }

    /** Drops the names held of event {@code eid}. */
    private void drop(String eid) {
        roster(eid).clear();
        tfs.drop(eid);
        for (String cmd : KEPT) kept.remove(cmd + "#" + eid);
    }

    /** Keeps an ended event this install hosts while a prize is not marked paid, for 30 days from its start, at most
     *  {@link #UNPAID_MAX} of them; true when the stored list changed. */
    private boolean keepUnpaid(JsonObject v) {
        var card = optObject(v, "card");
        String eid = optString(card, "eid");
        if (!EID.matcher(eid).matches()) return false;
        boolean open = false;
        if (optBool(v, "host", false) && "ended".equals(optString(card, "status"))
            && optLong(card, "start_at", 0) > tfs.now.getAsLong() / 1000 - UNPAID_SEC) {
            for (var p : optArray(v, "prizes")) open |= p.isJsonObject() && !optBool(p.getAsJsonObject(), "paid", false);
        }
        if (open == unpaid.contains(eid)) return false;
        if (open && unpaid.size() >= UNPAID_MAX) unpaid.remove(unpaid.iterator().next());
        if (open) unpaid.add(eid);
        else unpaid.remove(eid);
        saveUnpaid.accept(String.join(",", unpaid));
        return true;
    }

    /** Reads the stored events with prizes to mark paid ({@code stored}: eids, comma-separated); each change is saved
     *  with {@code save}. */
    public void unpaidStore(String stored, Consumer<String> save) {
        unpaid.clear();
        if (stored != null) {
            for (String e : stored.split(",")) if (EID.matcher(e).matches() && unpaid.size() < UNPAID_MAX) unpaid.add(e);
        }
        saveUnpaid = save;
    }

    /** The ended events this install hosts with a prize not marked paid. */
    public List<String> unpaid() {
        return new ArrayList<>(unpaid);
    }

    /** A name was accepted or the socket closed: a refused name's text goes. */
    private void clearRefused() {
        refused = false;
        if (NAME_REFUSED.equals(status)) status = "";
    }

    /** A refusal; a name refused at hello is kept as {@link #refused()}, and while it is, a refusal for having no name
     *  reads {@link #NAME_REFUSED}; a hello refused with {@code name_in_use} or {@code too_many_names} shows nothing. */
    private void error(JsonObject d) {
        String cmd = optString(d, "cmd"), code = optString(d, "code");
        if ("event/view".equals(cmd)) for (var r : rosters.values()) r.refused();
        if ("puzzle_needed".equals(code)) {
            status = "Checking, up to 30 seconds.";
        }
        else if ("in_other_event".equals(code) && "event/register".equals(pendingCmd)) {
            String eid = optString(pendingData, "eid"), with = optString(pendingData, "code", null);
            pendingCmd = null;
            boxes.alert("Yes", "No", () -> register(eid, true, with), titleOf(eid), OTHER_EVENT);
            status = "";
        }
        else if ("hello".equals(cmd) && NAME_REFUSED.equals(ERRORS.get(code))) refused = true;
        else if (!"hello".equals(cmd) || !"name_in_use".equals(code) && !"too_many_names".equals(code)) {
            if (cmd.equals(pendingCmd)) pendingCmd = null;
            status = refused && "no_name".equals(code) ? NAME_REFUSED : ERRORS.getOrDefault(code, "The server refused the request.");
        }
        if ("hello".equals(cmd) && !"name_in_use".equals(code)) {
            answered = true;
            release();
        }
        fire();
    }

    /** The puzzle's answer, worked out off RuneLite's threads, goes with the request that needed it; when it fails or
     *  takes too long, nothing goes. */
    private void puzzle(JsonObject d) {
        String cmd = pendingCmd, challenge = optString(d, "challenge");
        var data = pendingData;
        if (cmd == null || data == null) return;
        stop();
        var f = Puzzle.solve(challenge, optInt(d, "bits", 0));
        solving = f;
        f.thenAccept(nonce -> {
            var out = data.deepCopy();
            var p = new JsonObject();
            p.addProperty("challenge", challenge);
            p.addProperty("nonce", nonce);
            out.add("puzzle", p);
            socket.send(cmd, out);
        }).exceptionally(e -> {
            if (f.isCancelled()) return null;
            status = ERRORS.get("puzzle_bad");
            fire();
            return null;
        });
    }

    /** Stops the puzzle being worked out. */
    public void stop() {
        var f = solving;
        solving = null;
        if (f != null) f.cancel(true);
    }

    // ---------------------------------------------------------------- requests

    /** Sends {@code cmd} with the fields given as name, value pairs; a null value is left out. */
    public boolean send(String cmd, Object... fields) {
        return socket.send(cmd, data(fields));
    }

    private static JsonObject data(Object... fields) {
        var d = new JsonObject();
        for (int i = 0; i + 1 < fields.length; i += 2) {
            Object v = fields[i + 1];
            if (v instanceof JsonElement) d.add((String) fields[i], (JsonElement) v);
            else if (v instanceof Number) d.addProperty((String) fields[i], (Number) v);
            else if (v instanceof Boolean) d.addProperty((String) fields[i], (Boolean) v);
            else if (v != null) d.addProperty((String) fields[i], v.toString());
        }
        return d;
    }

    /** The events, by {@code sort} ("players" or "date"): the public ones, or with {@code query} those whose host's or a
     *  player's name starts with it, private ones too. */
    public void list(String sort, String query) {
        listSort = sort;
        listQuery = query == null || query.trim().isEmpty() ? null : query.trim();
        send("events/list", "sort", sort, "q", listQuery);
    }

    /** Sends a press's {@code cmd}, with fields as {@link #send} takes them. */
    public boolean press(String cmd, Object... fields) {
        return press(cmd, data(fields), () -> press(cmd, fields));
    }

    /** Sends a press once the server has answered hello; false for one made before that. It waits for the answer up to
     *  {@link #WAIT_MS}, the last one made alone, and {@code again} makes it then; with the player logged out none waits. */
    private synchronized boolean press(String cmd, JsonObject d, Runnable again) {
        if ((answered || !socket.isConnected()) && socket.send(cmd, d)) return true;
        boolean in = loggedIn.getAsBoolean();
        waiting = in ? again : null;
        waitsTill = mono.getAsLong() + WAIT_MS;
        status = in ? WAITING : NOT_CONNECTED;
        fire();
        return false;
    }

    /** Drops the press that has waited its time. */
    private synchronized void drop() {
        if (waiting == null || mono.getAsLong() < waitsTill) return;
        waiting = null;
        status = NOT_CONNECTED;
        fire();
    }

    /** The server answered hello: the press that waits is made again. */
    private void release() {
        Runnable again;
        synchronized (this) {
            drop();
            again = waiting;
            waiting = null;
        }
        if (again == null) return;
        status = "";
        again.run();
    }

    /** The private event with {@code code}: found by it, signed up for with it, then shown. */
    public void joinPrivate(String code) {
        shownCode = code.trim();
        joining = press("events/code", data("code", shownCode), () -> joinPrivate(code));
    }

    /** The panel shows event {@code eid} (null: none), found by {@code code} when private and not one's own. */
    public synchronized void show(String eid, String code) {
        if (!Objects.equals(eid, shown)) {
            if (shown != null) {
                roster(shown).clear();
                stale(shown);
            }
            view = null;
            status = "";
            shownCode = code;
        }
        else if (code != null) shownCode = code;
        shown = eid;
        if (eid != null) ask(eid);
        else unwatch();
        fire();
    }

    /** Whether the shown event's page can be seen: once it can, the event is asked for again. */
    public synchronized void onScreen(boolean on) {
        if (on == onScreen) return;
        onScreen = on;
        if (shown == null) return;
        if (on) ask(shown);
        else {
            unwatch();
            stale(shown);
        }
    }

    /** Asks for event {@code eid}: the shown one with its code, and with {@code watch} while its page can be seen. */
    private synchronized void ask(String eid) {
        boolean page = eid.equals(shown), watch = page && onScreen;
        if (page) askAt = 0;
        if (send("event/view", "eid", eid, "code", page ? shownCode : null, "watch", watch ? true : null)) watched |= watch;
    }

    /** Event {@code eid} started or closed: a player {@code in} it asks for it at once, anyone else's page on screen up to
     *  10 s later. */
    private synchronized void turned(String eid, boolean in) {
        if (in) refresh(eid);
        else {
            if (askAt == 0 && onScreen && eid.equals(shown)) askAt = tfs.now.getAsLong() + (long) (tfs.rnd.getAsDouble() * 10_000);
            fire();
        }
    }

    /** Each game tick: the press that has waited its time is dropped; the ask that waits, once it is time, unless the page
     *  already shows the event closed. */
    public synchronized void tick() {
        drop();
        if (askAt == 0 || tfs.now.getAsLong() < askAt) return;
        askAt = 0;
        if (!CLOSED.contains(optString(optObject(view, "card"), "status"))) ask(shown);
    }

    /** Asks for the shown event again: some of what its page is sent was missed. */
    private void again(String eid) {
        if (onScreen && eid.equals(shown)) ask(eid);
    }

    /** No page can be seen: no ask waits, and the socket that was told of one is told so, once. */
    private void unwatch() {
        askAt = 0;
        if (watched) send("event/unwatch");
        watched = false;
    }

    /** Drops event {@code eid}'s round, unless it is the player's event or the one they host. */
    private void stale(String eid) {
        if (!eid.equals(registered) && !eid.equals(optString(optObject(hosted, "card"), "eid"))) kept.remove("tournament/round#" + eid);
    }

    /** The region is {@code stored}, whatever its case, NA East for none or one not listed; each pick is saved with
     *  {@code save}. */
    public void regionStore(String stored, Consumer<String> save) {
        int i = Arrays.asList(REGIONS).indexOf(stored == null ? "" : stored.trim().toLowerCase(Locale.ROOT));
        region = REGIONS[Math.max(i, 0)];
        saveRegion = save;
    }

    /** The region sent with each registration; null before {@link #regionStore}. */
    public String region() {
        return region;
    }

    public void region(String r) {
        region = r;
        saveRegion.accept(r);
    }

    /** The player's channel is {@code stored}, none when it is not one; each change is saved with {@code save}, "" for
     *  none. */
    public void streamStore(String stored, Consumer<String> save) {
        stream = Stream.read(stored);
        saveStream = save;
    }

    /** The player's channel, sent with each event they host or sign up for; null for none. */
    public Stream stream() {
        return stream;
    }

    public void stream(Stream s) {
        stream = s;
        saveStream.accept(s == null ? "" : s.text());
    }

    /** Event {@code eid}, which the player is in or hosts, shows the player's channel as it is now. */
    public void sendStream(String eid) {
        press("event/stream", "eid", eid, "stream", channel());
    }

    private JsonObject channel() {
        var s = stream;
        return s == null ? null : s.json();
    }

    /** Asks for the kit list, once on a socket, until it has come; it is kept while the client runs. */
    public void askKits() {
        if (helloed && kits.isEmpty() && kitsAsked.compareAndSet(false, true) && !send("kits/get")) kitsAsked.set(false);
    }

    /** The time in ms: the server's, counted on from the last hello that named it, else the PC's. */
    public long nowMs() {
        return clock.getAsLong();
    }

    /** The events with reminders that are still to start: the one the player is in, the one they host and Toyco's; none
     *  while not connected. */
    public List<Upcoming> upcoming() {
        List<Upcoming> out = new ArrayList<>();
        if (!helloed) return out;
        String in = registered, mine = optString(optObject(hosted, "card"), "eid", null);
        var eids = new LinkedHashSet<>(Arrays.asList(in, mine));
        eids.addAll(toyco.keySet());
        for (String e : eids) {
            var c = e == null ? null : toyco.getOrDefault(e, cards.get(e));
            if (c != null && "open".equals(optString(c, "status", "open")))
                out.add(new Upcoming(e, optString(c, "title"), optLong(c, "start_at", 0), e.equals(in), e.equals(mine)));
        }
        return out;
    }

    public void register(String eid, boolean replace) {
        register(eid, replace, eid.equals(shown) ? shownCode : null);
    }

    /** Signs up for {@code eid} with private code {@code code}, null for none. */
    public void register(String eid, boolean replace, String code) {
        pend("event/register", "eid", eid, "code", code, "replace", replace, "region", region, "stream", channel());
    }

    public void unregister(String eid) {
        press("event/unregister", "eid", eid);
    }

    /** Hosts an event with the Host form's fields. */
    public void create(JsonObject form) {
        if (stream != null) form.add("stream", channel());
        pendingCmd = "host/create";
        pendingData = form;
        if (!press("host/create", form, () -> create(form))) pendingCmd = null;
    }

    private void pend(String cmd, Object... fields) {
        pendingCmd = cmd;
        pendingData = data(fields);
        if (!press(cmd, pendingData, () -> pend(cmd, fields))) pendingCmd = null;
    }

    /** A box at the top of the game view with {@code lines} as they are when it shows; none drops it. */
    public void notice(Supplier<String[]> lines) {
        boxes.notice(lines);
    }

    public void here(String sid) {
        press("tournament/here", "sid", sid);
    }

    /** Asks for {@code eid}'s view again when the panel shows it or the player is registered in it. */
    private void refresh(String eid) {
        if (eid.equals(shown) || eid.equals(registered)) ask(eid);
        fire();
    }

    /** The request that needed a puzzle went through; {@code text} becomes the status. */
    private void done(String text) {
        pendingCmd = null;
        if (text != null) status = text;
        fire();
    }

    /** The player's registration is over. */
    private void leave() {
        registered = null;
        match = null;
        absent = null;
    }

    // ---------------------------------------------------------------- state

    public void listen(Runnable l) {
        listeners.add(l);
    }

    public void unlisten(Runnable l) {
        listeners.remove(l);
    }

    void fire() {
        SwingUtilities.invokeLater(() -> {
            for (var l : listeners) {
                try {
                    l.run();
                }
                catch (Exception e) {
                }
            }
        });
    }

    /** Whether the server has answered {@code hello} on the open socket. */
    public boolean connected() {
        return helloed;
    }

    /** Whether the server refused the player's name on the open socket. */
    public boolean refused() {
        return refused;
    }

    public JsonObject list() {
        return list;
    }

    /** The shown event's view, or its card alone when found by code; null before it arrives. */
    public JsonObject view() {
        return view;
    }

    public String shown() {
        return shown;
    }

    /** Event {@code eid}'s players, as far as the server sent them. */
    public Roster roster(String eid) {
        return rosters.computeIfAbsent(eid, e -> new Roster());
    }

    /** The hosted event's host view; null for none. */
    public JsonObject hosted() {
        return hosted;
    }

    /** The open game; null for none. */
    public JsonObject match() {
        return match;
    }

    public String registered() {
        return registered;
    }

    /** The game the player was reported absent from; null for none. */
    public String absent() {
        return absent;
    }

    public String status() {
        return status;
    }

    /** The last {@code cmd} frame of {@code eid}: tournament/round, standings or finished; null for none. */
    public JsonObject kept(String cmd, String eid) {
        return eid == null ? null : kept.get(cmd + "#" + eid);
    }


    public List<GearSet> kits() {
        return kits;
    }

    /** On the client thread: each arena item not yet looked up is, with {@code look} (its id and the arena's quantity);
     *  the panel draws again when any was. The list is asked for once the event shown or the registered one has a kit. */
    public void lookUp(BiFunction<Integer, Integer, ArenaItem> look) {
        if (kitOf(shown) != null || kitOf(registered) != null) askKits();
        var list = arenaList;
        if (arena.size() >= list.size()) return;
        boolean any = false;
        for (var e : list) {
            var o = e.isJsonObject() ? e.getAsJsonObject() : null;
            int id = optInt(o, "id", 0);
            var a = id > 0 && !arena.containsKey(id) ? look.apply(id, Math.max(1, optInt(o, "qty", 1))) : null;
            if (a == null) continue;
            arena.put(id, a);
            any = true;
        }
        if (any) fire();
    }

    /** The arena items looked up, by name. */
    public List<ArenaItem> arena() {
        List<ArenaItem> out = new ArrayList<>(arena.values());
        out.sort(Comparator.comparing(a -> a.name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /** Arena item {@code id}, once looked up; null otherwise. */
    public ArenaItem arenaItem(int id) {
        return arena.get(id);
    }

    /** The last game decision; null for none. */
    public JsonObject decided() {
        return decided;
    }

    /** The kit of the event this install is registered in, while its Kit check is On; null otherwise. */
    public GearSet checkedKit() {
        String eid = registered;
        return eid != null && optBool(cards.get(eid), "kit_check", false) ? kitOf(eid) : null;
    }

    /** Event {@code eid}'s kit, from its card; null for none. */
    public GearSet kitOf(String eid) {
        return eid == null ? null : eventKits.get(eid);
    }

    /** Whether event {@code eid}'s card says it is running. */
    public boolean running(String eid) {
        return eid != null && "running".equals(optString(cards.get(eid), "status"));
    }

    public String titleOf(String eid) {
        var c = eid == null ? null : cards.get(eid);
        return c == null ? "Events" : optString(c, "title");
    }

    private void card(JsonElement card) {
        if (card == null || !card.isJsonObject()) return;
        var c = card.getAsJsonObject();
        String eid = optString(c, "eid");
        cards.put(eid, c);
        toyco.replace(eid, c);
        var kit = GearSet.fromJson(c.get("kit"));
        if (kit == null) eventKits.remove(eid);
        else eventKits.put(eid, kit);
    }

    static String result(String r) {
        switch (r) {
            case "win": return "Win";
            case "loss": return "Loss";
            case "draw": return "Draw";
            default: return "No result";
        }
    }

    /** {@code p} without a trailing ".0". */
    public static String points(double p) {
        return p == Math.rint(p) ? String.valueOf((long) p) : String.valueOf(p);
    }
}
