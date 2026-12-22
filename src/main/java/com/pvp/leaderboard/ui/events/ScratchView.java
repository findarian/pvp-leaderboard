package com.pvp.leaderboard.ui.events;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.StreamLink;
import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.swing.*;
import javax.swing.border.Border;
import static com.pvp.leaderboard.ui.Ui.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static javax.swing.BorderFactory.*;

/** An event view's From Scratch part. Before play: the lobby teams, "Team n" with each player on a line under it, solo
 *  too, and in a team event Join team (grey while the team is full; none on the player's own team) and a search for a
 *  player of the event. From play: the live leaderboard, and in a team event the player's own team with Vote to kick or
 *  Kick (votes/needed) on each teammate. */
public final class ScratchView extends PlayerList {
    private static final Color RED = new Color(0xFF3B3B), GREEN = new Color(0x3ECF8E), OWN = new Color(0x1f3a2a);
    /** The space between a board row's two texts. */
    private static final int GAP = 6;
    private final TfsSvc tfs;
    private final JTextField q = new JTextField();
    private final Runnable redraw = this::redraw;
    private JsonObject view = new JsonObject();
    private Roster players = new Roster();

    public ScratchView(TfsSvc tfs) {
        this.tfs = tfs;
        setOpaque(false);
        q.setName("scratch-search");
        font(q, Font.PLAIN, EventsPanel.LINE_PT);
        q.putClientProperty("JTextField.placeholderText", "Find a player");
        q.addActionListener(e -> {
            String s = q.getText().trim();
            if (!s.isEmpty()) tfs.search(eid(), s.substring(0, Math.min(12, s.length())));
        });
    }

    public void show(JsonObject v) {
        show(v, new Roster());
    }

    /** Shows event view {@code v}'s From Scratch part, with its {@code players}; the lobby teams, the board and the search
     *  answer kept for its event are drawn as they change. */
    void show(JsonObject v, Roster players) {
        view = v == null ? new JsonObject() : v;
        this.players = players;
        redraw();
    }

    public void addNotify() {
        super.addNotify();
        tfs.changed.add(redraw);
    }

    public void removeNotify() {
        tfs.changed.remove(redraw);
        super.removeNotify();
    }

    private String eid() {
        return optString(optObject(view, "card"), "eid");
    }

    void redraw() {
        var card = optObject(view, "card");
        String eid = eid(), status = optString(card, "status"), me = optString(optObject(view, "me"), "name");
        int size = optInt(card, "team_size", 0);
        boolean solo = size == 1, in = optBool(view, "registered", false);
        JsonArray board = tfs.boardOf(eid), teams = tfs.teamsOf(eid) == null ? players.teams(size) : tfs.teamsOf(eid);
        boolean lobby = board == null && !tfs.inPlay(eid) && ("open".equals(status) || "running".equals(status));
        int own = optInt(optObject(view, "me"), "team", 0);
        for (var t : board != null ? board : teams)
            if (members(t.getAsJsonObject()).contains(new JsonPrimitive(me))) own = optInt(t.getAsJsonObject(), "team", 0);
        if (board != null) board(board, own);
        else for (var e : teams) {
            var t = e.getAsJsonObject();
            int n = optInt(t, "team", 0);
            boolean open = optBool(t, "open", false), join = !solo && in && lobby && n != own;
            put(Arrays.asList("team", eid, n, join, open), () -> row(label("scratch-team-" + n, "Team " + n, Font.PLAIN,
                EventsPanel.LINE_PT, null), join ? join(eid, n, open) : null));
            names(n, t);
        }
        if (!solo && lobby && (in || optBool(view, "host", false))) search(eid, teams, in ? own : -1);
        if (!solo) mine(eid);
        flush();
    }

    /** The live leaderboard as the old tournament tab drew it: a row per team, "1 · Team 2" with its gp on the right, red
     *  below 0; under it, muted, its banked gp, what is on people (its gp less the banked) and each member with their
     *  gains, a line each; the player's own row bold, with "(you)", in a green-lined box. Every row at the largest size
     *  from 16 down to 12 pt at which each row's two texts and each of its member lines fit the panel, its member lines
     *  at 15 pt or under. */
    private void board(JsonArray board, int own) {
        put("board", () -> EventsPanel.header("Live leaderboard"));
        if (board.size() == 0) put("empty", () -> EventsPanel.text("No standings yet.", MUTED));
        List<Row> rows = new ArrayList<>();
        for (var e : board) rows.add(new Row(rows.size() + 1, e.getAsJsonObject(), own));
        int at = 16;
        while (at > 12 && !fits(rows, at)) at--;
        int pt = at;
        for (Row r : rows) put(Arrays.asList(r.rank, r.me, r.team, r.channels, pt), () -> r.line(pt));
    }

