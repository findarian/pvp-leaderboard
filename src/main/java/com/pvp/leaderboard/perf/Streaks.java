package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.config.*;
import java.util.*;
import java.util.function.*;
import javax.inject.*;
import lombok.*;
import static java.lang.Math.*;

/** A character's kill streaks by style, from the stored fights as the Performance tab lists them: a win adds one, a loss
 *  or a death ends the streak; a fight stored without a style counts in the style of the one before it. The stored fights
 *  are looked at once a second at most and counted again when they or the character changed. Runs on the client thread. */
@Singleton
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class Streaks {
    /** One style's figures. */
    public static final class Streak {
        public int current, longest, wins, losses;
    }

    private static final long LOOK_MS = 1_000L;
    private static final FightFilter WINS = showing("win"), LOSSES = showing("loss");

    private final FightStore store;
    private final LongSupplier nowMs;
    private final Map<StreakBucket, Streak> streaks = new EnumMap<>(StreakBucket.class);
    private StreakBucket last;
    /** The character and the stored fights last counted, and when they were last looked at. */
    private String self;
    private List<FightLog.Fight> local, grabbed;
    private long lookedMs;

    @Inject
    public Streaks(FightStore store) {
        this(store, System::currentTimeMillis);
    }

    private static FightFilter showing(String result) {
        var f = new FightFilter();
        f.result = result;
        return f;
    }

    /** {@code name}'s figures in {@code style}. */
    public Streak of(String name, StreakBucket style) {
        look(name);
        return streaks.get(style);
    }

    /** The style of {@code name}'s last fight outside an event; null for none. */
    public StreakBucket last(String name) {
        look(name);
        return last;
    }

    private void look(String name) {
        long now = nowMs.getAsLong();
        boolean same = name.equals(self);
        if (same && abs(now - lookedMs) < LOOK_MS) return;
        lookedMs = now;
        var l = store.local();
        var g = store.grabbed();
        if (same && l.equals(local) && g.equals(grabbed)) return;
        self = name;
        local = l;
        grabbed = g;
        count();
    }

    private void count() {
        for (var b : StreakBucket.values()) streaks.put(b, new Streak());
        last = null;
        var mine = new FightFilter();
        mine.self = self;
        var fights = mine.apply(FightMerge.merge(local, grabbed));
        fights.sort(Comparator.comparingLong(f -> f.endSec));
        StreakBucket style = null;
        for (var f : fights) {
            if (!f.style.isEmpty()) style = StreakBucket.forKey(f.style);
            if (style == null) continue;
            if (style != StreakBucket.EVENT) last = style;
            Streak s = streaks.get(style);
            if (WINS.keeps(f)) {
                s.wins++;
                s.longest = max(s.longest, ++s.current);
            }
            else if (LOSSES.keeps(f)) {
                s.losses++;
                s.current = 0;
            }
        }
    }
}
