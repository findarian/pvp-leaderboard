package com.pvp.leaderboard.ui.events;

import com.google.gson.*;
import com.pvp.leaderboard.config.PvPLeaderboardConfig;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.List;
import java.util.function.*;
import javax.swing.*;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.*;
import static com.pvp.leaderboard.tournament.TourneySvc.points;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static javax.swing.BorderFactory.*;

/**
 * The Events view: the warning until Yes in its box, then Toyco's events, Host an event, the list with its sorts, the
 * player-name search and Join Private Event, an event (its card, rules, sign-up, channels, game, kit, standings, names,
 * host tools and banned players) and the Host form.
 */
public class EventsPanel extends JPanel {
    static final String[] TOURNAMENT_RULES = {"Each round you fight a player on the same score.", "Per round points",
        "Kill = 2 points", "Expect Damage on Tracker = 1 point", "KO = 0.5 points"};
    static final String SWISS_LAST = "Most points after the last round wins.";
    static final String KNOCKOUT_LAST = "From round 3, the bottom players on points are out after each round, fewer each "
        + "time, until 2 are left. Whoever wins the final fight wins.";
    static final String SATURDAY = "9 rounds. Players level for first play on until one is left.";
    static final String SCRATCH_RULES = "Go to world 304 in Ferox and deposit all items. Anything gained in the wilderness "
        + "will count towards gp. You can buy items from the ge or withdraw them from the bank as long as you have gained "
        + "the gp from the wilderness. Most gp at the end wins";
    /** The text sizes: buttons, headings, lines, small muted lines, and the code and Host tools. */
    static final float BUTTON_PT = 16f, HEAD_PT = 18f, LINE_PT = 18f, SMALL_PT = 15f, BIG_PT = 20f;
    /** The side panel's width inside its 10 px border. */
    static final int WIDTH = PluginPanel.PANEL_WIDTH - 20;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE MMM d HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final Color RED = new Color(0xFF3B3B), GREEN = new Color(0x3ECF8E), RED_BG = new Color(0x5A2A2A),
        RED_FG = new Color(0xFFB3B3);

    private final TourneySvc svc;
    private final BooleanSupplier on, loggedIn, inCombat;
    private final Runnable accept;
    /** An item's icon by id and count. */
    private final BiFunction<Integer, Integer, AsyncBufferedImage> icons;
    /** The registered event's kit check. */
    private final Supplier<GearDiff> check;
    private final Runnable onChange = this::changed;
    /** Back to Performance, from the warning box's No. */
    Runnable cancel = () -> { };
    /** RuneLite's "Are you sure?" box with the Events warning: true for Yes. */
    BooleanSupplier ask = () -> JOptionPane.showOptionDialog(this, PvPLeaderboardConfig.EVENTS_WARNING, "Are you sure?",
        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, new String[]{"Yes", "No"}, "No") == JOptionPane.YES_OPTION;
    /** The tab was opened while Events was off, and its box has not shown yet. */
    private volatile boolean asking;
    /** The side panel is open on this plugin, and Events is picked in it. */
    private boolean active, picked;
    private final JPanel home = Ui.column(), top = Ui.column(), cards = Ui.column(), page = Ui.column();
    private final PlayerList ev = new PlayerList();
    private final JTextField search = field("Player name"), code = field("Private code"), cardCode = field("Private code");
    private String view = "home", sort = "players";
    private boolean rulesShown;
    /** The private card whose code box is open, and whether its button signs up (else it opens the event). */
    private String codeFor;
    private boolean codeRegister;
    /** The player whose host tools are open. */
    private String hostOpen;
    private HostForm form;
    private ScratchView scratch;

