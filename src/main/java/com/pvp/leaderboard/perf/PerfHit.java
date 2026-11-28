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

import java.util.function.*;
import net.runelite.api.kit.KitType;

/** One hit from both sides' inputs: its expected damage, accuracy and hit range, and the chance it ends the fight.
 *  Adapted from PvP Performance Tracker's FightLogEntry and its hitsplat matching. */
final class PerfHit
{
    private static final int WEAPON = KitType.WEAPON.getIndex();

    /** One side of a hit: boosted attack, strength, defence, ranged and magic levels; the active prayers (bits of
     *  {@link PerfCalc#PRAYERS}); worn item ids by KitType index (-1 empty); the ring and ammo; an item's 13 bonuses
     *  (null when unknown); measured (its ring and ammo count) or assumed (the berserker ring (i), the weapon's usual
     *  ammo); its hitpoints and Hitpoints level. */
    static final class Fighter
    {
        final int[] levels;
        final int prayers;
        final int[] gear;
        final int ring, ammo;
        final IntFunction<int[]> stats;
        final boolean measured;
        int hp = 99, hpLv = 99;

        Fighter(int[] levels, int prayers, int[] gear, int ring, int ammo, IntFunction<int[]> stats, boolean measured)
        {
            this.levels = levels;
            this.prayers = prayers;
            this.gear = gear;
            this.ring = ring;
            this.ammo = ammo;
            this.stats = stats;
            this.measured = measured;
        }
    }

    /** A hit's average damage, accuracy, minimum and maximum, and its roll's shape; an enchanted bolt's effect as a
     *  roll of its own: its chance (0 for none), its range, and whether it lands whatever the accuracy; the roll times
     *  mn / md, rounded down, on a share mc of the hits (0 for none); its highest hit after that, peak; the hitsplats it
     *  makes; for a protection switch on its tick, the protected hit as alt and the order that settles it unprotected
     *  as open (1 for a switch on, 2 for one off). */
    static class Hit
    {
        double avg, acc, procChance, mc;
        int min, max, shape, shapeHits, procMin, procMax, peak, mn = 1, md = 1, hits = 1, open = 1;
        boolean procSure, procNoKo;
        Hit alt;

        /** The highest hit possible: the roll's, or the bolt effect's when it is higher. */
        int top()
        {
            return Math.max(Math.max(max, peak), procChance > 0 ? procMax : 0);
        }
    }

    /** One attack; {@code procs}: 1 an Elysian proc on the defender, 2 a staff special's melee protection. */
    static Hit of(boolean lms, Fighter attacker, Fighter defender, Anim anim, boolean success, int stacks, int procs)
    {
        if (longsword(attacker.gear[WEAPON]))
        {
            int[] g = attacker.gear.clone();
            g[WEAPON] = Gear.VESTAS_LONGSWORD.id;
            attacker = new Fighter(attacker.levels, attacker.prayers, g, attacker.ring, attacker.ammo, attacker.stats,
                attacker.measured);
            anim = anim.spec ? Anim.MELEE_VLS_SPEC : Anim.MELEE_SCIM_SLASH;
        }
        PerfCalc c = new PerfCalc(lms);
        c.attack(attacker, defender, anim, success, stacks);
        if ((procs & 1) != 0) c.reduce(0.75);
        if ((procs & 2) != 0 && anim.style.melee()) c.reduce(0.5);
        return c;
    }

    /** The same for a protection flag: 1 off the defender's prayer, 0 on it, 2 switched on during the attack's tick, 3
     *  switched off (the unprotected hit with the protected one as its alt, and their average damage). */
    static Hit of(boolean lms, Fighter attacker, Fighter defender, Anim anim, int success, int stacks, int procs)
    {
        Hit h = of(lms, attacker, defender, anim, success != 0, stacks, procs);
        if (success > 1)
        {
            h.alt = of(lms, attacker, defender, anim, false, stacks, procs);
            h.avg = (h.avg + h.alt.avg) / 2;
            h.open = success - 1;
        }
        return h;
    }

