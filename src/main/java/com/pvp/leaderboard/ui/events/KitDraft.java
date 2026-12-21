package com.pvp.leaderboard.ui.events;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import java.util.*;
import java.util.function.*;
import static com.pvp.leaderboard.tournament.GearItem.SLOTS;

/** A kit as the kit view edits it: its name, build and spellbook (null for any), and the id and count of the item in
 *  each worn slot, in {@link GearItem#SLOTS} order, and in each of the 28 inventory slots, 0 for none; with each item's
 *  other ids and whether it stacks. */
final class KitDraft {
    private static final int WEAPON = SLOTS.indexOf("weapon"), SHIELD = SLOTS.indexOf("shield");

    String name, build, book;
    final int[] worn = new int[SLOTS.size()], wornQty = new int[SLOTS.size()], inv = new int[GearItem.INVENTORY_SLOTS],
        invQty = new int[GearItem.INVENTORY_SLOTS];
    private final Set<Integer> stacks = new HashSet<>();
    private final Map<Integer, List<Integer>> alts = new HashMap<>();

    /** {@code k}'s items where it puts them; rows with no inventory slots take the free ones in order. */
    static KitDraft of(GearSet k) {
        var d = new KitDraft();
        d.name = k.name;
        d.build = k.build;
        d.book = k.spellbook;
        for (var r : k.items) {
            if (r.stackable) d.stacks.add(r.id);
            if (!r.altIds.isEmpty()) d.alts.put(r.id, r.altIds);
            if (r.isWorn()) d.wear(SLOTS.indexOf(r.slot), r.id, r.qty);
            for (int at : r.inv) d.carry(at, r.id, r.stackable ? r.qty : 1);
        }
        for (var r : k.items)
            for (int n = 0; !r.isWorn() && r.inv.isEmpty() && n < (r.stackable ? 1 : r.qty); n++)
                d.carry(d.free(), r.id, r.stackable ? r.qty : 1);
        return d;
    }

    KitDraft copy() {
        var d = new KitDraft();
        d.set(this);
        return d;
    }

    /** This kit becomes {@code o}. */
    void set(KitDraft o) {
        name = o.name;
        build = o.build;
        book = o.book;
        System.arraycopy(o.worn, 0, worn, 0, worn.length);
        System.arraycopy(o.wornQty, 0, wornQty, 0, worn.length);
        System.arraycopy(o.inv, 0, inv, 0, inv.length);
        System.arraycopy(o.invQty, 0, invQty, 0, inv.length);
        stacks.addAll(o.stacks);
        alts.putAll(o.alts);
    }

    /** Every item goes. */
    void clear() {
        for (var a : new int[][]{worn, wornQty, inv, invQty}) Arrays.fill(a, 0);
    }

    boolean empty() {
        return Arrays.stream(worn).allMatch(i -> i == 0) && Arrays.stream(inv).allMatch(i -> i == 0);
    }

    /** Item {@code a}: worn in its own slot when {@code toWorn} and it is worn, else in the first free inventory slot; a
     *  stackable once, with the arena's quantity. A two-handed weapon takes the shield off, and a shield a two-handed
     *  weapon, as {@code info} tells. */
    void add(ArenaItem a, boolean toWorn, IntFunction<ArenaItem> info) {
        if (a.stackable && (has(worn, a.id) || has(inv, a.id))) return;
        if (a.stackable) stacks.add(a.id);
        int s = toWorn && a.slot != null ? SLOTS.indexOf(a.slot) : -1, qty = a.stackable ? a.qty : 1;
        if (s < 0) {
            carry(free(), a.id, qty);
            return;
        }
        wear(s, a.id, qty);
        var w = info.apply(worn[WEAPON]);
        if (s == WEAPON && a.twoHanded) wear(SHIELD, 0, 0);
        if (s == SHIELD && w != null && w.twoHanded) wear(WEAPON, 0, 0);
    }

    /** The item at {@code at} goes: a worn slot's index, or 11 and up for the inventory. */
    void remove(int at) {
        if (at < worn.length) wear(at, 0, 0);
        else carry(at - worn.length, 0, 0);
    }

    /** The name shown: {@code base}'s while the kit is {@code base}, "Custom kit" otherwise, "No kit" with no items. */
    String label(KitDraft base) {
        return empty() ? "No kit" : Objects.equals(json(), base.json()) ? base.name : "Custom kit";
    }

    /** The kit as host/create sends it: the build, the spellbook (none for any) and the rows, worn by slot, then each
     *  carried item with its inventory slots; null with no items. */
    JsonObject json() {
        if (empty()) return null;
        var k = new JsonObject();
        k.addProperty("build", build);
        if (book != null) k.addProperty("spellbook", book);
        var rows = new JsonArray();
        for (int s = 0; s < worn.length; s++) {
            if (worn[s] == 0) continue;
            var r = row(worn[s], wornQty[s]);
            r.addProperty("slot", SLOTS.get(s));
            rows.add(r);
        }
        Map<Integer, JsonObject> carried = new LinkedHashMap<>();
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] == 0) continue;
            var r = carried.computeIfAbsent(inv[i], id -> {
                var o = row(id, 0);
                o.add("inv", new JsonArray());
                rows.add(o);
                return o;
            });
            r.addProperty("qty", r.get("qty").getAsInt() + invQty[i]);
            r.getAsJsonArray("inv").add(i);
        }
        k.add("items", rows);
        return k;
    }

    private JsonObject row(int id, int qty) {
        var r = new JsonObject();
        r.addProperty("id", id);
        r.addProperty("qty", qty);
        if (stacks.contains(id)) r.addProperty("stackable", true);
        var a = alts.get(id);
        if (a != null) {
            var ids = new JsonArray();
            a.forEach(ids::add);
            r.add("alt_ids", ids);
        }
        return r;
    }

    private void wear(int s, int id, int qty) {
        worn[s] = id;
        wornQty[s] = qty;
    }

    private void carry(int at, int id, int qty) {
        if (at < 0) return;
        inv[at] = id;
        invQty[at] = qty;
    }

    private int free() {
        for (int i = 0; i < inv.length; i++) if (inv[i] == 0) return i;
        return -1;
    }

    private static boolean has(int[] ids, int id) {
        return Arrays.stream(ids).anyMatch(i -> i == id);
    }
}
