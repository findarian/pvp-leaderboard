package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.perf.*;
import com.pvp.leaderboard.util.*;
import java.util.*;
import java.util.function.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.client.game.*;
import net.runelite.client.util.*;
import static com.pvp.leaderboard.util.JsonLenient.*;

/**
 * The open game in the game: its opponent in the scene, the fight with them and its result with the tracker's
 * figures and whether the kit matched at the fight's start, the leave, logout or opponent's leave that forfeits it,
 * the in-combat reports, and the check of the arena kit last read for the event's build. A decision that leaves the
 * game open watches it for its next fight. Every finished fight still goes to the tracker. Runs on the client thread.
 */
public final class MatchWatch implements FightMonitor.PerfSink {
    /** The most tiles between the player and the opponent's last tile for their leaving to forfeit the game. */
    static final int NEAR = 10;
    /** Ticks after the last hit between the two that they are still in combat. */
    static final int COMBAT_TICKS = 17;
    static final long IN_COMBAT_MS = 30_000L;
    static final String LEAVE = "Are you sure you wish to quit this Duel?";
    public static final String UNREAD = "The plugin hasn't read your kit yet — open your kit tab";
    public static final String STALE = "Your kit changed since the plugin last read it — open your kit tab";

    private final Client client;
    private final TourneySvc svc;
    private final PerfTracker perf;
    private final KitStore store;
    private final KitReader reader;
    private final GearMatcher matcher = new GearMatcher(ItemVariationMapping::map, this::isRune);
    private final LongSupplier clock;
    /** The game watched, its opponent's name key, the opponent in the scene and their name there, and the build last
     *  picked on the duel screen. */
    private String sid, key, name, build;
    private Player opponent;
    private boolean fought, sent;
    /** Whether the kit matched at the fight's start; null without a kit to check or before the fight. */
    private Boolean kitOk;
    private int lastHit = -1, goneTick = -1;
    private long inCombatAt;
    private WorldPoint goneAt;
    /** The rune pouch's runes, once read. */
    private Set<Integer> runes;
    /** The last decision looked at, and the check's shape last drawn. */
    private JsonObject decided;
    private String kitShape;
    private volatile GearDiff check;

    public MatchWatch(Client client, TourneySvc svc, PerfTracker perf, KitStore store, KitReader reader, LongSupplier clock) {
        this.client = client;
        this.svc = svc;
        this.perf = perf;
        this.store = store;
        this.reader = reader;
        this.clock = clock;
    }

    /** An OSRS name's key: case-blind, with space, - and _ alike. */
    public static String key(String name) {
        return NameUtils.canonicalKey(name).replace('_', ' ').replace('-', ' ');
    }

    /** The opponent to outline: in the scene until the two fight; null otherwise. */
    public Player opponent() {
        return fought || sent ? null : opponent;
    }

    /** The registered event's kit, while its Kit check is On, against the kit last read for its build; null when none
     *  was read or there is none. */
    public GearDiff check() {
        return check;
    }

    // ---------------------------------------------------------------- the tracker

    public Map<String, String> finish(String opp, String result, String style) {
        boolean ours = watching(opp);
        var before = ours ? perf.last() : null;
        var stats = perf.finish(opp, result, style(style));
        if (ours) report("tie".equals(result) ? "draw" : result, stats, before, null);
        return stats;
    }

    public int inFlight(String opp, boolean ours, int before) {
        return perf.inFlight(opp, ours, before);
    }

    public boolean ended(String opp, boolean ours, int tick) {
        return perf.ended(opp, ours, tick);
    }

    public void died(String style) {
        perf.died(style(style));
    }

    public void energy(int value) {
        perf.energy(value);
    }

    /** The style a fight is kept with: the event's while the player is in a running one, else {@code own}. */
    private String style(String own) {
        return svc.running(svc.registered()) ? StreakBucket.EVENT.bucketKey : own;
    }

    private boolean watching(String opp) {
        return sid != null && !sent && opp != null && key.equals(key(opp));
    }

    /** The game's result, with the tracker's figures for the fight just closed (when {@code before} is no longer the
     *  last stored fight), {@code forfeit} when given and, with a kit to check, whether it matched at the fight's start
     *  (now, without a fight). */
    private void report(String result, Map<String, String> stats, FightLog.Fight before, String forfeit) {
        sent = true;
        var f = perf.last();
        f = f == before ? null : f;
        Boolean ok = kitOk != null ? kitOk : kitNow();
        svc.send("tournament/result", "sid", sid, "result", result, "v", PvpConsts.VERSION,
            "ed", whole(stats, "pf_ed"), "oed", whole(stats, "pf_oed"),
            "dmg", f == null || f.damage(true) < 0 ? null : f.damage(true),
            "taken", f == null || f.damage(false) < 0 ? null : f.damage(false), "forfeit", forfeit, "kit_ok", ok);
    }

    /** Whether the kit last read for the event's build matches now, with the build last picked; null without a kit
     *  to check. */
    private Boolean kitNow() {
        GearSet set = svc.checkedKit();
        if (set == null) return null;
        GearDiff d = matcher.match(set, store.get(set.build), build);
        return d != null && d.ok;
    }

