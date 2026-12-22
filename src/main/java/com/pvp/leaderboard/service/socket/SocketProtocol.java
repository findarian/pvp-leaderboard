package com.pvp.leaderboard.service.socket;

import com.google.gson.*;
import java.util.*;

/** The frames' wire form: the commands the plugin may send, and the reading of the server's frames. */
public final class SocketProtocol {
    public static final Set<String> ALLOWED_OUTGOING = Set.of(
        "hello", "events/list", "events/code", "kits/get",
        "host/create", "host/mine", "host/cancel", "host/start_now", "host/end", "host/remove", "host/ban", "host/unban",
        "host/move", "host/decide", "host/paid",
        "event/register", "event/unregister", "event/view", "event/unwatch", "event/stream",
        "tournament/result", "tournament/no_show", "tournament/here", "tournament/in_combat",
        "tournament/forfeit",
        "scratch/join_team", "scratch/search", "tfs/batch", "tfs/vote", "tfs/mine", "prices/get");

    /** The frame for {@code cmd} and {@code data}; an unlisted cmd throws {@link IllegalArgumentException}. */
    public static String encode(Gson gson, String cmd, JsonObject data) {
        if (cmd == null || !ALLOWED_OUTGOING.contains(cmd))
            throw new IllegalArgumentException("cmd not in ALLOWED_OUTGOING: " + cmd);
        return gson.toJson(new SocketCommand(cmd, data));
    }

    /** The server's frame read: {@code null} unless it is an object with a non-empty string cmd; data that is not an
     *  object reads as empty. */
    public static SocketCommand decode(Gson gson, String wire) {
        try {
            var root = gson.fromJson(wire, JsonObject.class);
            var c = root == null ? null : root.get("cmd");
            if (c == null || !c.isJsonPrimitive() || !c.getAsJsonPrimitive().isString() || c.getAsString().isEmpty()) return null;
            var d = root.get("data");
            return new SocketCommand(c.getAsString(), d != null && d.isJsonObject() ? d.getAsJsonObject() : null);
        }
        catch (JsonParseException | IllegalStateException | ClassCastException e) {
            return null;
        }
    }
}
