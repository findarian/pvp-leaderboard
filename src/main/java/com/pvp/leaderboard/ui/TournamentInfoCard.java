package com.pvp.leaderboard.ui;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.util.*;
import java.awt.*;
import java.time.*;
import java.util.*;
import java.util.function.*;
import javax.swing.*;
import java.util.List;
import static com.pvp.leaderboard.ui.TourneyPanel.*;
import static com.pvp.leaderboard.ui.Ui.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static java.awt.Font.*;

final class TournamentInfoCard extends CapPanel
{
    /** The lobby's chip palette: region white, style yellow, build cyan. */
    private static final Color CHIP_FORMAT = Color.WHITE;
    private static final Color CHIP_CATEGORY = new Color(0xffc107);
    private static final Color CHIP_BUILD = new Color(0x4fc3f7);
    private static final float LINE_PT = 15f;
    private static final float CHIP_PT = 14f;
    /** Card buttons: the full-width one, and the most / least a pair row may use. */
    static final float BUTTON_PT = 16f;
    /** The width a card's text wraps to (the side panel's card, inside its border). */
    static final int TEXT_WIDTH = 170;

    private final Tourney t;
    private final TourneyPanel p;
    private final ZoneId zone;
    private final LongSupplier nowMs;
    private final JLabel when;
    /** {@code null} when the event has no registration window to show. */
    private final JLabel closes;
    /** A Team From Scratch event's Leave; {@code null} without one. */
    private JButton leave;

    /** {@code myCount} is the player's own match count in the event's bucket
     *  ({@code null} when unknown); {@code refused} marks an event whose
     *  registration was refused for its minimum. */
    TournamentInfoCard(Tourney t, String myStatus, ZoneId zone, LongSupplier nowMs, TourneyPanel p,
                       Integer myCount, boolean refused)
    {
        this.t = t;
        this.p = p;
        this.zone = zone;
        this.nowMs = nowMs;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setName("tournament-card-" + t.tournamentId);
        cardStyle(this);

        header(myStatus);
        add(vgap(3));
        add(chips());
        add(vgap(3));
        addLine("tournament-players-", playersLine(t), INFO);
        String prize = t.isTfs() ? "" : prizeLine(t);
        if (!prize.isEmpty()) addLine("tournament-prize-", prize, INFO);
        String ranks = limitsLine(t);
        if (!ranks.isEmpty()) addLine("tournament-ranks-", ranks, MUTED);
        String need = minGamesLine(t);
        if (!need.isEmpty()) addLine("tournament-min-games-", need, MUTED);
        if (t.creatorName != null && !t.creatorName.trim().isEmpty()) addLine("tournament-host-", "Host: " + t.creatorName.trim(), MUTED);
        if (t.gearSet != null) addLine("tournament-kit-", kitLine(t), INFO);
        when = label("tournament-when-" + t.tournamentId, "", PLAIN, LINE_PT, null);
        add(when);
        if (closes(t, zone, nowMs.getAsLong()).isEmpty())
            closes = null;
        else
        {
            closes = label("tournament-closes-" + t.tournamentId, "", PLAIN, LINE_PT, MUTED);
            add(closes);
        }
        tick();
        add(vgap(6));
        add(pairRow(tabButton(t.isRunning() || t.isTfs() ? "Standings" : "Players", "tournament-standings-" + t.tournamentId, () -> p.openView(t)),
            tabButton("Rules", "tournament-rules-" + t.tournamentId, () -> p.openRules(t))));
        var signUp = signUp(myStatus, p, myCount, refused);
        if (signUp != null)
        {
            add(vgap(4));
            add(signUp);
        }
        if (t.isTfs()) team(p);
    }

    /** Re-renders the two time lines (the panel's 1 Hz beat), a label set only when its text moved; Leave goes from the
     *  event's end. */
    void tick()
    {
        long now = nowMs.getAsLong();
        setWrapped(when, p.whenText(t));
        if (closes != null) setWrapped(closes, closes(t, zone, now));
        if (leave != null) leave.setVisible(!ended());
    }

