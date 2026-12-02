/*
 * Copyright (c) 2021, Matsyir <https://github.com/Matsyir>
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
import com.pvp.leaderboard.game.FightItems;
import com.pvp.leaderboard.game.FightMonitor;
import com.pvp.leaderboard.game.KitRouter;
import java.util.*;
import java.util.function.*;
import javax.inject.*;
import lombok.extern.slf4j.*;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.HeadIcon;
import net.runelite.api.HitsplatID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.*;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.kit.KitType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemEquipmentStats;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStats;
import static java.lang.Math.*;
import static java.util.Arrays.*;

/** Feeds each fight's tracker from the client: attacks, hitsplats, hitpoints, magic experience and the local
 *  player's levels, prayers and worn items; one fight per opponent. Every hook keeps its own faults, so a tracker fault
 *  never stops a match result; {@link #reset} may come from another thread. Adapted from PvP Performance Tracker's
 *  plugin hooks. */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class PerfTracker implements FightMonitor.PerfSink
{
    /** Ticks (21 s) without an attack or hit after which a fight ends as Partial; within them the same opponent's
     *  next attack or hit continues it. */
    private static final int WINDOW = 35;
    /** Ticks after a fight's result in which an attack on or by its opponent opens no fight. */
    private static final int AFTER = 5;
    /** How long an ended fight stays in {@link #live}, in ms. */
    private static final long SHOWN_MS = 3000;
    private static final Set<Integer> DAMAGE = new HashSet<>(asList(HitsplatID.DAMAGE_ME, HitsplatID.DAMAGE_ME_ORANGE,
        HitsplatID.DAMAGE_OTHER_ORANGE, HitsplatID.DAMAGE_OTHER, HitsplatID.DAMAGE_MAX_ME, HitsplatID.DAMAGE_MAX_ME_ORANGE,
        HitsplatID.POISON, HitsplatID.VENOM, HitsplatID.BURN));
    private static final Set<Integer> NOT_HITS = new HashSet<>(asList(HitsplatID.HEAL, HitsplatID.POISON,
        HitsplatID.VENOM, HitsplatID.BURN, HitsplatID.DISEASE));
    /** Damage no player owns: on an opponent it counts as the local player's. */
    private static final Set<Integer> UNOWNED = new HashSet<>(asList(HitsplatID.POISON, HitsplatID.VENOM,
        HitsplatID.BURN));
    private static final Skill[] LEVELS = {Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE, Skill.RANGED, Skill.MAGIC};

    private final Client client;
    private final ClientThread clientThread;
    private final ItemManager itemManager;
    private final FightLog fightLog;
    private final Map<String, PerfFight> fights = new LinkedHashMap<>();
    private final Map<Integer, List<PerfFight.Splat>> splats = new HashMap<>();
    /** The open fights and those ended in the last 3 s, oldest first; when each ended. */
    private final List<PerfFight> shown = new ArrayList<>();
    private final Map<PerfFight, Long> endedAt = new HashMap<>();
    private volatile Predicate<String> hold = n -> false;
    LongSupplier clock = System::currentTimeMillis;
    private int magicXp = -1;
    /** The local player's hitpoints read at the last GameTick and at the one before it, with their ticks. */
    private int hpTick = -1, hpRead, hpTickBefore = -1, hpReadBefore;
    /** The local player's name at the last attack. */
    private String myName;
    /** The local player's vengeance is up: seen cast, not yet fired; the tick of its last cast; the damage on the
     *  local player at one tick, with that tick. */
    private boolean veng;
    private int vengTick = -1, hurtTick = -1, hurt;
    /** The local player's special energy at the last read (-1 before one); a fall seen then, decided at the next tick:
     *  its tick (-1 for none) and size; whether a fall comes on its attack's tick (0) or a tick late (1), from the first
     *  one given to an attack with a special animation, -1 before. */
    private int energy = -1, fallTick = -1, fall, delay = -1;
    /** The tick each opponent's fight last ended with a result. */
    private final Map<String, Integer> over = new HashMap<>();

    /** An attack animation by the local player on a player, or by a player on the local player. Read a moment later,
     *  once the attack's gear has loaded. A vengeance cast. */
    public void onAnimation(AnimationChanged e)
    {
        try
        {
            Actor a = e.getActor();
            Player me = client.getLocalPlayer();
            int id = a == null ? -1 : a.getAnimation();
            if (id == AnimationID.VENGEANCE_SPELL_ANIM_NOSTALLING || id == AnimationID.VENGEANCE_SPELL_ANIM_STALLING)
            {
                cast(a, me, client.getTickCount());
                return;
            }
            Anim anim = a instanceof Player && me != null ? Anim.of(id) : null;
            Actor target = anim == null ? null : a.getInteracting();
            boolean ours = a == me;
            if (!(target instanceof Player) || !ours && target != me) return;
            int tick = client.getTickCount();
            clientThread.invokeLater(() -> attack(ours, (Player) a, (Player) target, anim, tick));
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** One attack, given to its opponent's fight; none while no fight with them is open and their last result is at
     *  most {@link #AFTER} ticks away. */
    private synchronized void attack(boolean ours, Player attacker, Player defender, Anim anim, int tick)
    {
        try
        {
            String name = (ours ? defender : attacker).getName(), mine = (ours ? attacker : defender).getName();
            if (mine != null) myName = mine;
            if (name == null || !fights.containsKey(name) && abs(tick - over.getOrDefault(name, -9)) <= AFTER) return;
            var f = open(name, tick);
            boolean fresh = f.me.attacks + f.them.attacks == 0;
            f.attack(ours, attacker, defender, anim, tick, self());
            if (fresh && veng) f.vengeance(tick);
            if (attacker.hasSpotAnim(SpotanimID.QUEST_LUNAR_SPELLBOOK_VENGEANCE_SPOT_ANIM)) cast(attacker, ours ? attacker : defender, tick);
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** A vengeance cast at {@code tick}: the local player's is up and a V record in each open fight; an opponent's is
     *  up in its fight. */
    private synchronized void cast(Actor a, Player me, int tick)
    {
        if (a == me)
        {
            if (vengTick == tick) return;
            veng = true;
            vengTick = tick;
            for (var f : fights.values()) f.vengeance(tick);
        }
        else
        {
            var f = a == null ? null : fights.get(a.getName());
            if (f != null) f.oppVeng = true;
        }
    }

    /** A hitsplat on an opponent or on the local player: damage dealt, and a hit to match to an attack. On an opponent
     *  only the local player's own hitsplats and {@link #UNOWNED} damage count, and the delayed hit of the local
     *  player's ancient godsword special ({@link PerfFight#sacrifice}), which matches no attack. */
    public synchronized void onHit(HitsplatApplied e)
    {
        try
        {
            Actor a = e.getActor();
            Player me = client.getLocalPlayer();
            if (fights.isEmpty() || !(a instanceof Player) || me == null) return;
            boolean onMe = a == me;
            int type = e.getHitsplat().getHitsplatType(), amount = e.getHitsplat().getAmount(), tick = client.getTickCount();
            var f = !onMe ? fights.get(a.getName()) : fights.size() == 1 ? fights.values().iterator().next()
                : NOT_HITS.contains(type) ? latest() : null;
            if (!onMe && f == null) return;
            if (amount > 0 && !DAMAGE.contains(type)) return;
            if (onMe)
            {
                if (hurtTick != tick) hurt = 0;
                hurtTick = tick;
                hurt += amount;
            }
            if (!onMe && !UNOWNED.contains(type) && !FightMonitor.isOwnHitsplat(type, e.getHitsplat().isMine()))
            {
                if (f.sacrifice(tick, amount))
                {
                    f.me.dealt += amount;
                    f.lastTick = tick;
                }
                return;
            }
            if (f != null)
            {
                (onMe ? f.them : f.me).dealt += amount;
                if (!onMe && UNOWNED.contains(type)) f.me.unowned += amount;
                f.lastTick = tick;
            }
            if (NOT_HITS.contains(type)) return;
            var s = new PerfFight.Splat(a, amount);
            if (onMe) s.to = f;
            splats.computeIfAbsent(tick, k -> new ArrayList<>()).add(s);
            clientThread.invokeLater(() ->
            {
                s.ratio = a.getHealthRatio();
                s.scale = a.getHealthScale();
            });
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** Hitpoints healed, and magic experience without a spell's animation (a ghost barrage). */
    public synchronized void onStat(StatChanged e)
    {
        try
        {
            if (e.getSkill() == Skill.HITPOINTS)
            {
                for (var f : fights.values()) f.hp(e.getBoostedLevel());
            }
            else if (e.getSkill() == Skill.MAGIC)
            {
                boolean rose = magicXp >= 0 && e.getXp() > magicXp;
                magicXp = e.getXp();
                if (rose && !fights.isEmpty()) clientThread.invokeLater(this::ghost);
            }
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** Magic experience for a player whose experience no longer rises. */
    public synchronized void onFakeXp(FakeXpDrop e)
    {
        try
        {
            if (e.getSkill() == Skill.MAGIC && !fights.isEmpty()) clientThread.invokeLater(this::ghost);
        }
        catch (RuntimeException ex)
        {
        }
    }

    private synchronized void ghost()
    {
        try
        {
            Player me = client.getLocalPlayer();
            Actor t = me == null ? null : me.getInteracting();
            var f = t instanceof Player ? fights.get(t.getName()) : null;
            Anim a = f == null ? null : Anim.of(me.getAnimation());
            if (f == null || a != null && a.style == Anim.Style.MAGIC) return;
            f.ghost((Player) t, client.getTickCount(), self());
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** Each tick: the last tick's fall in special energy given to an attack ({@link #spent}); the last tick's
     *  hitsplats matched to attacks, those on the local player from the hitpoints read at the GameTick before the last
     *  one, with that tick's heal (the hitpoints read after it less those before, plus its damage on the local player);
     *  the local player's hitpoints read; both players' overheads and weapons and the local player's state for the
     *  open fights; fights idle for 35 ticks kept as Partial, unless held; a held fight whose hold has ended kept as
     *  Partial. Runs before the fight results of the tick are read. */
    public synchronized void onTick()
    {
        try
        {
            int now = client.getTickCount();
            if (fallTick >= 0) spent(fallTick, fall);
            fallTick = -1;
            var last = splats.remove(now - 1);
            splats.keySet().removeIf(t -> t < now - 5);
            int start = hpTickBefore == now - 2 ? hpReadBefore : -1, after = hpTick == now - 1 ? hpRead : -1;
            int heal = start < 0 || after <= 0 ? -1 : max(0, after - start + (hurtTick == now - 1 ? hurt : 0));
            hpTickBefore = hpTick;
            hpReadBefore = hpRead;
            hpTick = now;
            hpRead = client.getBoostedSkillLevel(Skill.HITPOINTS);
            Player me = client.getLocalPlayer();
            var before = credit(now - 1, last == null ? Collections.<PerfFight.Splat>emptyList() : last, me);
            var self = fights.isEmpty() ? null : self();
            HeadIcon head = self == null || me == null ? null : me.getOverheadIcon();
            int weapon = self == null ? -1 : self.gear[KitType.WEAPON.getIndex()];
            for (var f : new ArrayList<>(fights.values()))
            {
                f.tick(now, head, weapon);
                List<PerfFight.Splat> own = new ArrayList<>();
                for (var s : last == null ? Collections.<PerfFight.Splat>emptyList() : last)
                {
                    if (s.actor == me ? s.to == f : f.opponent.equals(s.actor.getName())) own.add(s);
                }
                Integer b = before.get(f);
                if (!own.isEmpty() && f.settle(now, own, true, b == null || start < 0 ? start : start - b, heal, veng))
                    veng = false;
                f.state(now, self);
                f.endTick();
                if (held(f.opponent)) f.held = true;
                else if (f.held) close(f, "partial", null, "left_arena");
                else if (now - f.lastTick >= WINDOW) close(f, "partial", null, "no_hits=" + WINDOW);
            }
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** The fight with {@code opponent} ended with {@code result}: kept with this computer's fights; its eight stats
     *  for the match body, or null when there were none. */
    public synchronized Map<String, String> finish(String opponent, String result)
    {
        return finish(opponent, result, null);
    }

    /** The same, with the fight's style (its bucket). */
    public synchronized Map<String, String> finish(String opponent, String result, String style)
    {
        try
        {
            var f = opponent == null ? null : fights.get(opponent);
            over.put(opponent, client.getTickCount());
            if (f == null) return null;
            close(f, result, style, "result=" + result);
            return f.values();
        }
        catch (RuntimeException ex)
        {
            return null;
        }
    }

    /** The damage taken in the open fight with {@code opponent}: each damage hitsplat on the local player given to it
     *  ({@link #credit}); null without that fight or an attack in it. */
    public synchronized Long taken(String opponent)
    {
        var f = attacked(opponent);
        return f == null ? null : (long) f.them.dealt;
    }

    /** The damage dealt in the open fight with {@code opponent}: the local player's hitsplats on that opponent, the
     *  ancient godsword special's delayed hit, and poison, venom and burn only with {@code unowned}; null without that
     *  fight or an attack in it. */
    public synchronized Long dealt(String opponent, boolean unowned)
    {
        var f = attacked(opponent);
        return f == null ? null : (long) (unowned ? f.me.dealt : f.me.dealt - f.me.unowned);
    }

    /** The items read when the open fight with {@code opponent} began; null without that fight. */
    public synchronized FightItems items(String opponent)
    {
        var f = fights.get(opponent);
        return f == null ? null : f.items;
    }

    public synchronized int inFlight(String opponent, boolean ours, int before)
    {
        var f = fights.get(opponent);
        return f == null ? -1 : f.inFlight(ours, before);
    }

    public synchronized boolean ended(String opponent, boolean ours, int tick)
    {
        var f = fights.get(opponent);
        return f != null && (ours ? f.me : f.them).ended == tick;
    }

    /** The local player's special energy read at this GameTick: a fall from the last read is decided at the next tick
     *  ({@link #spent}). */
    public synchronized void energy(int value)
    {
        fallTick = energy > value ? client.getTickCount() : -1;
        fall = energy - value;
        energy = value;
    }

    /** The local player died and no fight settled it: each open fight in which the opponent attacked is kept as a
     *  death. */
    public synchronized void died()
    {
        try
        {
            for (var f : new ArrayList<>(fights.values())) if (f.them.attacks > 0) close(f, "died", null, "result=died");
        }
        catch (RuntimeException ex)
        {
        }
    }

    /** The open fight with {@code opponent} when it has an attack; null otherwise. */
    private PerfFight attacked(String opponent)
    {
        var f = fights.get(opponent);
        return f == null || f.me.attacks + f.them.attacks == 0 ? null : f;
    }

    /** Logout or shutdown: open fights are kept as Partial. */
    public synchronized void reset()
    {
        try
        {
            for (var f : new ArrayList<>(fights.values())) close(f, "partial", null, "reset");
        }
        catch (RuntimeException ex)
        {
        }
        fights.clear();
        splats.clear();
        over.clear();
        magicXp = hpTick = hpTickBefore = vengTick = hurtTick = energy = fallTick = delay = -1;
        veng = false;
    }

    /** The newest {@code max} fights to show, oldest first: the open ones and those ended in the last 3 s (until the
     *  same opponent's next fight), each with its opponent, world and both sides' values. */
    public synchronized List<FightLog.Fight> live(int max)
    {
        prune();
        List<FightLog.Fight> out = new ArrayList<>();
        for (var f : shown) out.add(new FightLog.Fight(0, f.opponent, "", f.world, f.stats(true), f.stats(false)));
        return out.subList(max(0, out.size() - max), out.size());
    }

    /** The latest stored fight of any character; null for none. */
    public FightLog.Fight last()
    {
        return fightLog.last();
    }

    /** The fights FightMonitor holds whole (a running tournament match's, in the arena), by opponent; null holds
     *  none. */
    public void setHold(Predicate<String> hold)
    {
        this.hold = hold == null ? n -> false : hold;
    }

    synchronized PerfFight fight(String opponent)
    {
        return fights.get(opponent);
    }

    /** The opponent's fight; after 35 ticks without an attack or hit a new one, the old kept as Partial, unless the
     *  fight is held; a held fight whose hold has ended is kept as Partial too. */
    private PerfFight open(String name, int tick)
    {
        var f = fights.get(name);
        boolean held = held(name);
        if (f != null && !held && (f.held || tick - f.lastTick >= WINDOW))
        {
            close(f, "partial", null, f.held ? "left_arena" : "idle_gap=" + (tick - f.lastTick));
            f = null;
        }
        if (f == null)
        {
            int world = client.getWorld();
            boolean lms = client.getVarbitValue(VarbitID.BR_INGAME) != 0;
            boolean arena = KitRouter.ARENA_WORLDS.contains(world);
            int def = lms ? client.getBoostedSkillLevel(Skill.DEFENCE) : client.getRealSkillLevel(Skill.DEFENCE);
            f = new PerfFight(name, world, lms, arena, def, client.getBoostedSkillLevel(Skill.HITPOINTS), tick,
                this::stats);
            f.build = PerfFight.build(lms, client.getVarbitValue(VarbitID.BR_ACTIVE_BUILD_PLAYER), arena, def);
            f.items = FightItems.read(client, tick);
            fights.put(name, f);
            shown.removeIf(x -> x.opponent.equals(name) && endedAt.remove(x) != null);
            prune();
            shown.add(f);
            log.info("[Perf] fight start opponent={} world={} tick={}", name, world, tick);
        }
        if (held) f.held = true;
        return f;
    }

    /** Whether FightMonitor holds the fight against {@code opponent} now; a fault holds nothing. */
    private boolean held(String opponent)
    {
        try
        {
            return hold.test(opponent);
        }
        catch (RuntimeException ex)
        {
            return false;
        }
    }

    /** Drops the fights that ended 3 s ago or more. */
    private void prune()
    {
        long now = clock.getAsLong();
        shown.removeIf(f -> {
            Long at = endedAt.get(f);
            if (at == null || now - at < SHOWN_MS) return false;
            endedAt.remove(f);
            return true;
        });
    }

    /** Ends {@code f} for {@code reason}, logged with each side's attacks: kept with this computer's fights when it
     *  had an attack, and shown 3 s more. */
    private void close(PerfFight f, String result, String style, String reason)
    {
        fights.remove(f.opponent);
        endedAt.put(f, clock.getAsLong());
        if ("died".equals(result)) over.put(f.opponent, client.getTickCount());
        log.info("[Perf] fight end opponent={} {} my_attacks={} their_attacks={}", f.opponent, reason, f.me.attacks,
            f.them.attacks);
        if (f.me.attacks + f.them.attacks > 0)
        {
            var x = new FightLog.Fight(clock.getAsLong() / 1000, f.opponent, result, f.world,
                f.stats(true), f.stats(false));
            x.self = myName == null ? "" : myName;
            x.style = style == null ? "" : style;
            fightLog.add(x);
        }
    }

    /** Each hitsplat on the local player of {@code tick} not yet given to a fight, given to one, counted in its damage
     *  taken: the only open fight's; a rebound of the local player's hit on one opponent that tick is theirs; else the
     *  only fight whose opponent has an attack landing on it; of several, the one whose attack can deal it, else the
     *  earliest attack; with none, the nearest expected landing, else the opponent who attacked last (a guess, kept out
     *  of the fight log). The damage on us that tick before each fight's first hit, by fight. */
    private Map<PerfFight, Integer> credit(int tick, List<PerfFight.Splat> all, Player me)
    {
        Map<PerfFight, Integer> before = new HashMap<>(), used = new HashMap<>();
        int seen = 0;
        for (var s : all)
        {
            if (s.actor != me) continue;
            var f = s.to;
            if (f == null && !fights.isEmpty())
            {
                f = fights.size() == 1 ? fights.values().iterator().next() : rebound(s, all, me);
                if (f == null) f = due(tick, s, used);
                if (f == null)
                {
                    int best = Integer.MAX_VALUE;
                    for (var g : fights.values())
                    {
                        int d = g.gap(tick);
                        if (d < best)
                        {
                            best = d;
                            f = g;
                        }
                    }
                    if (f == null) f = latest();
                    s.guess = true;
                }
                s.to = f;
                f.them.dealt += s.amount;
                f.lastTick = max(f.lastTick, tick);
            }
            if (f != null) before.putIfAbsent(f, seen);
            seen += s.amount;
        }
        return before;
    }

    /** The fight whose opponent took the local player's hit that tick that {@code s} rebounds (75%, at least 1, or 10%
     *  plus one of it); null for none or several. */
    private PerfFight rebound(PerfFight.Splat s, List<PerfFight.Splat> all, Player me)
    {
        PerfFight one = null;
        for (var in : all)
        {
            var f = in.actor == me ? null : fights.get(in.actor.getName());
            if (f == null || s.amount != max(1, in.amount * 3 / 4) && s.amount != in.amount / 10 + 1) continue;
            if (one != null && one != f) return null;
            one = f;
        }
        return one;
    }

    /** The fight one of whose opponent's attacks lands on {@code tick} with a hitsplat not yet given ({@code used}): the
     *  only one; of several, the only one whose attack can deal {@code s}, else the earliest attack's (a guess); null
     *  for none. */
    private PerfFight due(int tick, PerfFight.Splat s, Map<PerfFight, Integer> used)
    {
        PerfFight pick = null;
        int at = Integer.MAX_VALUE, n = 0, can = 0;
        for (int pass = 0; pass < 2 && pick == null; pass++)
        {
            for (var f : fights.values())
            {
                int[] e = f.due(tick, used.getOrDefault(f, 0));
                if (e == null) continue;
                if (pass == 0)
                {
                    n++;
                    if (e[1] >= s.amount) can++;
                    continue;
                }
                if ((can == 0 || e[1] >= s.amount) && e[0] < at)
                {
                    at = e[0];
                    pick = f;
                }
            }
            if (n == 0) return null;
        }
        used.merge(pick, 1, Integer::sum);
        s.guess = n > 1 && can != 1;
        return pick;
    }

    /** A fall of {@code size} in the local player's special energy seen at {@code tick}, given to one of the local
     *  player's attacks with no fall yet: once the delay is known, the attack it points to; before, the attack on the
     *  tick before when it has a special animation, else the one on {@code tick}, else the one on the tick before. A
     *  granite maul special counts round(size / 500) specials, 1 or 2; any other attack one. The delay is learned from
     *  the first fall given to an attack with a special animation. */
    private void spent(int tick, int size)
    {
        PerfFight.Pending at = null, late = null;
        for (var f : fights.values())
        {
            if (at == null) at = f.own(tick);
            if (late == null) late = f.own(tick - 1);
        }
        var e = delay == 0 ? at : delay == 1 ? late
            : late != null && PerfFight.special(late.anim) && late.specials == 0 ? late : at != null ? at : late;
        if (e != null && e.specials > 0) e = null;
        if (e != null && delay < 0 && PerfFight.special(e.anim)) delay = tick - e.tick;
        if (e != null) e.spent(e.gmaul ? max(1, min(2, round(size / 500f))) : 1);
    }

    /** The fight whose opponent attacked the local player last, else the one active last. */
    private PerfFight latest()
    {
        PerfFight best = null;
        for (var f : fights.values())
        {
            if (best == null || f.hitBy > best.hitBy || f.hitBy == best.hitBy && f.lastTick > best.lastTick) best = f;
        }
        return best;
    }

    /** The local player now: boosted levels, active prayers, worn items, ring and ammo, Prayer level and Zeal,
     *  hitpoints and Hitpoints level. */
    private PerfFight.Self self()
    {
        int[] lv = new int[LEVELS.length], gear = new int[KitType.values().length];
        for (int i = 0; i < lv.length; i++) lv[i] = client.getBoostedSkillLevel(LEVELS[i]);
        int prayers = 0;
        for (int b = 0; b < PerfCalc.PRAYERS.length; b++)
        {
            if (client.getVarbitValue(PerfCalc.PRAYERS[b].getVarbit()) == 1) prayers |= 1 << b;
        }
        var c = client.getItemContainer(InventoryID.WORN);
        for (int i = 0; i < gear.length; i++) gear[i] = worn(c, i);
        var s = new PerfFight.Self(lv, prayers, gear, worn(c, EquipmentInventorySlot.RING.getSlotIdx()),
            worn(c, EquipmentInventorySlot.AMMO.getSlotIdx()), client.getRealSkillLevel(Skill.PRAYER), zeal());
        s.hp = client.getBoostedSkillLevel(Skill.HITPOINTS);
        s.hpLv = client.getRealSkillLevel(Skill.HITPOINTS);
        return s;
    }

    private boolean zeal()
    {
        return client.getVarbitValue(VarbitID.PRAYER_ZEAL_UNLOCKED) != 0 && client.getRealSkillLevel(Skill.ATTACK) >= 75
            && client.getRealSkillLevel(Skill.STRENGTH) >= 75;
    }

    /** The item id worn in equipment slot {@code slot}, -1 for none; slots 0-11 are KitType's. */
    private static int worn(ItemContainer c, int slot)
    {
        Item i = c == null ? null : c.getItem(slot);
        return i == null || i.getId() < 0 ? -1 : i.getId();
    }

    /** An item's 13 equipment bonuses, in RuneLite's order; null when unknown. */
    private int[] stats(int id)
    {
        var s = itemManager.getItemStats(id);
        var e = s == null ? null : s.getEquipment();
        return e == null ? null : new int[]{e.getAstab(), e.getAslash(), e.getAcrush(), e.getAmagic(), e.getArange(),
            e.getDstab(), e.getDslash(), e.getDcrush(), e.getDmagic(), e.getDrange(), e.getStr(), e.getRstr(), (int) e.getMdmg()};
    }
}