    private boolean fits(List<Row> rows, int pt) {
        Font plain = new JLabel().getFont().deriveFont(Font.PLAIN, (float) pt), bold = plain.deriveFont(Font.BOLD);
        Font small = plain.deriveFont(small(pt));
        for (Row r : rows) {
            if (GAP + width(r.left, r.me ? bold : plain) + width(r.right, plain) > r.room) return false;
            for (int i = 0; i < r.names.size(); i++)
                if ((r.channels.get(i) == null ? 0 : StreamLink.ICON) + width(r.names.get(i) + r.gains.get(i), small) > r.room) return false;
        }
        return true;
    }

    /** The size of the lines under a board row's first at {@code pt}. */
    private static float small(int pt) {
        return Math.min(pt, 15f);
    }

    private int width(String s, Font f) {
        return getFontMetrics(f).stringWidth(s);
    }

    /** A board row: its rank, its team as the server sent it, whether it is the player's own, its two texts, the width
     *  inside it, and its members with the text of their gains and their channels. */
    private final class Row {
        final int rank, room;
        final JsonObject team;
        final boolean me;
        final String left, right;
        final Border border;
        final List<String> names = new ArrayList<>(), gains = new ArrayList<>(), channels = new ArrayList<>();

        Row(int rank, JsonObject team, int own) {
            this.rank = rank;
            this.team = team;
            int n = optInt(team, "team", 0);
            me = own > 0 && n == own;
            left = rank + " \u00b7 Team " + n + (me ? " (you)" : "");
            right = gp(optLong(team, "gp", 0L)) + " gp";
            border = me ? createCompoundBorder(createLineBorder(GREEN), pad(1, 4, 1, 4)) : pad(1, 4, 1, 4);
            room = EventsPanel.WIDTH - (me ? 10 : 8);
            var gained = optArray(team, "gained");
            var in = members(team);
            for (int i = 0; i < in.size(); i++) {
                String name = str(in.get(i));
                if (name == null) continue;
                names.add(name);
                var g = i < gained.size() ? gained.get(i) : null;
                gains.add(" " + gp(g != null && g.isJsonPrimitive() && g.getAsJsonPrimitive().isNumber() ? g.getAsLong() : 0L));
                var s = players.stream(name);
                channels.add(s == null ? null : s.text());
            }
        }

        JPanel line(int pt) {
            var line = new JPanel(new BorderLayout(GAP, 0));
            line.setName("scratch-board-" + rank);
            line.setOpaque(me);
            if (me) line.setBackground(OWN);
            line.setBorder(border);
            long gp = optLong(team, "gp", 0L), bank = optLong(team, "bank", 0L);
            line.add(label(null, left, me ? Font.BOLD : Font.PLAIN, pt, Color.WHITE), BorderLayout.CENTER);
            line.add(label(null, right, Font.PLAIN, pt, gp < 0 ? RED : Color.WHITE), BorderLayout.EAST);
            var foot = column();
            foot.setOpaque(false);
            foot.add(under("Banked gp " + gp(bank), pt));
            foot.add(under("On people " + gp(gp - bank), pt));
            for (int i = 0; i < names.size(); i++) foot.add(member(i, pt));
            line.add(foot, BorderLayout.SOUTH);
            return pin(left(line));
        }

        /** Member {@code i} with their gains, "Alice 1.2K"; too wide for the row, the end of the name goes. */
        private JComponent member(int i, int pt) {
            String name = names.get(i), gain = gains.get(i);
            var s = Stream.read(channels.get(i));
            if (s != null) return StreamLink.line("", name, s, gain, Font.PLAIN, small(pt), MUTED, room);
            var l = under(name + gain, pt);
            for (int c = name.length(); c > 1 && width(l.getText(), l.getFont()) > room; ) l.setText(name.substring(0, --c) + "..." + gain);
            return l;
        }

        private JLabel under(String text, int pt) {
            return left(label(null, text, Font.PLAIN, small(pt), MUTED));
        }
    }

