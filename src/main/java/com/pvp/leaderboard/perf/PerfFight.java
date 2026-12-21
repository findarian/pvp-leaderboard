/*
 * Copyright (c) 2021, Matsyir <https://github.com/matsyir>
 * Copyright (c) 2020, Mazhar <https://twitter.com/maz_rs>
 * Copyright (c) 2025, Sacca <https://github.com/Sacca-1>
 * Copyright (c) 2025, Matsyir <https://github.com/matsyir>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.pvp.leaderboard.perf;

import lombok.*;
import java.util.*;
import java.util.function.*;
import net.runelite.api.Actor;
import net.runelite.api.HeadIcon;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Prayer;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.kit.KitType;
import static com.pvp.leaderboard.perf.Anim.Style.*;
import static net.runelite.api.gameval.SpotanimID.*;
import static java.lang.Math.*;
import static java.util.Arrays.*;

/** One fight against one opponent: each side's totals, the attacks waiting for their hitsplats, the stats and the log;
 *  the local player as measured, the opponent as assumed. Adapted from PvP Performance Tracker's Fighter,
 *  FightPerformance, FightLogEntry, HitsplatInfo and its hitsplat matching. */
final class PerfFight {
    private static final int WEAPON = KitType.WEAPON.getIndex();
    private static final int[] STAFF_SPECS = {SOTD_SPECIAL_START, SOTD_SPECIAL_EXTRA,
        STAFF_OF_LIGHT_SPECIAL_START, STAFF_OF_LIGHT_SPECIAL_EXTRA,
        STAFF_OF_BALANCE_SPECIAL_START, STAFF_OF_BALANCE_SPECIAL_EXTRA};
    /** The Ancient spells' graphics on their target: rush, blitz, burst and barrage; smoke, shadow, blood and ice. */
    private static final int[][] SPELLS = {
        {SMOKE_RUSH_IMPACT, SHADOW_RUSH_IMPACT, BLOOD_RUSH_IMPACT, ICE_RUSH_IMPACT},
        {SMOKE_BLITZ_IMPACT, SHADOW_BLITZ_IMPACT, BLOOD_BLITZ_IMPACT, ICE_BLITZ_IMPACT},
        {SMOKE_BURST_IMPACT, SHADOW_BURST_IMPACT, SPELL_BLOOD_BURST_IMPACT, ICE_BURST_IMPACT},
        {SMOKE_BARRAGE_IMPACT, SHADOW_BARRAGE_IMPACT, SPELL_BLOOD_BARRAGE_IMPACT, ICE_BARRAGE_IMPACT}};
    private static final String[] BUILDS = {"max_med", "zerker", "pure"};
    /** The weapons whose specials count on robes the other way round: on a defender not in robes. */
    private static final Set<Integer> REVERSED = Set.of(ItemID.NIGHTMARE_STAFF_VOLATILE, ItemID.BR_NIGHTMARE_STAFF_VOLATILE,
        ItemID.DEADMAN_NIGHTMARE_STAFF_VOLATILE, ItemID.DEADMAN_BLIGHTED_VOLATILE_STAFF, ItemID.NIGHTMARE_STAFF_ELDRITCH,
        ItemID.WILD_CAVE_ACCURSED_CHARGED, ItemID.WILD_CAVE_ACCURSED_CHARGED_RECOL, ItemID.BLESSED_SARADOMIN_SWORD,
        ItemID.BLESSED_SARADOMIN_SWORD_DEGRADED, ItemID.ECLIPSE_ATLATL, ItemID.BR_ECLIPSE_ATLATL);
    /** An ancient godsword special's delayed hit: the ticks after the special's own hitsplat, the most it deals. */
    private static final int SACRIFICE_TICKS = 8, SACRIFICE_MAX = 25;
    /** A Morrigan's javelin special: the ticks its hit can take, then its bleed each tick after; Last Man Standing's
     *  fog: the ticks between its hits, the most one deals. */
    private static final int JAVELIN_WAIT = 5, BLEED = 10, FOG_TICKS = 2, FOG_MAX = 10;

    final String opponent;
    final int world;
    final boolean lms;
    final Side me = new Side(), them = new Side();
    int lastTick;
    /** The build the fight opened with ({@link #build(boolean, int, boolean, int)}), or null. */
    String build;
    /** The opponent's vengeance is up: seen cast, not yet fired. */
    boolean oppVeng;
    /** The tick of the opponent's last attack on the local player; -1 for none. */
    int hitBy = -1;
    private final boolean arena;
    private final int[] table;
    private final IntFunction<int[]> stats;
    private final PerfLog log;
    private final List<Pending> pending = new ArrayList<>();
    /** The local player's attacks of the last few ticks, for the special energy. */
    private final List<Pending> owns = new ArrayList<>();
    /** The ticks the delayed hits of the local player's landed ancient godsword specials are due on, and the
     *  opponent's on the local player. */
    private final List<Integer> sacrifices = new ArrayList<>(), theirSacrifices = new ArrayList<>();
    /** Fog on the local player: the tick its next hit is due on (-1 for none), and its last hit. */
    private int fogDue = -1, fogLast;
    private int prevHp, ghostTick = -1;
    /** The opponent's hitpoints from the last health bar read with a hitsplat on an earlier tick; -1 before any. */
    private int barHp = -1;
    /** The opponent; the local player's and the opponent's overheads and weapons read at the last tick (0, 1) and at
     *  the one before (2, 3), with those ticks. */
    private Player foe;
    private final HeadIcon[] heads = new HeadIcon[4];
    private final int[] weapons = new int[4];
    private int readTick = -1, readBefore = -1;
    /** The hitpoints a full health bar allows the opponent above 99; the tick an own hit that heals landed, who was
     *  processed first on it ({@link PerfCalc#order}) and its heal of a fixed size (-1 for the whole heal); the tick of
     *  the local player's vengeance cast; the local player's gear at the last attack. */
    private int over, healTick = -1, healOrder, healOwn, vengAt = -1;
    private int[] myGear = new int[KitType.values().length];