    public EventsPanel(TourneySvc svc, BooleanSupplier on, BooleanSupplier loggedIn, Runnable accept,
                       BiFunction<Integer, Integer, AsyncBufferedImage> icons, Supplier<GearDiff> check, BooleanSupplier inCombat) {
        super(new BorderLayout());
        this.svc = svc;
        this.on = on;
        this.loggedIn = svc.loggedIn = loggedIn;
        this.accept = accept;
        this.icons = icons;
        this.check = check;
        this.inCombat = inCombat;
        var region = new JComboBox<>(TourneySvc.REGION_NAMES);
        Ui.font(region, Font.PLAIN, LINE_PT);
        region.setSelectedIndex(Math.max(0, Arrays.asList(TourneySvc.REGIONS).indexOf(svc.region())));
        region.addActionListener(e -> svc.region(TourneySvc.REGIONS[region.getSelectedIndex()]));
        home.add(row(text("Your region", Color.WHITE), region));
        home.add(top);
        home.add(row(button("Host an event", () -> {
            form = new HostForm(svc, () -> go("home"), icons);
            go("host");
        })));
        home.add(Ui.left(text("Sort by", Color.WHITE)));
        home.add(row(button("Date", () -> sort("date")), button("Most players", () -> sort("players"))));
        search.addActionListener(e -> sort(sort));
        home.add(row(search, button("Search", () -> sort(sort))));
        code.addActionListener(e -> svc.joinPrivate(code.getText()));
        home.add(row(code));
        home.add(row(button("Join Private Event", () -> svc.joinPrivate(code.getText()))));
        home.add(cards);
        cardCode.addActionListener(e -> {
            if (codeFor != null) codeEntered(codeFor);
        });
        page.add(row(button("Back", () -> svc.show(null, null))));
        page.add(ev);
        svc.listen(onChange);
        draw();
    }

    /** Stops following the server's frames. */
    public void close() {
        svc.unlisten(onChange);
    }

    /** Events was picked at the top of the panel: while Events is off, the warning's box, once out of combat. */
    public void opened() {
        if (on.getAsBoolean() && view.equals("home")) svc.list(sort, search.getText());
        picked = true;
        asking = !on.getAsBoolean();
        draw();
        if (asking) SwingUtilities.invokeLater(this::askNow);
    }

    /** Performance was picked: no box waits. */
    public void left() {
        asking = false;
        picked = false;
        seen();
    }

    /** RuneLite opened the side panel on this plugin, or closed it. */
    public void active(boolean active) {
        this.active = active;
        seen();
    }

    /** Tells the service whether an event's page can be seen now. */
    private void seen() {
        svc.onScreen(active && picked && on.getAsBoolean());
    }

    /** Each game tick: an ask that waits, and a box that waits is looked at again on Swing's thread. */
    public void tick() {
        svc.tick();
        if (asking) SwingUtilities.invokeLater(this::askNow);
    }

    /** The warning's box, while one waits, the player is out of combat with another player and Events is still off:
     *  Yes turns Events on and opens the Events view; No, or closing it, goes back to Performance. */
    private void askNow() {
        if (!asking || inCombat.getAsBoolean()) return;
        asking = false;
        if (on.getAsBoolean()) return;
        if (ask.getAsBoolean()) {
            accept.run();
            opened();
        }
        else cancel.run();
    }

    /** Shows event {@code eid}. */
    public void showEvent(String eid) {
        showEvent(eid, null);
    }

    /** Shows event {@code eid}, private with code {@code code} (null: none). */
    private void showEvent(String eid, String code) {
        rulesShown = false;
        hostOpen = null;
        svc.show(eid, code);
        go("event");
    }

    private void sort(String s) {
        sort = s;
        svc.list(s, search.getText());
    }

    private void go(String v) {
        view = v;
        draw();
    }

    /** The whole view again: the warning while Events is off. */
    public void draw() {
        seen();
        removeAll();
        if (!on.getAsBoolean()) add(text(PvPLeaderboardConfig.EVENTS_WARNING, Color.WHITE), BorderLayout.NORTH);
        else if (view.equals("host") && form != null) add(form, BorderLayout.NORTH);
        else if (view.equals("event") && svc.shown() != null) add(page, BorderLayout.NORTH);
        else {
            view = "home";
            add(home, BorderLayout.NORTH);
        }
        changed();
        revalidate();
        repaint();
    }

    /** What the server sent changed: the part of the view drawn from it again. */
    private void changed() {
        if (!on.getAsBoolean()) return;
        boolean shown = svc.shown() != null;
        if (shown != view.equals("event")) {
            view = shown ? "event" : "home";
            draw();
            return;
        }
        if (view.equals("home")) fillHome();
        else if (view.equals("event")) fillEvent();
        else if (form != null) form.changed();
        revalidate();
        repaint();
    }

