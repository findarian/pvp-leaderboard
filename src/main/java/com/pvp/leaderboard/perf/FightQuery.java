package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.util.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.*;

/** The player search's text read as commands and a name: results, worlds, stat terms on your side or, after opp, the
 *  opponent's, rank terms on the opponent's stored rank, and name for a name only. Every other word is the name. */
final class FightQuery
{
    private static final String OP = "([<>]=?|=)\\s*", NUM = "(\\d*\\.?\\d+)", OPP = "(?:(?<!\\S)(opp)\\s*)?";
    private static final Pattern STAT = Pattern.compile("(?i)" + OPP + OP + "([+-]?)\\s*" + NUM + "\\s*(?:(/)\\s*" + NUM
        + "|(%))?\\s*(mmr|op|ed|hp|rh|ko|gb|sa|d|m|p)(?:\\s*([1-4]))?(?!\\w)");
    private static final Pattern RANK = Pattern.compile("(?i)" + OPP + OP + "(3rd\\s*age|[a-z]+)(?:\\s*([1-3]))?(?!\\w)");
    private static final Pattern WORLD = Pattern.compile("(?i)(?<!\\S)w(\\d{1,4})(?!\\S)");
    private static final Pattern RESULT = Pattern.compile("(?i)(?<!\\S)(win|loss|double\\s*ko)(?!\\S)");
    private static final Pattern NAME = Pattern.compile("(?i)(?<!\\S)name\\s+(\\S.*)$");
    /** MMR's row; the card's rows are 0-9, as in {@link FightsPanel#SHORT}. */
    private static final int MMR = -2;
    /** Each card row's numbers from the left, and the rows a % or a pair reads. */
    private static final int[] SIZES = {3, 3, 2, 3, 2, 1, 2, 2, 2, 4};
    private static final String PCT = "034679", PAIR = "0346789";

    /** The name part as {@link FightFilter#key}; null for none. */
    final String name;
    /** Every command the text holds as one test; null for none. */
    final Predicate<FightLog.Fight> test;

    private FightQuery(String name, Predicate<FightLog.Fight> test)
    {
        this.name = name;
        this.test = test;
    }

    static FightQuery of(String text)
    {
        StringBuilder t = new StringBuilder(text == null ? "" : text);
        String tail = "";
        Matcher n = NAME.matcher(t);
        if (n.find())
        {
            tail = n.group(1);
            t.setLength(n.start());
        }
        List<Predicate<FightLog.Fight>> all = new ArrayList<>();
        Set<String> results = new HashSet<>();
        Set<Integer> worlds = new HashSet<>();
        read(t, STAT, m -> add(all, stat(m)));
        read(t, RANK, m -> add(all, rank(m)));
        read(t, WORLD, m -> worlds.add(Integer.parseInt(m.group(1))) || true);
        read(t, RESULT, m -> {
            String r = m.group(1).toLowerCase(Locale.ROOT);
            return results.addAll(r.startsWith("w") ? List.of("win") : r.startsWith("l") ? List.of("loss", "died")
                : List.of("tie")) || true;
        });
        if (!results.isEmpty()) all.add(f -> results.contains(f.result));
        if (!worlds.isEmpty()) all.add(f -> f.world > 0 && worlds.contains(f.world));
        String k = FightFilter.key(t + " " + tail);
        return new FightQuery(k.isEmpty() ? null : k, all.isEmpty() ? null : f -> {
            for (Predicate<FightLog.Fight> p : all) if (!p.test(f)) return false;
            return true;
        });
    }

    private static boolean add(List<Predicate<FightLog.Fight>> all, Predicate<FightLog.Fight> p)
    {
        return p != null && all.add(p);
    }

    /** Each match of {@code p} in {@code t} that {@code take} takes, then out of {@code t} as spaces, so the words left
     *  keep their places. */
    private static void read(StringBuilder t, Pattern p, Predicate<Matcher> take)
    {
        List<int[]> taken = new ArrayList<>();
        for (Matcher m = p.matcher(t.toString()); m.find(); )
        {
            if (take.test(m)) taken.add(new int[]{m.start(), m.end()});
        }
        for (int[] s : taken) for (int i = s[0]; i < s[1]; i++) t.setCharAt(i, ' ');
    }