    /** {@code defLevel}: the local defence level the build or the loadout is read from. */
    PerfFight(String opponent, int world, boolean lms, boolean arena, int defLevel, int hp, int tick,
        IntFunction<int[]> stats) {
        this.opponent = opponent;
        this.world = world;
        this.lms = lms;
        this.arena = arena;
        this.table = PerfCalc.levels(lms, arena, defLevel);
        this.stats = stats;
        this.log = new PerfLog(lms, stats);
        this.prevHp = hp;
        this.lastTick = tick;
    }

    /** The local player at one moment: boosted attack, strength, defence, ranged and magic; the active prayers (bits of
     *  {@link PerfCalc#PRAYERS}); worn item ids by KitType index, the ring and the ammo (-1 none); the real Prayer
     *  level; Zeal unlocked with its Attack and Strength; the hitpoints and the Hitpoints level. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class Self {
        final int[] lv;
        final int prayers;
        final int[] gear;
        final int ring, ammo, prayer;
        final boolean zeal;
        int hp = 99, hpLv = 99;

    }

    /** Worn item ids by KitType index, -1 for a slot without an item. */
    static int[] worn(Player p) {
        int[] out = new int[KitType.values().length];
        fill(out, -1);
        var c = p == null ? null : p.getPlayerComposition();
        int[] ids = c == null ? null : c.getEquipmentIds();
        for (int i = 0; ids != null && i < min(ids.length, out.length); i++) {
            if (ids[i] > PlayerComposition.ITEM_OFFSET) out[i] = ids[i] - PlayerComposition.ITEM_OFFSET;
        }
        return out;
    }

    /** The worn weapon's id, -1 for none. */
    private static int weapon(Player p) {
        var c = p == null ? null : p.getPlayerComposition();
        int[] ids = c == null ? null : c.getEquipmentIds();
        return ids != null && ids.length > WEAPON && ids[WEAPON] > PlayerComposition.ITEM_OFFSET
            ? ids[WEAPON] - PlayerComposition.ITEM_OFFSET : -1;
    }

    /** The tiles between two players, -1 when unknown. */
    private static int distance(Player a, Player b) {
        WorldPoint p = a.getWorldLocation(), q = b.getWorldLocation();
        return p == null || q == null ? -1 : p.distanceTo2D(q);
    }

    /** The build a match result names: in Last Man Standing the game's active build {@code lmsBuild} (0 max_med,
     *  1 zerker, 2 pure); in the PvP Arena the loadout the real Defence level {@code def} sets (over 50 max_med, over 1
     *  zerker, else pure); null elsewhere, and for another {@code lmsBuild}. */
    static String build(boolean lms, int lmsBuild, boolean arena, int def) {
        if (lms) return lmsBuild >= 0 && lmsBuild < BUILDS.length ? BUILDS[lmsBuild] : null;
        return arena ? BUILDS[def > 50 ? 0 : def > 1 ? 1 : 2] : null;
    }

    /** The local player as measured; the build's or the loadout's levels in Last Man Standing and the arena. */
    private PerfHit.Fighter mine(Self s) {
        var f = new PerfHit.Fighter(lms || arena ? table : s.lv, s.prayers, s.gear, s.ring, s.ammo, stats, true);
        f.hp = s.hp;
        f.hpLv = s.hpLv;
        return f;
    }

    /** The opponent as assumed, wearing {@code gear}, with {@code prayers}, on its last health bar's hitpoints. */
    private PerfHit.Fighter theirs(int[] gear, int prayers) {
        var f = new PerfHit.Fighter(table, prayers, gear, -1, -1, stats, false);
        if (barHp > 0) f.hp = barHp;
        return f;
    }

    /** The reading of the tick before {@code tick}: 0 the last, 2 the one before it; -1 for none. */
    private int before(int tick) {
        return readTick == tick - 1 ? 0 : readBefore == tick - 1 ? 2 : -1;
    }

