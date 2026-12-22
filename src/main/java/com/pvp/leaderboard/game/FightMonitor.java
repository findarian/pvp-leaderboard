package com.pvp.leaderboard.game;

import lombok.*;
import com.pvp.leaderboard.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javax.inject.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import static java.lang.System.*;
import static java.lang.Math.*;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FightMonitor {
    private final Client client;

    // Tracks multiple simultaneous fights (per-opponent) - damage is now tracked per-FightEntry
    private final ConcurrentHashMap<String, FightEntry> activeFights = new ConcurrentHashMap<>();

    // Tick counters
    private int muteTicks;
    private final ConcurrentHashMap<String, Integer> oppMuteUntil = new ConcurrentHashMap<>();

    private static final int IDLE_TICKS = 16;
    private int gcTicks;

    /** Death events settled together: from the first one's tick until no attack of a player who died on it can still
     *  land ({@link #until}); each opponent's death tick; the local death's tick and killers. */
    private int pendingDeathTick = -1, localTick;
    private final Map<String, Integer> deadOpponents = new LinkedHashMap<>();
    private boolean localDied;
    private String deathKiller, otherKiller, deathStyle;

    /** Wall-clock timestamp (ms) of the most recent inbound damage
     *  hitsplat where the attacker is identifiable as another Player
     *  (not an NPC, not a self-deal). Updated on every qualifying
     *  hit in {@link #handleHit}; used by
     *  {@link #syncInCombat()} for the "passively-attacked, not yet
     *  retaliated" case — {@link #activeFights} is only populated by
     *  OUTBOUND damage (see findAttacker's intentional
     *  null-on-no-existing-fight contract), so without this separate
     *  signal a player being attacked first reads as out-of-combat for
     *  the ~600ms–4s window before they retaliate. */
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

    /** Wall-clock ms of the last hit dealt or taken in a fight; 0 before the first. */
    @Getter private volatile long lastHitMs;

    // --- LMS: a fight in an arena is kept open longer ---

    /** RuneLite config group these plugin settings live under. */
    public static final String CONFIG_GROUP = "PvPLeaderboard";

    /** How long an in-progress fight is retained while the player is in an
     *  LMS arena (longer than the normal 10s idle-GC window). */
    static final long LMS_KEEP_MS = 90_000L;

    /** How recently (ms) the player must have been confirmed inside an
     *  LMS arena for the longer retention to apply. Game ticks fire
     *  ~every 600ms while logged in; the window is padded to absorb a
     *  couple of missed ticks. */
    static final long LMS_AREA_MS = 10_000L;

    /** Wall-clock ms of the last game tick on which the local player
     *  was confirmed standing inside an {@link PvpConsts#LMS_AREAS}
     *  rectangle on an LMS world. */
    private volatile long lmsSeenMs;

    /** Turned on in game: drops every open fight. */
    public void turnedOn() {
        clearPendingDeaths();
        activeFights.clear();
        syncInCombat();
    }

    public void resetFight() {
        clearPendingDeaths();
        muteTicks = 2;
        activeFights.clear();
        oppMuteUntil.clear();
        // Reset the inbound-PvP-damage signal too — a logout/login
        // or game-state bounce should not leave the in-combat flag
        // stuck on indefinitely.
        inboundHitMs = 0L;
        syncInCombat();
    }

    /** The Performance tracker's side of each fight: its end, by opponent, result and style (null for none), and the
     *  figures the death settling reads. */
    public interface PerfSink {
        Map<String, String> finish(String opponent, String result, String style);

        /** The last tick an attack of the local player ({@code ours}) or of {@code opponent} in their open fight,
         *  started before {@code before}, can still land; -1 for none. */
        default int inFlight(String opponent, boolean ours, int before) {
            return -1;
        }

        /** Whether a hit of the local player ({@code ours}) or of {@code opponent} in their open fight ended the other
         *  player on {@code tick}. */
        default boolean ended(String opponent, boolean ours, int tick) {
            return false;
        }

        /** The local player died, a player killed them, and no fight settled it. */
        default void died() {
        }

        /** {@link #died()}, in {@code style}. */
        default void died(String style) {
            died();
        }

        /** The local player's special energy (0-1000), read at each GameTick. */
        default void energy(int value) {
        }
    }

    @Setter private volatile PerfSink perfSink;

    private Map<String, String> perfOf(String opponent, String result, String style) {
        PerfSink sink = perfSink;
        try {
            return sink == null ? null : sink.finish(opponent, result, style);
        }
        catch (RuntimeException e) {
            return null;
        }
    }

    /** One of the tracker's figures for {@code opponent}'s open fight; null without the tracker or on a fault. */
    private <T> T figure(String opponent, Function<PerfSink, T> read) {
        PerfSink sink = perfSink;
        try {
            return sink == null ? null : read.apply(sink);
        }
        catch (RuntimeException e) {
            return null;
        }
    }

    /** Recency window (ms) for {@link #isInCombat()}. Matches the GC
     *  threshold inside {@link #handleTick} so the in-combat window is
     *  coherent with when stale fights drop out of {@link #activeFights}. */
    static final long COMBAT_MS = 10_000L;

    /** Pure recency predicate. {@code true} iff {@code activityMs}
     *  sits within {@link #COMBAT_MS} of {@code nowMs}.
     *
     *  <p>Edge cases (pinned in {@code FightMonitorCombatWindowTest}):
     *  <ul>
     *    <li>Exact-boundary elapsed → in combat (inclusive).</li>
     *    <li>Negative elapsed (clock skew, e.g. NTP correction
     *        mid-fight) → in combat (the safer side).</li>
     *  </ul>
     */
    static boolean isInWindow(long activityMs, long nowMs) {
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
    void syncInCombat() {
        long now = currentTimeMillis();
        int fightCount = 0;
        for (var fe : activeFights.values()) {
            if (!fe.finalized) fightCount++;
        }
        long inboundMs = inboundHitMs;
        boolean newValue = isInCombatDecision(inboundMs, fightCount > 0, now);

        if (newValue != inCombat) {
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
     *  not a parallel 10s recency check that would read out of combat
     *  before the GC actually runs. The inbound-damage branch
     *  still uses the recency window because it has no FightEntry
     *  backing it (no GC to defer to).
     *
     *  <p>Extracted as a static helper so
     *  {@code FightMonitorCombatWindowTest} can pin the two-signal
     *  OR-gate without instantiating FightMonitor. */
    static boolean isInCombatDecision(long inboundHitMs, boolean inFight, long nowMs) {
        if (inboundHitMs > 0L
            && isInWindow(inboundHitMs, nowMs)) return true;
        return inFight;
    }

    /**
     * Clear only a specific fight without affecting other ongoing fights.
     * Used when a fight ends but other multi-combat fights continue.
     */
    private void clearFight(String opponentName) {
        activeFights.remove(opponentName);
        oppMuteUntil.put(opponentName, 5);

        // Only reset global state if ALL fights are done
        if (activeFights.isEmpty())
            muteTicks = 2;
        // Recompute the cached in-combat flag — removing a FightEntry
        // can flip the gate to false (singles kill, last multi
        // opponent cleared, GC after fight-finalize).
        syncInCombat();
    }

    public void handleTick(GameTick tick) {
        try {
            energyOf();
            // Handle fight suppression ticks
            if (muteTicks > 0)
                muteTicks--;

            // Per-opponent suppression: one tick less each; gone at zero.
            oppMuteUntil.replaceAll((name, ticks) -> ticks - 1);
            oppMuteUntil.values().removeIf(ticks -> ticks < 1);

            if (pendingDeathTick >= 0 && client.getTickCount() > until())
                resolvePendingDeaths();

            // Refresh the LMS-arena presence cache BEFORE the GC pass so
            // the extended-retention decision below sees the current
            // tick's position.
            updateLms();
            updateAreaFlags();

            // Handle GC (every 33 ticks approx 20s)
            if (++gcTicks >= 33) {
                gcTicks = 0;
                long now = currentTimeMillis();
                // While the player is inside an LMS arena, retain
                // in-progress fights far longer (90s). Outside LMS the
                // normal 10s idle window is unchanged.
                long idleLimit = isLmsRecent(lmsSeenMs, now) ? LMS_KEEP_MS : 10_000L;
                activeFights.values().removeIf(fe -> !fe.finalized && now - fe.activityMs > idleLimit);
            }

            // Recompute the cached in-combat flag every tick: the
            // inbound-damage recency window expires without an event, and
            // the GC pass above can evict entries. A no-op when the value
            // is unchanged.
            syncInCombat();
        }
        catch (Exception e) {
            // log.error("Uncaught exception in FightMonitor.onGameTick", e);
        }
    }

    public static boolean isOwnHitsplat(int hitsplatType, boolean isMine) {
        return isMine || hitsplatType == HitsplatID.DAMAGE_ME || hitsplatType == HitsplatID.BLOCK_ME;
    }

    public void handleHit(HitsplatApplied event) {
        try {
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

            // Only process relevant damage hitsplat types
            if (amt > 0) {
                if (!(hitsplatType == HitsplatID.DAMAGE_ME
                    || hitsplatType == HitsplatID.DAMAGE_OTHER
                    || hitsplatType == HitsplatID.POISON
                    || hitsplatType == HitsplatID.VENOM))
                        return;
            }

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

            if (hitPlayer == localPlayer) {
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
                    inboundHitMs = currentTimeMillis();
                opponentName = findAttacker(localPlayer);
                startNow = opponentName != null && isDamage;
            }
            else {
                // Hitsplat on another player (outbound)
                if (hitName == null) return;

                // If this is OUR damage (DAMAGE_ME type), this player is definitely our opponent
                // Don't rely on getInteracting() which can be unreliable in chaotic multi-combat
                if (isOurDamage && isDamage) {
                    opponentName = hitName;
                    startNow = true;
                }
                else {
                    // For non-damage hitsplats or other players' damage, use targeting checks.
                    // All three are read, and the casts stay: a non-player target throws
                    // here and skips the rest of this hitsplat, as it always has.
                    boolean isActiveOpponent = activeFights.containsKey(hitName);
                    boolean isTarget = (Player) localPlayer.getInteracting() == hitPlayer;
                    boolean targetsUs = (Player) hitPlayer.getInteracting() == localPlayer;

                    if (isActiveOpponent || isTarget || targetsUs)
                        opponentName = hitName;
                }
            }

            // Handle fight start/continuation
            boolean validOpp = (opponentName != null && isOpponent(opponentName));
            if (startNow && validOpp) {
                int tickNow = client.getTickCount();

                if (opponentName.equals(localPlayer.getName())) return;
                if (muteTicks > 0) return;
                if (oppMuteUntil.containsKey(opponentName)) return;

                // Check if THIS opponent's fight is stale (no activity for 16+ ticks)
                // If stale, remove only this opponent's fight entry so a fresh one is created
                var existingFight = activeFights.get(opponentName);
                if (existingFight != null && hitPlayer != localPlayer && existingFight.isStale(tickNow, IDLE_TICKS))
                    activeFights.remove(opponentName);

                touchFight(opponentName);
            }

            // Add the damage to per-fight tracking in FightEntry
            if (opponentName != null && amt > 0) {
                var fe = activeFights.get(opponentName);
                if (fe != null) {
                    int currentTick = client.getTickCount();
                    fe.mark(false, insideBounty);
                    lastHitMs = currentTimeMillis();

                    if (hitPlayer == localPlayer) {
                        // Damage received from opponent
                        fe.addReceived(amt, currentTick);
                    }
                    else if (isOurDamage) {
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
        catch (Exception e) {
            // log.debug("Uncaught exception in FightMonitor.onHitsplatApplied", e);
        }
    }

    public void handleDeath(ActorDeath event) {
        try {
            if (!(event.getActor() instanceof Player)) return;
            Player player = (Player) event.getActor();
            Player localPlayer = client.getLocalPlayer();

            int eventTick = client.getTickCount();
            if (pendingDeathTick >= 0 && eventTick > until())
                resolvePendingDeaths();

            if (player == localPlayer) {
                if (!localDied) {
                    localDied = true;
                    localTick = eventTick;
                    deathKiller = killer(localPlayer, Collections.emptySet());
                    otherKiller = killer(localPlayer, deadOpponents.keySet());
                    String book = getBookName(client.getVarbitValue(VarbitID.SPELLBOOK));
                    deathStyle = styleOf(client.getWorld(), client.getVarbitValue(VarbitID.MULTIWAY_INDICATOR) == 1, book, book,
                        insideBounty);
                    if (pendingDeathTick < 0) pendingDeathTick = eventTick;
                }
            }
            else {
                String name = player.getName();
                if (name != null) {
                    var fe = activeFights.get(name);
                    if (fe != null && !fe.finalized && fe.damageDealt.get() > 0
                        && deadOpponents.putIfAbsent(name, eventTick) == null) {
                        if (pendingDeathTick < 0) pendingDeathTick = eventTick;
                    }
                }
            }
        }
        catch (Exception e) {
        }
    }

    /** The last tick the open deaths wait for: the first death's, or the last an attack started before it, of a player
     *  who died on it, can still land. */
    private int until() {
        int w = pendingDeathTick;
        for (String o : activeFights.keySet()) {
            if (localDied && localTick == pendingDeathTick) w = max(w, flight(o, true));
            if (Objects.equals(deadOpponents.get(o), pendingDeathTick)) w = max(w, flight(o, false));
        }
        return w;
    }

    private int flight(String o, boolean ours) {
        Integer t = figure(o, s -> s.inFlight(o, ours, pendingDeathTick));
        return t == null ? -1 : t;
    }

    private boolean ended(String o, boolean ours, int tick) {
        return Boolean.TRUE.equals(figure(o, s -> s.ended(o, ours, tick)));
    }

    /** Settles the open deaths: a death on another tick than the local one is a tie only when the hit of the player who
     *  died first ended the other. */
    private void resolvePendingDeaths() {
        boolean died = localDied;
        int lt = localTick;
        String killer = deathKiller, other = otherKiller, style = deathStyle;
        Map<String, Integer> opponents = new LinkedHashMap<>(deadOpponents);
        clearPendingDeaths();

        Set<String> tied = new HashSet<>();
        for (var d : opponents.entrySet()) {
            String opponent = d.getKey();
            int t = d.getValue();
            if (died && (t == lt || (t > lt ? ended(opponent, true, t) : ended(opponent, false, lt)))) {
                tied.add(opponent);
                endFightFor(opponent, "tie");
            }
            else if (!died || t < lt) endFightFor(opponent, "win");
        }

        if (died) {
            Integer kt = killer == null ? null : opponents.get(killer);
            String k = kt != null && kt < lt && !tied.contains(killer) ? other : killer;
            boolean lost = k != null && !tied.contains(k) && endFightFor(k, "loss");
            if (!lost && tied.isEmpty() && killer != null) diedOf(style);
            resetFight();
        }
    }

    private void clearPendingDeaths() {
        pendingDeathTick = -1;
        deadOpponents.clear();
        localDied = false;
        deathKiller = otherKiller = deathStyle = null;
    }

    /** Hands the tracker the local player's special energy; a tracker fault never stops the tick. */
    private void energyOf() {
        PerfSink sink = perfSink;
        try {
            if (sink != null) sink.energy(client.getVarpValue(VarPlayerID.SA_ENERGY));
        }
        catch (RuntimeException e) {
        }
    }

    /** Tells the tracker the local player died in {@code style} and no fight settled it. */
    private void diedOf(String style) {
        PerfSink sink = perfSink;
        try {
            if (sink != null) sink.died(style);
        }
        catch (RuntimeException e) {
        }
    }

    /** Ends the fight with {@code opponentName} with {@code result}; false when there is no open fight with them. */
    private boolean endFightFor(String opponentName, String result) {
        var fe = activeFights.get(opponentName);
        if (fe == null || fe.finalized) return false;

        fe.finalized = true;
        finalizeFight(opponentName, result, fe);
        clearFight(opponentName);  // Use targeted clear instead of resetFight

        // Clear the inbound signal the moment the fight
        // ends, instead of waiting up to {@link #COMBAT_MS}
        // for the lingering {@link #inboundHitMs} from the
        // just-finished fight to age out. Stays
        // engaged while any other {@code activeFights} entry remains
        // OR a fresh player attacker is interacting-with the local player.
        Player local = client.getLocalPlayer();
        if (shouldClear(!activeFights.isEmpty(), local != null && hasAttacker(local)))
            inboundHitMs = 0L;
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
                                                           boolean beingHit) {
        return !othersActive && !beingHit;
    }

    /** Inside the Clan Wars FFA portal, as of the last tick. */
    @Getter private volatile boolean insideFfaPortal;
    private volatile boolean insideBounty;

    static boolean isInFfa(WorldPoint wp) {
        return wp != null && wp.getX() >= 3263 && wp.getX() <= 3391 && wp.getY() >= 4735 && wp.getY() <= 4864;
    }

    static boolean isInBounty(WorldPoint wp) {
        return wp != null && PvpConsts.isBountyArea(wp.getX(), wp.getY());
    }

    /** The local player's world tile ({@link #tileOf}). */
    private WorldPoint selfPoint() {
        return tileOf(client.getLocalPlayer());
    }

    /** {@code p}'s world tile ({@link WorldPoint#fromLocalInstance}: the template tile in an instance), or {@code null}
     *  without a player or location. */
    private WorldPoint tileOf(Player p) {
        var lpnt = p == null ? null : p.getLocalLocation();
        return lpnt == null ? null : WorldPoint.fromLocalInstance(client, lpnt);
    }

    /** Refresh the FFA portal and Bounty Hunter flags from one read of the player's tile; anything thrown reads as
     *  outside. */
    private void updateAreaFlags() {
        boolean ffaPortal = false, bountyHunter = false;
        try {
            var wp = selfPoint();
            ffaPortal = isInFfa(wp);
            bountyHunter = isInBounty(wp);
        }
        catch (Exception ignore) {
            // Defensive: presence tracking must never break the tick loop.
        }
        insideFfaPortal = ffaPortal;
        insideBounty = bountyHunter;
    }

    // ------------------------------------------------------------------
    // LMS arenas
    // ------------------------------------------------------------------

    /** Pure recency predicate for LMS-arena presence — mirrors
     *  {@link #isInWindow}. A never-set ({@code <= 0})
     *  timestamp reads as "not in area". Negative elapsed (clock skew)
     *  reads as in-area (safer side). */
    static boolean isLmsRecent(long lmsSeenMs, long nowMs) {
        if (lmsSeenMs <= 0L) return false;
        long elapsed = nowMs - lmsSeenMs;
        if (elapsed < 0L) return true;
        return elapsed <= LMS_AREA_MS;
    }

    /** Refresh the cached LMS-arena presence from the live client. No-op unless the player is on an LMS world, inside an
     *  instanced region, and physically within an {@link
     *  PvpConsts#LMS_AREAS} rectangle (template coords via
     *  {@link WorldPoint#fromLocalInstance}). */
    private void updateLms() {
        try {
            Player lp = client.getLocalPlayer();
            if (lp == null) return;
            int world = client.getWorld();
            if (!PvpConsts.isLmsWorld(world)) return;
            var wv = client.getTopLevelWorldView();
            if (wv == null || !wv.isInstance()) return;
            var wp = selfPoint();
            if (wp != null && PvpConsts.isInLmsArea(wp.getX(), wp.getY())) {
                lmsSeenMs = currentTimeMillis();
            }
        }
        catch (Exception ignore) {
            // Defensive: presence tracking must never break the tick loop.
        }
    }

    /** Ends the fight with {@code opponentName}: its area flags, its style and the Performance tracker's record of it. */
    private void finalizeFight(String opponentName, String result, FightEntry entry) {
        int endSb = client.getVarbitValue(VarbitID.SPELLBOOK);
        int world = client.getWorld();
        entry.mark(false, insideBounty);
        String startBook = getBookName(entry.startBook);
        String endSpellbook = getBookName(endSb);
        String style = styleOf(world, entry.wasInMulti, startBook, endSpellbook, entry.wasInBounty);
        perfOf(opponentName, result, style);
    }

    private void touchFight(String opponentName) {
        if (opponentName == null || opponentName.isEmpty()) return;
        long ts = currentTimeMillis() / 1000;
        int sb = client.getVarbitValue(VarbitID.SPELLBOOK);
        // Only tracks if WE enter multi, not if the opponent does.
        boolean selfInMulti = client.getVarbitValue(VarbitID.MULTIWAY_INDICATOR) == 1;
        boolean selfInBounty = insideBounty;
        int currentTick = client.getTickCount();
        activeFights.compute(opponentName, (k, v) -> {
            if (v == null) {
                v = new FightEntry(ts, sb, selfInMulti, currentTick);
            }
            else {
                // Update activity timestamps
                v.activityMs = currentTimeMillis();
                v.activityTick = currentTick;
            }
            v.mark(selfInMulti, selfInBounty);
            return v;
        });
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
    private String findAttacker(Player localPlayer) {
        // Only return players we already have an active fight with
        for (var other : players()) {
            if (other == null || other == localPlayer) continue;

            String otherName = other.getName();
            if (otherName != null && activeFights.containsKey(otherName))
                return otherName;
        }
        return null;
    }

    /** The killer at the local death, leaving out {@code skip}: the most damage to the local player, else the player
     *  attacking them, else the latest fight. */
    private String killer(Player me, Set<String> skip) {
        String k = findKillerByDamage(skip);
        if (k == null) k = findKiller(me);
        return k == null || skip.contains(k) ? recentOpp(skip) : k;
    }

    private String recentOpp(Set<String> skip) {
        long best = -1L; String bestName = null;
        for (var e : activeFights.entrySet()) {
            long la = e.getValue().activityMs;
            if (la > best && !skip.contains(e.getKey())) { best = la; bestName = e.getKey(); }
        }
        return bestName;
    }

    /** The opponent who dealt the most damage to us (at least 1), leaving out {@code skip}, or null. */
    private String findKillerByDamage(Set<String> skip) {
        String killer = null;
        long bestDmg = 0L;
        for (var e : activeFights.entrySet()) {
            if (skip.contains(e.getKey())) continue;
            long dmgReceived = e.getValue().damageReceived.get();
            if (dmgReceived > bestDmg) {
                bestDmg = dmgReceived;
                killer = e.getKey();
            }
        }
        return killer;
    }

    /** The first player in the scene {@code test} accepts; {@code null} when none does. */
    private Player findPlayer(Predicate<Player> test) {
        for (var p : players()) {
            if (test.test(p)) return p;
        }
        return null;
    }

    /** The top-level world view's players, in the order the client's deprecated {@code getPlayers()} gave them. */
    private Iterable<? extends Player> players() {
        var wv = client.getTopLevelWorldView();
        return wv == null ? Collections.<Player>emptyList() : wv.players();
    }

    private String findKiller(Player localPlayer) {
        Player killer = findPlayer(p -> p != localPlayer && p.getInteracting() == localPlayer);
        return killer == null ? null : killer.getName();
    }

    /** True the moment any other Player is found whose
     *  {@code getInteracting()} is the local player. Used by the
     *  inbound-damage path of {@link #handleHit} and by
     *  {@link #endFightFor}. */
    private boolean hasAttacker(Player localPlayer) {
        return findPlayer(p -> p != null && p != localPlayer && p.getInteracting() == localPlayer) != null;
    }

    private boolean isOpponent(String name) {
        return name != null && !"Unknown".equals(name) && findPlayer(p -> name.equals(p.getName())) != null;
    }

    static String getBookName(int spellbook) {
        switch (spellbook) {
            case 0: return "Standard";
            case 1: return "Ancient";
            case 2: return "Lunar";
            case 3: return "Arceuus";
            default: return "Unknown";
        }
    }

    private static boolean isLunar(String spellbook) {
        return spellbook != null && "Lunar".equals(spellbook.trim());
    }

    /** This fight's style: the Deadman world (DMM), then the Bounty Hunter area (Veng), then multi, then Veng when
     *  either spellbook is Lunar, else NH. */
    static String styleOf(int world, boolean wasInMulti, String startBook, String endSpellbook, boolean wasInBounty) {
        if (world == PvpConsts.DMM_WORLD) return "dmm";
        if (wasInBounty) return "veng";
        if (wasInMulti) return "multi";
        return isLunar(startBook) || isLunar(endSpellbook) ? "veng" : "nh";
    }

    // Package-private (not private) so same-package unit tests can seed
    // an in-progress fight without replaying the full hitsplat pipeline.
    static class FightEntry {
        final long startTs;
        final int startBook;
        volatile boolean wasInMulti;  // Mutable: set true if LOCAL player ever enters multi during this fight
        volatile boolean wasInBounty;
        volatile long activityMs;
        volatile int activityTick;  // Track per-opponent combat activity in game ticks
        volatile boolean finalized;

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
         *  multi / in the Bounty Hunter area, always so). */
        void mark(boolean multi, boolean bountyHunter) {
            if (multi) wasInMulti = true;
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
