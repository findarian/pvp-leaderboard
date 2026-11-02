package com.pvp.leaderboard.game;

import java.util.function.*;
import net.runelite.api.*;
import net.runelite.api.events.*;

/** When the local player last hit anything or was hit by anything, misses included: RuneLite's own hitsplats. */
public final class HitClock
{
    static final long HOLD_MS = 10_000L;

    private final LongSupplier nowMs;
    /** The last own hitsplat; at the start, longer ago than the hold. */
    private volatile long last;

    public HitClock(LongSupplier nowMs)
    {
        this.nowMs = nowMs;
        last = nowMs.getAsLong() - HOLD_MS - 1;
    }

    public void onHit(HitsplatApplied e)
    {
        Hitsplat h = e.getHitsplat();
        if (h != null && h.isMine()) last = nowMs.getAsLong();
    }

    /** A hit in the last 10 seconds. */
    public boolean recent()
    {
        return nowMs.getAsLong() - last <= HOLD_MS;
    }
}