    private void fillHome() {
        top.removeAll();
        cards.removeAll();
        String line = !loggedIn.getAsBoolean() ? "Log in to use Events." : svc.refused() ? TourneySvc.NAME_REFUSED
            : svc.connected() ? null : "Connecting.";
        if (line != null) top.add(text(line, Ui.MUTED));
        String reg = svc.registered(), hosted = hostedEid();
        if (reg != null) top.add(link("events-top-" + reg, "Your event", svc.titleOf(reg), () -> showEvent(reg)));
        if (hosted != null && !hosted.equals(reg))
            top.add(link("events-top-" + hosted, "Your hosted event", optString(optObject(svc.hosted(), "card"), "title"), () -> showEvent(hosted)));
        for (String eid : svc.unpaid()) top.add(link("events-paid-" + eid, "Prizes to mark paid", svc.titleOf(eid), () -> showEvent(eid)));
        var list = svc.list();
        var toyco = optArray(list, "toyco");
        if (toyco.size() > 0) top.add(header("Toyco's events"));
        for (var c : toyco) top.add(card(c.getAsJsonObject()));
        String s = svc.status();
        if (!s.isEmpty() && !s.equals(line)) cards.add(text(s, Color.WHITE));
        var events = optArray(list, "events");
        if (list != null && events.size() == 0) cards.add(text("No events.", Ui.MUTED));
        for (var c : events) cards.add(card(c.getAsJsonObject()));
    }

    /** The event this install hosts; null for none. */
    private String hostedEid() {
        var h = svc.hosted();
        return h == null ? null : optString(optObject(h, "card"), "eid", null);
    }

    /** The event's page: each part is made again only when what it shows changed. */
    private void fillEvent() {
        var v = svc.view();
        String eid = svc.shown(), said = svc.status();
        if (v == null) {
            say(said.isEmpty() ? "Loading." : said, Ui.MUTED, Font.PLAIN);
            ev.flush();
            return;
        }
        var card = optObject(v, "card");
        var players = svc.roster(eid);
        String status = optString(card, "status");
        boolean scratchKind = "scratch".equals(optString(card, "kind")), reg = optBool(v, "registered", false);
        boolean live = status.equals("open") || status.equals("running"), host = optBool(v, "host", false);
        say(optString(card, "title"), Color.WHITE, Font.BOLD);
        for (String l : details(card, status.equals("open") ? players.size() : -1)) say(l, Color.WHITE, Font.PLAIN);
        var channel = Stream.of(optObject(card, "stream"));
        if (channel != null) linked("Host: ", channel.name, channel, "", Color.WHITE, Font.PLAIN);
        ev.put(Arrays.asList("rules", rulesShown), () -> row(button(rulesShown ? "Hide rules" : "Rules", () -> {
            rulesShown = !rulesShown;
            changed();
        })));
        if (rulesShown) for (String l : rules(card)) say(l, Ui.MUTED, Font.PLAIN);
        var hosted = svc.hosted();
        String code = hosted != null && eid.equals(optString(optObject(hosted, "card"), "eid")) ? optString(hosted, "code") : "";
        if (!code.isEmpty()) ev.put("Code: " + code, () -> big("Code: " + code));
        if (!said.isEmpty()) say(said, Color.WHITE, Font.PLAIN);
        if (live && !reg) ev.put("register" + eid, () -> row(green("Register", () -> svc.register(eid, false))));
        else if (reg && status.equals("open")) ev.put("unregister" + eid, () -> row(red("Unregister", () -> svc.unregister(eid))));
        else if (reg && status.equals("running") && !scratchKind)
            ev.put("leave" + eid, () -> row(red("Leave event", () -> svc.press("tournament/forfeit", "eid", eid))));
        if (live && reg) channelRow(eid);
        if (scratchKind) {
            if (scratch == null) scratch = Ui.left(new ScratchView(svc.tfs));
            scratch.show(v, players);
            ev.put(scratch);
        }
        else tournament(eid, v, card, players);
        if (host) hostTools(eid, v, status, scratchKind, players);
        if (host && live) banned(eid, v);
        ev.flush();
    }

    /** {@code s} as the page's next line. */
    private void say(String s, Color c, int style) {
        ev.put(Arrays.asList(s, c, style), () -> text(s, c, style));
    }