    /** One attack; {@code ours} when the local player attacked; {@code self}: the local player at the attack. A
     *  protection switched on during the attack's tick is flag 2, one switched off flag 3; a ranged attack with an empty
     *  weapon slot uses the weapon worn the tick before. */
    void attack(boolean ours, Player attacker, Player defender, Anim anim, int tick, Self self) {
        foe = ours ? defender : attacker;
        int[] opp = worn(foe), g = ours ? self.gear : opp;
        int k = before(tick), side = ours ? 0 : 1;
        if (anim.style == RANGED && g[WEAPON] < 0 && k >= 0) g[WEAPON] = weapons[k + side];
        log.state(tick, self);
        myGear = self.gear;
        over = PerfCalc.over(opp);
        Side s = ours ? me : them;
        Gear w = Gear.of(g[WEAPON]);
        int stacks = w == Gear.SOULREAPER_AXE && anim.soulreaper() ? s.stacks(anim, tick) : 0;
        HeadIcon prot = anim.style.protection();
        int flag = defender.getOverheadIcon() != prot ? k >= 0 && heads[k + 1 - side] == prot ? 3 : 1
            : k >= 0 && heads[k + 1 - side] != prot ? 2 : 0;
        if (w == Gear.DARK_BOW && anim == Anim.RANGED_SHORTBOW)
            anim = defender.hasSpotAnim(DARKBOW_DRAGON_HEAD_FLYING_IMPACT_ANIM) ? Anim.RANGED_DARK_BOW_SPEC
                : Anim.RANGED_DARK_BOW;
        else if (w == Gear.DRAGON_CROSSBOW && (anim == Anim.RANGED_CROSSBOW_PVP || anim == Anim.RANGED_RUNE_CROSSBOW)
            && defender.hasSpotAnim(FIREWAVE_IMPACT))
                anim = Anim.RANGED_DRAGON_CROSSBOW_SPEC;
        else if (anim == Anim.MAGIC_ANCIENT_SINGLE_TARGET || anim == Anim.MAGIC_ANCIENT_MULTI_TARGET)
            anim = spell(anim, defender);
        s.attacks++;
        if (!ours) hitBy = tick;
        if (flag % 2 == 1) s.offPray++;
        int right = 0;
        for (var p : anim.style.prayers()) right |= PerfCalc.bit(p);
        if (ours && (self.prayers & right) != 0) s.prayed++;
        int procs = (defender.hasSpotAnim(ELYSIAN_SHIELD_DEFEND_SPOTANIM) ? 1 : 0)
            | (stream(STAFF_SPECS).anyMatch(defender::hasSpotAnim) ? 2 : 0);
        PerfHit.Fighter assumed = theirs(opp, ours ? PerfCalc.guard(anim.style, lms, arena, self.prayer, table[2])
            : PerfCalc.bit(PerfCalc.assumed(anim.style, lms, arena, self.zeal, self.prayer, self.lv[2]))), m = mine(self);
        var h = PerfHit.of(lms, ours ? m : assumed, ours ? assumed : m, anim, flag, stacks, procs);
        s.expected += h.avg;
        if (anim.spec && anim != Anim.MELEE_GRANITE_MAUL_SPEC) s.specTick = tick;
        lastTick = tick;
        Pending e = new Pending(ours, anim, tick, log.tick(tick), h, stacks, flag, procs);
        boolean robed = PerfCalc.robes(stats, ours ? opp : self.gear);
        e.robed = REVERSED.contains(g[WEAPON]) ? !robed : anim.style != MAGIC && robed;
        if (flag % 2 == 0 && (ours || special(anim)))
            e.lost = PerfHit.of(lms, ours ? m : assumed, ours ? assumed : m, anim, 1, stacks, procs).avg - h.avg;
        if (ours) {
            owns.removeIf(o -> o.tick < tick - 3);
            owns.add(e);
        }
        else if (special(anim)) them.sa.add(1, e);
        int d = distance(attacker, defender);
        e.dist = d > 30 ? -1 : d;
        e.hp = self.hp;
        e.blood = anim.style == MAGIC && stream(SPELLS).anyMatch(z -> defender.hasSpotAnim(z[2]));
        e.heals = ours && (PerfCalc.heals(anim, g) || e.blood);
        log.put(ours ? 'A' : 'H', e.rel, e);
        if (anim.style == MAGIC) {
            s.magicAttacks++;
            s.magicExpected += h.acc;
            if (defender.hasSpotAnim(FAILEDSPELL_IMPACT)) return;
            s.magicHits++;
        }
        else if (robed)
            (ours ? them : me).robeHits++;
        pending.add(e);
    }

    /** The spell of an Ancient {@code cast}, from its graphic on {@code target}: of the cast's two sizes (rush and
     *  blitz, or burst and barrage) the highest shown, a blitz's or a burst's graphic as the cast's own (they never
     *  share a cast; the game names ice's two the other way round); the cast when none shows, as on a splash. */
    private static Anim spell(Anim cast, Player target) {
        int multi = cast == Anim.MAGIC_ANCIENT_MULTI_TARGET ? 1 : 0;
        for (int i = 7; i >= 0; i--) {
            int size = i / 4 + 2 * multi, el = i % 4;
            if (target.hasSpotAnim(SPELLS[size][el]) || (size == 1 || size == 2) && target.hasSpotAnim(SPELLS[3 - size][el]))
                return Anim.values()[Anim.MAGIC_ANCIENT_SMOKE_RUSH.ordinal() + 8 * multi + i];
        }
        return cast;
    }

    /** Magic experience without a spell's animation: a barrage cast while the animation was stalled; it waits for its
     *  hitsplat like a cast one, unless it splashed. On the tick of the local player's vengeance cast it is none. */
    void ghost(Player opp, int tick, Self self) {
        if (tick <= ghostTick || tick == vengAt) return;
        ghostTick = tick;
        foe = opp;
        log.state(tick, self);
        boolean success = opp.getOverheadIcon() != HeadIcon.MAGIC;
        var h = PerfHit.of(lms, mine(self), theirs(worn(opp), PerfCalc.guard(MAGIC, lms, arena, self.prayer,
            table[2])), Anim.MAGIC_ANCIENT_MULTI_TARGET, success, 0, 0);
        me.ghosts++;
        me.ghostExpected += h.avg;
        log.put('B', log.tick(tick), "B," + log.tick(tick) + "," + (success ? 1 : 0));
        if (!opp.hasSpotAnim(FAILEDSPELL_IMPACT))
            pending.add(new Pending(true, Anim.MAGIC_ANCIENT_MULTI_TARGET, tick, 0, h, 0, success ? 1 : 0, 0));
    }

    /** The local player's ({@code head}, {@code weapon}) and the opponent's overheads and weapons at {@code tick}, the
     *  reading before kept. */
    void tick(int tick, HeadIcon head, int weapon) {
        System.arraycopy(heads, 0, heads, 2, 2);
        System.arraycopy(weapons, 0, weapons, 2, 2);
        readBefore = readTick;
        readTick = tick;
        heads[0] = head;
        heads[1] = foe == null ? null : foe.getOverheadIcon();
        weapons[0] = weapon;
        weapons[1] = weapon(foe);
    }

    /** The local player cast Vengeance at {@code tick}. */
    void vengeance(int tick) {
        vengAt = tick;
        log.put('V', log.tick(tick), "V," + log.tick(tick));
    }

    /** The local player at {@code tick}, logged when it changed. */
    void state(int tick, Self self) {
        log.state(tick, self);
    }

    /** The local player's hitpoints now; a rise counts as healed. */
    void hp(int current) {
        if (current > prevHp) me.healed += current - prevHp;
        prevHp = current;
    }