    /** The chance the hit ends the fight from {@code hpBefore}; {@code heal}: the hitpoints healed between the halves
     *  of a dragon claws special or a dark bow shot, null when not all of it landed. A landed spell counts without its
     *  accuracy. With a bolt's effect: (1 - its chance) x the roll's chance, plus its chance x (1 when it lands
     *  whatever the accuracy, else the accuracy) x the effect's. With a multiplier: (1 - mc) x the roll's chance, plus
     *  mc x the share of rolls reaching the hitpoints after it. Null when it cannot. */
    static Double ko(Hit hit, Anim anim, int hpBefore, Integer heal)
    {
        if (anim == Anim.MELEE_DRAGON_CLAWS_SPEC)
        {
            return heal == null ? null : PerfCalc.clawsKo(hit.acc, hit.max, hpBefore, heal);
        }
        if (anim == Anim.RANGED_DARK_BOW || anim == Anim.RANGED_DARK_BOW_SPEC)
        {
            return heal == null ? null : PerfCalc.dbowKo(hit.acc, hit.min, hit.max, hpBefore, heal);
        }
        double acc = anim.style == Anim.Style.MAGIC ? 1 : hit.acc;
        if (hit.shape == PerfCalc.STANDARD && hit.procChance > 0)
        {
            if (hpBefore <= 0 || hit.top() < hpBefore) return null;
            Double roll = PerfCalc.ko(acc, hit.min, hit.max, hpBefore);
            Double effect = PerfCalc.ko(1.0, hit.procMin, hit.procMax, hpBefore);
            double c = hit.procChance, p = (1 - c) * (roll == null ? 0 : roll)
                + c * (hit.procSure ? 1 : acc) * (effect == null || hit.procNoKo ? 0 : effect);
            return Math.max(0.0, Math.min(p, 1.0));
        }
        if (hit.shape != PerfCalc.STANDARD)
        {
            return PerfCalc.clampedKo(acc, hit.min, hit.max, hit.shape == PerfCalc.CLAMPED ? 1 : hit.shapeHits, hpBefore);
        }
        return mix(PerfCalc.ko(acc, hit.min, hit.max, hpBefore),
            PerfCalc.ko(acc, hit.min, hit.max, -Math.floorDiv(-hpBefore * hit.md, hit.mn)), hit.mc);
    }

    /** The same for a protection switch on the attack's tick, settled by {@code order} ({@link #settled}), else the two
     *  averaged. */
    static Double ko(Hit hit, Anim anim, int hp, Integer heal, int order)
    {
        Hit s = settled(hit, order);
        return s != null ? ko(s, anim, hp, heal) : mean(ko(hit, anim, hp, heal), ko(hit.alt, anim, hp, heal));
    }

    /** The hit {@code order} ({@link PerfCalc#order}) settles a protection switch on its tick to: the unprotected one
     *  (the attacker first for a switch on, the defender first for one off) or the protected one; null when it cannot be
     *  read; a hit without a switch is itself. */
    static Hit settled(Hit hit, int order)
    {
        return hit.alt == null || order == hit.open ? hit : order == 3 - hit.open ? hit.alt : null;
    }

    /** The average of two chances, a missing one as none; null when both are missing. */
    static Double mean(Double a, Double b)
    {
        return mix(a, b, 0.5);
    }

    private static Double mix(Double a, Double b, double w)
    {
        return a == null && b == null ? null : (1 - w) * (a == null ? 0 : a) + w * (b == null ? 0 : b);
    }

    /** The chance a rebound of {@code kinds} ({@link PerfCalc#reflect}; the damned recoil on a quarter of the hits) from
     *  one hit of {@code hit} ends the fight of a receiver on {@code hp}, each part capped at {@code cap}; null when none
     *  can. */
    static Double rebound(Hit hit, Anim anim, int kinds, int hp, int cap)
    {
        double p = (kinds & 4) > 0 ? 0.75 * reflects(hit, anim, kinds & 3, hp, cap) + 0.25 * reflects(hit, anim, kinds, hp, cap)
            : reflects(hit, anim, kinds, hp, cap);
        return hp <= 0 || p <= 0 ? null : p;
    }