    /** The event's held Team From Scratch frame says its end has come. */
    private boolean ended()
    {
        long e = optLong(p.service.tfs.team(t.tournamentId), "ends_at", 0L);
        return e > 0 && nowMs.getAsLong() >= e * 1000L;
    }

    // ---------------------------------------------------------------- rows
    /** The event's name at the card's full width, then the player's status
     *  marker (if any) on its own line. */
    private void header(String myStatus)
    {
        JLabel name = label("tournament-name-" + t.tournamentId, "", BOLD, BUTTON_PT, Color.WHITE);
        wrap(name, t.name);
        add(name);
        if (myStatus != null && !myStatus.isEmpty())
        {
            boolean registered = "registered".equals(myStatus);
            add(label("tournament-my-" + t.tournamentId, registered ? "Registered" : "You: " + myStatus, BOLD, CHIP_PT, registered ? GREEN : MUTED));
            String meeting = meetingLine(t);
            if (registered && !meeting.isEmpty())
            {
                JLabel meet = label("tournament-meeting-" + t.tournamentId, "", PLAIN, CHIP_PT, MUTED);
                wrap(meet, meeting);
                add(meet);
            }
        }
    }

    /** [Swiss] [NH] [Main] — the lobby's [Region] [style] / [build] rows collapsed to one. */
    private JPanel chips()
    {
        var chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        chips.setOpaque(false);
        chips.setName("tournament-chips-" + t.tournamentId);
        chips.add(chip(formatLabel(t), CHIP_FORMAT));
        if (!t.isTfs())
        {
            chips.add(chip(t.categoryLabel(), CHIP_CATEGORY));
            chips.add(chip(t.buildLabel(), CHIP_BUILD));
        }
        return pin(left(chips));
    }

    private void addLine(String namePrefix, String text, Color fg)
    {
        JLabel l = label(namePrefix + t.tournamentId, "", PLAIN, LINE_PT, fg);
        wrap(l, text);
        add(l);
    }

    /** Register or Withdraw, whichever the event and the player's status
     *  allow, as the card's full-width button (while the event runs Register
     *  reads "Join late", or "Re-enter next round" for {@code my_join}
     *  "reenter"); in Register's place the minimum's sentence when the player
     *  is below it; {@code null} for neither. */
    private JComponent signUp(String myStatus, TourneyPanel p, Integer myCount, boolean refused)
    {
        boolean registered = "registered".equals(myStatus);
        if (t.isTfs())
        {
            JButton b = tabButton(registered ? "Leave" : "Register", "tournament-" + (registered ? "leave-" : "register-") + t.tournamentId, () ->
            {
                if (!registered) p.service.tfs.register(t.tournamentId);
                else p.service.tfs.leave(t.tournamentId);
            });
            b.setBackground(registered ? RED : GREEN);
            b.setForeground(registered ? RED_FG : Color.BLACK);
            if (registered)
            {
                leave = b;
                b.setVisible(!ended());
            }
            return b;
        }
        if (registered && (t.isRegOpen() || t.isRunning()))
        {
            JButton withdraw = tabButton("Withdraw", "tournament-withdraw-" + t.tournamentId, () -> p.service.withdraw(t.tournamentId));
            withdraw.setBackground(RED);
            withdraw.setForeground(RED_FG);
            return withdraw;
        }
        if (!registered && (t.isRegOpen() || (t.isRunning() && t.lateJoins)))
        {
            if (belowMinimum(t, myCount, refused))
            {
                JLabel blocked = label("tournament-min-games-blocked-" + t.tournamentId, "", PLAIN, LINE_PT, INFO);
                wrap(blocked, gamesRefusal(t));
                return blocked;
            }
            String label = !t.isRunning() ? "Register" : "reenter".equals(t.myJoin) ? "Re-enter next round" : "Join late";
            JButton register = tabButton(label, "tournament-register-" + t.tournamentId, () -> p.register(t));
            register.setBackground(GREEN);
            register.setForeground(Color.BLACK);
            return register;
        }
        return null;
    }

