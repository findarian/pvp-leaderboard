package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import java.util.regex.*;
import static com.pvp.leaderboard.util.JsonLenient.*;

/** A Twitch or Kick channel: its site ("twitch" or "kick") and its name. */
public final class Stream {
    private static final String NAME = "([A-Za-z0-9_-]{1,25})";
    private static final Pattern TEXT = Pattern.compile("(twitch|kick)/" + NAME), TYPED = Pattern.compile(
        "(?i)(?:(?:https?://)?(?:www\\.|m\\.)?(?:(twitch)(?:\\.tv)?|(kick)(?:\\.com)?)/)?" + NAME + "(?:[/?#].*)?");
    public final String site, name;

    public Stream(String site, String name) {
        this.site = site;
        this.name = name;
    }

    /** The channel written as {@link #text} writes it; null for anything else. */
    public static Stream read(String text) {
        var m = TEXT.matcher(text == null ? "" : text);
        return m.matches() ? new Stream(m.group(1), m.group(2)) : null;
    }

    /** The channel typed as {@code text}: its name on {@code site}, or its link on either site; null for neither. */
    public static Stream typed(String site, String text) {
        var m = TYPED.matcher(text.trim());
        return m.matches() ? new Stream(m.group(1) != null ? "twitch" : m.group(2) != null ? "kick" : site, m.group(3)) : null;
    }

    /** The channel the server sent as {@code d}; null for none, and for anything that is not one. */
    public static Stream of(JsonObject d) {
        return d == null ? null : read(optString(d, "site") + "/" + optString(d, "name"));
    }

    public JsonObject json() {
        var d = new JsonObject();
        d.addProperty("site", site);
        d.addProperty("name", name);
        return d;
    }

    public String text() {
        return site + "/" + name;
    }

    public String url() {
        return ("kick".equals(site) ? "https://kick.com/" : "https://www.twitch.tv/") + name;
    }
}