    /** The first of the opponent's attacks, in attack order, that lands on {@code tick} (its delay at its distance
     *  through one tick later, two with more than one hitsplat; its lookback with no distance) with a hitsplat still to
     *  come once {@code used} of them are given: its tick and max hit; null for none. */
    int[] due(int tick, int used) {
        for (var e : pending) {
            int d = PerfCalc.delay(e.anim, e.dist), left = e.hits - e.matched;
            if (e.ours || left <= 0 || tick < e.tick + max(0, d)
                || tick > e.tick + (d < 0 ? e.lookback() : d + (e.hits > 1 ? 2 : 1))) continue;
            if (used < left) return new int[]{e.tick, e.hit.max};
            used -= left;
        }
        return null;
    }

    /** The ticks from {@code tick} to the nearest expected landing of an opponent attack still waiting then (within its
     *  lookback, a hitsplat still to come); MAX_VALUE for none. */
    int gap(int tick) {
        int best = Integer.MAX_VALUE;
        for (var e : pending) {
            if (e.ours || e.matched >= e.hits || e.tick > tick || tick - e.tick > e.lookback()) continue;
            best = min(best, abs(tick - e.tick - max(0, PerfCalc.delay(e.anim, e.dist))));
        }
        return best;
    }

    /** The last tick, from {@code before} on, an attack of one side ({@code ours}: the local player's) started before
     *  {@code before} and waiting for its hitsplats can land: its delay at its distance plus one tick, two with more
     *  than one hitsplat, else its lookback; -1 for none. */
    int inFlight(boolean ours, int before) {
        int last = -1;
        for (var e : pending) {
            if (e.ours != ours || e.tick >= before || e.matched >= e.hits) continue;
            int d = PerfCalc.delay(e.anim, e.dist), end = e.tick + (d < 0 ? e.lookback() : d + (e.hits > 1 ? 2 : 1));
            if (end >= before) last = max(last, end);
        }
        return last;
    }

    /** Whether a hitsplat of {@code amount} on the opponent on {@code tick}, not the local player's own, is the delayed
     *  hit of the local player's ancient godsword special: at most 25, 8 ticks after the special's own hitsplat, one
     *  per special. It heals the local player. */
    boolean sacrifice(int tick, int amount) {
        sacrifices.removeIf(t -> t < tick);
        boolean ours = amount >= 1 && amount <= SACRIFICE_MAX && sacrifices.remove(Integer.valueOf(tick));
        if (ours) {
            healTick = tick;
            healOrder = 0;
            healOwn = -1;
        }
        return ours;
    }

    /** A Morrigan's javelin special by the local player ({@code ours}) or the opponent at {@code tick}: its hit and
     *  its bleed are looked for. */
    void javelin(boolean ours, int tick) {
        Side s = ours ? me : them;
        s.javAt = tick;
        s.javLast = -1;
        s.javLeft = 0;
    }

    /** The local player's javelin special waits for its hit or bleeds. */
    boolean bleeding() {
        return me.javAt >= 0;
    }

    /** Matches the hitsplats of tick {@code now - 1} (on the opponent, and on the local player when this is the only
     *  fight and {@code startHp}, the local player's hitpoints at that tick's start, is known; {@code heal}: what the
     *  local player healed on it, -1 when it ended the fight or is unknown) to the attacks waiting for them, adds each
     *  landed attack's KO chance and the rebounds' ({@link #rebounds}); then keeps the opponent's health bar of that
     *  tick. True when the local player's vengeance, up with {@code veng}, fired. */
    boolean settle(int now, List<Splat> splats, boolean solo, int startHp, int heal, boolean veng) {
        int tick = now - 1, bar = -1;
        solo &= startHp >= 0;
        due(splats, tick);
        List<Splat> incoming = new ArrayList<>(), hits = new ArrayList<>(), left = new ArrayList<>();
        for (Splat s : splats) {
            if (s.foreign) continue;
            incoming.add(s);
            boolean theirs = !s.onMe(opponent);
            if (solo || theirs) hits.add(s);
            if (theirs && s.ratio >= 0 && s.scale > 0) bar = PerfCalc.hpBefore(s.ratio, s.scale, 99, 0, over);
        }
        if (hits.isEmpty()) return false;
        int expected = 0;
        for (var e : pending) {
            if ((solo || e.ours) && tick - e.tick <= max(5, e.lookback())) expected += e.hits;
        }
        dropRetaliation(hits, incoming, expected, left);
        List<Pending> landed = new ArrayList<>();
        match(true, hits, now, tick, landed, startHp, heal);
        int taken = solo ? match(false, hits, now, tick, landed, startHp, heal) : 0;
        Map<Integer, List<Pending>> groups = new TreeMap<>();
        for (var e : landed) {
            if (e.hitTick >= 0) groups.computeIfAbsent(e.hitTick * 2 + (e.ours ? 1 : 0), k -> new ArrayList<>()).add(e);
        }
        for (var g : groups.values()) chances(g);
        left.addAll(hits);
        leftovers(left, incoming, tick, veng);
        boolean fired = solo && rebounds(left, incoming, landed, tick, PerfCalc.landHp(startHp, heal, taken), heal, veng,
            bar >= 0 ? bar : barHp);
        if (bar >= 0) barHp = bar;
        return fired;
    }