    /** The player's Team From Scratch team, when they have one: its name and total (the frame's team total, gp, where it
     *  has one), each member with their rank, Vote to kick or Kick (votes/needed) (none on the player) and under them
     *  the items they carry, each with its count on its image and its value at the event's prices, the highest value
     *  first; then the player's gains and withdrawals. */
    private void team(TourneyPanel p)
    {
        TfsSvc s = p.service.tfs;
        String tid = t.tournamentId;
        JsonObject f = s.team(tid), team = TfsSvc.teamOf(f);
        if (team == null || s.other(tid)) return;
        add(vgap(6));
        long total = optLong(team, team.has("gp") ? "gp" : "total", 0L);
        addLine("tfs-team-", optString(team, "name") + " - " + gp(total) + " gp", total < 0 ? NEGATIVE : Color.WHITE);
        var votes = optObject(team, "votes");
        var mine = optArray(team, "mine");
        for (var e : optArray(team, "members"))
        {
            if (!e.isJsonObject()) continue;
            var m = e.getAsJsonObject();
            String k = optString(m, "k"), name = optString(m, "name"), rank = optString(m, "rank");
            var row = new JPanel(new BorderLayout(4, 0));
            row.setOpaque(false);
            row.add(label("tfs-member-" + name, rank.isEmpty() ? name : name + " (" + rank + ")", PLAIN, LINE_PT, null), BorderLayout.CENTER);
            if (!optBool(m, "me", false))
            {
                int v = optInt(votes, k, 0);
                boolean on = !mine.contains(new JsonPrimitive(k));
                JButton b = tabButton(v > 0 ? "Kick (" + v + "/" + optInt(team, "needed", 0) + ")" : "Vote to kick", "tfs-vote-" + name, () -> s.vote(tid, k, on));
                b.setFont(b.getFont().deriveFont(CHIP_PT));
                row.add(b, BorderLayout.EAST);
            }
            add(pin(left(row)));
            var items = new ArrayList<int[]>();
            for (var i : optArray(m, "items"))
            {
                var a = i.isJsonArray() ? i.getAsJsonArray() : new JsonArray();
                if (a.size() > 1) items.add(new int[]{a.get(0).getAsInt(), a.get(1).getAsInt()});
            }
            if (items.isEmpty()) continue;
            items.sort(Comparator.comparingLong(i -> -s.price(i[0]) * i[1]));
            var grid = new JPanel(new GridLayout(0, 2));
            grid.setName("tfs-items-" + name);
            grid.setOpaque(false);
            for (int[] i : items)
            {
                JLabel l = label("tfs-item-" + name + "-" + i[0], gp(s.price(i[0]) * i[1]), PLAIN, CHIP_PT, MUTED);
                p.icons.apply(l, i[0], i[1], i[1] > 1);
                grid.add(l);
            }
            add(pin(left(grid)));
        }
        addLine("tfs-me-", "You: " + gp(s.gained(tid)) + " gained, " + gp(optLong(optObject(f, "me"), "withdrawn", 0L)) + " withdrawn", INFO);
    }

    /** The pair's side margins: the narrow button takes 4 px a side from the wide one. */
    static final Insets WIDE_MARGIN = new Insets(6, 4, 6, 4);
    static final Insets SLIM_MARGIN = new Insets(6, 12, 6, 12);

