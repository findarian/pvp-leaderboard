package com.pvp.leaderboard.game;

import lombok.*;
import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.config.PvPLeaderboardConfig.*;
import com.pvp.leaderboard.lobby.*;
import com.pvp.leaderboard.overlay.*;
import com.pvp.leaderboard.service.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.util.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javax.inject.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.*;
import net.runelite.client.util.Text;
import static java.lang.System.*;
import static java.util.concurrent.TimeUnit.*;

@Singleton
public class FightMonitor
{
    private final Client client;
    private final PvPLeaderboardConfig config;
    private final ConfigManager configManager;
    private final ScheduledExecutorService scheduler;
    private final ResultSender resultSender;
    private final PvpApi pvpApi;
    private final IdentitySvc identitySvc;
    private final ProfileGate profileGate;

    // RankOverlay reference for MMR notifications
    private RankOverlay rankOverlay;

    // Tracks multiple simultaneous fights (per-opponent) - damage is now tracked per-FightEntry
    private final ConcurrentHashMap<String, FightEntry> activeFights = new ConcurrentHashMap<>();

    // Tick counters
    private int muteTicks;
    private final ConcurrentHashMap<String, Integer> oppMuteUntil = new ConcurrentHashMap<>();
    /** Opponents whose overall shard lookup has answered (only membership is ever read). */
    private final Set<String> shardPresence = ConcurrentHashMap.newKeySet();

    private static final int IDLE_TICKS = 16;
    private int gcTicks;

    /** The tick the plugin was turned on in game, or -1; the players of hits that opened no fight since then
     *  (name -> first and last tick). */
    private int onTick = -1;
    private final Map<String, int[]> early = new HashMap<>();

    /** Death events settled together: from the first one's tick until no attack of a player who died on it can still
     *  land ({@link #until}); each opponent's death tick; the local death's tick, killers, end items and tile. */
    private int pendingDeathTick = -1, localTick;
    private final Map<String, Integer> deadOpponents = new LinkedHashMap<>();
    private boolean localDied;
    private String deathKiller, otherKiller;
    private FightItems localEnd;
    private WorldPoint localTile;

    /** Wall-clock timestamp (ms) of the most recent inbound damage
     *  hitsplat where the attacker is identifiable as another Player
     *  (not an NPC, not a self-deal). Updated on every qualifying
     *  hit in {@link #handleHit}; used by
     *  {@link #syncInCombat()} to gate popup suppression for
     *  the "passively-attacked, not yet retaliated" case —
     *  {@link #activeFights} is only populated by OUTBOUND damage
     *  (see findAttacker's intentional null-on-no-existing-fight
     *  contract), so without this separate signal a user being
     *  ganked / opener-attacked in a matchmaking arena reads as
     *  out-of-combat for the ~600ms–4s window before they retaliate,
     *  and an invite popup arriving in that window slips through
     *  the suppression gate. */
    private volatile long inboundHitMs;

    /** Push-model cache for {@link #isInCombat()}: combat is state, so it
     *  is cached and updated only at the mutation sites that can change
     *  it, by {@link #syncInCombat()}, which is called from every
     *  site that mutates {@link #activeFights} or
     *  {@link #inboundHitMs}:
     *  <ul>
     *    <li>{@link #handleHit} — after recording inbound
     *        damage and/or seeding/touching a {@link FightEntry}.</li>
     *    <li>{@link #handleTick} — after the 33-tick GC pass
     *        evicts stale entries (combat exit edge).</li>
     *    <li>{@link #endFightFor} — after the conditional
     *        {@link #shouldClear} clear
     *        on kill/death.</li>
     *    <li>{@link #clearFight} — covers the other entry-removal
     *        path used post-fight.</li>
     *    <li>{@link #resetFight} — login/logout bounce reset.</li>
     *  </ul>
     *  Default value {@code false} is the correct login/startup
     *  reading: a fresh plugin start has never seen a combat event
     *  and must not read as in-combat until one fires. */
    @Getter private volatile boolean inCombat;

    /** Wall-clock ms of the last hit dealt or taken in a fight (the hits that reset the rank's timer); 0 before the first. */
    @Getter private volatile long lastHitMs;

    // --- LMS freeze-log detection state ---

    /** RuneLite config group these plugin settings live under. */
    public static final String CONFIG_GROUP = "PvPLeaderboard";

    /** Config key for the "show the plugin-disable ban warning on next
     *  login" marker. Written (value {@code "true"}) when a
     *  {@code plugin_disabled} freeze-log is submitted, so the warning
     *  survives the plugin being toggled off; read + cleared by the
     *  plugin on the next {@code LOGGED_IN}. */
    public static final String LMS_WARN_KEY = "lmsDisablePendingWarning";

    /** Config keys for the "show the freeze-log MMR delta on next
     *  login" marker. A freeze-log is submitted at logout / shutdown, so
     *  there is no live session left to poll the match-history API and
     *  surface the {@code -XX.XX MMR} notification the way a normal loss
     *  does. Instead the submitted opponent id + fight_end_ts are
     *  persisted here (surviving the plugin being toggled off) and read
     *  back on the next {@code LOGGED_IN} to run the identical delta
     *  fetch + {@link RankOverlay#showMmrDelta} display. */
    public static final String LMS_OPP_KEY = "lmsFreezeMmrOpponent";
    public static final String LMS_END_KEY = "lmsFreezeMmrEndTs";

    /** How long an in-progress fight is retained for freeze-log
     *  purposes while the player is in an LMS arena (longer than the
     *  normal 10s idle-GC window). */
    static final long LMS_KEEP_MS = 90_000L;

    /** How recently (ms) the player must have been confirmed inside an
     *  LMS arena for a logout to count as a freeze-log. Game ticks fire
     *  ~every 600ms while logged in, so {@link #lmsSeenMs} is
     *  sub-second-fresh at a genuine mid-arena logout; the window is
     *  padded to absorb a couple of missed ticks. */
    static final long LMS_AREA_MS = 10_000L;

    /** Wall-clock ms of the last game tick on which the local player
     *  was confirmed standing inside an {@link PvpConsts#LMS_AREAS}
     *  rectangle on an LMS world. Cached because at {@code LOGIN_SCREEN}
     *  (and during {@code shutDown}) the local player object is gone. */
    private volatile long lmsSeenMs;

    /** World number captured alongside {@link #lmsSeenMs}. */
    private volatile int lastLmsWorld;

    /** Local player name captured on the last tick it was resolvable,
     *  used as the {@code player_id} for a freeze-log submission when
     *  the live player object is already gone. */
    private volatile String lastSelfName;

    /** In-memory guard so a pending freeze-log MMR replay is scheduled at
     *  most once per login session. Both {@code startUp}'s already-logged-in
     *  branch and the {@code LOGGED_IN} event call
     *  {@link #showLmsMmr()}, and a world hop
     *  re-fires {@code LOGGED_IN}. Reset on {@link #resetFight()}
     *  (logout) so a genuine relog re-attempts when the prior login's
     *  fetch failed and left the persistent marker intact. */
    private volatile boolean mmrReplaying;

    @Inject
    public FightMonitor(
        Client client,
        PvPLeaderboardConfig config,
        ConfigManager configManager,
        ScheduledExecutorService scheduler,
        ResultSender resultSender,
        PvpApi pvpApi,
        IdentitySvc identitySvc,
        ProfileGate profileGate)
    {
        this.client = client;
        this.config = config;
        this.configManager = configManager;
        this.scheduler = scheduler;
        this.resultSender = resultSender;
        this.pvpApi = pvpApi;
        this.identitySvc = identitySvc;
        this.profileGate = profileGate;
    }

    /**
     * Initialize with RankOverlay for MMR change notifications.
     */
    public void init(RankOverlay rankOverlay)
    {
        this.rankOverlay = rankOverlay;
        stopped = false;
    }

    /** Post-fight refreshes still waiting; cancelled when the plugin stops. */
    private final Set<Future<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;

    /** Cancels the post-fight refreshes still waiting; none is scheduled again until {@link #init}. */
    public synchronized void cancelPending()
    {
        stopped = true;
        for (Future<?> f : pending) f.cancel(false);
        pending.clear();
    }

    /** Runs {@code task} in {@code secs} seconds unless the plugin stops first. */
    private synchronized void later(Runnable task, long secs)
    {
        if (stopped) return;
        pending.removeIf(Future::isDone);
        Future<?> f = scheduler.schedule(task, secs, SECONDS);
        if (f != null) pending.add(f);
    }

    /** While the local player is in a RUNNING tournament
     *  (and the config allows it) the auto-switch targets the Tournament
     *  bucket instead of the fight's style, so a tournament game does not
     *  flip the panel to NH. Cleared by the session tracker when the player
     *  leaves the bracket; the next ordinary fight then switches like every
     *  bucket. Wired by the plugin; defaults to "never pinned". */
    @Setter private volatile BooleanSupplier tournamentBucketPin = () -> false;

    /** The bucket the auto-switch should land on: the Tournament bucket while
     *  pinned, else the fight's own bucket (may be {@code null} when unmapped). */
    static RankBucket resolveAutoSwitchTarget(RankBucket fightBucket, boolean isPinned)
    {
        return isPinned ? RankBucket.TOURNAMENT : fightBucket;
    }

