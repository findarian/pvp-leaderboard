package com.pvp.leaderboard.tournament;

import java.util.*;
import java.util.function.*;
import lombok.*;

/** Checks a kit read against an event's kit. */
@RequiredArgsConstructor
public final class GearMatcher {
    private final IntUnaryOperator variations;
    private final IntPredicate isRune;

    @RequiredArgsConstructor
    private static final class Units {
        final String name;
        final boolean stackable;
        long qty;
    }

    @RequiredArgsConstructor
    private static final class Group {
        final boolean exact;
        final Set<Integer> keys;
        final GearItem first;
        long need;
        long have;
    }

    /** Null without a kit or a reading; {@code buildInUse} is the build picked on the duel screen, null when it is
     *  closed. */
    public GearDiff match(GearSet set, GearKit kit, String buildInUse) {
        if (set == null || kit == null) return null;
        String kitBuild = buildInUse != null ? buildInUse : kit.build;
        boolean buildOk = kitBuild == null || set.build.equals(kitBuild);
        boolean spellbookOk = set.spellbook == null || set.spellbook.equals(kit.spellbook);

        Map<Integer, Units> units = new LinkedHashMap<>();
        Map<Integer, Units> noted = new LinkedHashMap<>();
        collect(kit.worn, units, noted);
        collect(kit.carried, units, noted);
        if (listsRunes(set) && kit.pouchKnown) collect(kit.pouch, units, noted);

        Map<String, Group> groups = new LinkedHashMap<>();
        for (var item : set.items) {
            boolean exact = GearSet.VARIANTS_EXACT.equals(set.variantsFor(item));
            Set<Integer> keys = new TreeSet<>();
            for (int id : item.ids()) keys.add(exact ? id : variations.applyAsInt(id));
            Group g = groups.computeIfAbsent((exact ? "x" : "a") + keys, k -> new Group(exact, keys, item));
            g.need += item.qty;
        }

        Map<Integer, Long> remaining = new LinkedHashMap<>();
        for (var e : units.entrySet()) remaining.put(e.getKey(), e.getValue().qty);
        for (boolean exact : new boolean[]{true, false}) {
            for (Group g : groups.values()) if (g.exact == exact) take(g, remaining);
        }

        List<GearDiff.Row> standalone = new ArrayList<>();
        for (var e : remaining.entrySet()) {
            long left = e.getValue();
            if (left <= 0) continue;
            Group owner = ownerOf(groups.values(), e.getKey());
            if (owner != null) {
                owner.have += left;
                continue;
            }
            Units u = units.get(e.getKey());
            standalone.add(new GearDiff.Row(e.getKey(), u.name, 0, clamp(left), u.stackable));
        }

        List<GearDiff.Row> missing = new ArrayList<>();
        List<GearDiff.Row> extra = new ArrayList<>();
        for (Group g : groups.values()) {
            var row = new GearDiff.Row(g.first.id, g.first.name, clamp(g.need), clamp(g.have), g.first.stackable);
            if (row.isMissing()) missing.add(row);
            else if (row.isExtra()) extra.add(row);
        }
        extra.addAll(standalone);
        for (var e : noted.entrySet())
            extra.add(new GearDiff.Row(e.getKey(), e.getValue().name, 0, clamp(e.getValue().qty), e.getValue().stackable));
        return new GearDiff(buildOk, spellbookOk, missing, extra, kit.stale);
    }

    private boolean listsRunes(GearSet set) {
        for (var item : set.items) {
            for (int id : item.ids()) {
                if (isRune.test(id) || isRune.test(variations.applyAsInt(id))) return true;
            }
        }
        return false;
    }

    private void take(Group g, Map<Integer, Long> remaining) {
        for (var e : remaining.entrySet()) {
            if (g.have >= g.need) return;
            if (e.getValue() <= 0 || !holds(g, e.getKey())) continue;
            long taken = Math.min(e.getValue(), g.need - g.have);
            g.have += taken;
            e.setValue(e.getValue() - taken);
        }
    }

    private Group ownerOf(Collection<Group> groups, int id) {
        for (boolean exact : new boolean[]{true, false}) {
            for (Group g : groups) if (g.exact == exact && holds(g, id)) return g;
        }
        return null;
    }

    private boolean holds(Group g, int kitId) {
        return g.keys.contains(g.exact ? kitId : variations.applyAsInt(kitId));
    }

    private static void collect(List<GearItem> items, Map<Integer, Units> units, Map<Integer, Units> noted) {
        for (var i : items) {
            if (i == null || i.id <= 0 || i.qty <= 0) continue;
            var into = i.noted ? noted : units;
            into.computeIfAbsent(i.id, k -> new Units(i.name, i.stackable)).qty += i.qty;
        }
    }

    private static int clamp(long v) {
        return (int) Math.min(v, Integer.MAX_VALUE);
    }
}