    /** Two buttons on one row: {@code narrow} is as wide as its label at
     *  {@link #BUTTON_PT} with its insets plus 8 px of spare room, at
     *  every size; {@code wide} fills the rest, both at the largest size from
     *  {@link #BUTTON_PT} down that keeps {@code wide}'s label on one line;
     *  {@code narrow} gets the wider side margins. */
    static JPanel pairRow(JButton wide, JButton narrow)
    {
        wide.setMargin(WIDE_MARGIN);
        narrow.setMargin(SLIM_MARGIN);
        narrow.setPreferredSize(null);
        narrow.setFont(narrow.getFont().deriveFont(BUTTON_PT));
        int narrowWidth = narrow.getPreferredSize().width + 8;
        for (float pt = BUTTON_PT; pt >= CHIP_PT; pt--)
        {
            wide.setFont(wide.getFont().deriveFont(pt));
            narrow.setFont(narrow.getFont().deriveFont(pt));
            if (wide.getPreferredSize().width + narrowWidth + 4 <= TEXT_WIDTH) break;
        }
        narrow.setPreferredSize(new Dimension(narrowWidth, narrow.getPreferredSize().height));
        narrow.setMinimumSize(new Dimension(narrowWidth, narrow.getMinimumSize().height));
        var row = new JPanel(new BorderLayout(4, 0));
        row.setOpaque(false);
        row.add(wide, BorderLayout.CENTER);
        row.add(narrow, BorderLayout.EAST);
        return pin(left(row));
    }