    /** Names this tick's hitsplats for Damage over time before any attack takes them: either side's javelin bleed; the
     *  hitsplats on the opponent not the local player's own, the local player's in Last Man Standing (Damage too); the
     *  delayed hit of the opponent's ancient godsword special; the fog due on the local player, the hit of 1 to
     *  {@link #FOG_MAX} closest to its last one. */
    private void due(List<Splat> splats, int tick) {
        theirSacrifices.removeIf(t -> t < tick);
        for (Side s : new Side[]{me, them}) {
            if (s.javAt >= 0 && (s.javLast < 0 ? tick - s.javAt > JAVELIN_WAIT : tick > s.javLast + 1)) {
                s.javAt = -1;
            }
        }
        if (fogDue >= 0 && fogDue < tick) fogDue = -1;
        Splat fog = null;
        for (Splat s : splats) {
            boolean onMe = s.onMe(opponent);
            Side by = onMe ? them : me;
            if (bleeds(by, s, tick)) name(by, s);
            else if (s.foreign) {
                if (lms) name(me, s);
            }
            else if (onMe && s.amount >= 1 && s.amount <= SACRIFICE_MAX && theirSacrifices.remove(Integer.valueOf(tick)))
                name(them, s);
            else if (onMe && fogDue == tick && s.amount >= 1 && s.amount <= FOG_MAX
                && (fog == null || abs(s.amount - fogLast) < abs(fog.amount - fogLast))) fog = s;
            if (s.foreign && s.named) {
                me.dealt += s.amount;
                lastTick = max(lastTick, tick);
            }
        }
        if (fogDue != tick) return;
        if (fog == null) fogDue = -1;
        else {
            name(them, fog);
            fogLast = fog.amount;
            fogDue = tick + FOG_TICKS;
        }
    }

    /** Whether {@code s} is the bleed of {@code by}'s javelin special on its target: one hit on each tick after the
     *  special's hit, each {@link #BLEED}, the last what is left of 75% of that hit (rounded either way). */
    private boolean bleeds(Side by, Splat s, int tick) {
        if (s.named || by.javAt < 0 || by.javLast < 0 || tick != by.javLast + 1) return false;
        int a = s.amount;
        if (by.javLeft >= 4 * BLEED ? a != BLEED : a < 1 || abs(4 * a - by.javLeft) >= 4) return false;
        by.javLast = tick;
        by.javLeft -= 4 * a;
        if (by.javLeft <= 3) {
            by.javAt = -1;
        }
        return true;
    }

    /** Names this tick's hitsplats no attack took ({@code left}): a rebound (vengeance, recoil, the damned recoil) in
     *  its holder's Damage over time; the hit a javelin special waits for; on the local player in Last Man Standing,
     *  while no fog is due, a hit of 1 to {@link #FOG_MAX} that is no rebound: the first fog hit, the next due
     *  {@link #FOG_TICKS} ticks later. */
    private void leftovers(List<Splat> left, List<Splat> all, int tick, boolean veng) {
        int[] foeGear = worn(foe);
        for (Splat s : left) {
            if (s.named) continue;
            boolean mine = s.onMe(opponent);
            Side by = mine ? them : me;
            int k = kind(s, all, mine ? oppVeng : veng, PerfCalc.recoils(mine ? foeGear : myGear));
            if (k > 0 && s.amount > 0) name(by, s);
            else if (by.javAt >= 0 && by.javLast < 0 && tick > by.javAt) {
                by.javLast = tick;
                by.javLeft = 3 * s.amount;
                s.named = true;
                if (s.amount == 0) by.javAt = -1;
            }
            else if (mine && lms && fogDue < 0 && s.amount >= 1 && s.amount <= FOG_MAX) {
                name(them, s);
                fogLast = s.amount;
                fogDue = tick + FOG_TICKS;
            }
        }
    }

    /** {@code s} in {@code by}'s Damage over time. */
    private void name(Side by, Splat s) {
        by.dot += s.amount;
        s.named = true;
    }

    /** Vengeance and recoil splats beyond the hits the waiting attacks can make, moved to {@code left}: each matches 75%
     *  (vengeance; less under the holder's "Taste vengeance!") or 10% plus one (recoil) of a hit the other player took
     *  that tick. */
    private void dropRetaliation(List<Splat> hits, List<Splat> incoming, int expected, List<Splat> left) {
        for (int round = 0, rounds = hits.size() * 2; hits.size() > expected && round < rounds; round++) {
            Splat drop = null;
            for (Splat h : hits) {
                for (Splat in : incoming) {
                    if (in.onMe(opponent) == h.onMe(opponent)) continue;
                    int veng = max(1, in.amount * 3 / 4);
                    if (h.amount == veng || h.amount == in.amount / 10 + 1 || h.amount < veng && taste(in.actor)) drop = h;
                }
                if (drop != null) break;
            }
            if (drop == null) return;
            hits.remove(drop);
            left.add(drop);
        }
    }

    private static boolean taste(Actor a) {
        return "Taste vengeance!".equals(a.getOverheadText());
    }

    /** The hitsplats no attack took ({@code left}) as rebounds of this tick's hits: on the local player each is a U
     *  record from {@code hp} (1 vengeance, 2 recoil, 3 the damned recoil, else 0); each hit that first landed this
     *  tick on a holder carries its rebound's chance for the holder's side, from its own roll: vengeance while up or
     *  seen, recoil when seen, the damned recoil when the holder wears it; on the local player against {@code hp},
     *  capped at it less the tick's heal, on the opponent against {@code bar}, or its rebound's own reading. */
    private boolean rebounds(List<Splat> left, List<Splat> all, List<Pending> landed, int tick, int hp, int heal,
        boolean veng, int bar) {
        int[] foeGear = worn(foe);
        int used = 0, onMe = 0, onThem = 0, rel = log.tick(tick);
        for (Splat s : left) {
            boolean mine = s.onMe(opponent);
            int k = kind(s, all, mine ? oppVeng : veng, PerfCalc.recoils(mine ? foeGear : myGear));
            if (mine) {
                if (!s.guess) {
                    log.put('U', rel, "U," + rel + "," + k + "," + s.amount + "," + max(0, hp - used) + ","
                        + (heal < 0 ? "" : heal));
                }
                used += s.amount;
                onMe |= k == 3 ? 0 : k;
            }
            else if (k > 0 && k < 3) {
                onThem |= k;
                if (s.ratio >= 0 && s.scale > 0) bar = PerfCalc.hpBefore(s.ratio, s.scale, 99, s.amount, over);
            }
        }
        boolean fired = false;
        for (var e : landed) {
            if (e.hitTick != tick) continue;
            int kinds = e.ours ? (oppVeng ? 1 : 0) | onMe | (PerfCalc.recoils(foeGear) ? 4 : 0)
                : (veng ? 1 : 0) | onThem | (PerfCalc.recoils(myGear) ? 4 : 0), on = e.ours ? hp : bar;
            Double ko = kinds == 0 ? null : PerfHit.rebound(e.hit, e.anim, kinds, on, e.ours ? hp - max(0, heal) : on,
                e.order());
            if (ko != null && ko > 0) {
                Side s = e.ours ? them : me;
                s.kos++;
                s.survive *= 1 - ko;
            }
            if ((kinds & 1) > 0 && e.dmg > 0) {
                if (e.ours) oppVeng = false;
                else fired = true;
            }
        }
        return fired;
    }

