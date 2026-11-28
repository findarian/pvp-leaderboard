package com.pvp.leaderboard.tournament;

import com.pvp.leaderboard.util.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import lombok.*;

/**
 * The tournament box's pairings and start reminders, each also a chat line: each round's pairing, and 15 and 5 minutes
 * before each listed event starts by the server's time, whether the player is registered and the world to meet on. A
 * reminder's box reads its lines when it shows: the minutes left then, or none once that event's next reminder was
 * given, it started or left the list, or what the box says about the player no longer holds. While registration is open
 * the not-registered box offers Register; the server's answer to a press turns that box into the registered text, a
 * refusal closes it. The event list is asked once per login. A world warning is an alert box titled with its round,
 * with I'm here when the server offers it, and the same text as a chat line; the opponent's report that the player is
 * absent is an alert box saying when it counts, with I'm here. I'm here tells the server, then shows the match's pairing
 * again.
 */
@RequiredArgsConstructor
public final class TourneyAlerts implements TournamentEventListener
{
    /** Shows a box, its first line the title. */
    public interface Boxes
    {
        /** A round's pairing ({@code pairing}) or a box whose lines never change. */
        void show(boolean pairing, String... lines);

        /** A reminder for {@code tournamentId}, its lines read each time it starts to show ({@code null}: it is dropped);
         *  with {@code register} it offers Register, a press running it. */
        void remind(String tournamentId, Runnable register, Supplier<String[]> lines);

        /** The box whose Register was pressed for {@code tournamentId} gives way to one with {@code lines}, read when it
         *  shows; {@code null} closes it. */
        default void answer(String tournamentId, Supplier<String[]> lines)
        {
        }

        /** A box with no setting, offering I'm here when {@code here} is given, a press running it. */
        default void alert(Runnable here, String... lines)
        {
        }
    }

    static final String JOIN = "Click the white skull on the right of RuneLite, then click Events and register if you wish to join";
    static final String JOIN_HERE = "Click Register to join.";
    static final String ABSENT = "Your opponent reported you as absent.";
    private static final int[] MARKS = {15, 5};

    private final TourneySvc service;
    private final Boxes boxes;
    private final Consumer<String> chat;
    private final LongSupplier nowMs;
    /** Signs the player up for an event, as the Events tab's Register does. */
    private final Consumer<Tourney> register;
    private volatile List<Tourney> events = Collections.emptyList(), regs = Collections.emptyList();
    /** The list was asked since the last login. */
    private volatile boolean listed;
    /** The series of the last pairing shown. */
    private String series;
    /** The open match: the last pairing, or the status's after a login. */
    private volatile MatchSeries match;
    /** The reminders given or never due, "id minutes". */
    private final Set<String> done = ConcurrentHashMap.newKeySet();
    /** The event a box's Register was pressed for and that box's mark, until the server answers. */
    private volatile Tourney pressed;
    private volatile int pressedMark;

    @Override
    public void onConnected()
    {
        if (listed) return;
        listed = true;
        service.list();
    }

    /** The player logged out: the next login asks for the list again. */
    public void loggedOut()
    {
        listed = false;
    }

    @Override
    public void onTournamentList(List<Tourney> tournaments)
    {
        events = tournaments;
    }

    @Override
    public void onTournamentState(List<Tourney> registrations, LiveTourney state)
    {
        regs = registrations;
        if (state != null && state.series != null) match = state.series;
    }

    @Override
    public void onCancelled(String tournamentId, String reason)
    {
        for (int m : MARKS) done.add(tournamentId + " " + m);
        List<Tourney> left = new ArrayList<>(events);
        left.removeIf(t -> t.tournamentId.equals(tournamentId));
        events = left;
    }

    @Override
    public void onMatchAssigned(MatchSeries s)
    {
        match = s;
        if (s.seriesId.equals(series)) return;
        series = s.seriesId;
        String[] lines = pairing(s);
        String text = String.join(". ", lines);
        boxes.show(true, lines);
        chat.accept(text);
    }

    /** "Round N", "Opponent: name", "World N". */
    private static String[] pairing(MatchSeries s)
    {
        return new String[]{"Round " + s.round, "Opponent: " + s.opponentName, "World " + s.worldLabel().replace("W", "")};
    }

    /** "Round N"; "Round ?" without a round. */
    private static String title(int round)
    {
        return "Round " + (round > 0 ? String.valueOf(round) : "?");
    }

