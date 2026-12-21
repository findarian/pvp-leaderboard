package com.pvp.leaderboard.ui.events;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import javax.swing.*;
import static com.pvp.leaderboard.ui.Ui.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static javax.swing.BorderFactory.*;

/** An event view's From Scratch part. Before play: the lobby teams, "Team n" with each player on a line under it, solo
 *  too, and in a team event Join team (grey while the team is full; none on the player's own team) and a search for a
 *  player of the event. From play: the live leaderboard, and in a team event the player's own team with Vote to kick or
 *  Kick (votes/needed) on each teammate. */
public final class ScratchView extends JPanel {
    private static final Color RED = new Color(0xFF3B3B), GREEN = new Color(0x3ECF8E), OWN = new Color(0x1f3a2a);
    /** The space between a board row's two texts. */
    private static final int GAP = 6;
    private final TfsSvc tfs;
    private final JTextField q = new JTextField();
    private final Runnable redraw = this::redraw;
    private JsonObject view = new JsonObject();

    public ScratchView(TfsSvc tfs) {
        this.tfs = tfs;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setOpaque(false);
        q.setName("scratch-search");
        font(q, Font.PLAIN, EventsPanel.LINE_PT);
        q.putClientProperty("JTextField.placeholderText", "Find a player");
        q.addActionListener(e -> {
            String s = q.getText().trim();
            if (!s.isEmpty()) tfs.search(eid(), s.substring(0, Math.min(12, s.length())));
        });
    }

    /** Shows event view {@code v}'s From Scratch part; the lobby teams, the board and the search answer kept for its
     *  event are drawn as they change. */
    public void show(JsonObject v) {
        view = v == null ? new JsonObject() : v;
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
        removeAll();
        var card = optObject(view, "card");
        String eid = eid(), status = optString(card, "status"), me = optString(optObject(view, "me"), "name");
        boolean solo = optInt(card, "team_size", 0) == 1, in = optBool(view, "registered", false);
        JsonArray board = tfs.boardOf(eid), teams = tfs.teamsOf(eid);
        boolean lobby = board == null && !tfs.inPlay(eid) && ("open".equals(status) || "running".equals(status));
        int own = optInt(optObject(view, "me"), "team", 0);
        for (var t : board != null ? board : teams == null ? new JsonArray() : teams)
            if (members(t.getAsJsonObject()).contains(new JsonPrimitive(me))) own = optInt(t.getAsJsonObject(), "team", 0);
        if (board != null) board(board, own);
        else if (teams != null) {
            for (var e : teams) {
                var t = e.getAsJsonObject();
                int n = optInt(t, "team", 0);
                line("scratch-team-" + n, "Team " + n, null, !solo && in && lobby && n != own ? join(eid, n, optBool(t, "open", false)) : null);
                names(t);
            }
        }
        if (!solo && lobby && (in || optBool(view, "host", false))) search(eid, teams, in ? own : -1);
        if (!solo) mine(eid);
        revalidate();
        repaint();
    }

    /** The live leaderboard as the old tournament tab drew it: a row per team, "1 · Team 2" with its gp on the right, red
     *  below 0; under it, muted, its banked gp, what is on people (its gp less the banked) and each member with their
     *  gains; the player's own row bold, with "(you)", in a green-lined box. */
    private void board(JsonArray board, int own) {
        add(EventsPanel.header("Live leaderboard"));
        if (board.size() == 0) add(EventsPanel.text("No standings yet.", MUTED));
        List<Row> rows = new ArrayList<>();
        for (var e : board) {
            var t = e.getAsJsonObject();
            int team = optInt(t, "team", 0);
            boolean me = own > 0 && team == own;
            long gp = optLong(t, "gp", 0L), bank = optLong(t, "bank", 0L);
            var r = new Row(rows.size() + 1, me);
            r.left.setText(r.rank + " \u00b7 Team " + team + (me ? " (you)" : ""));
            r.right.setText(gp(gp) + " gp");
            r.right.setForeground(gp < 0 ? RED : Color.WHITE);
            r.figures = "Banked gp " + gp(bank) + "<br>On people " + gp(gp - bank);
            var gained = optArray(t, "gained");
            var names = members(t);
            for (int i = 0; i < names.size(); i++) {
                String n = str(names.get(i));
                if (n == null) continue;
                r.names.add(n);
                r.gains.add(i < gained.size() && gained.get(i).isJsonPrimitive() && gained.get(i).getAsJsonPrimitive().isNumber()
                    ? gained.get(i).getAsLong() : 0L);
            }
            rows.add(r);
            add(left(r.line));
        }
        fit(rows);
    }