    /** The same for a protection switch on the trigger's tick, settled by {@code order} as its KO chance is. */
    static Double rebound(Hit hit, Anim anim, int kinds, int hp, int cap, int order)
    {
        Hit s = settled(hit, order);
        return s != null ? rebound(s, anim, kinds, hp, cap) : mean(rebound(hit, anim, kinds, hp, cap), rebound(hit.alt, anim,
            kinds, hp, cap));
    }

    /** The chance one hit of {@code hit} reflects at least {@code hp}, its first hitsplat as its KO chance rolls it: a
     *  dragon claws special's first swing (0 to (max - 1) / 2, at the swing's own accuracy), a dark bow's first arrow and
     *  a clamped roll's first hitsplat (low rolls counted as the minimum); else the roll, its share mc times mn / md (not
     *  when that makes a second hitsplat), or its bolt effect's own range, a multi-hitsplat special by half its max. A
     *  landed spell counts without its accuracy. */
    private static double reflects(Hit hit, Anim anim, int kinds, int hp, int cap)
    {
        double acc = anim.style == Anim.Style.MAGIC ? 1 : hit.acc, c = hit.shape == PerfCalc.STANDARD ? hit.procChance : 0,
            m = hit.hits > anim.hits ? 0 : hit.mc;
        int n = hit.shape == PerfCalc.CLAMPED ? 1 : Math.max(1, hit.shapeHits), top = hit.max / (anim.hits > 1 ? 2 : 1),
            lo = Math.min(hit.min, top);
        if (anim == Anim.MELEE_DRAGON_CLAWS_SPEC) return (1 - Math.pow(1 - acc, 0.25)) * clamped(0, (hit.max - 1) / 2, 0, kinds,
            hp, cap);
        if (anim == Anim.RANGED_DARK_BOW || anim == Anim.RANGED_DARK_BOW_SPEC) return acc * clamped(hit.min / 2, hit.max / 2,
            48, kinds, hp, cap);
        if (hit.shape != PerfCalc.STANDARD) return acc * clamped(hit.min / n, Math.max(hit.min / n, hit.max / n), 0, kinds, hp,
            cap);
        return (1 - c) * acc * ((1 - m) * share(lo, top, 1, 1, kinds, hp, cap) + m * share(lo, top, hit.mn, hit.md, kinds, hp,
            cap)) + c * (hit.procSure ? 1 : acc) * share(hit.procMin, hit.procMax, 1, 1, kinds, hp, cap);
    }

    /** The share of the rolls {@code lo}..{@code hi} whose hit, times {@code n} / {@code d} rounded down, reflects at
     *  least {@code hp}. */
    private static double share(int lo, int hi, int n, int d, int kinds, int hp, int cap)
    {
        return hi < lo ? 0 : (hi - need(lo, hi, n, d, kinds, hp, cap) + 1.0) / (hi - lo + 1);
    }

    /** The share of the rolls 0..{@code hi} whose hit, at least {@code lo} and at most {@code most} (0 for no cap),
     *  reflects at least {@code hp}. */
    private static double clamped(int lo, int hi, int most, int kinds, int hp, int cap)
    {
        int t = most > 0 ? Math.min(hi, most) : hi, f = Math.min(Math.max(0, lo), t), a = need(f, t, 1, 1, kinds, hp, cap);
        return a > t ? 0 : (hi + 1 - (a > f ? a : 0)) / (hi + 1.0);
    }

    /** The least roll of {@code lo}..{@code hi} whose hit, times {@code n} / {@code d} rounded down, reflects at least
     *  {@code hp}; past {@code hi} for none. */
    private static int need(int lo, int hi, int n, int d, int kinds, int hp, int cap)
    {
        int a = lo, b = hi + 1;
        while (a < b)
        {
            int r = (a + b) >>> 1;
            if (PerfCalc.reflect(r * n / d, kinds, cap) >= hp) b = r;
            else a = r + 1;
        }
        return a;
    }

    /** A dragon longsword or Vesta's longsword, which hit as Vesta's longsword. */
    static boolean longsword(int itemId)
    {
        Gear g = Gear.of(itemId);
        return g == Gear.DRAGON_LONGSWORD || g == Gear.VESTAS_LONGSWORD;
    }
}
