package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import java.util.*;
import java.util.regex.*;
import lombok.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static java.lang.Math.*;

@EqualsAndHashCode
public final class StandingsRow
{
    public final int rank;
    public final String displayName;
    public final double points;
    public final int wins, losses, draws, byes;
    public final String status;
    /** The tier's label from the payload's {@code tier_labels} ("Adamant 3"), {@code null} when none applies. */
    public final String rankLabel;
    /** The prize in whole gp ({@code prize_gp}), -1 when the row has none. */
    public final long prizeGp;
    /** The prize came from the random draw: {@code prize_random} is a JSON {@code true}. */
    public final boolean prizeRandom;
    /** {@code round_done} is {@code true}: the player has a result in the current round. */
    public final boolean roundDone;
    /** The player's stream page from {@code stream} ({@code "t:<channel>"} Twitch, {@code "k:<channel>"} Kick); {@code null} for anything else. */
    public final String streamUrl;
    /** The row's key ({@code k}), {@code ""} without one. */
    final String k;
    /** A Team From Scratch team's gp, -1 for any other row. */
    public final long gp;
    /** The row is a Team From Scratch team's: it has a gp, which may be below 0. */
    public final boolean team;
    /** A Team From Scratch team's members. */
    public final List<String> members = new ArrayList<>();
    /** A Team From Scratch team's banked gp, -1 for a row without it. */
    public final long banked;
    /** Its members, each with their rank from {@code ranks} when it has one: "Alice (Rune 2), Bob". */
    public final String roster;
    /** Its signed banked gp ({@code bank}), {@code Long.MIN_VALUE} without it. */
    public final long bank;
    /** Its members' ranks, {@code null} for none, in the order of {@link #members}. */
    public final List<String> ranks = new ArrayList<>();
    /** Its members' gp gained ({@code gained}), in the order of {@link #members}; {@code null} unless a number each. */
    public final long[] gained;
    private static final Pattern STREAM = Pattern.compile("[tk]:[A-Za-z0-9_]{1,25}");

    private StandingsRow(JsonObject o, int fallbackRank, List<String> tierLabels)
    {
        String acct = optString(o, "acct_sha");
        int tier = optInt(o, "tier", -1);
        String label = tier >= 0 && tier < tierLabels.size() ? tierLabels.get(tier) : null;
        rank = optInt(o, "rank", fallbackRank);
        displayName = optString(o, "display_name", optString(o, "name", acct.length() >= 8 ? acct.substring(0, 8) : acct));
        points = optDouble(o, "points", 0.0);
        wins = max(0, optInt(o, "wins", 0));
        losses = max(0, optInt(o, "losses", 0));
        draws = max(0, optInt(o, "draws", 0));
        byes = max(0, optInt(o, "byes", 0));
        status = optString(o, "status", "active");
        rankLabel = label == null || label.trim().isEmpty() ? null : label.trim();
        prizeGp = optWhole(o, "prize_gp");
        prizeRandom = new JsonPrimitive(true).equals(o.get("prize_random"));
        roundDone = optBool(o, "round_done", false);
        String stream = str(o.get("stream"));
        streamUrl = stream == null || !STREAM.matcher(stream).matches() ? null
            : (stream.charAt(0) == 't' ? "https://www.twitch.tv/" : "https://kick.com/") + stream.substring(2);
        k = optString(o, "k");
        long g = optLong(o, "gp", Long.MIN_VALUE);
        team = g != Long.MIN_VALUE;
        gp = team ? g : -1L;
        banked = optLong(o, "banked", -1L);
        bank = optLong(o, "bank", Long.MIN_VALUE);
        JsonArray names = optArray(o, "members"), rk = optArray(o, "ranks"), gs = optArray(o, "gained");
        var who = new StringJoiner(", ");
        long[] got = new long[names.size()];
        boolean each = gs.size() == names.size();
        for (int i = 0; i < names.size(); i++)
        {
            String m = str(names.get(i)), r = i < rk.size() ? str(rk.get(i)) : null;
            if (m == null || m.trim().isEmpty()) continue;
            each = each && gs.get(i).isJsonPrimitive() && gs.get(i).getAsJsonPrimitive().isNumber();
            if (each) got[members.size()] = gs.get(i).getAsLong();
            members.add(m.trim());
            ranks.add(r);
            who.add(r == null ? m.trim() : m.trim() + " (" + r + ")");
        }
        roster = who.toString();
        gained = each && !members.isEmpty() ? Arrays.copyOf(got, members.size()) : null;
    }

    /** The payload's {@code tier_labels} in order, a non-string entry as {@code null}; empty when absent. */
    public static List<String> tierLabels(JsonObject payload)
    {
        List<String> out = new ArrayList<>();
        for (var e : optArray(payload, "tier_labels"))
            out.add(str(e));
        return out;
    }

    /** Rows in wire order with their labels from the payload's {@code tier_labels}; non-object entries are skipped. Never null. */
    public static List<StandingsRow> fromArray(JsonArray arr, List<String> tierLabels)
    {
        List<StandingsRow> out = new ArrayList<>(arr.size());
        int i = 0;
        for (var e : arr)
        {
            i++;
            if (e == null || !e.isJsonObject()) continue;
            out.add(new StandingsRow(e.getAsJsonObject(), i, tierLabels));
        }
        return out;
    }

    /** Any status but {@code active}. */
    public boolean removed()
    {
        return !"active".equals(status);
    }
}
