package com.pvp.leaderboard.tournament;

import java.util.*;

/** A kit read against an event's kit: the build and spellbook verdicts, the rows short or over, and whether the read
 *  is out of date. */
public final class GearDiff {
    public static final class Row {
        public final int itemId;
        public final String name;
        public final int need;
        public final int have;
        public final boolean stackable;

        public Row(int itemId, String name, int need, int have, boolean stackable) {
            this.itemId = itemId;
            this.name = name;
            this.need = need;
            this.have = have;
            this.stackable = stackable;
        }

        public boolean isMissing() {
            return have < need;
        }

        public boolean isExtra() {
            return have > need;
        }

        public int overBy() {
            return Math.max(0, have - need);
        }

        public String toString() {
            return itemId + " " + have + "/" + need;
        }
    }

    public final boolean buildOk;
    public final boolean spellbookOk;
    public final List<Row> missing;
    public final List<Row> extra;
    public final boolean stale;
    public final boolean ok;

    public GearDiff(boolean buildOk, boolean spellbookOk, List<Row> missing, List<Row> extra, boolean stale) {
        this.buildOk = buildOk;
        this.spellbookOk = spellbookOk;
        this.missing = missing;
        this.extra = extra;
        this.stale = stale;
        ok = buildOk && spellbookOk && missing.isEmpty() && extra.isEmpty() && !stale;
    }

    /** The missing items, one id per item and one for a stack short of its count. */
    public List<Integer> missingIds() {
        List<Integer> out = new ArrayList<>();
        for (var r : missing) for (int k = r.stackable ? 1 : r.need - r.have; k > 0; k--) out.add(r.itemId);
        return out;
    }

    public String summary() {
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) parts.add(missing.size() + " missing");
        if (!extra.isEmpty()) parts.add(extra.size() + " extra");
        if (!buildOk) parts.add("wrong build");
        if (!spellbookOk) parts.add("wrong spellbook");
        return String.join(", ", parts);
    }
}
