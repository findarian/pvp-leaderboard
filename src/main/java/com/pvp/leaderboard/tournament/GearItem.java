package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import java.util.*;
import lombok.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static java.util.Collections.*;

/** One item: a row of a kit (an item, how many, its worn slot, null when carried, the other ids it may be, and the
 *  inventory slots it takes in the kit's picture), or an item read from a player's kit ({@code noted} only there). */
@EqualsAndHashCode
public final class GearItem {
    public static final int INVENTORY_SLOTS = 28;
    /** The worn slots, in the order the kit shows them. */
    public static final List<String> SLOTS = List.of("head", "cape", "neck", "weapon", "body", "shield", "legs", "hands",
        "feet", "ring", "ammo");

    public final int id;
    public final int qty;
    public final String name;
    public final String slot;
    public final boolean stackable;
    public final boolean noted;
    public final String variants;
    public final List<Integer> altIds;
    /** The inventory slots (0-27) a carried row takes in the kit's picture, sorted; empty when it has none. */
    public final List<Integer> inv;

    /** An item read from a kit. */
    public GearItem(int id, int qty, String name, String slot, boolean stackable, boolean noted) {
        this(id, qty, name, slot, stackable, noted, null, emptyList(), emptyList());
    }

    private GearItem(int id, int qty, String name, String slot, boolean stackable, boolean noted, String variants,
                     List<Integer> altIds, List<Integer> inv) {
        this.id = id;
        this.qty = qty;
        this.name = name;
        this.slot = slot;
        this.stackable = stackable;
        this.noted = noted;
        this.variants = variants;
        this.altIds = altIds;
        this.inv = inv;
    }

    /** The row, or null without a whole id and qty of at least 1; junk in its other fields reads as absent. */
    public static GearItem fromJson(JsonElement e) {
        if (e == null || !e.isJsonObject()) return null;
        var o = e.getAsJsonObject();
        Integer id = optInteger(o, "id");
        Integer qty = optInteger(o, "qty");
        if (id == null || id < 1 || qty == null || qty < 1) return null;
        String name = optString(o, "name").trim();
        String s = optString(o, "slot", null);
        String slot = s != null && SLOTS.contains(s) ? s : null;
        boolean stackable = optBool(o, "stackable", false);
        String v = optString(o, "variants", null);
        return new GearItem(id, qty, name.isEmpty() ? "Item " + id : name, slot, stackable, false,
            GearSet.VARIANTS_ANY.equals(v) || GearSet.VARIANTS_EXACT.equals(v) ? v : null, alternatives(id, o),
            slot != null ? emptyList() : invOf(o, stackable ? 1 : qty));
    }

    /** {@code inv}: exactly {@code need} distinct whole slots 0-27, sorted; empty for anything else. */
    private static List<Integer> invOf(JsonObject o, int need) {
        var e = o.get("inv");
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != need) return emptyList();
        Set<Integer> out = new TreeSet<>();
        for (var a : e.getAsJsonArray()) {
            Integer v = wholeNumber(a);
            if (v == null || v < 0 || v >= INVENTORY_SLOTS || !out.add(v)) return emptyList();
        }
        return unmodifiableList(new ArrayList<>(out));
    }

    /** {@code alt_ids}: the whole ids above 0 other than {@code id}, each once. */
    private static List<Integer> alternatives(int id, JsonObject o) {
        Set<Integer> out = new LinkedHashSet<>();
        for (var a : optArray(o, "alt_ids")) {
            Integer v = wholeNumber(a);
            if (v != null && v > 0 && v != id) out.add(v);
        }
        return out.isEmpty() ? emptyList() : unmodifiableList(new ArrayList<>(out));
    }

    private static Integer wholeNumber(JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return null;
        double d = e.getAsDouble();
        return d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE ? null : (int) d;
    }

    /** The row's id, then its other ids. */
    public List<Integer> ids() {
        List<Integer> out = new ArrayList<>(1 + altIds.size());
        out.add(id);
        out.addAll(altIds);
        return out;
    }

    public boolean isWorn() {
        return slot != null;
    }
}
