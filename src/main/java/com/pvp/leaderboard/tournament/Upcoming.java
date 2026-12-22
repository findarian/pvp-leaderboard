package com.pvp.leaderboard.tournament;

import lombok.*;

/** An event with reminders: its title, its start in epoch seconds, and whether the player is signed up for it or hosts
 *  it. */
@RequiredArgsConstructor
public final class Upcoming {
    public final String eid, title;
    public final long start;
    public final boolean registered, hosted;
}
