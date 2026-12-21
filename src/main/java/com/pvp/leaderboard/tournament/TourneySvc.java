package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import com.pvp.leaderboard.service.socket.*;
import java.util.*;
import java.util.concurrent.*;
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
    }

    static final String WRONG_KIT = "You do not have the right equipment, finish the fight with the right equipment "
        + "before the end of the round or you will be given a loss this round";
    static final String OTHER_EVENT = "You're in another event, would you like to unregister for that one to register for this one?";
    public static final String NAME_REFUSED = "Your name can't be used.";
    public static final String NOT_CONNECTED = "Not connected.";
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
    private static final Pattern EID = Pattern.compile("[A-Za-z0-9]{10}");
    /** The regions' wire codes and names. */
    public static final String[] REGIONS = {"na-e", "na-w", "eu", "br", "oce", "other"},
        REGION_NAMES = {"NA East", "NA West", "EU", "Brazil", "OCE", "Other"};
    /** The most stored events with prizes to mark paid, and how long one is kept after its start. */
    static final int UNPAID_MAX = 10;
    static final long UNPAID_SEC = 30 * 86400L;
    /** The frames kept per event: the last of each. */
    private static final String[] KEPT = {"tournament/round", "tournament/standings", "tournament/finished"};

    public final TfsSvc tfs;
    private final SocketMgr socket;
    private final SocketBus bus;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, JsonObject> kept = new ConcurrentHashMap<>();
    /** Each event's last card, and its kit. */
    private final Map<String, JsonObject> cards = new ConcurrentHashMap<>();
    private final Map<String, GearSet> eventKits = new ConcurrentHashMap<>();
    /** The ended events this install hosts with a prize not marked paid, oldest first. */
    private final Set<String> unpaid = new CopyOnWriteArraySet<>();
    private volatile Consumer<String> saveUnpaid = s -> { };
    private boolean started;
    private volatile Boxes boxes;
    private volatile boolean helloed;
    /** The server refused the player's name on the open socket. */
    private volatile boolean refused;
    private volatile JsonObject list, view, hosted, match, decided;
    private volatile List<GearSet> kits = List.of();
    /** The arena list as the server sent it, and each of its items looked up. */
    private volatile JsonArray arenaList = new JsonArray();
    private final Map<Integer, ArenaItem> arena = new ConcurrentHashMap<>();
    /** The event shown in the panel, its code when found by one, the event this install is registered in, the game
     *  reported absent, and the last outcome to show. */
    private volatile String shown, shownCode, registered, absent, status = "";
    private volatile String listSort, listQuery, region;
    private volatile Consumer<String> saveRegion = r -> { };
    /** The last host/create or event/register, sent again with a puzzle's answer. */
    private volatile String pendingCmd;
    /** A Join Private Event press waits for its card, to sign up with its code. */
    private volatile boolean joining;
    private volatile JsonObject pendingData;
    /** The puzzle being worked out; null for none. */
    private volatile CompletableFuture<String> solving;

    @Inject
    public TourneySvc(SocketMgr socket, SocketBus bus) {
        this.socket = socket;
        this.bus = bus;
        tfs = new TfsSvc(socket, bus);
        tfs.now = System::currentTimeMillis;
        tfs.unsent = () -> sent(false);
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
                helloed = false;
                clearRefused();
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
            refresh(eid);
        });
        bus.register("event/view", this::viewed);
        bus.register("event/started", d -> refresh(optString(d, "eid")));
        bus.register("event/gone", d -> {
            String eid = optString(d, "eid");
            if (eid.equals(registered)) leave();
            if (eid.equals(shown)) status = GONE.getOrDefault(optString(d, "why"), "");
            fire();
        });
        for (String cmd : KEPT) bus.register(cmd, d -> {
            String eid = optString(d, "eid");
            kept.put(cmd + "#" + eid, d);
            if (cmd.equals("tournament/standings") && match != null && eid.equals(optString(match, "eid"))) match = null;
            if (cmd.equals("tournament/finished")) {
                boolean mine = eid.equals(registered);
                if (mine) leave();
                if (!mine || eid.equals(shown)) send("event/view", "eid", eid, "code", eid.equals(shown) ? shownCode : null);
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
        helloed = true;
        clearRefused();
        if (NOT_CONNECTED.equals(status)) status = "";
        String eid = optString(d, "eid", null);
        if (eid == null) leave();
        else registered = eid;
        send("host/mine");
        send("kits/get");
        if (eid != null) send("event/view", "eid", eid);
        String s = shown;
        if (s != null && !s.equals(eid)) send("event/view", "eid", s, "code", shownCode);
        for (String e : unpaid) if (!e.equals(eid) && !e.equals(s)) send("event/view", "eid", e);
        if (listSort != null) list(listSort, listQuery);
        fire();
    }

    private void viewed(JsonObject d) {
        var card = optObject(d, "card");
        card(card);
        String eid = optString(card, "eid");
        if (eid.equals(registered)) match = optObject(d, "match");
        boolean listed = keepUnpaid(d) || unpaid.contains(eid);
        if (!eid.equals(shown)) {
            if (listed) fire();
            return;
        }
        view = d;
        fire();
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
        var d = new JsonObject();
        for (int i = 0; i + 1 < fields.length; i += 2) {
            Object v = fields[i + 1];
            if (v instanceof JsonElement) d.add((String) fields[i], (JsonElement) v);
            else if (v instanceof Number) d.addProperty((String) fields[i], (Number) v);
            else if (v instanceof Boolean) d.addProperty((String) fields[i], (Boolean) v);
            else if (v != null) d.addProperty((String) fields[i], v.toString());
        }
        return socket.send(cmd, d);
    }

    /** The events, by {@code sort} ("players" or "date"): the public ones, or with {@code query} those whose host's or a
     *  player's name starts with it, private ones too. */
    public void list(String sort, String query) {
        listSort = sort;
        listQuery = query == null || query.trim().isEmpty() ? null : query.trim();
        send("events/list", "sort", sort, "q", listQuery);
    }

    /** Sends a press's {@code cmd} as {@link #send} does; one that cannot be sent makes the status "Not connected.". */
    public boolean press(String cmd, Object... fields) {
        return sent(send(cmd, fields));
    }

    /** {@code ok}; false makes the status "Not connected.". */
    private boolean sent(boolean ok) {
        if (!ok) {
            status = NOT_CONNECTED;
            fire();
        }
        return ok;
    }

    /** The private event with {@code code}: found by it, signed up for with it, then shown. */
    public void joinPrivate(String code) {
        shownCode = code.trim();
        joining = sent(send("events/code", "code", shownCode));
    }

    /** The panel shows event {@code eid} (null: none), found by {@code code} when private and not one's own. */
    public void show(String eid, String code) {
        if (!Objects.equals(eid, shown)) {
            view = null;
            status = "";
            shownCode = code;
        }
        else if (code != null) shownCode = code;
        shown = eid;
        if (eid != null) send("event/view", "eid", eid, "code", shownCode);
        fire();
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

    public void register(String eid, boolean replace) {
        register(eid, replace, eid.equals(shown) ? shownCode : null);
    }

    /** Signs up for {@code eid} with private code {@code code}, null for none. */
    public void register(String eid, boolean replace, String code) {
        pend("event/register", "eid", eid, "code", code, "replace", replace, "region", region);
    }

    public void unregister(String eid) {
        press("event/unregister", "eid", eid);
    }

    /** Hosts an event with the Host form's fields. */
    public void create(JsonObject form) {
        pendingCmd = "host/create";
        pendingData = form;
        if (!sent(socket.send("host/create", form))) pendingCmd = null;
    }

    private void pend(String cmd, Object... fields) {
        var d = new JsonObject();
        pendingCmd = cmd;
        pendingData = d;
        for (int i = 0; i + 1 < fields.length; i += 2) {
            Object v = fields[i + 1];
            if (v instanceof Boolean) d.addProperty((String) fields[i], (Boolean) v);
            else if (v != null) d.addProperty((String) fields[i], v.toString());
        }
        if (!sent(socket.send(cmd, d))) pendingCmd = null;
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
        if (eid.equals(shown) || eid.equals(registered)) send("event/view", "eid", eid, "code", eid.equals(shown) ? shownCode : null);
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
     *  the panel draws again when any was. */
    public void lookUp(BiFunction<Integer, Integer, ArenaItem> look) {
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