    /** The page's next line: {@code before}, {@code name}, the link to {@code s} unless that is null, and {@code after}. */
    private void linked(String before, String name, Stream s, String after, Color c, int style) {
        ev.put(Arrays.asList(before, name, s == null ? null : s.text(), after, c, style),
            () -> StreamLink.line(before, name, s, after, style, LINE_PT, c, WIDTH));
    }

    /** The player's own channel for event {@code eid}. */
    private void channelRow(String eid) {
        ev.put("channel" + eid, () -> Ui.left(new StreamRow(svc, eid)));
    }

    private void tournament(String eid, JsonObject v, JsonObject card, Roster players) {
        var round = svc.kept("tournament/round", eid);
        if (round != null && "running".equals(optString(card, "status"))) say(roundText(round), Color.WHITE, Font.PLAIN);
        var m = svc.match();
        if (m != null && eid.equals(optString(m, "eid"))) {
            String sid = optString(m, "sid");
            int r = Arrays.asList(TourneySvc.REGIONS).indexOf(optString(m, "opponent_region"));
            say("Opponent: " + optString(m, "opponent") + (r < 0 ? "" : " (" + TourneySvc.REGION_NAMES[r] + ")"), Color.WHITE,
                Font.BOLD);
            say("World " + optInt(m, "world", 0) + ", " + optString(m, "place"), Color.WHITE, Font.PLAIN);
            boolean absent = sid.equals(svc.absent());
            ev.put(Arrays.asList(sid, absent), () -> row(
                button("Opponent not here", () -> svc.press("tournament/no_show", "sid", sid)),
                absent ? button("I'm here", () -> svc.here(sid)) : null));
        }
        var kit = svc.kitOf(eid);
        if (kit != null) ev.put(kit(kit, eid.equals(svc.registered()) && optBool(card, "kit_check", false), check.get()));
        var fin = svc.kept("tournament/finished", eid);
        var st = svc.kept("tournament/standings", eid);
        var rows = fin != null ? optArray(fin, "rows") : st != null ? optArray(st, "rows") : optArray(v, "rows");
        boolean over = fin != null || "ended".equals(optString(card, "status"));
        int line = over ? 0 : optInt(st != null ? st : v, "line", 0);
        if (rows.size() > 0) {
            head(over ? "Final standings" : "Standings");
            standings(rows, line, optString(optObject(v, "me"), "name"), players);
        }
        var prizes = optArray(v, "prizes");
        if (prizes.size() > 0) head("Prizes");
        boolean host = optBool(v, "host", false);
        for (var e : prizes) {
            if (!e.isJsonObject()) continue;
            var p = e.getAsJsonObject();
            int place = optInt(p, "place", 0);
            if (!host || optBool(p, "paid", false)) say(prize(p), Color.WHITE, Font.PLAIN);
            else ev.put(Arrays.asList(eid, p), () -> row(text(prize(p), Color.WHITE),
                button("Mark paid", () -> svc.press("host/paid", "eid", eid, "place", place))));
        }
        if (players.size() < 1 || !"open".equals(optString(card, "status"))) return;
        head("Players");
        for (var p : players.players()) ev.put(p, () -> StreamLink.of(name(optString(p, "name")), Stream.of(optObject(p, "stream"))));
    }

    private static JLabel name(String s) {
        return Ui.left(Ui.label(null, s, Font.PLAIN, LINE_PT, Color.WHITE));
    }

    private void head(String s) {
        ev.put("# " + s, () -> header(s));
    }