    /** What a hitsplat no attack took is, from the hits on the other player that tick: 1 vengeance (75%, or under it
     *  with vengeance {@code up} or its text), 2 recoil (10% plus one), 3 the damned recoil (15%, when {@code damned}),
     *  else 0. */
    private int kind(Splat s, List<Splat> all, boolean up, boolean damned) {
        int k = 0;
        for (Splat in : all) {
            if (in.onMe(opponent) == s.onMe(opponent) || in.amount < 1) continue;
            int veng = max(1, in.amount * 3 / 4);
            if (s.amount == veng) return 1;
            if (s.amount == in.amount / 10 + 1) k = 2;
            else if (k == 0 && damned && s.amount == in.amount * 3 / 20) k = 3;
            else if (k == 0 && s.amount < veng && (up || taste(in.actor))) k = 1;
        }
        return k;
    }

    /** One side's waiting attacks take their hitsplats in attack order: the opponent's hitpoints from its health bar,
     *  for a killing hit (the bar after it reads 0) at most what the bar of an earlier tick left less the earlier
     *  attacks' damage that tick; the local player's from {@code startHp} less the earlier attacks' damage that tick,
     *  its KO chance from that plus the tick's {@code heal}: food first, the part from an own healing hit landing that
     *  tick ({@link PerfCalc#ownHeal}, else all of it) ordered by who was processed first. The damage they took. */
    private int match(boolean ours, List<Splat> all, int now, int tick, List<Pending> landed, int startHp, int heal) {
        List<Splat> hits = new ArrayList<>();
        for (Splat s : all) {
            if (s.onMe(opponent) != ours) hits.add(s);
        }
        List<Pending> waiting = new ArrayList<>();
        for (var e : pending) {
            if (e.ours == ours && now - e.tick <= max(5, e.lookback())) waiting.add(e);
        }
        waiting.sort(Comparator.comparingInt(e -> e.tick));
        List<Pending> mauls = new ArrayList<>();
        int maulHits = 0, spent = 0;
        for (var e : waiting) {
            if (now - e.tick > e.lookback() || e.hits <= e.matched) {
                pending.remove(e);
                continue;
            }
            int want = e.gmaul ? 2 : e.hits - e.matched;
            if (e.anim == Anim.MELEE_DRAGON_CLAWS_SPEC && e.matched < 2) want = min(want, 2 - e.matched);
            if (e.gmaul && (ours ? me : them).specTick == e.tick - 1) want = min(want, 1);
            int n = 0, dmg = 0;
            boolean guess = false;
            Splat last = null;
            for (Iterator<Splat> it = hits.iterator(); n < want && it.hasNext(); n++) {
                last = it.next();
                dmg += last.amount;
                guess |= last.guess;
                it.remove();
                all.remove(last);
            }
            if (n > 0) {
                if (ours) {
                    int ratio = last.ratio, scale = last.scale;
                    if (ratio < 0 || scale <= 0) {
                        ratio = last.actor.getHealthRatio();
                        scale = last.actor.getHealthScale();
                    }
                    int hp = PerfCalc.hpBefore(ratio, scale, 99, dmg, over);
                    if (ratio == 0 && barHp > 0) hp = min(hp, max(1, barHp - spent));
                    int before = hp < 0 ? -1 : hp + e.dmg;
                    e.ended |= ratio == 0;
                    e.landed(n, dmg, tick, hp, before > 0 ? before : null);
                    if (e.anim == Anim.MELEE_ANCIENT_GODSWORD_SPEC && dmg > 0) sacrifices.add(tick + SACRIFICE_TICKS);
                    if (e.heals && dmg > 0) {
                        healTick = tick;
                        healOrder = e.order();
                        healOwn = PerfCalc.ownHeal(e.anim, e.blood, dmg);
                    }
                }
                else {
                    int before = max(0, startHp - spent), h = max(0, heal);
                    boolean own = healTick == tick;
                    int mine = !own ? 0 : healOwn < 0 ? h : min(healOwn, h);
                    e.ended |= !guess && heal < 0 && dmg >= before;
                    e.guess |= guess;
                    if (e.matched == 0) {
                        e.lheal = heal;
                        e.oheal = mine;
                        e.koHp = before + h - (healOrder == 1 ? mine : 0);
                        e.koAlt = own && healOrder == 0 && mine > 0 ? before + h - mine : -1;
                    }
                    e.landed(n, dmg, tick, before, e.matched == 0 ? before : null);
                    if (e.anim == Anim.MELEE_ANCIENT_GODSWORD_SPEC && dmg > 0) theirSacrifices.add(tick + SACRIFICE_TICKS);
                }
                Side side = ours ? me : them;
                if (e.ended && side.ended < 0) side.ended = tick;
                spent += dmg;
                landed.add(e);
                if (!ours && e.gmaul && e.matched == 2 && tick == e.tick) them.sa.add(1, e);
                if (e.gmaul) {
                    mauls.add(e);
                    maulHits += n;
                }
            }
            if (e.matched >= e.hits || e.gmaul && e.tick == tick || e.hits > e.anim.hits && e.hitTick >= 0) pending.remove(e);
        }
        if (maulHits >= 2) {
            for (var g : mauls) {
                g.hit.max *= maulHits;
                g.hit.min *= maulHits;
            }
        }
        return spent;
    }