    /** Turned on in game at {@code tick}: keeps it and drops every open fight. */
    public void turnedOn(int tick)
    {
        offGame();
        onTick = tick;
        clearPendingDeaths();
        activeFights.clear();
        syncInCombat();
    }

    /** Forgets the turn-on tick, and the login is to settle again. */
    public void offGame()
    {
        onTick = -1;
        early.clear();
        settled = Integer.MAX_VALUE;
    }

    /** The tick the login settles on, three ticks after the first tick back in the game. */
    private int settled = Integer.MAX_VALUE;

    /** {@code f}, or null when it misses a container the game had not sent before the login settled. */
    private FightItems kept(FightItems f)
    {
        return f == null || f.whole || f.tick >= settled ? f : null;
    }

    /** Notes the players of a hit (damage or a zero) that may open no fight: a zero we dealt, or each player targeting
     *  us when we are hit. */
    private void early(Player on, Player self, int type, int amt, boolean mine)
    {
        if (onTick < 0 || !(amt > 0 ? type == HitsplatID.DAMAGE_ME || type == HitsplatID.DAMAGE_OTHER
            : type == HitsplatID.BLOCK_ME || type == HitsplatID.BLOCK_OTHER)) return;
        int t = client.getTickCount();
        if (on != self)
        {
            if (amt == 0 && mine) note(on.getName(), t);
            return;
        }
        for (Player p : players()) if (p != null && p != self && p.getInteracting() == self) note(p.getName(), t);
    }

    /** A hit with {@code name} on tick {@code t}: extends its note when within {@code IDLE_TICKS} of the last, else
     *  starts one within 10 ticks of the turn-on tick. */
    private void note(String name, int t)
    {
        if (name == null) return;
        int[] n = early.get(name);
        if (n != null && t - n[1] <= IDLE_TICKS) n[1] = t;
        else if (t >= onTick && t - onTick <= 10) early.put(name, new int[] {t, t});
        else early.remove(name);
    }

    /** Whether a fight opened with {@code name} on {@code tick} had its first hit within 10 ticks of the turn-on tick. */
    private boolean cold(String name, int tick)
    {
        int[] n = early.remove(name);
        int first = n != null && tick - n[1] <= IDLE_TICKS ? n[0] : tick;
        return onTick >= 0 && first >= onTick && first - onTick <= 10;
    }

    public void resetFight()
    {
        clearPendingDeaths();
        muteTicks = 2;
        activeFights.clear();
        oppMuteUntil.clear();
        shardPresence.clear();
        // Reset the inbound-PvP-damage signal too — a logout/login
        // or game-state bounce should not leave the popup-suppression
        // gate stuck on "in combat" indefinitely.
        inboundHitMs = 0L;
        // Allow the freeze-log MMR replay to re-attempt on the next login
        // (logout clears the in-session guard, not the persistent marker).
        mmrReplaying = false;
        syncInCombat();
    }

    /** The bucket of the last fight this session classified — the
     *  kill-streak box's "current style"; {@code null} until
     *  then. Deliberately not cleared by {@link #resetFight()}: a relog
     *  does not change the style you were last fighting in. */
    private volatile RankBucket lastBucket;

    /** Where the bucket auto-switch would land right now: the Tournament
     *  bucket while pinned, else the last classified fight's bucket, else
     *  {@code null} (no fight yet this session). The kill-streak box reads
     *  this so "which style am I in" has one source of truth. */
    public RankBucket getAutoSwitchTarget()
    {
        return resolveAutoSwitchTarget(lastBucket, tournamentBucketPin.getAsBoolean());
    }

    @Setter private volatile BiConsumer<String, String> streakSink;

    @Setter private volatile Consumer<String> profileRefreshSink;

    /** A rank read right after a fight: the fight's opponent and end (epoch seconds), whether it is your own, and the
     *  new rating system's division ("Adamant 2"). */
    public interface RankSink
    {
        void rank(String opponent, long endSec, boolean mine, String rank);
    }

    @Setter private volatile RankSink rankSink;

    private void rankOf(String opponent, long endSec, boolean mine, String rank)
    {
        RankSink sink = rankSink;
        try
        {
            if (sink != null && rank != null) sink.rank(opponent, endSec, mine, rank);
        }
        catch (RuntimeException e)
        {
        }
    }

    /** The fight's performance stats for the match body, by opponent, result and style (null for none), and its damage
     *  taken and dealt. */
    public interface PerfSink
    {
        Map<String, String> finish(String opponent, String result, String style);

        /** The damage taken so far in the open fight with {@code opponent}; null for none. */
        default Long taken(String opponent)
        {
            return null;
        }

        /** The damage dealt so far in the open fight with {@code opponent}, poison, venom and burn only with
         *  {@code unowned}; null for none. */
        default Long dealt(String opponent, boolean unowned)
        {
            return null;
        }

        /** The items read when the open fight with {@code opponent} began; null for none. */
        default FightItems items(String opponent)
        {
            return null;
        }

        /** The last tick an attack of the local player ({@code ours}) or of {@code opponent} in their open fight,
         *  started before {@code before}, can still land; -1 for none. */
        default int inFlight(String opponent, boolean ours, int before)
        {
            return -1;
        }

        /** Whether a hit of the local player ({@code ours}) or of {@code opponent} in their open fight ended the other
         *  player on {@code tick}. */
        default boolean ended(String opponent, boolean ours, int tick)
        {
            return false;
        }

        /** The local player died, a player killed them, and no fight settled it. */
        default void died()
        {
        }

        /** The local player's special energy (0-1000), read at each GameTick. */
        default void energy(int value)
        {
        }
    }

    @Setter private volatile PerfSink perfSink;
    /** Told each fight's row the post-fight lookup found. */
    @Setter private volatile Consumer<JsonObject> rowSink;

    private static <T> void tell(Consumer<T> sink, T value)
    {
        try
        {
            if (sink != null) sink.accept(value);
        }
        catch (RuntimeException e)
        {
        }
    }