    @Override
    public void onWorldWarning(String tournamentId, String seriesId, int round, String text, boolean here)
    {
        boxes.alert(here ? () -> here(tournamentId, seriesId) : null, title(round), text);
        chat.accept(text);
    }

    @Override
    public void onNoShowReported(String tournamentId, String seriesId, long effectiveAtS)
    {
        MatchSeries m = match;
        String at = effectiveAtS > 0 ? " It counts at " + TimeText.hhmm(effectiveAtS, ZoneId.systemDefault()) + " unless you press I'm here." : "";
        boxes.alert(() -> here(tournamentId, seriesId), title(m != null && m.seriesId.equals(seriesId) ? m.round : 0), ABSENT + at);
    }

    /** I'm here: sent, then the match's pairing box again. */
    private void here(String tournamentId, String seriesId)
    {
        service.here(tournamentId, seriesId);
        MatchSeries m = match;
        if (m != null && m.seriesId.equals(seriesId)) boxes.show(true, pairing(m));
    }

    /** The server registered the player: the box pressed for that event says so. */
    @Override
    public void onRegistered(Tourney tournament, String regStatus)
    {
        Tourney t = pressed;
        if (t == null || !t.tournamentId.equals(tournament.tournamentId)) return;
        pressed = null;
        boxes.answer(t.tournamentId, lines(t.tournamentId, pressedMark, true, false, true));
    }

    /** The server refused the pressed registration: its box closes. */
    @Override
    public void onTournamentError(String code, String message, String cmd)
    {
        Tourney t = pressed;
        if (t == null || !"tournament/register".equals(cmd)) return;
        pressed = null;
        boxes.answer(t.tournamentId, null);
    }

    /** Each game tick: the reminders due by the server's time, within a minute of their mark. */
    public void tick()
    {
        long now = nowMs.getAsLong();
        for (Tourney t : events)
        {
            for (int m : MARKS)
            {
                long due = t.startsAt * 1000L - m * 60_000L;
                if (t.startsAt <= 0 || t.isRunning() || now < due || now >= due + 60_000L || !done.add(t.tournamentId + " " + m)) continue;
                boolean registered = "registered".equals(Tourney.statusIn(t, regs)), offer = !registered && t.isRegOpen();
                String title = head(m) + (registered ? "registered" : "NOT registered");
                boxes.remind(t.tournamentId, offer ? () -> press(t, m) : null, lines(t.tournamentId, m, registered, offer, false));
                chat.accept(title + ". " + (registered ? meet(t) : JOIN));
            }
        }
    }

    /** "Event starts in 15 minutes, you are ". */
    private static String head(long m)
    {
        return "Event starts in " + m + (m == 1 ? " minute" : " minutes") + ", you are ";
    }

    /** The world everyone meets on before the start: 578, or 345 for a DMM event. */
    static String meet(Tourney t)
    {
        return "Meet world " + ("dmm".equals(t.category) ? 345 : 578) + " for the event";
    }

    /** The lines of event {@code id}'s box from mark {@code m} as they read now: the minutes left, rounded up; none once
     *  that event's next reminder was given, it started or left the list, or (unless it is a Register press's
     *  {@code answer}) the player's registration or the open Register changed. */
    private Supplier<String[]> lines(String id, int m, boolean registered, boolean offer, boolean answer)
    {
        return () ->
        {
            Tourney t = listed(id);
            long left = t == null ? 0 : t.startsAt * 1000L - nowMs.getAsLong();
            if (left <= 0 || t.isRunning() || later(id, m)
                || !answer && (registered != "registered".equals(Tourney.statusIn(t, regs)) || offer && !t.isRegOpen())) return null;
            String head = head((left + 59_999L) / 60_000L);
            return registered ? new String[]{head + "registered", meet(t)} : new String[]{head + "NOT registered", offer ? JOIN_HERE : JOIN};
        };
    }

    /** Event {@code id} in the last list; {@code null} when it is not there. */
    private Tourney listed(String id)
    {
        for (Tourney t : events) if (t.tournamentId.equals(id)) return t;
        return null;
    }

    /** A reminder of event {@code id} later than mark {@code m} was given. */
    private boolean later(String id, int m)
    {
        for (int k : MARKS) if (k < m && done.contains(id + " " + k)) return true;
        return false;
    }

    /** A box's Register: that event's sign-up, its answer awaited. */
    private void press(Tourney t, int m)
    {
        pressedMark = m;
        pressed = t;
        register.accept(t);
    }
}