    /** The search box and the last answer for {@code eid}: each name with its team, and Join team for an open team that
     *  is not {@code own} ({@code -1}: none at all). */
    private void search(String eid, JsonArray teams, int own) {
        put(left(maxH(q, q.getPreferredSize().height)));
        var f = tfs.found(eid);
        if (f == null) return;
        var names = optArray(f, "names");
        if (names.size() == 0) line("scratch-found-none", "No player found", MUTED, null);
        for (var e : names) {
            var o = e.getAsJsonObject();
            int n = optInt(o, "team", 0);
            boolean open = false;
            for (var t : teams) open |= optInt(t.getAsJsonObject(), "team", 0) == n && optBool(t.getAsJsonObject(), "open", false);
            line("scratch-found-" + optString(o, "name"), optString(o, "name") + " - Team " + n, null, own >= 0 && n != own ? join(eid, n, open) : null);
        }
    }

    /** The player's own team of {@code eid} during the event: its total, each member with their kick vote during play
     *  (none on the player, none while no kick is possible), then the player's gains and withdrawals. */
    private void mine(String eid) {
        var f = tfs.team(eid);
        if (f == null || tfs.other(eid)) return;
        long gp = optLong(f, "gp", 0L);
        line("scratch-own", "Team " + optInt(f, "team", 0) + " - " + exact(gp) + " gp", gp < 0 ? RED : null, null);
        int needed = optInt(f, "needed", 0);
        var voted = optArray(f, "voted");
        for (var e : optArray(f, "members")) {
            var m = e.getAsJsonObject();
            String name = optString(m, "name");
            int v = optInt(m, "votes", 0);
            boolean on = !voted.contains(new JsonPrimitive(name));
            JButton b = null;
            if (tfs.inPlay(eid) && needed > 0 && tfs.mate(name) != null) {
                b = EventsPanel.button(v > 0 ? "Kick (" + v + "/" + needed + ")" : "Vote to kick", () -> tfs.vote(eid, name, on));
                b.setName("scratch-vote-" + name);
            }
            line("scratch-member-" + name, name, null, b);
        }
        line("scratch-me", "You: " + exact(tfs.gained(eid)) + " gained, " + exact(optLong(optObject(f, "me"), "withdrawn", 0L)) + " withdrawn", MUTED, null);
    }

    private JButton join(String eid, int team, boolean open) {
        JButton b = EventsPanel.button("Join team", () -> tfs.join(eid, team));
        b.setName("scratch-join-" + team);
        b.setEnabled(open);
        return b;
    }

    /** A row named {@code name}: {@code text} in {@code fg} (the default for null), with {@code b} at its right; a text
     *  too wide for the panel wraps across it, and {@code b} goes on the line under a text it does not fit beside. */
    private void line(String name, String text, Color fg, JButton b) {
        JLabel l = label(name, text, Font.PLAIN, EventsPanel.LINE_PT, fg);
        int w = l.getPreferredSize().width;
        if (w > EventsPanel.WIDTH) wrap(l, EventsPanel.WIDTH, text);
        boolean beside = b == null || w + 4 + b.getPreferredSize().width <= EventsPanel.WIDTH;
        if (!beside) put(pin(left(l)));
        put(row(beside ? l : null, b));
    }

    /** {@code l} with {@code b} at its right; null for none. */
    private static JPanel row(JLabel l, JButton b) {
        var row = new JPanel(new BorderLayout(4, 0));
        row.setOpaque(false);
        if (l != null) row.add(l, BorderLayout.CENTER);
        if (b != null) row.add(b, BorderLayout.EAST);
        return pin(left(row));
    }

    /** The names of team {@code n}, {@code t}, each on a muted line of its own under its row, with its channel. */
    private void names(int n, JsonObject t) {
        for (var m : members(t)) {
            String s = str(m);
            if (s == null) continue;
            var at = players.stream(s);
            put(Arrays.asList(n, s, at == null ? null : at.text()), () -> {
                JLabel l = label(null, s, Font.PLAIN, EventsPanel.LINE_PT, MUTED);
                l.setBorder(pad(0, 8, 0, 0));
                return left(StreamLink.of(l, at));
            });
        }
    }

    private static JsonArray members(JsonObject t) {
        return optArray(t, "members");
    }

    /** {@code v} rounded as the old board did: "1.5M", "250K", "999", with a minus below 0. */
    static String gp(long v) {
        double a = Math.abs((double) v);
        String s = v < 0 ? "-" : "";
        if (a >= 1_000_000) return s + trim(a / 1_000_000.0) + "M";
        if (a >= 1_000) return s + trim(a / 1_000.0) + "K";
        return Long.toString(v);
    }

    private static String trim(double v) {
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    private static String exact(long v) {
        return String.format(Locale.ROOT, "%,d", v);
    }
}