    /** A stat term's test; null for one the row cannot read. */
    private static Predicate<FightLog.Fight> stat(Matcher m)
    {
        String key = m.group(8).toLowerCase(Locale.ROOT), op = m.group(2);
        int r = "mmr".equals(key) ? MMR : -1, part = m.group(9) == null ? 0 : Integer.parseInt(m.group(9));
        for (int i = 0; r != MMR && i < FightsPanel.SHORT.length; i++)
        {
            if (FightsPanel.SHORT[i].equalsIgnoreCase(key)) r = i;
        }
        if (r == -1) return null;
        boolean opp = m.group(1) != null, pair = m.group(5) != null, pct = m.group(7) != null;
        int size = r == MMR ? 1 : SIZES[r];
        String row = String.valueOf(r);
        if (part > size || part > 0 && (pair || pct) || pct && !PCT.contains(row) || pair && !PAIR.contains(row))
        {
            return null;
        }
        double a = Double.parseDouble(m.group(3) + m.group(4)), b = pair ? Double.parseDouble(m.group(6)) : 0;
        int at = part > 0 ? part - 1 : m.group(3).isEmpty() ? 0 : r == 2 ? 1 : r == 1 || r == 9 ? 2 : 0;
        final int fr = r;
        return f -> {
            double[] v = parts(f, fr, opp);
            if (pct) return cmp(op, fr == 4 || fr == 6 || fr == 9 ? share(v) : v[fr == 7 ? 1 : 2], a);
            return cmp(op, v[at], a) && (!pair || cmp(op, v[1], b));
        };
    }

    /** A rank term's test on the opponent's stored rank; null for a division that does not exist. */
    private static Predicate<FightLog.Fight> rank(Matcher m)
    {
        String typed = m.group(3).replaceAll("\\s", ""), tier = null;
        for (String t : FightFilter.TIERS) if (t.replace(" ", "").equalsIgnoreCase(typed)) tier = t;
        String op = m.group(2), div = m.group(4);
        boolean age = "3rd Age".equals(tier);
        int lo = RankUtils.indexOfTier(age ? tier : tier + " " + (div == null ? "3" : div));
        int hi = RankUtils.indexOfTier(age ? tier : tier + " " + (div == null ? "1" : div));
        if (lo < 0 || hi < 0 || age && div != null) return null;
        return f -> {
            int s = RankUtils.indexOfTier(f.oppRank);
            return s >= 0 && (op.equals("=") ? s >= lo && s <= hi
                : cmp(op, s, op.contains(">") == op.contains("=") ? lo : hi));
        };
    }

    /** {@code v} against {@code n} by {@code op}; false when {@code v} is not known. */
    private static boolean cmp(String op, double v, double n)
    {
        int c = Double.compare(v + 0.0, n + 0.0);
        return !Double.isNaN(v) && op.contains(c > 0 ? ">" : c < 0 ? "<" : "=");
    }

    /** Row {@code r}'s numbers on one side as the card shows them, left to right; NaN where not known. */
    static double[] parts(FightLog.Fight f, int r, boolean opp)
    {
        String[] s = opp ? f.theirs : f.mine, o = opp ? f.mine : f.theirs;
        if (r == MMR) return new double[]{opp ? Double.NaN : FightsPanel.number(FightsPanel.mmr(f.change))};
        if (r == 1 || r == 2)
        {
            double g = r == 1 ? FightsPanel.ghostPart(at(s, 8)) : 0, x = shown(FightsPanel.number(at(s, r)) + g);
            double d = x - shown(FightsPanel.number(at(o, r)) + (r == 1 ? FightsPanel.ghostPart(at(o, 8)) : 0));
            d = Math.abs(d) < 1e-9 ? 0 : Math.signum(d) * shown(Math.abs(d));
            return r == 1 ? new double[]{x, Double.isNaN(x) ? x : shown(g), d} : new double[]{x, d};
        }
        if (r == 9)
        {
            long[] p = FightsPanel.specialsParts(at(s, 9));
            double n = Double.NaN;
            return p == null ? new double[]{n, n, n, n}
                : new double[]{p[0], p[1], p[1] > 0 ? -p[2] : n, p[1] > 0 ? p[3] : n};
        }
        String raw = at(s, r);
        String[] p = FightMerge.number(raw) ? raw.split("/", -1) : new String[0];
        double[] v = new double[SIZES[r]];
        Arrays.fill(v, Double.NaN);
        int want = r == 3 ? 3 : r == 5 ? 1 : 2;
        if (p.length != want) return v;
        for (int i = 0; i < want; i++) v[i] = FightsPanel.number(p[i]);
        if (r == 0) v[2] = share(v);
        if (r == 3) v[2] = v[2] > 0 ? Math.round(v[0] / v[2] * 100) : Double.NaN;
        return v;
    }

    /** The first number over the second as a whole %, as the card and the Overall box show it; NaN with nothing under
     *  it. */
    private static double share(double[] v)
    {
        return v[1] > 0 ? Math.round(v[0] * 100 / v[1]) : Double.NaN;
    }

    /** A number as the card shows it ({@link OverallStats#num}). */
    private static double shown(double v)
    {
        return FightsPanel.number(OverallStats.num(v));
    }

    private static String at(String[] side, int i)
    {
        return i < side.length ? side[i] : "-";
    }
}