    private static Integer whole(Map<String, String> stats, String k) {
        try {
            return stats == null ? null : (int) Math.round(Double.parseDouble(stats.get(k)));
        }
        catch (RuntimeException e) {
            return null;
        }
    }

    /** The open fight ends as {@code forfeit}: the tracker closes it with {@code result}. */
    private void forfeit(String result, String forfeit) {
        var before = perf.last();
        report(result, name == null ? null : perf.finish(name, result, style(null)), before, forfeit);
    }

    // ---------------------------------------------------------------- game events

    /** After the fight tracking's tick. */
    public void tick() {
        var m = svc.match();
        String s = m == null ? null : optString(m, "sid"), opp = m == null ? null : optString(m, "opponent");
        if (!Objects.equals(s, sid)) target(s, opp);
        else if (opp != null && !key(opp).equals(key)) follow(opp);
        var d = svc.decided();
        if (d != decided) {
            decided = d;
            if (sid != null && sid.equals(optString(d, "sid")) && optBool(d, "open", false)) watchAgain();
        }
        String picked = reader.selectedBuild();
        if (picked != null) build = picked;
        int tick = client.getTickCount();
        if (goneTick >= 0 && tick >= goneTick + 2) {
            Player me = client.getLocalPlayer();
            if (!sent && me != null && me.getWorldLocation().distanceTo(goneAt) <= NEAR) forfeit("win", "opponent_left");
            goneTick = -1;
        }
        long now = clock.getAsLong();
        if (sid != null && !sent && lastHit >= 0 && tick - lastHit <= COMBAT_TICKS && now - inCombatAt >= IN_COMBAT_MS) {
            inCombatAt = now;
            svc.send("tournament/in_combat", "sid", sid);
        }
        kitCheck(picked);
    }

    /** A new open game, or none. */
    private void target(String s, String opp) {
        sid = s;
        build = null;
        watchAgain();
        follow(opp);
    }

    /** The game's opponent is {@code opp}: looked for once in the scene, then followed by spawns. */
    private void follow(String opp) {
        key = opp == null ? null : key(opp);
        opponent = null;
        name = null;
        var wv = client.getTopLevelWorldView();
        if (key != null && wv != null) for (Player p : wv.players()) spawned(p);
    }

    /** The game's next fight is watched as its first was. */
    private void watchAgain() {
        fought = sent = false;
        kitOk = null;
        lastHit = goneTick = -1;
        inCombatAt = 0;
    }

    public void spawned(Player p) {
        if (key == null || p == null || p == client.getLocalPlayer() || p.getName() == null || !key.equals(key(p.getName()))) return;
        opponent = p;
        name = p.getName();
    }

    public void despawned(Player p) {
        if (p == null || p != opponent) return;
        opponent = null;
        if (!fought || sent || client.getGameState() != GameState.LOGGED_IN) return;
        goneAt = p.getWorldLocation();
        goneTick = client.getTickCount();
    }

    /** A hit between the player and the opponent: the two are fighting. */
    public void hit(HitsplatApplied e) {
        Player me = client.getLocalPlayer();
        if (opponent == null || sent) return;
        if (e.getActor() == opponent && e.getHitsplat().isMine() || e.getActor() == me && opponent.getInteracting() == me) {
            if (!fought) kitOk = kitNow();
            fought = true;
            lastHit = client.getTickCount();
        }
    }

    /** The confirmed leave of a duel while fighting the opponent loses the game. */
    public void option(MenuOptionClicked e) {
        if (!fought || sent || goneTick >= 0 || e.getMenuAction() != MenuAction.WIDGET_CONTINUE || e.getParam1() != InterfaceID.Chatmenu.OPTIONS) return;
        var w = e.getWidget();
        var menu = client.getWidget(InterfaceID.Chatmenu.OPTIONS);
        var title = menu == null ? null : menu.getChild(0);
        if (w != null && title != null && "Yes".equals(Text.removeTags(w.getText())) && LEAVE.equals(Text.removeTags(title.getText())))
            forfeit("loss", "left");
    }

    /** A logout or the client's exit while fighting the opponent loses the game; true when that was sent. */
    public boolean quit() {
        if (!fought || sent) return false;
        forfeit("loss", "logout");
        return true;
    }

    /** The registered event's kit, while its Kit check is On, against the kit last read for its build with the build
     *  picked now, for the panel; the panel draws again when it changes. */
    private void kitCheck(String picked) {
        GearSet set = svc.checkedKit();
        GearDiff d = set == null ? null : matcher.match(set, store.get(set.build), picked);
        check = d;
        String shape = set == null ? null : d == null ? "unread" : d.ok + " " + d.stale + d.buildOk + d.spellbookOk + d.missing + d.extra;
        if (!Objects.equals(shape, kitShape)) {
            kitShape = shape;
            svc.fire();
        }
    }

    /** Whether {@code id} is a rune the rune pouch takes. */
    private boolean isRune(int id) {
        if (runes == null) {
            var e = client.getEnum(EnumID.RUNEPOUCH_RUNE);
            if (e == null) return false;
            runes = new HashSet<>();
            for (int v : e.getIntVals()) runes.add(v);
        }
        return runes.contains(id);
    }
}