    private Map<String, String> perfOf(String opponent, String result, String style)
    {
        PerfSink sink = perfSink;
        try
        {
            return sink == null ? null : sink.finish(opponent, result, style);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /** The tracker's damage taken in the open fight with {@code opponent}, read before {@link #perfOf} closes it. */
    private Long takenOf(String opponent)
    {
        return figure(opponent, s -> s.taken(opponent));
    }

    /** The tracker's damage dealt in the open fight with {@code opponent}, read before {@link #perfOf} closes it:
     *  poison, venom and burn only when the fight was in neither multi nor the FFA portal. */
    private Long dealtOf(String opponent, FightEntry fe)
    {
        boolean singles = !fe.wasInMulti && !fe.wasInFfa;
        return figure(opponent, s -> s.dealt(opponent, singles));
    }

    /** The fight's start items as the body's object: its own or the tracker's, whichever were read first; read before
     *  {@link #perfOf} closes the tracker's fight. */
    private JsonObject startOf(String opponent, FightEntry fe)
    {
        return json(FightItems.first(kept(fe.itemsStart), kept(figure(opponent, s -> s.items(opponent)))));
    }

    private static JsonObject json(FightItems items)
    {
        return items == null ? null : items.json();
    }

    /** One of the tracker's figures for {@code opponent}'s open fight; null without the tracker or on a fault. */
    private <T> T figure(String opponent, Function<PerfSink, T> read)
    {
        PerfSink sink = perfSink;
        try
        {
            return sink == null ? null : read.apply(sink);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    Consumer<JsonObject> streakResolver(String guessBucket, String guessResult)
    {
        var settled = new AtomicBoolean();
        return row -> {
            BiConsumer<String, String> sink = streakSink;
            if (sink == null || !settled.compareAndSet(false, true)) return;
            String bucket = nonBlank(JsonLenient.optString(row, "bucket", null), guessBucket);
            String result = nonBlank(JsonLenient.optString(row, "result", null), guessResult);
            try
            {
                sink.accept(bucket, result);
            }
            catch (RuntimeException e)
            {
            }
        };
    }

    private static String nonBlank(String value, String fallback)
    {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    /** Recency window (ms) for {@link #isInCombat()}. Matches the GC
     *  threshold inside {@link #handleTick} so the
     *  popup-suppression window is coherent with when stale fights
     *  drop out of {@link #activeFights}. */
    static final long COMBAT_MS = 10_000L;

    /** Pure recency predicate. {@code true} iff {@code activityMs}
     *  sits within {@link #COMBAT_MS} of {@code nowMs}.
     *
     *  <p>Edge cases (pinned in {@code FightMonitorCombatWindowTest}):
     *  <ul>
     *    <li>Exact-boundary elapsed → in combat (inclusive).</li>
     *    <li>Negative elapsed (clock skew, e.g. NTP correction
     *        mid-fight) → in combat. Safer side: at worst we delay
     *        a popup, we never replay one the user already
     *        dismissed.</li>
     *  </ul>
     */
    static boolean isInWindow(long activityMs, long nowMs)
    {
        long elapsed = nowMs - activityMs;
        if (elapsed < 0L) return true;
        return elapsed <= COMBAT_MS;
    }

    /** Recompute {@link #inCombat} from the current values of
     *  {@link #activeFights} and {@link #inboundHitMs}.
     *  Called from every site that mutates either of those (see
     *  {@link #inCombat} field docs for the enumerated list).
     *
     *  <p><b>Decision rule:</b> in combat iff EITHER any non-finalized
     *  entry exists in {@link #activeFights} (regardless of recency — let
     *  the 33-tick GC at {@link #handleTick} decide when to evict),
     *  OR {@link #inboundHitMs} is within
     *  {@link #COMBAT_MS} of now. Both branches are pinned
     *  by {@link FightMonitorCombatWindowTest}.
     *
     *  <p><b>Logging:</b> one DEBUG line per {@code false→true} or
     *  {@code true→false} transition; steady state is silent. */
    void syncInCombat()
    {
        long now = currentTimeMillis();
        int fightCount = 0;
        for (FightEntry fe : activeFights.values())
        {
            if (!fe.finalized) fightCount++;
        }
        long inboundMs = inboundHitMs;
        boolean newValue = isInCombatDecision(inboundMs, fightCount > 0, now);

        if (newValue != inCombat)
        {
            inCombat = newValue;
        }
    }

    /** Pure decision helper: in combat iff EITHER
     *  {@code inboundHitMs} is within
     *  {@link #COMBAT_MS} of {@code nowMs}, OR
     *  {@code inFight} is true. Both signals are independent;
     *  either alone is sufficient.
     *
     *  <p>The active-fight branch deliberately does NOT consult a
     *  recency window: the source of truth for "match is over" is the GC
     *  pass that removes idle entries from {@link #activeFights},
     *  not a parallel 10s recency check that would un-suppress the
     *  popup before the GC actually runs. The inbound-damage branch
     *  still uses the recency window because it has no FightEntry
     *  backing it (no GC to defer to).
     *
     *  <p>Extracted as a static helper so
     *  {@code FightMonitorCombatWindowTest} can pin the two-signal
     *  OR-gate without instantiating FightMonitor. */
    static boolean isInCombatDecision(long inboundHitMs, boolean inFight, long nowMs)
    {
        if (inboundHitMs > 0L
            && isInWindow(inboundHitMs, nowMs)) return true;
        return inFight;
    }

    /**
     * Clear only a specific fight without affecting other ongoing fights.
     * Used when a fight ends but other multi-combat fights continue.
     */
    private void clearFight(String opponentName)
    {
        activeFights.remove(opponentName);
        oppMuteUntil.put(opponentName, 5);
        shardPresence.remove(opponentName);

        // Only reset global state if ALL fights are done
        if (activeFights.isEmpty())
        {
            muteTicks = 2;
        }
        // Recompute the cached in-combat flag — removing a FightEntry
        // can flip the gate to false (singles kill, last multi
        // opponent cleared, GC after fight-finalize).
        syncInCombat();
    }

    public void handleTick(GameTick tick)
    {
        try
        {
            if (settled == Integer.MAX_VALUE) settled = client.getTickCount() + 3;
            energyOf();
            // Handle fight suppression ticks
            if (muteTicks > 0)
            {
                muteTicks--;
            }

            // Per-opponent suppression: one tick less each; gone at zero.
            oppMuteUntil.replaceAll((name, ticks) -> ticks - 1);
            oppMuteUntil.values().removeIf(ticks -> ticks < 1);

            if (pendingDeathTick >= 0 && client.getTickCount() > until())
            {
                resolvePendingDeaths();
            }

            // Refresh the LMS-arena presence cache BEFORE the GC pass so
            // the extended-retention decision below sees the current
            // tick's position (and so a mid-arena logout has a fresh
            // lmsSeenMs to read after the player object is gone).
            updateLms();
            updateAreaFlags();

            // Handle GC (every 33 ticks approx 20s)
            if (++gcTicks >= 33)
            {
                gcTicks = 0;
                long now = currentTimeMillis();
                // While the player is inside an LMS arena, retain
                // in-progress fights far longer (90s) so a freeze-log
                // after the combat timer lapses still has a live
                // FightEntry to submit. Outside LMS the normal 10s
                // idle window is unchanged.
                long idleLimit = isLmsRecent(lmsSeenMs, now) ? LMS_KEEP_MS : 10_000L;
                activeFights.values().removeIf(fe -> !fe.finalized && now - fe.activityMs > idleLimit);
            }

            // Recompute the cached in-combat flag every tick: the
            // inbound-damage recency window expires without an event, and
            // the GC pass above can evict entries. A no-op when the value
            // is unchanged.
            syncInCombat();
        }
        catch (Exception e)
        {
            // log.error("Uncaught exception in FightMonitor.onGameTick", e);
        }
    }

    @Setter private volatile ObjIntConsumer<String> combatSink;

    public static boolean isOwnHitsplat(int hitsplatType, boolean isMine)
    {
        return isMine || hitsplatType == HitsplatID.DAMAGE_ME || hitsplatType == HitsplatID.BLOCK_ME;
    }

    private void reportOwnHit(String playerName)
    {
        ObjIntConsumer<String> sink = combatSink;
        if (sink == null) return;
        try
        {
            sink.accept(playerName, client.getWorld());
        }
        catch (RuntimeException e)
        {
        }
    }

    public void handleHit(HitsplatApplied event)
    {
        try
        {
            if (!(event.getActor() instanceof Player)) return;

            Player hitPlayer = (Player) event.getActor();
            Player localPlayer = client.getLocalPlayer();
            if (localPlayer == null) return;

            Hitsplat hs = event.getHitsplat();
            if (hs == null) return;

            int hitsplatType = hs.getHitsplatType();
            int amt = hs.getAmount();
            boolean isMine = hs.isMine();
            String hitName = hitPlayer.getName();

            if (hitPlayer != localPlayer && hitName != null && isOwnHitsplat(hitsplatType, isMine))
            {
                reportOwnHit(hitName);
            }

            // Only process relevant damage hitsplat types
            if (amt > 0)
            {
                if (!(hitsplatType == HitsplatID.DAMAGE_ME
                    || hitsplatType == HitsplatID.DAMAGE_OTHER
                    || hitsplatType == HitsplatID.POISON
                    || hitsplatType == HitsplatID.VENOM))
                {
                    return;
                }
            }

            early(hitPlayer, localPlayer, hitsplatType, amt, isOwnHitsplat(hitsplatType, isMine));

            // Determine if this should start/continue a fight
            // For inbound damage (on us): any damage from opponent starts the fight
            // For outbound damage (on them): only OUR hitsplats count
            boolean isDamage = (amt > 0) &&
                (hitsplatType == HitsplatID.DAMAGE_ME || hitsplatType == HitsplatID.DAMAGE_OTHER);

            // Check if this is OUR damage - either isMine is true OR hitsplatType is DAMAGE_ME
            // DAMAGE_ME is the red hitsplat type shown specifically for YOUR damage on others
            // We check both because isMine can sometimes be incorrectly false
            boolean isOurDamage = isMine || (hitsplatType == HitsplatID.DAMAGE_ME);

            String opponentName = null;
            boolean startNow = false;

            if (hitPlayer == localPlayer)
            {
                // Hitsplat on us = opponent dealt damage to us (inbound).
                // Mark the inbound-PvP-damage timestamp BEFORE the
                // findAttacker call so the popup-suppression
                // gate engages even when there's no active fight yet
                // (findAttacker only returns existing fight
                // opponents, by design, to prevent NPC/trade/item-use
                // damage from spawning false PvP fights). Any other Player
                // whose getInteracting() is the local player counts as our
                // attacker for combat-state purposes only.
                if (isDamage && hasAttacker(localPlayer))
                {
                    inboundHitMs = currentTimeMillis();
                }
                opponentName = findAttacker(localPlayer);
                startNow = opponentName != null && isDamage;
            }
            else
            {
                // Hitsplat on another player (outbound)
                if (hitName == null) return;

                // If this is OUR damage (DAMAGE_ME type), this player is definitely our opponent
                // Don't rely on getInteracting() which can be unreliable in chaotic multi-combat
                if (isOurDamage && isDamage)
                {
                    opponentName = hitName;
                    startNow = true;
                }
                else
                {
                    // For non-damage hitsplats or other players' damage, use targeting checks.
                    // All three are read, and the casts stay: a non-player target throws
                    // here and skips the rest of this hitsplat, as it always has.
                    boolean isActiveOpponent = activeFights.containsKey(hitName);
                    boolean isTarget = (Player) localPlayer.getInteracting() == hitPlayer;
                    boolean targetsUs = (Player) hitPlayer.getInteracting() == localPlayer;

                    if (isActiveOpponent || isTarget || targetsUs)
                    {
                        opponentName = hitName;
                    }
                }
            }

            // Handle fight start/continuation
            boolean validOpp = (opponentName != null && isOpponent(opponentName));
            if (startNow && validOpp)
            {
                int tickNow = client.getTickCount();

                if (opponentName.equals(localPlayer.getName())) return;
                if (muteTicks > 0) return;
                if (oppMuteUntil.containsKey(opponentName)) return;

                // Check if THIS opponent's fight is stale (no activity for 16+ ticks)
                // If stale, remove only this opponent's fight entry so a fresh one is created
                FightEntry existingFight = activeFights.get(opponentName);
                if (existingFight != null && hitPlayer != localPlayer && existingFight.isStale(tickNow, IDLE_TICKS))
                {
                    activeFights.remove(opponentName);
                }

                touchFight(opponentName);
            }

            // Add the damage to per-fight tracking in FightEntry
            if (opponentName != null && amt > 0)
            {
                FightEntry fe = activeFights.get(opponentName);
                if (fe != null)
                {
                    int currentTick = client.getTickCount();
                    fe.mark(false, insideFfaPortal, insideBounty);
                    lastHitMs = currentTimeMillis();

                    // Update combat timestamps for "hide rank out of combat" feature
                    if (rankOverlay != null)
                    {
                        rankOverlay.updateSelfCombatTime();
                    }

                    if (hitPlayer == localPlayer)
                    {
                        // Damage received from opponent
                        fe.addReceived(amt, currentTick);
                    }
                    else if (isOurDamage)
                    {
                        // Count damage dealt if it's OUR damage (isMine=true OR type=DAMAGE_ME)
                        fe.addDealt(amt, currentTick);
                    }
                }
            }

            // Recompute the cached in-combat flag — this hitsplat
            // path is the primary "false→true" transition source
            // (inbound damage seeds {@link #inboundHitMs};
            // outbound damage seeds {@link #activeFights}).
            syncInCombat();
        }
        catch (Exception e)
        {
            // log.debug("Uncaught exception in FightMonitor.onHitsplatApplied", e);
        }
    }

    public void handleDeath(ActorDeath event)
    {
        try
        {
            if (!(event.getActor() instanceof Player)) return;
            Player player = (Player) event.getActor();
            Player localPlayer = client.getLocalPlayer();

            int eventTick = client.getTickCount();
            if (pendingDeathTick >= 0 && eventTick > until())
            {
                resolvePendingDeaths();
            }

            if (player == localPlayer)
            {
                if (!localDied)
                {
                    localDied = true;
                    localTick = eventTick;
                    deathKiller = killer(localPlayer, Collections.emptySet());
                    otherKiller = killer(localPlayer, deadOpponents.keySet());
                    if (pendingDeathTick < 0) pendingDeathTick = eventTick;
                    String k = deathKiller, o = otherKiller;
                    if (k == null) pvm(localPlayer);
                    else
                    {
                        localEnd = FightItems.read(client, eventTick);
                        localTile = selfPoint();
                        tiles(activeFights.get(k), findPlayer(p -> k.equals(p.getName())));
                        if (o != null && !o.equals(k)) tiles(activeFights.get(o), findPlayer(p -> o.equals(p.getName())));
                    }
                }
            }
            else
            {
                String name = player.getName();
                if (name != null)
                {
                    FightEntry fe = activeFights.get(name);
                    if (fe != null && !fe.finalized && fe.damageDealt.get() > 0
                        && deadOpponents.putIfAbsent(name, eventTick) == null)
                    {
                        if (pendingDeathTick < 0) pendingDeathTick = eventTick;
                        tiles(fe, player);
                        fe.deathTile = tileOf(player);
                    }
                }
            }
        }
        catch (Exception e)
        {
        }
    }

    /** Sends one socket frame ({@code cmd}, {@code data}); null sends nothing. */
    @Setter private volatile BiPredicate<String, JsonObject> socket;

    /** One {@code pvm/death} frame with the world, {@code me}'s tile ({@link #tileOf}) and the NPC's name
     *  ({@link #npcName}) when there is one; nothing without a tile. */
    void pvm(Player me)
    {
        WorldPoint p = tileOf(me);
        BiPredicate<String, JsonObject> s = socket;
        if (p == null || s == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("world", client.getWorld());
        d.addProperty("x", p.getX());
        d.addProperty("y", p.getY());
        d.addProperty("plane", p.getPlane());
        String npc = npcName(me);
        if (npc != null) d.addProperty("npc", npc);
        s.test("pvm/death", d);
    }

    /** Of the NPCs targeting {@code me} with a name, the nearest's; else the name of the NPC {@code me} targets; else
     *  {@code null}. */
    private String npcName(Player me)
    {
        LocalPoint at = me.getLocalLocation();
        WorldView wv = client.getTopLevelWorldView();
        Iterable<? extends NPC> npcs = wv == null || at == null ? null : wv.npcs();
        String best = null;
        int near = Integer.MAX_VALUE;
        if (npcs != null) for (NPC n : npcs)
        {
            LocalPoint l = n.getLocalLocation();
            String name = n.getInteracting() == me && l != null ? name(n) : null;
            if (name != null && l.distanceTo(at) < near)
            {
                best = name;
                near = l.distanceTo(at);
            }
        }
        Actor t = me.getInteracting();
        return best != null ? best : t instanceof NPC ? name((NPC) t) : null;
    }

    /** {@code n}'s name without tags or non-breaking spaces, trimmed, at most 64 characters; {@code null} when none is
     *  left or one is unreadable. */
    private static String name(NPC n)
    {
        String s = n.getName() == null ? "" : Text.removeTags(n.getName()).replace('\u00A0', ' ').trim();
        if (s.isEmpty() || s.chars().anyMatch(c -> c < 32 || c == '<' || c == '>')) return null;
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    /** Keeps the local player's tile, {@code opp}'s and the items (the fight's end) on {@code fe}, read now, once per
     *  fight. */
    private void tiles(FightEntry fe, Player opp)
    {
        if (fe == null || fe.myTile != null || fe.oppTile != null) return;
        if (fe.itemsEnd == null) fe.itemsEnd = FightItems.read(client, client.getTickCount());
        fe.myTile = selfPoint();
        fe.oppTile = tileOf(opp);
    }

    /** The last tick the open deaths wait for: the first death's, or the last an attack started before it, of a player
     *  who died on it, can still land. */
    private int until()
    {
        int w = pendingDeathTick;
        for (String o : activeFights.keySet())
        {
            if (localDied && localTick == pendingDeathTick) w = Math.max(w, flight(o, true));
            if (Objects.equals(deadOpponents.get(o), pendingDeathTick)) w = Math.max(w, flight(o, false));
        }
        return w;
    }

    private int flight(String o, boolean ours)
    {
        Integer t = figure(o, s -> s.inFlight(o, ours, pendingDeathTick));
        return t == null ? -1 : t;
    }

    private boolean ended(String o, boolean ours, int tick)
    {
        return Boolean.TRUE.equals(figure(o, s -> s.ended(o, ours, tick)));
    }

    /** Settles the open deaths: a death on another tick than the local one is a tie only when the hit of the player who
     *  died first ended the other; a tie on two ticks carries the local end items and tile and the opponent's death
     *  tile. */
    private void resolvePendingDeaths()
    {
        boolean died = localDied;
        int lt = localTick;
        String killer = deathKiller, other = otherKiller;
        FightItems end = localEnd;
        WorldPoint mine = localTile, gone = gonePoint;
        Map<String, Integer> opponents = new LinkedHashMap<>(deadOpponents);
        clearPendingDeaths();

        Set<String> tied = new HashSet<>();
        for (Map.Entry<String, Integer> d : opponents.entrySet())
        {
            String opponent = d.getKey();
            int t = d.getValue();
            if (died && (t == lt || (t > lt ? ended(opponent, true, t) : ended(opponent, false, lt))))
            {
                tied.add(opponent);
                FightEntry fe = activeFights.get(opponent);
                if (fe != null && t != lt)
                {
                    fe.itemsEnd = end;
                    fe.myTile = mine;
                    fe.oppTile = fe.deathTile;
                }
                endFightFor(opponent, "tie", null);
            }
            else if (!died || t < lt) endFightFor(opponent, "win", null);
        }

        if (died)
        {
            Integer kt = killer == null ? null : opponents.get(killer);
            String k = kt != null && kt < lt && !tied.contains(killer) ? other : killer;
            boolean lost = k != null && !tied.contains(k) && endFightFor(k, "loss", null);
            if (!lost && tied.isEmpty() && killer != null) diedOf();
            resetFight();
        }

        // The match opponent left the scene and no death ended the fight on that tick.
        String opp = gone == null ? null : forfeitOpp();
        if (opp == null) return;
        Player me = client.getLocalPlayer();
        WorldPoint at = me == null ? null : me.getWorldLocation();
        if (at != null && at.distanceTo(gone) <= NEAR) endFightFor(opp, "win", "opponent_left");
        else done();
    }

    private void clearPendingDeaths()
    {
        pendingDeathTick = -1;
        deadOpponents.clear();
        localDied = false;
        deathKiller = otherKiller = null;
        localEnd = null;
        localTile = gonePoint = null;
    }

    // ------------------------------------------------------------------
    // Tournament forfeits
    // ------------------------------------------------------------------

    /** The open tournament match; {@code null} when there is none. */
    @Setter private volatile Supplier<MatchSeries> tourneyMatch = () -> null;

    /** The series whose match has its result: no forfeit is sent for it. */
    private volatile String doneSeries;

    /** Where the match opponent was when they left the scene; settled with the tick's deaths on the next tick. */
    private WorldPoint gonePoint;

    /** The most tiles between the player and the opponent's last tile for the opponent's disappearance to be their leave. */
    static final int NEAR = 10;

    /** The fight with the open match's opponent (any name they are logged in with) while the match has no result;
     *  {@code null} when there is none. A fight opens on the player's own damage, so it has always traded damage. */
    private String forfeitOpp()
    {
        MatchSeries s = tourneyMatch.get();
        if (s == null || s.seriesId.equals(doneSeries)) return null;
        for (String name : activeFights.keySet())
        {
            if (listed(s, name)) return name;
        }
        return null;
    }

    /** Whether {@code name} is one of the match opponent's names. */
    private static boolean listed(MatchSeries s, String name)
    {
        String key = NameUtils.canonicalKey(name);
        return s.outlineNames().stream().anyMatch(n -> key.equals(NameUtils.canonicalKey(n)));
    }

    /** True while the open match has no result, lists {@code name} as its opponent and the player is on a PvP Arena
     *  world: the Performance tracker keeps that fight whole. */
    public boolean holds(String name)
    {
        MatchSeries s = tourneyMatch.get();
        return name != null && s != null && !s.seriesId.equals(doneSeries)
            && KitRouter.ARENA_WORLDS.contains(client.getWorld()) && listed(s, name);
    }

    /** Marks the open match as having its result. */
    private void done()
    {
        MatchSeries s = tourneyMatch.get();
        if (s != null) doneSeries = s.seriesId;
    }

    /** The match opponent leaving the scene while the player is logged in; settled on the next tick. */
    public void handleDespawn(Player p)
    {
        String opp = forfeitOpp();
        if (opp == null || !opp.equals(p.getName()) || client.getGameState() != GameState.LOGGED_IN) return;
        gonePoint = p.getWorldLocation();
        if (pendingDeathTick < 0) pendingDeathTick = client.getTickCount();
    }

    /** A dialogue option clicked; the confirmed leave (the chat menu's prompt read at the click) during the open
     *  match's fight is a forfeit loss. */
    public void handleOption(MenuOptionClicked e)
    {
        if (e.getMenuAction() != MenuAction.WIDGET_CONTINUE) return;
        var w = e.getWidget();
        String text = w == null ? null : w.getText();
        String opp = forfeitOpp();
        if (opp == null || gonePoint != null) return;
        var menu = client.getWidget(InterfaceID.Chatmenu.OPTIONS);
        var title = menu == null ? null : menu.getChild(0);
        if (title != null && LeaveOption.matches(e.getParam1(), text, title.getText())) endFightFor(opp, "loss", "left");
    }

    /** A logout, lost connection or client exit during the match's fight: its forfeit loss from the cached values;
     *  {@code null} when there is none. */
    public CompletableFuture<Boolean> handleQuit()
    {
        String opp = forfeitOpp();
        if (opp == null) return null;
        FightEntry fe = activeFights.get(opp);
        done();
        fe.finalized = true;
        Long taken = takenOf(opp), dealt = dealtOf(opp, fe);
        JsonObject start = startOf(opp, fe);
        Map<String, String> stats = perfOf(opp, "loss", tournamentBucketPin.getAsBoolean() ? "tournament" : null);
        return finalizeLms(opp, client.getWorld(), fe, null, stats, taken, dealt, start);
    }

    /** Hands the tracker the local player's special energy; a tracker fault never stops the tick. */
    private void energyOf()
    {
        PerfSink sink = perfSink;
        try
        {
            if (sink != null) sink.energy(client.getVarpValue(VarPlayerID.SA_ENERGY));
        }
        catch (RuntimeException e)
        {
        }
    }

    /** Tells the tracker the local player died and no fight settled it. */
    private void diedOf()
    {
        PerfSink sink = perfSink;
        try
        {
            if (sink != null) sink.died();
        }
        catch (RuntimeException e)
        {
        }
    }

    /** Ends the fight with {@code opponentName} with {@code result}; false when there is no open fight with them. */
    private boolean endFightFor(String opponentName, String result, String forfeit)
    {
        FightEntry fe = activeFights.get(opponentName);
        if (fe == null || fe.finalized) return false;

        if (opponentName.equals(forfeitOpp())) done();
        fe.finalized = true;
        finalizeFight(opponentName, result, fe, forfeit);
        clearFight(opponentName);  // Use targeted clear instead of resetFight

        // Release the popup-suppression gate the moment the match is
        // submitted, instead of waiting up to {@link #COMBAT_MS}
        // for the lingering {@link #inboundHitMs} from the
        // just-finished fight to age out. Stays
        // engaged while any other {@code activeFights} entry remains
        // OR a fresh player attacker is interacting-with the local player.
        Player local = client.getLocalPlayer();
        if (shouldClear(!activeFights.isEmpty(), local != null && hasAttacker(local)))
        {
            inboundHitMs = 0L;
        }
        // Final recompute after all the kill-path mutations.
        syncInCombat();
        return true;
    }

    /** Pure decision helper: should {@link #inboundHitMs}
     *  be cleared after {@link #endFightFor} finalizes a fight?
     *
     *  <p>Clear iff BOTH:
     *  <ul>
     *    <li>{@code othersActive} is {@code false} — no
     *        multi-opponent FightEntry still in
     *        {@link #activeFights}. In multi the gate must stay
     *        engaged until ALL multi-opponents are cleared.</li>
     *    <li>{@code beingHit} is {@code false} — no Player
     *        on the scene whose {@code getInteracting()} is the local
     *        player (the singles-with-fresh-attacker flicker case).</li>
     *  </ul>
     *
     *  <p>Extracted as a static helper so
     *  {@code FightMonitorCombatWindowTest} can pin the truth table
     *  without instantiating FightMonitor. */
    static boolean shouldClear(boolean othersActive,
                                                           boolean beingHit)
    {
        return !othersActive && !beingHit;
    }

    @Getter private volatile boolean insideFfaPortal;

    static boolean isInFfa(WorldPoint wp)
    {
        return wp != null && PvpConsts.isFfaArea(wp.getX(), wp.getY());
    }

    private volatile boolean insideBounty;

    static boolean isInBounty(WorldPoint wp)
    {
        return wp != null && PvpConsts.isBountyArea(wp.getX(), wp.getY());
    }

    /** The local player's world tile ({@link #tileOf}). */
    private WorldPoint selfPoint()
    {
        return tileOf(client.getLocalPlayer());
    }

    /** {@code p}'s world tile ({@link WorldPoint#fromLocalInstance}: the template tile in an instance), or {@code null}
     *  without a player or location. */
    private WorldPoint tileOf(Player p)
    {
        LocalPoint lpnt = p == null ? null : p.getLocalLocation();
        return lpnt == null ? null : WorldPoint.fromLocalInstance(client, lpnt);
    }

    /** Refresh the FFA portal and Bounty Hunter flags from one read of the
     *  player's tile; anything thrown reads as outside both. */
    private void updateAreaFlags()
    {
        boolean ffaPortal = false;
        boolean bountyHunter = false;
        try
        {
            WorldPoint wp = selfPoint();
            ffaPortal = isInFfa(wp);
            bountyHunter = isInBounty(wp);
        }
        catch (Exception ignore)
        {
            // Defensive: presence tracking must never break the tick loop.
        }
        insideFfaPortal = ffaPortal;
        insideBounty = bountyHunter;
    }

    // ------------------------------------------------------------------
    // LMS freeze-log detection
    // ------------------------------------------------------------------

    /** Pure recency predicate for LMS-arena presence — mirrors
     *  {@link #isInWindow}. A never-set ({@code <= 0})
     *  timestamp reads as "not in area". Negative elapsed (clock skew)
     *  reads as in-area (safer side). */
    static boolean isLmsRecent(long lmsSeenMs, long nowMs)
    {
        if (lmsSeenMs <= 0L) return false;
        long elapsed = nowMs - lmsSeenMs;
        if (elapsed < 0L) return true;
        return elapsed <= LMS_AREA_MS;
    }

    /** Pure freeze-log gate: submit a freeze-log iff the player is on
     *  an LMS world, was inside an LMS arena recently, and an eligible
     *  in-progress fight exists. Extracted static so the truth table is
     *  unit-testable without the injected-client graph (mirrors
     *  {@link #isInCombatDecision} / {@link #shouldClear}). */
    static boolean shouldFreeze(boolean lmsWorld,
                                         boolean inLmsLately,
                                         boolean hasEligible)
    {
        return lmsWorld && inLmsLately && hasEligible;
    }

    /** Normalise the caller-supplied reason to one of the two known
     *  wire values. Anything other than {@code "plugin_disabled"}
     *  (including null / blank) collapses to {@code "logout"}. */
    static String cleanReason(String reason)
    {
        return "plugin_disabled".equals(reason) ? "plugin_disabled" : "logout";
    }

    /** Refresh the cached LMS-arena presence + self name from the live
     *  client. No-op unless the player is on an LMS world, inside an
     *  instanced region, and physically within an {@link
     *  PvpConsts#LMS_AREAS} rectangle (template coords via
     *  {@link WorldPoint#fromLocalInstance}). */
    private void updateLms()
    {
        try
        {
            Player lp = client.getLocalPlayer();
            if (lp == null) return;
            String name = lp.getName();
            if (name != null && !name.trim().isEmpty())
            {
                lastSelfName = name;
            }
            int world = client.getWorld();
            if (!PvpConsts.isLmsWorld(world)) return;
            WorldView wv = client.getTopLevelWorldView();
            if (wv == null || !wv.isInstance()) return;
            WorldPoint wp = selfPoint();
            if (wp != null && PvpConsts.isInLmsArea(wp.getX(), wp.getY()))
            {
                lmsSeenMs = currentTimeMillis();
                lastLmsWorld = world;
            }
        }
        catch (Exception ignore)
        {
            // Defensive: presence tracking must never break the tick loop.
        }
    }

    /** Pick the opponent for a freeze-log loss: the most-recently-active
     *  non-finalized fight that exchanged damage and is still within the
     *  extended LMS retention window. Returns null when none qualifies. */
    private String findLmsOpp(long nowMs)
    {
        String best = null;
        long bestActivity = -1L;
        for (Map.Entry<String, FightEntry> e : activeFights.entrySet())
        {
            FightEntry fe = e.getValue();
            if (fe.finalized) continue;
            boolean damageTraded = fe.damageDealt.get() > 0 || fe.damageReceived.get() > 0;
            if (!damageTraded) continue;
            if (nowMs - fe.activityMs > LMS_KEEP_MS) continue;
            if (fe.activityMs > bestActivity)
            {
                bestActivity = fe.activityMs;
                best = e.getKey();
            }
        }
        return best;
    }

    /**
     * Detect and submit an LMS freeze-log. Called from the plugin's
     * {@code LOGIN_SCREEN} (reason {@code "logout"}) and {@code shutDown}
     * (reason {@code "plugin_disabled"}) paths <b>before</b>
     * {@link #resetFight}. When an eligible in-progress fight is
     * found in an LMS arena, it is finalized as a {@code loss} carrying
     * the {@code lms_freeze_logout} flag.
     * For {@code plugin_disabled} it additionally persists a
     * pending-warning marker so the ban warning shows on next login.
     *
     * <p>Double-submit safe: the chosen fight's {@code finalized} flag
     * is set before submission, so a second call (e.g. LOGIN_SCREEN then
     * shutDown) is a no-op.
     *
     * <p>When no freeze-log applies, a {@code logout} sends the open
     * tournament match's forfeit instead ({@link #handleQuit}).
     *
     * @param reason {@code "logout"} or {@code "plugin_disabled"}
     * @return the submission future when a freeze-log was submitted, or
     *         {@code null} when nothing qualified.
     */
    public CompletableFuture<Boolean> handleFreeze(String reason)
    {
        try
        {
            long now = currentTimeMillis();
            boolean lmsWorld = PvpConsts.isLmsWorld(lastLmsWorld);
            boolean inArea = isLmsRecent(lmsSeenMs, now);
            String oppName = (lmsWorld && inArea) ? findLmsOpp(now) : null;
            if (!shouldFreeze(lmsWorld, inArea, oppName != null))
            {
                return "plugin_disabled".equals(reason) ? null : handleQuit();
            }
            FightEntry fe = activeFights.get(oppName);
            if (fe == null || fe.finalized) return null;
            // Guard against double-submit across LOGIN_SCREEN + shutDown.
            fe.finalized = true;

            String normReason = cleanReason(reason);
            CompletableFuture<Boolean> future =
                finalizeLms(oppName, lastLmsWorld, fe, normReason, null, takenOf(oppName), dealtOf(oppName, fe),
                    startOf(oppName, fe));
            if ("plugin_disabled".equals(normReason))
            {
                markWarning();
            }
            return future;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /** Persist the "show ban warning on next login" marker. Written to
     *  RuneLite config so it survives the plugin being toggled off. */
    private void markWarning()
    {
        try
        {
            configManager.setConfiguration(CONFIG_GROUP, LMS_WARN_KEY, "true");
        }
        catch (Exception e)
        {
        }
    }

    /** Persist the "show the freeze-log MMR delta on next login"
     *  marker (opponent id + the fight_end_ts the loss was submitted
     *  with). Written to RuneLite config so it survives the plugin being
     *  toggled off / the client restarting. */
    private void markLmsMmr(String opponentName, long endTs)
    {
        try
        {
            configManager.setConfiguration(CONFIG_GROUP, LMS_OPP_KEY, opponentName);
            configManager.setConfiguration(CONFIG_GROUP, LMS_END_KEY, String.valueOf(endTs));
        }
        catch (Exception e)
        {
        }
    }

    /** Clear the pending freeze-log MMR marker (both keys). */
    private void clearLmsMmr()
    {
        try
        {
            configManager.unsetConfiguration(CONFIG_GROUP, LMS_OPP_KEY);
            configManager.unsetConfiguration(CONFIG_GROUP, LMS_END_KEY);
        }
        catch (Exception e)
        {
        }
    }

    /**
     * Surface the MMR loss from a prior-session freeze-log the
     * next time the player logs in. If the pending marker is present the
     * <em>same</em> match-history delta fetch the normal post-fight path
     * uses is scheduled — so the player sees the identical {@code -XX.XX
     * MMR} overlay a real loss produces, just triggered on login instead
     * of at fight end. No marker → complete no-op.
     *
     * <p>The fetch is deferred a few seconds so client identity (account
     * SHA) and the local player name resolve after login before the API
     * call. The marker is cleared only after the delta is displayed (the
     * onDisplayed hook), so a bad-connection login where the fetch never
     * lands leaves it intact to retry on the next login.
     */
    public void showLmsMmr()
    {
        try
        {
            String opponent = configManager.getConfiguration(CONFIG_GROUP, LMS_OPP_KEY);
            String endTsStr = configManager.getConfiguration(CONFIG_GROUP, LMS_END_KEY);
            if (opponent == null || opponent.trim().isEmpty()
                || endTsStr == null || endTsStr.trim().isEmpty())
            {
                return;
            }

            long endTs;
            try
            {
                endTs = Long.parseLong(endTsStr.trim());
            }
            catch (NumberFormatException nfe)
            {
                // Corrupt marker — drop it so it can't wedge future logins.
                clearLmsMmr();
                return;
            }

            // In-session guard: startUp's logged-in branch AND the
            // LOGGED_IN event both call this, and a world hop re-fires
            // LOGGED_IN — schedule the replay at most once per login. The
            // guard is reset on logout (resetFight), so a genuine
            // relog re-attempts if the prior login's fetch failed.
            if (mmrReplaying)
            {
                return;
            }
            mmrReplaying = true;

            String selfName = lastSelfName != null ? lastSelfName : getLocalName();
            later(
                () -> fetchDelta(selfName, opponent, false, 0, endTs, this::clearLmsMmr, null), 5L);
        }
        catch (Exception e)
        {
        }
    }

    /** The fight's match payload with the tracker's damage {@code taken} and {@code dealt} (FightMonitor's own count
     *  without it); the caller adds the client id and any flags. */
    private static MatchResult.MatchResultBuilder matchOf(String self, String opponent, String result, int world, FightEntry fe,
        Long taken, Long dealt, long endTs, String startBook, String endSpellbook)
    {
        return MatchResult.builder()
            .playerId(self)
            .opponentId(opponent)
            .result(result)
            .world(world)
            .fightStartTs(fe.startTs)
            .fightEndTs(endTs)
            .fightStartSpellbook(startBook)
            .fightEndSpellbook(endSpellbook)
            .wasInMulti(fe.wasInMulti)
            .coldStart(fe.cold)
            .damageToOpponent(dealt != null ? dealt : fe.damageDealt.get())
            .damageFromOpponent(taken);
    }

    /** Build + submit the freeze-log loss using cached values (the live
     *  player object is already gone at logout / shutdown). Spellbook is
     *  best-effort from the fight's start value. A {@code null} reason is a
     *  tournament forfeit's logout instead, with the fight's {@code stats}.
     *  {@code taken} / {@code dealt}: the tracker's damage taken and dealt, read before the stats; {@code start} the
     *  start items, the only items sent. */
    private CompletableFuture<Boolean> finalizeLms(String opponentName,
                                                              int world,
                                                              FightEntry fe,
                                                              String reason,
                                                              Map<String, String> stats,
                                                              Long taken,
                                                              Long dealt,
                                                              JsonObject start)
    {
        String selfName = lastSelfName;
        if (selfName == null)
        {
            selfName = getLocalName();
        }
        long endTs = currentTimeMillis() / 1000;
        String sb = getBookName(fe.startBook);
        var b = matchOf(selfName, opponentName, "loss", world, fe, taken, dealt, endTs, sb, sb)
            .clientUniqueId(identitySvc.getClientUniqueId())
            .itemsStart(start);
        MatchResult match = (reason == null ? b.tournamentForfeit("logout").perf(stats) : b.lmsFreezeLogout(true).lmsFreezeReason(reason)).build();
        // Persist the pending-MMR marker BEFORE the fire-and-forget submit:
        // the player is logging out / disabling the plugin, so this session
        // can't poll for the resulting delta. On the next login we replay
        // the normal post-fight fetch keyed on this opponent + fight_end_ts.
        markLmsMmr(opponentName, endTs);
        return resultSender.submitResult(match);
    }

    /**
     * Submit the finished fight and, once the server has answered (or the
     * submit failed), fetch its rating change. The match is built on the
     * client thread; the client id is read and the submit made on the
     * scheduler, so the fetch always follows the server's acknowledgement.
     */
    private void finalizeFight(String opponentName, String result, FightEntry entry, String forfeit)
    {
        int endSb = client.getVarbitValue(VarbitID.SPELLBOOK);
        int world = client.getWorld();
        long endTs = currentTimeMillis() / 1000;
        String selfName = getLocalName();
        entry.mark(false, insideFfaPortal, insideBounty);
        boolean ffaPortal = entry.wasInFfa;
        String startBook = getBookName(entry.startBook);
        String endSpellbook = getBookName(endSb);
        // Determine the bucket this fight will be classified as
        RankBucket fb = determineBucket(world, entry.wasInMulti, startBook, endSpellbook, entry.wasInBounty);
        String fightBucket = RankBucket.key(fb);
        String style = tournamentBucketPin.getAsBoolean() ? "tournament" : fightBucket;
        Long taken = takenOf(opponentName), dealt = dealtOf(opponentName, entry);
        JsonObject start = startOf(opponentName, entry);
        boolean won = "win".equals(result);
        MatchResult.MatchResultBuilder match = matchOf(selfName, opponentName, result, world, entry, taken, dealt, endTs, startBook,
            endSpellbook)
            .ffaPortal(ffaPortal)
            .bountyHunter(entry.wasInBounty)
            .deathTile(won ? entry.oppTile : entry.myTile)
            .killerTile(won ? entry.myTile : entry.oppTile)
            .itemsStart(start)
            .itemsEnd(json(kept(forfeit == null ? entry.itemsEnd : FightItems.read(client, client.getTickCount()))))
            .perf(perfOf(opponentName, result, style))
            .tournamentForfeit(forfeit);

        lastBucket = fb;
        Consumer<JsonObject> streakOutcome = streakResolver(style, result);

        // Show the bucket label on the rating pop-up when the fight's bucket is
        // not the one the leaderboard shows; with auto-switch on, switch to it.
        RankBucket currentBucket = config.rankBucket();
        // A running tournament pins the target to the Tournament bucket.
        boolean isPinned = tournamentBucketPin.getAsBoolean();
        RankBucket target = resolveAutoSwitchTarget(fb, isPinned);
        boolean bucketInMmr = currentBucket != target;
        String apiBucket;
        if (config.autoSwitchBucket())
        {
            if (bucketInMmr)
            {
                // Defer config write off the game thread — setConfiguration triggers
                // config change listeners, panel rebuilds, and disk I/O synchronously
                scheduler.execute(() -> configManager.setConfiguration(CONFIG_GROUP, "rankBucket", target.name()));
            }
            else
            {
            }
            // Use fight bucket for API refresh when auto-switch is enabled;
            // a pinned tournament game is rated in the tournament bucket.
            apiBucket = isPinned ? "tournament" : fightBucket;
        }
        else
        {
            apiBucket = RankBucket.key(config.rankBucket());
        }

        Runnable postFight = () -> fetchLater(selfName, opponentName, bucketInMmr, endTs, ffaPortal, streakOutcome);
        CompletableFuture.supplyAsync(() -> {
            try
            {
                return resultSender.submitResult(match.clientUniqueId(identitySvc.getClientUniqueId()).build());
            }
            catch (Exception e)
            {
                return CompletableFuture.completedFuture(false);
            }
        }, scheduler).thenCompose(f -> f).thenAccept(success -> {
            if (Boolean.TRUE.equals(success))
            {
                scheduleLobbyGateRefresh();
            }
            postFight.run();
        }).exceptionally(ex -> {
            postFight.run();
            return null;
        });

        // Tier refreshes for overlay (don't depend on match being processed)
        refreshTiers(opponentName, apiBucket, endTs, style);
    }

    private void fetchLater(String selfName, String opponent, boolean bucketInMmr, long endTs,
                                        boolean ffaPortal, Consumer<JsonObject> streakOutcome)
    {
        boolean wanted = config.showMmrChangeNotification() || (streakSink != null
            && WinStreakOverlay.isShown(config.showKillStreakBox(), config.killStreakBoxInFfaPortal(), ffaPortal));
        if (!wanted || selfName == null)
        {
            settleStreak(streakOutcome, null);
            return;
        }
        later(() -> fetchDelta(selfName, opponent, bucketInMmr, 0, endTs, null, streakOutcome), 3L);
    }

    private static void settleStreak(Consumer<JsonObject> streakOutcome, JsonObject row)
    {
        if (streakOutcome != null) streakOutcome.accept(row);
    }

    /** Re-fetch the local player's cumulative_stats for the lobby
     *  match-count gate after a successful match submit, after a delay
     *  so /user includes the new fight. */
    private void scheduleLobbyGateRefresh()
    {
        later(() -> {
            try
            {
                if (profileGate.isLoggedIn())
                {
                    profileGate.refresh();
                }
            }
            catch (Exception e)
            {
            }
        }, 5L);
    }

    /**
     * Refresh tier/rank display for self and opponent.
     * Runs 5s after fight end — independent of match submission.
     * After each read, the new rating system's division of the fight's style in that profile goes to the rank sink
     * with the fight's opponent and end.
     */
    private void refreshTiers(String opponentName, String displayBucket, long endSec, String style) {
        later(() -> {
            try {
                String selfName = getLocalName();

                if (selfName != null) {
                    retryTier(selfName, displayBucket, 3,
                        () -> rankOf(opponentName, endSec, true, pvpApi.peekV3Rank(selfName, style)));
                }
                retryTier(opponentName, displayBucket, 3,
                    () -> rankOf(opponentName, endSec, false, pvpApi.peekV3Rank(opponentName, style)));
            } catch (Exception e) {
            }
        }, 5L);
    }

    /** Find this fight's row in the player's match history (the same opponent,
     *  within 10 s of the submitted end) and pop its {@code v3_change}. The row
     *  goes to {@code onRow} (the streak hook) first; {@code onDisplayed} runs
     *  after the pop-up. Not found, or a row that cannot be read: retry in 5 s,
     *  at most twice, then settle {@code onRow} with no row. */
    void fetchDelta(String selfName, String opponentName, boolean withBucket, int attempt,
                                       long submitEndTs, Runnable onDisplayed, Consumer<JsonObject> onRow) {
        Runnable retry = () -> {
            if (attempt < 2) {
                later(() -> fetchDelta(selfName, opponentName, withBucket, attempt + 1,
                    submitEndTs, onDisplayed, onRow), 5L);
            } else {
                settleStreak(onRow, null);
            }
        };

        // Use account SHA for accurate match history across name changes; fall
        // back to the name. 15 rows for multi-kills, bypassing the cache.
        String selfAcctSha = pvpApi.getSelfSha();
        pvpApi.getMatches(selfAcctSha, selfName, null, 15, true).thenAccept(response -> {
            JsonArray matches = JsonLenient.optArray(response, "matches");

            // Log first few matches for diagnostics
            for (int i = 0; i < Math.min(matches.size(), 5); i++) {
                if (!matches.get(i).isJsonObject()) continue;
                JsonObject m = matches.get(i).getAsJsonObject();
                JsonElement o = val(m, "opponent_id");
                JsonElement w = val(m, "when");
                String mOpp = o == null ? "?" : o.getAsString();
                long mWhen = w == null ? 0 : w.getAsLong();
            }

            for (JsonElement element : matches) {
                if (!element.isJsonObject()) continue;
                JsonObject match = element.getAsJsonObject();
                JsonElement opp = val(match, "opponent_id");
                if (opp == null || !opp.getAsString().equalsIgnoreCase(opponentName)) continue;
                JsonElement when = val(match, "when");
                long matchWhen = when == null ? 0 : when.getAsLong();
                long timeDiff = Math.abs(matchWhen - submitEndTs);
                if (timeDiff > 10) {
                    continue;
                }
                settleStreak(onRow, match);
                tell(rowSink, match);

                JsonElement delta = val(match, "v3_change");
                if (delta == null) {
                    return;
                }
                double mmrDelta = delta.getAsDouble();
                JsonElement bucket = val(match, "bucket");
                String matchBucket = bucket == null ? "nh" : bucket.getAsString();
                String bucketLabel = withBucket ? getBucketDisplayName(matchBucket) : null;
                boolean portalCapped = PortalCap.isCapped(match);

                if (rankOverlay != null) {
                    if (portalCapped) {
                        rankOverlay.showCapped(bucketLabel);
                    } else {
                        rankOverlay.showMmrDelta(mmrDelta, bucketLabel);
                    }
                }
                // Delta surfaced — let the caller finalize. The freeze-log login
                // replay uses this to clear its persistent marker ONLY after a
                // successful display.
                if (onDisplayed != null) {
                    onDisplayed.run();
                }
                return;
            }
            retry.run();
        }).exceptionally(ex -> {
            retry.run();
            return null;
        });
    }

    /** The value at {@code key}; {@code null} when absent or JSON null. No other
     *  leniency: a strict {@code getAsX} on the result still throws as before. */
    private static JsonElement val(JsonObject o, String key)
    {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e;
    }

    /** The local player's own profile was just refreshed: tell the sink. */
    private void reportOwn(String playerName)
    {
        Consumer<String> sink = profileRefreshSink;
        if (sink == null || playerName == null) return;
        String self = getLocalName();
        if (self == null || !NameUtils.canonicalKey(self).equals(NameUtils.canonicalKey(playerName))) return;
        try
        {
            sink.accept(playerName);
        }
        catch (RuntimeException e)
        {
        }
    }

    private void retryTier(String playerName, String bucket, int retriesLeft, Runnable onRefreshed) {
        Runnable retry = () -> {
            if (retriesLeft > 0) {
                later(() -> retryTier(playerName, bucket, retriesLeft - 1, onRefreshed), 2L);
            } else {
            }
        };
        pvpApi.getTierFromProfile(playerName, bucket).thenAccept(tier -> {
            if (tier == null) {
                retry.run();
                return;
            }
            if (rankOverlay != null) {
                rankOverlay.setApiRank(playerName, tier);
            }
            onRefreshed.run();
            reportOwn(playerName);
        }).exceptionally(ex -> {
            retry.run();
            return null;
        });
    }

    private void touchFight(String opponentName)
    {
        if (opponentName == null || opponentName.isEmpty()) return;
        long ts = currentTimeMillis() / 1000;
        int sb = client.getVarbitValue(VarbitID.SPELLBOOK);
        // Only tracks if WE enter multi, not if the opponent does.
        boolean selfInMulti = client.getVarbitValue(VarbitID.MULTIWAY_INDICATOR) == 1;
        boolean selfInFfa = insideFfaPortal;
        boolean selfInBounty = insideBounty;
        int currentTick = client.getTickCount();
        activeFights.compute(opponentName, (k, v) -> {
            if (v == null)
            {
                v = new FightEntry(ts, sb, selfInMulti, currentTick);
                v.cold = cold(k, currentTick);
                v.itemsStart = FightItems.read(client, currentTick);
            }
            else
            {
                // Update activity timestamps
                v.activityMs = currentTimeMillis();
                v.activityTick = currentTick;
            }
            v.mark(selfInMulti, selfInFfa, selfInBounty);
            return v;
        });

        if (!shardPresence.contains(opponentName))
        {
            pvpApi.getShardRank(opponentName, "overall", false).whenComplete((rank, ex) -> shardPresence.add(opponentName));
        }
    }

    // --- Helpers ---

    /**
     * Resolve who attacked us when we receive inbound damage.
     *
     * CRITICAL: This method should ONLY return existing fight opponents.
     * We do NOT start new fights from inbound damage because:
     * - getInteracting() returns true for non-combat actions (trading, item use, following)
     * - We cannot distinguish player damage from NPC damage by hitsplat alone
     * - If someone attacks us first, THEY will track the fight from their side
     *
     * New fights are ONLY started via outbound damage (when we attack someone).
     * This ensures we only track fights where we actually participated in combat.
     *
     * @param localPlayer The local player who received damage
     * @return The name of an existing fight opponent, or null if none found
     */
    private String findAttacker(Player localPlayer)
    {
        // Only return players we already have an active fight with
        for (Player other : players()) {
            if (other == null || other == localPlayer) continue;

            String otherName = other.getName();
            if (otherName != null && activeFights.containsKey(otherName)) {
                return otherName;
            }
        }
        return null;
    }

    /** The killer at the local death, leaving out {@code skip}: the most damage to the local player, else the player
     *  attacking them, else the latest fight. */
    private String killer(Player me, Set<String> skip)
    {
        String k = findKillerByDamage(skip);
        if (k == null) k = findKiller(me);
        return k == null || skip.contains(k) ? recentOpp(skip) : k;
    }

    private String recentOpp(Set<String> skip)
    {
        long best = -1L; String bestName = null;
        for (Map.Entry<String, FightEntry> e : activeFights.entrySet())
        {
            long la = e.getValue().activityMs;
            if (la > best && !skip.contains(e.getKey())) { best = la; bestName = e.getKey(); }
        }
        return bestName;
    }

    /** The opponent who dealt the most damage to us (at least 1), leaving out {@code skip}, or null. */
    private String findKillerByDamage(Set<String> skip)
    {
        String killer = null;
        long bestDmg = 0L;
        for (Map.Entry<String, FightEntry> e : activeFights.entrySet())
        {
            if (skip.contains(e.getKey())) continue;
            long dmgReceived = e.getValue().damageReceived.get();
            if (dmgReceived > bestDmg)
            {
                bestDmg = dmgReceived;
                killer = e.getKey();
            }
        }
        return killer;
    }

    /** The first player in the scene {@code test} accepts; {@code null} when none does. */
    private Player findPlayer(Predicate<Player> test)
    {
        for (Player p : players())
        {
            if (test.test(p)) return p;
        }
        return null;
    }

    /** The top-level world view's players, in the order the client's deprecated {@code getPlayers()} gave them. */
    private Iterable<? extends Player> players()
    {
        WorldView wv = client.getTopLevelWorldView();
        return wv == null ? Collections.<Player>emptyList() : wv.players();
    }

    private String findKiller(Player localPlayer)
    {
        Player killer = findPlayer(p -> p != localPlayer && p.getInteracting() == localPlayer);
        return killer == null ? null : killer.getName();
    }

    /** True the moment any other Player is found whose
     *  {@code getInteracting()} is the local player. Used by the
     *  inbound-damage path of {@link #handleHit} and by
     *  {@link #endFightFor}. */
    private boolean hasAttacker(Player localPlayer)
    {
        return findPlayer(p -> p != null && p != localPlayer && p.getInteracting() == localPlayer) != null;
    }

    private boolean isOpponent(String name)
    {
        return name != null && !"Unknown".equals(name) && findPlayer(p -> name.equals(p.getName())) != null;
    }

    private String getLocalName()
    {
        try
        {
            Player localPlayer = client.getLocalPlayer();
            return localPlayer == null ? null : localPlayer.getName();
        }
        catch (Exception e)
        {
            return null;
        }
    }

    static String getBookName(int spellbook)
    {
        switch (spellbook) {
            case 0: return "Standard";
            case 1: return "Ancient";
            case 2: return "Lunar";
            case 3: return "Arceuus";
            default: return "Unknown";
        }
    }

    private static boolean isLunar(String spellbook)
    {
        return spellbook != null && "Lunar".equals(spellbook.trim());
    }

    /** This fight's bucket: DMM world, then the
     *  Bounty Hunter area (Veng), then multi, then Veng when either spellbook
     *  is Lunar, else NH. */
    private RankBucket determineBucket(int world, boolean wasInMulti, String startBook, String endSpellbook,
                                       boolean wasInBounty)
    {
        // 1. DMM check - uses cached DMM worlds from PvpApi
        if (pvpApi.isDmmWorld(world)) return RankBucket.DMM;
        if (wasInBounty) return RankBucket.VENG;
        if (wasInMulti) return RankBucket.MULTI;
        return isLunar(startBook) || isLunar(endSpellbook) ? RankBucket.VENG : RankBucket.NH;
    }

    /**
     * Get the display name for a bucket (capitalized for UI): the leaderboard's
     * own label for a known bucket key, else the key in capitals.
     */
    private String getBucketDisplayName(String bucket)
    {
        if (bucket == null) return "NH";
        for (RankBucket b : RankBucket.values())
        {
            if (RankBucket.key(b).equals(bucket.toLowerCase())) return b.toString();
        }
        return bucket.toUpperCase();
    }

    // Package-private (not private) so same-package unit tests can seed
    // an in-progress fight for the freeze-log path without replaying the
    // full hitsplat pipeline.
    static class FightEntry {
        final long startTs;
        final int startBook;
        volatile boolean wasInMulti;  // Mutable: set true if LOCAL player ever enters multi during this fight
        volatile boolean wasInFfa;
        volatile boolean wasInBounty;
        volatile long activityMs;
        volatile int activityTick;  // Track per-opponent combat activity in game ticks
        volatile boolean finalized;
        /** The fight's first hit came within 10 ticks of the turn-on tick. */
        volatile boolean cold;
        /** The local player's and the opponent's tiles read at the fight's death, and the opponent's at their own death;
         *  null before it or when not read. */
        volatile WorldPoint myTile, oppTile, deathTile;
        /** The items read when the fight opened and at its death; null when not read. */
        volatile FightItems itemsStart, itemsEnd;

        // Per-fight damage tracking for multi-combat accuracy
        final AtomicLong damageDealt = new AtomicLong();    // Damage we dealt TO this opponent
        final AtomicLong damageReceived = new AtomicLong(); // Damage we received FROM this opponent

        FightEntry(long ts, int sb, boolean multi, int currentTick) {
            startTs = ts;
            startBook = sb;
            wasInMulti = multi;
            activityMs = currentTimeMillis();
            activityTick = currentTick;
        }

        /** Sets each area flag that is true; a flag is never cleared (once
         *  multi / in the portal / in the Bounty Hunter area, always so). */
        void mark(boolean multi, boolean ffaPortal, boolean bountyHunter) {
            if (multi) wasInMulti = true;
            if (ffaPortal) wasInFfa = true;
            if (bountyHunter) wasInBounty = true;
        }

        void addDealt(long amount, int currentTick) {
            damageDealt.addAndGet(amount);
            activityMs = currentTimeMillis();
            activityTick = currentTick;
        }

        void addReceived(long amount, int currentTick) {
            damageReceived.addAndGet(amount);
            activityMs = currentTimeMillis();
            activityTick = currentTick;
        }

        boolean isStale(int currentTick, int timeout) {
            return (currentTick - activityTick) > timeout;
        }
    }
}