    /** The host's tools: Start Event Now and Cancel, or End Event; while the event is live the channel of a host who does
     *  not play, and the name of each player who is not out, which a click opens or closes: under it Remove and Ban, and in
     *  a team From Scratch event's lobby "To team" with Move; then each dispute. */
    private void hostTools(String eid, JsonObject v, String status, boolean scratchKind, Roster players) {
        ev.put("tools", () -> big("Host tools"));
        if (status.equals("open"))
            ev.put("open" + eid, () -> row(button("Start Event Now", () -> svc.press("host/start_now", "eid", eid)),
                button("Cancel", () -> svc.press("host/cancel", "eid", eid))));
        if (status.equals("running")) ev.put("running" + eid, () -> row(button("End Event", () -> svc.press("host/end", "eid", eid))));
        var card = optObject(v, "card");
        int size = optInt(card, "team_size", 1), teams = Math.max(1, (optInt(card, "max_players", 1) + size - 1) / size);
        boolean live = status.equals("open") || status.equals("running");
        if (live && !optBool(v, "registered", false)) channelRow(eid);
        for (var p : live ? players.players() : List.<JsonObject>of()) {
            if (optBool(p, "out", false)) continue;
            String name = optString(p, "name");
            ev.put("host-player-" + name, () -> {
                var who = name(name);
                who.setName("host-player-" + name);
                return onRelease(Ui.pin(who), () -> {
                    hostOpen = name.equals(hostOpen) ? null : name;
                    changed();
                });
            });
            if (!name.equals(hostOpen)) continue;
            ev.put(Arrays.asList("remove", eid, name), () -> row(
                button("Remove", () -> svc.press("host/remove", "eid", eid, "name", name)),
                button("Ban", () -> svc.press("host/ban", "eid", eid, "name", name))));
            if (scratchKind && size > 1 && svc.tfs.boardOf(eid) == null) ev.put(Arrays.asList("move", eid, name, teams), () -> {
                var team = Ui.font(new JSpinner(new SpinnerNumberModel(1, 1, teams, 1)), Font.PLAIN, LINE_PT);
                return row(text("To team", Color.WHITE), team, button("Move", () ->
                    svc.press("host/move", "eid", eid, "name", name, "team", team.getValue())));
            });
        }
        for (var e : optArray(v, "disputes")) {
            if (!e.isJsonObject()) continue;
            var d = e.getAsJsonObject();
            String sid = optString(d, "sid");
            var two = names(d, "names");
            ev.put(sid, () -> text("Disputed, round " + optInt(d, "round", 0) + ": " + String.join(" vs ", two), Color.WHITE));
            ev.put(Arrays.asList(eid, d), () -> {
                List<String> choices = new ArrayList<>(two);
                choices.add("Draw");
                choices.add("No result");
                var pick = Ui.font(new JComboBox<>(choices.toArray(new String[0])), Font.PLAIN, LINE_PT);
                return row(pick, button("Decide", () -> {
                    int i = pick.getSelectedIndex(), n = two.size();
                    svc.press("host/decide", "eid", eid, "sid", sid, "winner", i < n ? two.get(i) : null,
                        "outcome", i == n ? "draw" : i > n ? "none" : null);
                }));
            });
        }
    }

    /** The host's banned players, each with Unban. */
    private void banned(String eid, JsonObject v) {
        var names = names(v, "banned");
        if (!names.isEmpty()) head("Banned players");
        for (String n : names) ev.put(Arrays.asList("unban", eid, n), () -> row(text(n, Color.WHITE),
            button("Unban", () -> svc.press("host/unban", "eid", eid, "name", n))));
    }

    // ---------------------------------------------------------------- texts

    /** The card's details, one line each, with {@code players} players (-1: the card's own count). */
    private static List<String> details(JsonObject c, int players) {
        List<String> out = new ArrayList<>();
        boolean scratch = "scratch".equals(optString(c, "kind"));
        if (!scratch) out.add("Format: " + ("knockout".equals(optString(c, "format")) ? "Knockout" : "Swiss"));
        switch (optString(c, "status")) {
            case "open":
                out.add("Starts: " + when(optLong(c, "start_at", 0)));
                break;
            case "running":
                out.add("Running");
                break;
            case "ended":
                out.add("Ended");
                break;
            default:
                out.add("Cancelled");
        }
        out.add("Players: " + (players < 0 ? optInt(c, "players", 0) : players) + "/" + optInt(c, "max_players", 0));
        if (scratch) {
            int size = optInt(c, "team_size", 1);
            out.add(size <= 1 ? "Solo" : "Team size: " + size);
            out.add("Length: " + length(optInt(c, "length_min", 0)));
        }
        else {
            int rounds = optInt(c, "rounds", 0), prize = optInt(c, "prize_pool_m", 0), winners = optInt(c, "winners", 0);
            out.add("Rounds: " + (rounds == 0 ? "Auto" : String.valueOf(rounds)));
            if (prize > 0) out.add("Prize pool: " + prize + "M gp");
            if (winners > 0) out.add("Winners: " + winners);
            out.add("Kit check: " + (optBool(c, "kit_check", false) ? "On" : "Off"));
        }
        if (scratch) out.add("Everyone starts in World " + optInt(c, "world", 0) + " Ferox");
        return out;
    }