    /** One attacker's attacks that landed on one tick, in order: each one's KO chance from the hitpoints before it,
     *  settled by who was processed first. A dragon claws special or a dark bow shot that ended the fight before all
     *  of it landed counts with no heal, once. */
    private void chances(List<Pending> group) {
        group.sort(Comparator.comparingInt(e -> e.tick));
        Pending last = group.get(group.size() - 1);
        Integer hp = group.get(0).hpBefore;
        if (last.hpBefore != null) {
            hp = last.hpBefore - last.dmg;
            for (var e : group) hp += e.dmg;
        }
        for (var e : group) {
            Integer before = e.ours ? hp : e.koHp, heal = e.heal();
            boolean end = heal == null && e.ended && e.halves();
            Integer at = end ? Integer.valueOf(0) : heal;
            Double ko = before == null || e.early ? null : PerfHit.ko(e.hit, e.anim, before, at, e.order());
            if (!e.early && e.koAlt >= 0) ko = PerfHit.mean(ko, PerfHit.ko(e.hit, e.anim, e.koAlt, at, e.order()));
            e.early |= end;
            if (ko != null && ko > 0) {
                Side s = e.ours ? me : them;
                s.kos++;
                s.survive *= 1 - ko;
            }
            hp = hp == null ? null : hp - e.dmg;
        }
    }

    /** A client tick ended, after its records: the log counts it when it was quiet. */
    void endTick() {
        log.endTick();
    }

