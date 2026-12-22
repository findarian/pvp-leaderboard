package com.pvp.leaderboard.tournament;

import java.util.*;
import java.util.function.*;
import lombok.*;

/**
 * The start reminders: 15 and 5 minutes before an event a box at the top of the game view and a chat line, each once. A
 * box reads its lines when it shows: the minutes left then, or none once the next reminder is due, the event started or
 * was cancelled, the player joined or left it, or reminders are off.
 */
@RequiredArgsConstructor
public final class Reminders {
    private final TourneySvc svc;
    private final TourneySvc.Boxes boxes;
    private final BooleanSupplier on;
    private final Runnable off;
    private final Consumer<String> chat;
    private final LongSupplier now;
    /** The events the player was in, and the reminders given, "eid minutes". */
    private final Set<String> joined = new HashSet<>(), done = new HashSet<>();

    /** Each game tick: the reminders that are due. */
    public void tick() {
        for (var u : events()) {
            long mark = left(u);
            if (mark != 15 && mark != 5 || !done.add(u.eid + " " + mark)) continue;
            boxes.remind(u.registered || u.hosted ? null : () -> svc.register(u.eid, false), off, () -> lines(u, mark));
            chat.accept(String.join(". ", text(u, mark)));
        }
    }

    /** The events to remind of: none while reminders are off, and not one the player left. */
    private List<Upcoming> events() {
        List<Upcoming> out = new ArrayList<>();
        if (on.getAsBoolean()) for (var u : svc.upcoming()) {
            if (u.registered) joined.add(u.eid);
            if (u.registered || u.hosted || !joined.contains(u.eid)) out.add(u);
        }
        return out;
    }

    /** The whole minutes to {@code u}'s start, rounded up. */
    private long left(Upcoming u) {
        return (u.start * 1000 - now.getAsLong() + 59_999) / 60_000;
    }

    /** The lines of {@code was}'s reminder at {@code mark} as they read now; null for none. */
    private String[] lines(Upcoming was, long mark) {
        for (var u : events()) {
            long left = left(u);
            if (u.eid.equals(was.eid) && u.registered == was.registered && left > (mark == 15 ? 5 : 0)) return text(u, left);
        }
        return null;
    }

    private static String[] text(Upcoming u, long left) {
        String in = " starts in " + left + (left == 1 ? " minute" : " minutes");
        return u.registered ? new String[]{u.title, "Event" + in + ", you are registered"}
            : u.hosted ? new String[]{u.title, "Your event" + in}
            : new String[]{u.title, "Event" + in + ", you are NOT registered", "Click Register to join."};
    }
}