    /** The event's rules, one line each. */
    static List<String> rules(JsonObject c) {
        if ("scratch".equals(optString(c, "kind"))) return Collections.singletonList(SCRATCH_RULES);
        List<String> out = new ArrayList<>(Arrays.asList(TOURNAMENT_RULES));
        if ("knockout".equals(optString(c, "format"))) out.add(KNOCKOUT_LAST);
        else {
            out.add(SWISS_LAST);
            if (optBool(c, "toyco", false)) out.add(SATURDAY);
        }
        return out;
    }

    static String roundText(JsonObject r) {
        String what = optBool(r, "tiebreak", false) ? "Tiebreak round " : optBool(r, "final", false) ? "Final round " : "Round ";
        long ends = optLong(r, "ends_at", 0);
        return what + optInt(r, "round", 0) + " of " + optInt(r, "of", 0)
            + (ends > 0 ? ", ends " + CLOCK.format(Instant.ofEpochSecond(ends).atZone(ZoneId.systemDefault())) : "");
    }

    static String when(long epochSec) {
        return WHEN.format(Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()));
    }

    static String length(int min) {
        return min < 60 ? min + " min" : min / 60 + " h" + (min % 60 == 0 ? "" : " " + min % 60 + " min");
    }

    /** A prize line: place, name, gp, and whether it is paid. */
    static String prize(JsonObject p) {
        return "#" + optInt(p, "place", 0) + " " + optString(p, "name") + ": " + String.format("%,d", optLong(p, "gp", 0)) + " gp"
            + (optBool(p, "paid", false) ? ", paid" : "");
    }

    /** {@code v}'s names under {@code key}. */
    private static List<String> names(JsonObject v, String key) {
        List<String> out = new ArrayList<>();
        for (var n : optArray(v, key)) {
            String s = str(n);
            if (s != null) out.add(s);
        }
        return out;
    }

    // ---------------------------------------------------------------- parts

    private void standings(JsonArray rows, int line, String me, Roster players) {
        for (int i = 0; i < rows.size(); i++) {
            if (line > 0 && i == line) ev.put("cut", () -> {
                JLabel cut = text("Elimination line", RED);
                cut.setBorder(createMatteBorder(1, 0, 0, 0, RED));
                return cut;
            });
            var r = rows.get(i).getAsJsonObject();
            String name = optString(r, "name");
            linked(optInt(r, "place", i + 1) + ". ", name, players.stream(name), " " + points(optDouble(r, "points", 0)),
                optInt(r, "out", 0) > 0 ? Ui.MUTED : Color.WHITE, name.equals(me) ? Font.BOLD : Font.PLAIN);
        }
    }

    /** The kit's worn items laid out like the equipment tab, then its inventory as the kit lays it out, from item icons.
     *  In the player's own event, the check {@code check} of the kit last read: a match, or what is wrong, a missing
     *  item framed in red and the extra items to remove. */
    private JComponent kit(GearSet kit, boolean mine, GearDiff check) {
        var p = Ui.column();
        GearDiff d = mine ? check : null;
        p.add(!mine ? text("Kit: " + kit.name, Color.WHITE) : d != null && d.ok ? text("Kit matches " + kit.name, GREEN, Font.BOLD)
            : text("Required kit: " + kit.name, Color.WHITE, Font.BOLD));
        if (mine && (d == null || d.stale)) p.add(text(d == null ? MatchWatch.UNREAD : MatchWatch.STALE, RED, Font.BOLD));
        if (d != null && !d.buildOk) p.add(text("Pick " + GearSet.buildLabel(kit.build) + " on the duel screen's Stats tab", RED, Font.BOLD));
        if (d != null && !d.spellbookOk)
            p.add(text("Spellbook: " + GearSet.bookLabel(kit.spellbook) + " — switch it in the kit tab's drop-down", RED, Font.BOLD));
        List<Integer> left = d != null ? d.missingIds() : new ArrayList<>();
        p.add(Ui.left(KitView.picture(KitDraft.of(kit), (id, n, at) -> icon(id, n, left))));
        if (d != null && !d.missing.isEmpty()) p.add(text("Missing items", RED, Font.BOLD));
        if (d != null && !d.extra.isEmpty()) {
            p.add(text("Extra items to remove", RED, Font.BOLD));
            var extras = new JPanel(new GridLayout(0, 4, 2, 2));
            for (var r : d.extra) {
                int n = r.need == 0 ? r.have : r.overBy();
                var l = icon(r.itemId, n, new ArrayList<>());
                l.setBorder(createLineBorder(RED));
                l.setToolTipText(r.name + ": remove " + n);
                extras.add(l);
            }
            p.add(Ui.left(Ui.pin(extras)));
        }
        return Ui.left(p);
    }

    /** Item {@code id}'s icon with {@code n} on it, framed in red when {@code left} still holds it; blank for id 0. */
    private JLabel icon(int id, int n, List<Integer> left) {
        var l = KitView.cell(icons, svc, id, n);
        if (left.remove((Integer) id)) l.setBorder(createLineBorder(RED));
        return l;
    }

    /** An event's card in a box: its title, its time and players, then Register while it takes a sign-up, or Unregister
     *  while the install is in it and it has not started. A private one of another host asks for its code in a box under
     *  them first. A release inside it opens the event. */
    private JComponent card(JsonObject c) {
        String eid = optString(c, "eid"), status = optString(c, "status");
        boolean in = eid.equals(svc.registered()), locked = optBool(c, "private", false) && !in && !eid.equals(hostedEid());
        var box = box("events-card-" + eid, optString(c, "title"), (status.equals("running") ? "Running" : when(optLong(c, "start_at", 0)))
            + " - " + optInt(c, "players", 0) + "/" + optInt(c, "max_players", 0) + " players");
        if (eid.equals(codeFor))
            box.add(row(cardCode, codeRegister ? green("Register", () -> codeEntered(eid)) : button("Open", () -> codeEntered(eid))));
        else if (in && status.equals("open")) box.add(row(red("Unregister", () -> svc.unregister(eid))));
        else if (!in && optBool(c, "joinable", false)) box.add(row(green("Register", () -> {
            if (locked) askCode(eid, true);
            else svc.register(eid, false, null);
        })));
        onRelease(box, () -> {
            if (locked) askCode(eid, false);
            else showEvent(eid);
        });
        return holder(box);
    }

    /** Opens {@code eid}'s code box under its card: its button signs up when {@code register}, else it opens the event. */
    private void askCode(String eid, boolean register) {
        if (!eid.equals(codeFor)) cardCode.setText("");
        codeFor = eid;
        codeRegister = register;
        changed();
        SwingUtilities.invokeLater(cardCode::requestFocusInWindow);
    }

    /** The code box's code went in: the sign-up with it, or the event opened with it. */
    private void codeEntered(String eid) {
        String c = cardCode.getText().trim();
        codeFor = null;
        if (!codeRegister) showEvent(eid, c);
        else {
            svc.register(eid, false, c);
            changed();
        }
    }

    /** A box at the top of the list, named {@code name}, which opens an event on a release inside it. */
    private static JComponent link(String name, String title, String sub, Runnable open) {
        var b = box(name, title, sub);
        onRelease(b, open);
        return holder(b);
    }

    /** A box named {@code name}: a grey line around {@code title} in bold and {@code sub} in small muted text. */
    private static JPanel box(String name, String title, String sub) {
        var p = Ui.column();
        p.setName(name);
        p.setBackground(Ui.CARD_BG);
        p.setOpaque(true);
        p.setBorder(createCompoundBorder(createLineBorder(Color.GRAY), Ui.pad(4, 6, 6, 6)));
        p.add(text(title, Color.WHITE, Font.BOLD));
        p.add(muted(sub));
        return Ui.left(p);
    }

    /** {@code box} with 4 px under it, as wide as its column. */
    private static JComponent holder(JComponent box) {
        var h = new JPanel(new BorderLayout());
        h.setOpaque(false);
        h.setBorder(Ui.pad(0, 0, 4, 0));
        h.add(box);
        return Ui.left(Ui.pin(h));
    }

    /** {@code c} runs {@code r} on a left button's release inside it, as a button does, whether or not a click event
     *  follows. */
    private static <T extends JComponent> T onRelease(T c, Runnable r) {
        c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        c.addMouseListener(new MouseAdapter() {
            public void mouseReleased(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && c.contains(e.getPoint())) r.run();
            }
        });
        return c;
    }

    static JLabel text(String s, Color c) {
        return text(s, c, Font.PLAIN);
    }

    static JLabel text(String s, Color c, int style) {
        return text(s, c, style, LINE_PT);
    }

    static JLabel text(String s, Color c, int style, float pt) {
        JLabel l = Ui.label(null, "", style, pt, c);
        Ui.wrap(l, s);
        return Ui.left(l);
    }

    /** {@code s} in small muted text. */
    static JLabel muted(String s) {
        return text(s, Ui.MUTED, Font.PLAIN, SMALL_PT);
    }

    static JLabel header(String s) {
        JLabel l = text(s, Color.WHITE, Font.BOLD, HEAD_PT);
        l.setBorder(Ui.pad(8, 0, 2, 0));
        return l;
    }

    /** {@code s} in large bold text, centered across the panel. */
    static JLabel big(String s) {
        JLabel l = Ui.label(null, s, Font.BOLD, BIG_PT, Color.WHITE);
        l.setHorizontalAlignment(SwingConstants.CENTER);
        l.setBorder(Ui.pad(8, 0, 2, 0));
        return Ui.left(Ui.maxH(l, l.getPreferredSize().height));
    }

    /** A bold button with the old tournament tab's look, which runs {@code r}. */
    static JButton button(String label, Runnable r) {
        var b = Ui.font(new JButton(label), Font.BOLD, BUTTON_PT);
        b.setMargin(new Insets(6, 8, 6, 8));
        b.setFocusPainted(false);
        b.addActionListener(e -> r.run());
        return b;
    }

    /** A green button with black text. */
    static JButton green(String label, Runnable r) {
        var b = button(label, r);
        b.setBackground(GREEN);
        b.setForeground(Color.BLACK);
        return b;
    }

    /** A dark red button with pink text. */
    static JButton red(String label, Runnable r) {
        var b = button(label, r);
        b.setBackground(RED_BG);
        b.setForeground(RED_FG);
        return b;
    }

    /** {@code parts} across the panel's width, a null one left out: buttons alone share it equally, or each fills a row
     *  of its own when one does not fit its share; beside a field or a text, the buttons end the row and the last part
     *  before them takes the rest. */
    static JPanel row(JComponent... parts) {
        List<JComponent> in = new ArrayList<>();
        for (var c : parts) if (c != null) in.add(c);
        boolean buttons = in.stream().allMatch(c -> c instanceof JButton);
        int share = (WIDTH - 2 * (in.size() - 1)) / Math.max(1, in.size());
        if (buttons && in.size() > 1 && in.stream().anyMatch(c -> c.getPreferredSize().width > share)) {
            var col = Ui.column();
            col.setOpaque(false);
            for (var c : in) col.add(row(c));
            return Ui.left(col);
        }
        var p = new JPanel(buttons ? new GridLayout(1, 0, 2, 2) : new GridBagLayout());
        p.setOpaque(false);
        p.setBorder(Ui.pad(2, 0, 2, 0));
        int fill = 0;
        for (int i = 0; i < in.size(); i++) if (!(in.get(i) instanceof JButton)) fill = i;
        for (int i = 0; i < in.size(); i++) {
            var at = new GridBagConstraints();
            at.fill = GridBagConstraints.HORIZONTAL;
            at.weightx = i == fill ? 1 : 0;
            at.insets = new Insets(0, i == 0 ? 0 : 2, 0, 0);
            p.add(in.get(i), buttons ? null : at);
        }
        return Ui.left(Ui.pin(p));
    }

    static JTextField field(String hint) {
        var f = Ui.font(new JTextField(9), Font.PLAIN, LINE_PT);
        f.putClientProperty("JTextField.placeholderText", hint);
        f.setToolTipText(hint);
        return f;
    }
}
