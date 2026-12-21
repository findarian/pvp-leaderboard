package com.pvp.leaderboard.service.socket;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.inject.*;

/**
 * The server's frames by cmd: each subscriber of a cmd gets the frame's {@code data}, in registration order, on the
 * socket's reader thread. A subscriber that throws does not stop the others.
 */
@Singleton
public final class SocketBus {
    private final Map<String, CopyOnWriteArrayList<Consumer<JsonObject>>> listeners = new HashMap<>();

    /** Subscribes {@code handler} to {@code cmd}; a null or empty cmd, or a null handler, is ignored. */
    public synchronized void register(String cmd, Consumer<JsonObject> handler) {
        if (cmd == null || cmd.isEmpty() || handler == null) return;
        listeners.computeIfAbsent(cmd, k -> new CopyOnWriteArrayList<>()).add(handler);
    }

    /** Gives {@code data} to every subscriber of {@code cmd}. */
    public void fire(String cmd, JsonObject data) {
        CopyOnWriteArrayList<Consumer<JsonObject>> subs;
        synchronized (this) {
            subs = listeners.get(cmd);
        }
        if (subs == null) return;
        for (var s : subs) {
            try {
                s.accept(data);
            }
            catch (Exception e) {
            }
        }
    }

    /** Whether {@code cmd} has a subscriber. */
    public synchronized boolean hasSubscribers(String cmd) {
        return listeners.containsKey(cmd);
    }
}