    /** Every row at the largest size from 16 down to 12 pt at which each row's two texts and each of its member lines
     *  fit the panel, its member lines at 15 pt or under; a member line too wide even then loses the end of the name. */
    private void fit(List<Row> rows) {
        int pt = 16;
        while (pt > 12 && !fits(rows, pt)) pt--;
        for (Row r : rows) {
            Font plain = r.left.getFont().deriveFont(Font.PLAIN, (float) pt), small = plain.deriveFont(Math.min(pt, 15f));
            r.left.setFont(r.me ? plain.deriveFont(Font.BOLD) : plain);
            r.right.setFont(plain);
            r.foot.setFont(small);
            r.foot.setText("<html>" + r.figures + "<br>" + members(r, small, room(r)) + "</html>");
            pin(r.line);
        }
    }

    private boolean fits(List<Row> rows, int pt) {
        for (Row r : rows) {
            Font plain = r.left.getFont().deriveFont(Font.PLAIN, (float) pt), small = plain.deriveFont(Math.min(pt, 15f));
            if (GAP + width(r.left.getText(), r.me ? plain.deriveFont(Font.BOLD) : plain) + width(r.right.getText(), plain) > room(r)) return false;
            for (int i = 0; i < r.names.size(); i++) if (width(r.names.get(i) + " " + gp(r.gains.get(i)), small) > room(r)) return false;
        }
        return true;
    }

    /** The width inside {@code r}'s row. */
    private static int room(Row r) {
        Insets in = r.line.getInsets();
        return EventsPanel.WIDTH - in.left - in.right;
    }

    /** {@code r}'s members a line each with their gains, "Alice 1.2K"; one too wide for {@code room} px at {@code f}
     *  loses the end of its name. */
    private String members(Row r, Font f, int room) {
        var out = new StringJoiner("<br>");
        for (int i = 0; i < r.names.size(); i++) {
            String n = r.names.get(i), tail = " " + gp(r.gains.get(i)), s = n + tail;
            for (int c = n.length(); c > 1 && width(s, f) > room; ) s = n.substring(0, --c) + "..." + tail;
            out.add(s);
        }
        return out.toString();
    }

    private int width(String s, Font f) {
        return getFontMetrics(f).stringWidth(s);
    }

    /** A board row: its line with the rank and team at the left, the gp at the right and the figures and members under
     *  them; whether it is the player's own; its members and their gains. */
    private static final class Row {
        final int rank;
        final boolean me;
        final JPanel line = new JPanel(new BorderLayout(GAP, 0));
        final JLabel left = new JLabel(), right = new JLabel(), foot = new JLabel();
        final List<String> names = new ArrayList<>();
        final List<Long> gains = new ArrayList<>();
        String figures = "";

        Row(int rank, boolean me) {
            this.rank = rank;
            this.me = me;
            line.setName("scratch-board-" + rank);
            line.setOpaque(me);
            line.setBorder(pad(1, 4, 1, 4));
            if (me) {
                line.setBackground(OWN);
                line.setBorder(createCompoundBorder(createLineBorder(GREEN), pad(1, 4, 1, 4)));
            }
            left.setForeground(Color.WHITE);
            foot.setForeground(MUTED);
            line.add(left, BorderLayout.CENTER);
            line.add(right, BorderLayout.EAST);
            line.add(foot, BorderLayout.SOUTH);
        }
    }

    /** The search box and the last answer for {@code eid}: each name with its team, and Join team for an open team that
     *  is not {@code own} ({@code -1}: none at all). */
    private void search(String eid, JsonArray teams, int own) {
        add(left(maxH(q, q.getPreferredSize().height)));
        var f = tfs.found(eid);
        if (f == null) return;
        var names = optArray(f, "names");
        if (names.size() == 0) line("scratch-found-none", "No player found", MUTED, null);
        for (var e : names) {
            var o = e.getAsJsonObject();
            int n = optInt(o, "team", 0);
            boolean open = false;
            for (var t : teams == null ? new JsonArray() : teams) open |= optInt(t.getAsJsonObject(), "team", 0) == n && optBool(t.getAsJsonObject(), "open", false);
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
        var row = new JPanel(new BorderLayout(4, 0));
        row.setOpaque(false);
        if (b == null || w + 4 + b.getPreferredSize().width <= EventsPanel.WIDTH) row.add(l, BorderLayout.CENTER);
        else add(pin(left(l)));
        if (b != null) row.add(b, BorderLayout.EAST);
        add(pin(left(row)));
    }

    /** {@code t}'s member names, each on a muted line of its own under its row. */
    private void names(JsonObject t) {
        for (var n : members(t)) {
            String s = str(n);
            if (s == null) continue;
            JLabel l = label(null, s, Font.PLAIN, EventsPanel.LINE_PT, MUTED);
            l.setBorder(pad(0, 8, 0, 0));
            add(pin(left(l)));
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
