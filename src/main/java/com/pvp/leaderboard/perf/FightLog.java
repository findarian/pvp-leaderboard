package com.pvp.leaderboard.perf;

import javax.inject.*;
import lombok.*;
import net.runelite.client.config.*;

/** The fights this computer tracks: each kept in the logged-in character's series of the store. */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FightLog {

    private final ConfigManager configManager;
    private final FightStore store;
    private String profile;

    /** One fight: its end, opponent, result (win, loss, tie or partial), world (0 when not known) and each side's nine
     *  values; the name played as and the style (a bucket key); the ranks, rating change and marks stored by earlier
     *  versions, kept as stored and not shown; "" for none. */
    @RequiredArgsConstructor
    public static final class Fight {
        final long endSec;
        final String opponent;
        final String result;
        final int world;
        final String[] mine;
        final String[] theirs;
        volatile String self = "", style = "", rank = "", oppRank = "", change = "", marks = "";

        /** The damage the player dealt ({@code dealt}) or took, as tracked; -1 when not known. */
        public int damage(boolean dealt) {
            try {
                return Integer.parseInt((dealt ? mine : theirs)[2]);
            }
            catch (RuntimeException e) {
                return -1;
            }
        }
    }

    /** A fight tracked here: kept in the logged-in character's series; after logout, the last one's. */
    public void add(Fight f) {
        String p;
        try {
            p = configManager.getRSProfileKey();
        }
        catch (RuntimeException e) {
            p = null;
        }
        synchronized (this) {
            if (p != null) profile = p;
            p = profile;
        }
        try {
            if (p != null) store.add(p, f);
        }
        catch (RuntimeException e) {
        }
    }

    /** The latest fight of any character; null for none. */
    public Fight last() {
        return store.newest();
    }
}
