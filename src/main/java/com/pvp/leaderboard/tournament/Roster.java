package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import java.util.*;
import static com.pvp.leaderboard.util.JsonLenient.*;

/** One event's players in the server's order, each as it was sent: {@code name}, and with one {@code team}, {@code stream}
 *  and {@code out}. */
public final class Roster {
    /** The number of the list held, and what was missed since. */
    static final class Held {
        /** The number (-1: none held), and that of the last change that did not follow it. */
        private int v = -1, missed = -1;
        /** The event was asked for again and has not come yet. */
        private boolean asked;

        /** Whether a whole list numbered {@code n} replaces the one held. */
        synchronized boolean whole(int n) {
            asked = false;
            if (n < v) return false;
            v = n;
            return true;
        }

        /** Whether a change from {@code from} to {@code to} goes on the list held. */
        synchronized boolean change(int from, int to) {
            if (to <= v) return false;
            if (v >= 0 && from <= v) {
                v = to;
                return true;
            }
            missed = Math.max(missed, to);
            return false;
        }

        /** Whether to ask for the event again: a change was missed, and it was not asked for since. */
        synchronized boolean ask() {
            if (asked || v < 0 || missed <= v) return false;
            missed = -1;
            asked = true;
            return true;
        }

        /** The event could not be asked for again. */
        synchronized void refused() {
            asked = false;
        }
    }

    private Held held = new Held();
    /** The list, by name. */
    private final Map<String, JsonObject> list = new LinkedHashMap<>();
    /** The install's own changes, each by the number of the first list that has it. */
    private final NavigableMap<Integer, Map<String, JsonObject>> own = new TreeMap<>();
    /** The list with the own changes it does not have; null before the first list. */
    private volatile Map<String, JsonObject> now;

    /** An event view: its list, or its names alone, replaces an older one; one with neither changes nothing. The own
     *  changes go once the player was removed. Whether to ask for the event again. */
    synchronized boolean view(JsonObject d) {
        var r = optObject(d, "roster");
        if (r == null && !d.has("names")) return false;
        if ("removed".equals(optString(optObject(d, "me"), "state"))) own.clear();
        if (held.whole(optInt(r, "v", 0))) {
            list.clear();
            apply(read(r == null ? optArray(d, "names") : optArray(r, "players"), new JsonArray()), list);
        }
        return settle();
    }

    /** A change of the list, or the install's own one. Whether to ask for the event again. */
    synchronized boolean change(JsonObject d) {
        var c = read(optArray(d, "set"), optArray(d, "gone"));
        if (d.has("n")) own.put(optInt(d, "n", 0), c);
        else if (held.change(optInt(d, "from", 0), optInt(d, "v", 0))) apply(c, list);
        return settle();
    }

    /** The event could not be asked for again. */
    synchronized void refused() {
        held.refused();
    }

    /** Drops the list; the own changes wait for the next one. */
    synchronized void clear() {
        held = new Held();
        list.clear();
        settle();
    }

    /** The players {@code set} by name, and null for each name {@code gone}. */
    private static Map<String, JsonObject> read(JsonArray set, JsonArray gone) {
        var m = new LinkedHashMap<String, JsonObject>();
        for (var g : gone) m.put(TfsSvc.key(str(g)), null);
        for (var p : set) {
            var o = p.isJsonObject() ? p.getAsJsonObject() : new JsonObject();
            if (str(p) != null) o.add("name", p);
            m.put(TfsSvc.key(optString(o, "name")), o);
        }
        return m;
    }

    /** {@code change} on {@code players}: one already there keeps their place, a new one goes last. */
    private static void apply(Map<String, JsonObject> change, Map<String, JsonObject> players) {
        change.forEach((k, p) -> {
            if (p == null) players.remove(k);
            else players.put(k, p);
        });
    }

    private boolean settle() {
        own.headMap(held.v, true).clear();
        var m = new LinkedHashMap<>(list);
        own.values().forEach(c -> apply(c, m));
        now = held.v < 0 ? null : m;
        return held.ask();
    }

    /** The players; none before the first list. */
    public List<JsonObject> players() {
        var m = now;
        return m == null ? List.of() : new ArrayList<>(m.values());
    }

    /** How many players there are; -1 before the first list. */
    public int size() {
        var m = now;
        return m == null ? -1 : m.size();
    }

    /** The channel of the player named {@code name}; null for none. */
    public Stream stream(String name) {
        var m = now;
        return m == null ? null : Stream.of(optObject(m.get(TfsSvc.key(name)), "stream"));
    }

    /** A From Scratch lobby's teams of {@code most}, each {@code {team, members, open}}: all up to an empty one after the
     *  last, solo only those with a player; none before the first list. */
    public JsonArray teams(int most) {
        var by = new TreeMap<Integer, JsonArray>();
        for (var p : players()) by.computeIfAbsent(optInt(p, "team", 0), t -> new JsonArray()).add(optString(p, "name"));
        var out = new JsonArray();
        int last = size() < 0 ? -1 : by.isEmpty() ? 0 : by.lastKey();
        for (int t = 1; t <= last + 1; t++) {
            var in = by.getOrDefault(t, new JsonArray());
            if (most == 1 && in.size() == 0) continue;
            var o = new JsonObject();
            o.addProperty("team", t);
            o.add("members", in);
            o.addProperty("open", in.size() < most);
            out.add(o);
        }
        return out;
    }
}