    /** The stats sent with the match, in the body's order: the version, the build when the fight has one, the eight,
     *  the opponent's expected damage, both sides' special attacks (the local player's also as the ones with a special
     *  animation) where they keep the bounds of {@link FightMerge#specials}, and the log, packed, when its text kept its
     *  bounds; null when no attack was seen. */
    Map<String, String> values() {
        if (me.attacks + them.attacks == 0) return null;
        String[] s = stats(true);
        Map<String, String> v = new LinkedHashMap<>();
        v.put("pf_v", "2");
        if (build != null) v.put("fight_build", build);
        String[] keys = {"pf_op", "pf_ed", null, "pf_mh", "pf_pr", "pf_hp", "pf_rh", "pf_ko", "pf_gb"};
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != null) v.put(keys[i], s[i]);
        }
        v.put("pf_oed", stats(false)[1]);
        String sa = me.sa.text(true), osa = them.sa.text(true);
        if (FightMerge.specials(sa)) {
            v.put("pf_sa", sa);
            v.put("pf_sas", me.seen.text(false));
        }
        if (FightMerge.specials(osa)) v.put("pf_osa", osa);
        String text = log.text();
        if (text != null) v.put("pf_log", PerfLog.pack(text));
        return v;
    }

    /** One side's eleven values as stored: off-pray, expected damage, damage dealt, magic hits, offensive prayer,
     *  hitpoints healed, hits on robes, KO chances, ghost barrages, special attacks, damage over time; "-" for what the
     *  client cannot see of the opponent. */
    String[] stats(boolean mine) {
        Side s = mine ? me : them, o = mine ? them : me;
        return new String[]{s.offPray + "/" + s.attacks, String.valueOf(round(s.expected)), String.valueOf(s.dealt),
            s.magicHits + "/" + s.magicAttacks + "/" + String.format(Locale.ROOT, "%.1f", s.magicExpected),
            mine ? s.prayed + "/" + s.attacks : "-", mine ? String.valueOf(s.healed) : "-",
            s.robeHits + "/" + (o.attacks - o.magicAttacks), PerfCalc.koShown(s.kos, s.survive),
            mine ? s.ghosts + "/" + round(s.ghostExpected) : "-", s.sa.text(true), String.valueOf(s.dot)};
    }

    /** One side's totals. */
    static final class Side {
        /** {@code dot}: the part of {@code dealt} no attack dealt directly. */
        int attacks, offPray, prayed, magicAttacks, magicHits, healed, robeHits, ghosts, dealt, kos, dot;
        /** This side's javelin special: its tick (-1 for none), then the tick of its hit or last bleed (-1 before), and
         *  four times the bleed still to come. */
        private int javAt = -1, javLast = -1, javLeft;
        /** The tick a hit of this side ended the other player; -1 before. */
        int ended = -1;
        double expected, magicExpected, ghostExpected, survive = 1;
        private int stacks, stackTick = -1, specTick = Integer.MIN_VALUE;
        /** The special attacks; the local player's with a special animation. */
        final Specials sa = new Specials(), seen = new Specials();

        /** Soulreaper axe stacks for this attack: one more per hit up to five, spent by the special, one lost per 50
         *  ticks. */
        private int stacks(Anim anim, int tick) {
            if (stackTick >= 0 && stacks > 0) stacks = max(0, stacks - max(0, tick - stackTick) / 50);
            int now = stacks;
            stacks = anim == Anim.MELEE_SOULREAPER_AXE_SPEC ? 0 : min(5, stacks + 1);
            stackTick = tick;
            return now;
        }
    }

    /** One side's special attacks: off the defender's prayer, all, on robes, and the expected damage lost into the
     *  defender's prayer. */
    static final class Specials {
        int off, total, robes;
        double lost;

        /** {@code n} specials of attack {@code e}, each with its prayer, robes and lost damage. */
        void add(int n, Pending e) {
            total += n;
            if (e.flag % 2 == 1) off += n;
            if (e.robed) robes += n;
            lost += n * e.lost;
        }

        /** "off/total/lost/robes", lost rounded once; "off/total/robes" without {@code lost}. */
        String text(boolean lost) {
            return off + "/" + total + "/" + (lost ? max(0, round(this.lost)) + "/" : "") + robes;
        }
    }

    /** A special attack's animation: every special one and the nightmare staves' special. */
    static boolean special(Anim a) {
        return a.spec || a == Anim.MAGIC_VOLATILE_NIGHTMARE_STAFF_SPEC;
    }

    /** The local player's attack on {@code tick}, the last one; null for none. */
    Pending own(int tick) {
        for (int i = owns.size() - 1; i >= 0; i--) if (owns.get(i).tick == tick) return owns.get(i);
        return null;
    }

    /** A hitsplat on the local player or the opponent, with the health bar read after it; on the local player, the
     *  fight it was given to and whether that was a guess. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    static final class Splat {
        final Actor actor;
        final int amount;
        int ratio = -1, scale = -1;
        PerfFight to;
        boolean guess;
        /** {@code foreign}: on the opponent, not the local player's own; it takes no attack. {@code named}: taken by a
         *  Damage over time rule or as a javelin special's hit. */
        boolean foreign, named;

        boolean onMe(String opponent) {
            return !opponent.equals(actor.getName());
        }
    }

    /** An attack waiting for its hitsplats, and its log record; its protection flag, the tiles at its swing (to 30),
     *  the attacker's hitpoints then, whether it is a blood spell; for an attack on the local player its landing tick's
     *  heal, the part of it from an own hit, and the hitpoints its KO chance is read from (with a second, averaged in,
     *  when the order against an own heal is unknown). */
    final class Pending {
        final boolean ours, gmaul;
        final Anim anim;
        final int tick, rel, hits, stacks, flag, procs;
        final PerfHit.Hit hit;
        int matched, dmg, hitTick = -1, dist = -1, hp, lheal = -1, oheal, koAlt = -1;
        Integer hpBefore, after1, before2, koHp;
        boolean first, stacked, heals, blood, guess;
        /** A landing left the defender on 0 hitpoints; its KO chance was counted then, before all of it landed. */
        boolean ended, early;
        /** Its special attack parts: on robes, the expected damage lost into the defender's prayer; for the local
         *  player's, the specials the special energy gave it. */
        boolean robed;
        double lost;
        int specials;

        Pending(boolean ours, Anim anim, int tick, int rel, PerfHit.Hit hit, int stacks, int flag, int procs) {
            this.ours = ours;
            this.anim = anim;
            this.tick = tick;
            this.rel = rel;
            this.hits = hit.hits;
            this.gmaul = anim == Anim.MELEE_GRANITE_MAUL_SPEC;
            this.hit = hit;
            this.stacks = stacks;
            this.flag = flag;
            this.procs = procs;
        }

        int lookback() {
            return anim.style.melee() ? 3 : anim.style == MAGIC ? 6 : 4;
        }

        /** Who was processed first, from its first hitsplat's delay ({@link PerfCalc#order}). */
        int order() {
            return hitTick < 0 ? 0 : PerfCalc.order(hitTick - tick, PerfCalc.delay(anim, dist));
        }

        /** {@code n} hitsplats of {@code dmg} landed on {@code tick} on {@code now} hitpoints; {@code before}: the
         *  hitpoints before the attack's first, null to keep the last. */
        void landed(int n, int dmg, int tick, int now, Integer before) {
            this.dmg += dmg;
            matched += n;
            if (hitTick < 0) hitTick = tick;
            if (before != null) hpBefore = before;
            if (anim == Anim.MELEE_DRAGON_CLAWS_SPEC) {
                if (matched == 2 && after1 == null && now > 0) after1 = now - dmg;
                if (matched >= hits && before2 == null && now > 0) before2 = now;
            }
            else if (anim == Anim.RANGED_DARK_BOW || anim == Anim.RANGED_DARK_BOW_SPEC) {
                if (matched == n && n >= 2) {
                    stacked = true;
                    first |= now > 0;
                }
                else {
                    if (matched >= 1 && !first && now > 0) {
                        first = true;
                        after1 = now - dmg;
                    }
                    if (matched >= hits && before2 == null && now > 0) before2 = now;
                }
            }
        }

        /** {@code n} specials for this attack of the local player's. */
        void spent(int n) {
            specials += n;
            me.sa.add(n, this);
            if (special(anim)) me.seen.add(n, this);
        }

        /** A dragon claws special or a dark bow shot: two halves, with a heal between them. */
        boolean halves() {
            return anim == Anim.MELEE_DRAGON_CLAWS_SPEC || anim == Anim.RANGED_DARK_BOW || anim == Anim.RANGED_DARK_BOW_SPEC;
        }

        /** The hitpoints healed between the halves of a dragon claws special or a dark bow shot once all of it
         *  landed; null otherwise. */
        Integer heal() {
            boolean dbow = anim == Anim.RANGED_DARK_BOW || anim == Anim.RANGED_DARK_BOW_SPEC;
            if (matched < hits || !dbow && anim != Anim.MELEE_DRAGON_CLAWS_SPEC) return null;
            return !(dbow && stacked) && after1 != null && before2 != null ? max(0, before2 - after1) : 0;
        }

        /** The log record: A for the local player's attack, H for an attack on the local player. */
        public String toString() {
            if (ours) return "A," + rel + "," + anim.name() + "," + stacks + "," + flag + "," + matched + ","
                + (matched > 0 ? dmg : "") + "," + hp + "," + (dist < 0 ? "" : dist);
            Integer heal = guess ? null : heal();
            boolean m = matched > 0 && !guess;
            return "H," + rel + "," + (m ? dmg + "," + hpBefore : ",") + "," + (heal == null ? "" : heal) + ","
                + procs + "," + (m ? (lheal < 0 ? "" : lheal) + "," + (hitTick - tick) + "," + (lheal < 0 ? "" : oheal)
                : ",,");
        }
    }
}
