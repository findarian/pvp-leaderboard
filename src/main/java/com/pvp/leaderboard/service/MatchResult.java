package com.pvp.leaderboard.service;

import com.google.gson.JsonObject;
import lombok.*;
import net.runelite.api.coords.WorldPoint;

@Getter
@Builder
public class MatchResult
{
    private final String playerId;
    private final String opponentId;
    private final String result; // "win", "loss", "tie"
    private final int world;
    private final long fightStartTs;
    private final long fightEndTs;
    private final String fightStartSpellbook;
    private final String fightEndSpellbook;
    private final boolean wasInMulti;
    private final long damageToOpponent;
    /** The damage taken in the Performance tracker's fight with the opponent; null leaves it out of the body. */
    private final Long damageFromOpponent;
    private final String clientUniqueId;

    /**
     * LMS freeze-log flag. When {@code true}, this loss was auto-submitted
     * because the player logged out / disabled the plugin mid-fight inside
     * an LMS arena. Serialized as the trailing optional {@code
     * lms_freeze_logout} field only when true; a normal fight leaves this
     * false and the field is omitted entirely (byte-for-byte unchanged
     * payload).
     */
    private final boolean lmsFreezeLogout;

    /**
     * Detection reason accompanying {@link #lmsFreezeLogout}: {@code
     * "logout"} (logout / connection lost mid-fight) or {@code
     * "plugin_disabled"} (plugin toggled off mid-fight). Null/blank when
     * {@link #lmsFreezeLogout} is false; serialized as the trailing
     * {@code lms_freeze_reason} field only when present.
     */
    private final String lmsFreezeReason;

    private final boolean ffaPortal;

    private final boolean bountyHunter;

    /** The fight's first hit came within 10 ticks of the plugin being turned on in game. */
    private final boolean coldStart;

    /** The fight's performance stats ({@code pf_v}, {@code pf_op} .. {@code pf_gb}, {@code pf_oed}, {@code pf_log}, in
     *  order), or {@code null} when none were tracked; appended last. */
    private final java.util.Map<String, String> perf;

    /** {@code left}, {@code logout} or {@code opponent_left} for a tournament match ended without a death; {@code null}
     *  otherwise. */
    private final String tournamentForfeit;

    /** The tile of the player who died and the other player's at that moment; null for none. */
    private final WorldPoint deathTile, killerTile;

    /** The worn items, the inventory and the rune pouch at the fight's start and end; null for none. */
    private final JsonObject itemsStart, itemsEnd;
}
