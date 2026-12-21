package com.pvp.leaderboard.service.socket;

import com.google.gson.*;

/** One frame, either way: {@code {"cmd": "<name>", "data": {...}}}; {@code data} is never null. */
public final class SocketCommand {
    public final String cmd;
    public final JsonObject data;

    public SocketCommand(String cmd, JsonObject data) {
        this.cmd = cmd;
        this.data = data == null ? new JsonObject() : data;
    }
}