    /** The lobby's chip: a tight bordered label, bold, coloured border + text. */
    private static JLabel chip(String text, Color color)
    {
        JLabel chip = label(null, text, BOLD, CHIP_PT, color);
        chip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(color, 1), pad(1, 5, 1, 5)));
        chip.setOpaque(false);
        return chip;
    }

    // ---------------------------------------------------------------- pure text builders
    /** {@code "Swiss"} — the format capitalised, Swiss when unset. */
    static String formatLabel(Tourney t)
    {
        if (t.isTfs()) return TfsSvc.LABEL;
        return t.format.isEmpty() ? "Swiss" : Character.toUpperCase(t.format.charAt(0)) + t.format.substring(1);
    }

    static String playersLine(Tourney t)
    {
        List<String> parts = new ArrayList<>();
        if (t.roundsAuto && t.isRegOpen()) parts.add("rounds: auto (set at the start)");
        else if (t.rounds > 0) parts.add(t.rounds + (t.rounds == 1 ? " round" : " rounds"));
        parts.add(t.maxPlayers > 0 ? t.regCount + " / " + t.maxPlayers + " players" : t.regCount + " registered");
        if (t.pluginRequired) parts.add("plugin required");
        return capitalise(String.join(" · ", parts));
    }

    static String prizeLine(Tourney t)
    {
        List<String> parts = new ArrayList<>();
        if (t.buyInGp > 0) parts.add("buy-in " + gp(t.buyInGp));
        String mode = t.prizeMode.trim().toLowerCase(Locale.ROOT);
        if (!"none".equals(mode))
        {
            int topX = Math.max(1, t.prizeTopX);
            parts.add("top_x_random_y".equals(mode)
                ? "prize: top " + topX + " + " + Math.max(0, t.prizeRandomY) + " random full participants"
                : "prize: top " + topX);
            if (t.prizePoolGp > 0) parts.add("prize pool " + gp(t.prizePoolGp));
        }
        return capitalise(String.join(" · ", parts));
    }

    /** {@code "Rank NH Rune 3 – Dragon 1"} / {@code "Min rank NH Rune 3"} / {@code "Max rank DMM Dragon 1"},
     *  one part per bucket; {@code ""} when the event has no limits. */
    static String limitsLine(Tourney t)
    {
        List<String> parts = new ArrayList<>();
        for (var l : t.rankLimits)
        {
            String label = Tourney.categoryLabel(l.bucket);
            if (l.minIdx >= 0 && l.maxIdx >= 0) parts.add("rank " + label + " " + rankLabel(l.minIdx) + " – " + rankLabel(l.maxIdx));
            else if (l.minIdx >= 0) parts.add("min rank " + label + " " + rankLabel(l.minIdx));
            else if (l.maxIdx >= 0) parts.add("max rank " + label + " " + rankLabel(l.maxIdx));
        }
        return capitalise(String.join(" · ", parts));
    }

    /** {@code "50 NH matches required"}; {@code ""} when the event has no minimum. */
    static String minGamesLine(Tourney t)
    {
        if (t.minGames <= 0) return "";
        return t.minGames + " " + bucketWord(t) + "matches required";
    }

    /** {@code "You need 50 NH matches to join."} */
    static String gamesRefusal(Tourney t)
    {
        return "You need " + t.minGames + " " + bucketWord(t) + "matches to join.";
    }

    /** {@code true} when the event has a minimum and the player is below it:
     *  a known count under it, or a registration already refused for it.
     *  An unknown count is not below. */
    static boolean belowMinimum(Tourney t, Integer myCount, boolean refused)
    {
        if (t.minGames <= 0) return false;
        if (refused) return true;
        return myCount != null && myCount < t.minGames;
    }

    /** The event bucket's label and a space ({@code "NH "}), or nothing when the event names no bucket. */
    private static String bucketWord(Tourney t)
    {
        return t.category.trim().isEmpty() ? "" : Tourney.categoryLabel(t.category.trim()) + " ";
    }

    /** {@code "Meet on W578 · PvP Arena entrance"} ({@code "Meet on W578"} without a place); {@code ""} without a world. */
    static String meetingLine(Tourney t)
    {
        if (t.meetingWorld == null) return "";
        return "Meet on " + t.meetingWorld + (t.meetingPlace == null ? "" : " · " + t.meetingPlace);
    }

    static String kitLine(Tourney t)
    {
        List<String> parts = new ArrayList<>();
        parts.add("Kit: " + t.gearSet.name);
        parts.add(t.gearSet.buildLabel);
        if (t.gearSet.bookLabel != null) parts.add(t.gearSet.bookLabel);
        String where = t.location == null ? "" : t.location.trim().toLowerCase(Locale.ROOT);
        if (where.isEmpty() || where.contains("arena")) parts.add("PvP Arena duels");
        return String.join(" · ", parts);
    }

    /** {@code 18} → {@code "Rune 3"}, {@code 24} → {@code "3rd Age"}, out of range → {@code "?"}. */
    static String rankLabel(int idx)
    {
        return idx < 0 || idx >= RankUtils.SLOTS.length ? "?" : RankUtils.SLOTS[idx];
    }

    /** Plain text as {@code <html>} lines joined by {@code <br>}, each no
     *  wider than {@code widthPx} at {@code font}; a word wider than that sits
     *  on its own line. Paragraphs start on a new line. */
    static String wrapHtml(Font font, int widthPx, String... paragraphs)
    {
        List<String> escaped = new ArrayList<>();
        for (String p : paragraphs) escaped.add(escape(p == null ? "" : p));
        return "<html>" + wrapLines(font, widthPx, escaped) + "</html>";
    }

    /** The {@code <br>}-joined lines of {@link #wrapEscaped}, without the
     *  {@code <html>} wrapper, for a label that adds its own markup after them. */
    static String wrapInner(Font font, int widthPx, String escaped)
    {
        return wrapLines(font, widthPx, Collections.singletonList(escaped == null ? "" : escaped));
    }

    /** {@link #wrapHtml} for text that is already escaped (entities, no tags). */
    static String wrapEscaped(Font font, int widthPx, String escaped)
    {
        return "<html>" + wrapInner(font, widthPx, escaped) + "</html>";
    }

    private static String wrapLines(Font font, int widthPx, List<String> paragraphs)
    {
        var fit = new RowTextFit();
        int budget = widthPx - 4;
        var out = new StringBuilder();
        for (String paragraph : paragraphs)
        {
            if (out.length() > 0) out.append("<br>");
            var line = new StringBuilder();
            for (String word : paragraph.split(" "))
            {
                if (word.isEmpty()) continue;
                String candidate = line.length() == 0 ? word : line + " " + word;
                if (line.length() > 0 && fit.textWidth(unescape(candidate), font) > budget)
                {
                    out.append(line).append("<br>");
                    line.setLength(0);
                    line.append(word);
                }
                else
                {
                    line.setLength(0);
                    line.append(candidate);
                }
            }
            out.append(line);
        }
        return out.toString();
    }

    private static String unescape(String s)
    {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static String capitalise(String s)
    {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
