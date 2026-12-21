package com.pvp.leaderboard.tournament;

import lombok.*;
import com.google.gson.*;
import java.util.*;
import java.util.function.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;
import net.runelite.client.game.*;
import net.runelite.client.util.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static net.runelite.api.GrandExchangeOfferState.*;
import static java.lang.Math.*;

/** The running From Scratch event's gate, gains, drops, deaths, uses, sales, bank and trades, sent through
 *  {@link TfsSvc}. A use is a change of form - an inventory or worn slot that holds another item after a tick than
 *  before it, as many of it, or an item lost as one of its variation group arrives - or an item that leaves; each only
 *  for what no key take, pickup, drop, death, deposit, withdrawal, trade, sell offer or move between the carried
 *  containers accounts for. Drops, pick-ups and a death's losses carry the tile the items lay on; a drop before the start
 *  is the gate's. A player kill's loot carries the kill's time, world and the killed player's tile; the loot of a
 *  teammate's kill is taken and not sent. */
@RequiredArgsConstructor
public final class TfsWatch {
    static final int[] KEYS = {ItemID.WILDY_LOOT_KEY0, ItemID.WILDY_LOOT_KEY1, ItemID.WILDY_LOOT_KEY2,
        ItemID.WILDY_LOOT_KEY3, ItemID.WILDY_LOOT_KEY4};
    static final int[] KEY_INVS = {InventoryID.DEADMAN_LOOT_INV0, InventoryID.DEADMAN_LOOT_INV1,
        InventoryID.DEADMAN_LOOT_INV2, InventoryID.DEADMAN_LOOT_INV3, InventoryID.DEADMAN_LOOT_INV4};
    static final int TRADE_OTHER = InventoryID.TRADEOFFER | 0x8000;
    /** The rune pouch's slots: the varbit of each one's rune and of its amount. */
    static final int[] POUCH_RUNES = {VarbitID.RUNE_POUCH_TYPE_1, VarbitID.RUNE_POUCH_TYPE_2, VarbitID.RUNE_POUCH_TYPE_3,
        VarbitID.RUNE_POUCH_TYPE_4, VarbitID.RUNE_POUCH_TYPE_5, VarbitID.RUNE_POUCH_TYPE_6},
        POUCH_AMOUNTS = {VarbitID.RUNE_POUCH_QUANTITY_1, VarbitID.RUNE_POUCH_QUANTITY_2, VarbitID.RUNE_POUCH_QUANTITY_3,
            VarbitID.RUNE_POUCH_QUANTITY_4, VarbitID.RUNE_POUCH_QUANTITY_5, VarbitID.RUNE_POUCH_QUANTITY_6};
    /** The rune pouch among the carried containers. */
    private static final int POUCH = -1;
    static final WorldArea FEROX = new WorldArea(3117, 3611, 39, 35, 0);
    /** Starts a line of the gate's box that is drawn red; it is not drawn itself. */
    public static final String RED = "\1";
    static final String DEPOSIT = "Bank everything you carry and wear to start";
    /** The kill of a teammate: its loot is taken and not sent. */
    static final JsonObject MATE = new JsonObject();
    static final long LOOT_MS = 180_000L;
    /** Ticks after a login or hop before a container the game has not sent counts as empty. */
    static final int SETTLE_TICKS = 3;
    /** Ticks a ground item's tile and a bank change wait for the carried items' change they explain. */
    static final int WINDOW = 3;
    /** Ticks after the player's death in which the items they lose are its losses. */
    static final int DEATH_TICKS = 10;
    /** Ticks from one start sent to the next. */
    static final int RETRY_TICKS = 9;
    private final Client client;
    private final IntUnaryOperator canon;
    private final TfsSvc svc;
    private final TfsSvc.Hold hold;
    private final IntPredicate odd;
    LongSupplier now = System::currentTimeMillis;
    /** This tick: the carried items in and out, the inventory's own losses, the player's ground items in and out and
     *  every ground item gone; the bank's items out and in, kept {@code WINDOW} ticks until a carried change takes them. */
    private Map<Integer, Integer> gain = map(), loss = map(), drop = map(), spawn = map(), despawn = map(), picked = map(), out = map(),
        in = map(), trade = map(), give = map(), bank;
    /** The tile each of the player's ground items appeared on this tick, and of each item gone from the ground in the
     *  last {@code WINDOW} ticks the tile nearest the player, with the tick it went in {@code laid}. */
    private final Map<Integer, WorldPoint> spawnAt = new HashMap<>(), lay = new HashMap<>();
    private final Map<Integer, Integer> laid = new HashMap<>();
    /** Where the player last died, and its world. */
    private WorldPoint deadAt;
    private int deadWorld;
    private final Map<Integer, Integer> expected = map();
    /** Withdrawals sent from the carried items with the bank open that its own change has not shown yet; gains of an
     *  item the player dropped at the gate that came with no ground item gone, held a tick for one. */
    private final Map<Integer, Integer> wout = map(), wait = map();
    /** The inventory, worn items, looting bag and rune pouch as last seen, slot by slot (one not seen since the login is
     *  absent), and those that changed this tick as they were before it. */
    private final Map<Integer, Item[]> carry = new HashMap<>(), start = new HashMap<>();
    private final Map<Integer, Map<Integer, Integer>> keys = new HashMap<>(), taken = new HashMap<>();
    /** The Grand Exchange slots as last seen: item, total, price, sold, coins. */
    private final Map<Integer, long[]> offers = new HashMap<>();
    /** The items of this tick's sell offers. */
    private final Set<Integer> sold = new HashSet<>();
    /** Each key's kill ({@link TfsSvc#kill}, or {@code MATE}). */
    private final JsonObject[] kill = new JsonObject[5];
    private final int[] arrived = new int[5];
    private final boolean[] held = new boolean[5];
    /** Loot on the floor: {id, qty, src, kill, at}. */
    private final List<Object[]> floor = new ArrayList<>();
    private String partner;
    private volatile String gated;
    private JsonObject lootKill;
    /** The gate box's lines; {@code null} while there is no gate. */
    private String[] lines;
    private int tick, lootTick = -9, pullTick = -9, tradeTick = -9, dead = -99, settle, retry, boxes, bankTick, heartTick = -9, heartMagic;
    /** The gate's box is held again from this tick on. */
    private volatile int back;
    private boolean pullBank, box, fresh, deadWild, deposit, banking;

    @Subscribe(priority = 1)
    public void onGameStateChanged(GameStateChanged e) {
        var s = e.getGameState();
        if (s == GameState.LOGGED_IN) {
            if (fresh) settle = SETTLE_TICKS;
            fresh = false;
        }
        else if (s != GameState.LOADING) {
            fresh = true;
            banking = false;
        }
        if (s == GameState.LOGIN_SCREEN) {
            gated = null;
            carry.clear();
            start.clear();
            offers.clear();
            svc.logout();
        }
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged e) {
        int id = e.getContainerId();
        Item[] items = items(e.getItemContainer());
        var now = count(items);
        if (id == InventoryID.INV || id == InventoryID.WORN || id == InventoryID.LOOTING_BAG) carry(id, items);
        else if (id == InventoryID.BANK) bank(now);
        else if (id == TRADE_OTHER) trade = now;
        else if (id == InventoryID.TRADEOFFER) give = now;
        for (int i = 0; i < 5; i++) {
            if (id != KEY_INVS[i]) continue;
            var was = keys.put(i, now);
            if (was != null) diff(was, now, map(), taken.computeIfAbsent(i, k -> map()));
        }
    }

    @Subscribe
    public void onPlayerLootReceived(PlayerLootReceived e) {
        Player p = e.getPlayer();
        lootKill = svc.mate(p.getName()) != null ? MATE : TfsSvc.kill(now.getAsLong() / 1000L, client.getWorld(), p.getWorldLocation());
        lootTick = tick;
        for (int i = 0; i < 5; i++) if (held[i] && kill[i] == null && tick - arrived[i] <= 1) kill[i] = lootKill;
        loot(e.getItems(), "floor", lootKill);
    }

    @Subscribe
    public void onNpcLootReceived(NpcLootReceived e) {
        loot(e.getItems(), "npc", null);
    }

    @Subscribe
    public void onItemSpawned(ItemSpawned e) {
        if (own(e.getItem(), spawn)) spawnAt.put(canon.applyAsInt(e.getItem().getId()), e.getTile().getWorldLocation());
    }

    @Subscribe
    public void onItemDespawned(ItemDespawned e) {
        TileItem i = e.getItem();
        int id = canon.applyAsInt(i.getId());
        add(picked, id, i.getQuantity());
        Player me = client.getLocalPlayer();
        lay.merge(id, e.getTile().getWorldLocation(), (a, b) -> me == null || a.distanceTo(me.getWorldLocation()) <= b.distanceTo(me.getWorldLocation()) ? a : b);
        laid.put(id, tick);
        own(i, despawn);
    }

    @Subscribe
    public void onMenuOptionClicked(MenuOptionClicked e) {
        if ("Invigorate".equals(e.getMenuOption()) && (e.getItemId() == ItemID.IMBUED_HEART || e.getItemId() == ItemID.SATURATED_HEART)) {
            heartTick = tick;
            heartMagic = client.getBoostedSkillLevel(Skill.MAGIC);
        }
        int w = e.getParam1();
        if (w == InterfaceID.WildyLootChest.WITHDRAWBANK || w == InterfaceID.WildyLootChest.WITHDRAWINV) {
            pullTick = tick;
            pullBank = w == InterfaceID.WildyLootChest.WITHDRAWBANK;
        }
    }

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded e) {
        if (e.getGroupId() == InterfaceID.BANK_DEPOSITBOX) box = true;
        if (e.getGroupId() == InterfaceID.BANKMAIN) banking = true;
        if (e.getGroupId() != InterfaceID.TRADECONFIRM) return;
        Widget w = client.getWidget(InterfaceID.Tradeconfirm.TRADEOPPONENT);
        partner = w == null ? null : partner(w.getText());
    }

    @Subscribe
    public void onWidgetClosed(WidgetClosed e) {
        if (e.getGroupId() == InterfaceID.BANK_DEPOSITBOX) box = false;
        if (e.getGroupId() == InterfaceID.BANKMAIN) banking = false;
    }

    @Subscribe
    public void onChatMessage(ChatMessage e) {
        if (e.getType() != ChatMessageType.TRADE || !"Accepted trade.".equals(e.getMessage())) return;
        String tid = counting();
        if (tid != null && partner != null && !(trade.isEmpty() && give.isEmpty())) svc.trade(tid, partner, json(trade), json(give));
        trade = map();
        give = map();
        partner = null;
        tradeTick = tick;
    }

    @Subscribe
    public void onActorDeath(ActorDeath e) {
        if (e.getActor() != client.getLocalPlayer()) return;
        dead = tick;
        deadWild = wild();
        deadAt = e.getActor().getWorldLocation();
        deadWorld = client.getWorld();
    }

    /** A sell offer's units sold since the slot was last seen and their coins; an offer first seen partly sold in a
     *  slot not seen empty since the login only from then on. */
    @Subscribe
    public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged e) {
        var o = e.getOffer();
        var s = o.getState();
        if (s == EMPTY && client.getGameState() != GameState.LOGGED_IN) return;
        long[] cur = {o.getItemId(), o.getTotalQuantity(), o.getPrice(), o.getQuantitySold(), o.getSpent()}, was = offers.put(e.getSlot(), cur);
        if (s != SELLING && s != SOLD && s != CANCELLED_SELL) return;
        int id = canon.applyAsInt(o.getItemId());
        sold.add(id);
        boolean same = was != null && was[0] == cur[0] && was[1] == cur[1] && was[2] == cur[2];
        long q = cur[3] - (same ? was[3] : 0);
        String tid = counting();
        if (tid != null && q > 0 && (same || was != null && was[1] == 0)) svc.sale(tid, id, q, cur[4] - (same ? was[4] : 0));
    }

    @Subscribe
    public void onGameTick(GameTick t) {
        tick++;
        if (tick - heartTick <= 3 && client.getBoostedSkillLevel(Skill.MAGIC) > heartMagic) {
            heartTick = -9;
            String c = counting();
            if (c != null) svc.fee(c, "heart");
        }
        if (settle > 0) settle--;
        String tid = playing();
        if (tid != null && !fresh && settle == 0) {
            for (int id : new int[]{InventoryID.INV, InventoryID.WORN}) carry.computeIfAbsent(id, k -> items(client.getItemContainer(k)));
            pouch();
        }
        if (tid != null) {
            Item[] was = start.get(InventoryID.INV);
            if (was != null) diff(count(was), count(carry.get(InventoryID.INV)), map(), drop);
            if (svc.started(tid)) settle(tid);
            else drops(tid, "gate", drop);
        }
        start.clear();
        gain = map();
        loss = map();
        drop = map();
        spawn = map();
        despawn = map();
        picked = map();
        if (tick - bankTick >= WINDOW) {
            out = map();
            in = map();
        }
        sold.clear();
        taken.clear();
        spawnAt.clear();
        laid.values().removeIf(at -> tick - at >= WINDOW);
        lay.keySet().retainAll(laid.keySet());
        gate(tid);
        Player me = client.getLocalPlayer();
        svc.safe(!wild() || me != null && FEROX.contains(me.getWorldLocation()));
        svc.tick();
    }

    /** The trade partner's name in the confirm screen's text: what follows its last colon. */
    static String partner(String text) {
        String s = Text.removeTags(text.replace("<br>", " "));
        return s.substring(s.lastIndexOf(':') + 1).trim();
    }

    private String counting() {
        String tid = playing();
        return tid != null && svc.started(tid) ? tid : null;
    }

    /** The running event, unless another character of this install plays it. */
    private String playing() {
        String tid = svc.active();
        return tid == null || svc.other(tid) ? null : tid;
    }

    private boolean wild() {
        return client.getVarbitValue(VarbitID.INSIDE_WILDERNESS) == 1;
    }

    /** The gate of {@code tid}, the running event: the start once the inventory and worn items are empty, the player
     *  is inside Ferox on the event's world and its play time has come, {@code RETRY_TICKS} after the last one at the
     *  soonest; until then its box with what is missing, the countdown in its title ("underway" once the play time has
     *  come), the player's team as its second line, the deposit line marked {@code RED}, and Leave event, which leaves
     *  the event; the box is held again {@code RETRY_TICKS} after that press while the event stays. A box held before
     *  the last one has no lines. */
    private void gate(String tid) {
        if (tid == null || svc.started(tid)) {
            gated = null;
            lines = null;
            return;
        }
        var f = svc.team(tid);
        int world = optInt(f, "world", 0);
        String starts = TfsSvc.startsIn(f, now.getAsLong());
        Player me = client.getLocalPlayer();
        boolean empty = empty(InventoryID.INV) && empty(InventoryID.WORN),
            there = me != null && FEROX.contains(me.getWorldLocation()) && (world <= 0 || client.getWorld() == world);
        if (empty && there && starts == null && tick >= retry) {
            retry = tick + RETRY_TICKS;
            svc.start(tid);
            var b = client.getItemContainer(InventoryID.BANK);
            bank = b == null ? null : count(b.getItems());
            gated = null;
            lines = null;
            return;
        }
        boolean solo = optInt(f, "size", 0) == 1;
        List<String> l = new ArrayList<>(List.of((solo ? TfsSvc.SOLO : TfsSvc.LABEL) + (starts == null ? ", underway" : ", s" + starts.substring(1))));
        if (!solo) l.add("You're Team " + optInt(f, "team", 0));
        deposit = !empty;
        if (deposit) l.add(RED + DEPOSIT);
        if (!there) l.add("Go to Ferox Enclave on world " + world);
        if (odd.test(world)) l.add("World " + world + " is not a normal world.");
        lines = l.toArray(new String[0]);
        if (tid.equals(gated) || tick < back) return;
        gated = tid;
        int n = ++boxes;
        hold.hold(() -> n == boxes ? lines : null, "Leave event", () -> {
            svc.leave(tid);
            gated = null;
            back = tick + RETRY_TICKS;
        });
    }

    /** Whether the gate holds with the deposit line on its box. */
    public boolean depositing() {
        return gated != null && deposit;
    }

    private boolean empty(int id) {
        var c = client.getItemContainer(id);
        return c == null ? !fresh && settle == 0 : count(c.getItems()).isEmpty();
    }

    /** Carried container {@code id} as it is now; one seen before keeps how it was when the tick began. */
    private void carry(int id, Item[] now) {
        Item[] was = carry.put(id, now);
        if (was != null) start.putIfAbsent(id, was);
    }

    /** The rune pouch's runes, as a carried container. */
    private void pouch() {
        List<Item> p = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            int q = client.getVarbitValue(POUCH_AMOUNTS[i]);
            if (q > 0) p.add(new Item(client.getEnum(EnumID.RUNEPOUCH_RUNE).getIntValue(client.getVarbitValue(POUCH_RUNES[i])), q));
        }
        carry(POUCH, p.toArray(new Item[0]));
    }

    /** The tick's frames: key takes, picked-up loot, drops, a death's losses, deposits, what the bank's changes do not
     *  cover with the bank open as a bank frame, then what is left of the carried items' changes as changes of form,
     *  gains inside the Wilderness (each ground item's tile taken once; one of a gate-dropped item with no tile waits a
     *  tick for it) and uses. */
    private void settle(String tid) {
        tiles(wait, lay).forEach((at, m) -> svc.entry(tid, "gain", json(m), null, false, at));
        lay.keySet().removeAll(wait.keySet());
        wait.clear();
        boolean wild = wild();
        start.forEach((id, was) -> diff(count(was), count(carry.get(id)), gain, loss));
        for (int i = 0; i < 5; i++) {
            if (take(gain, KEYS[i], 1) > 0 && wild) {
                arrived[i] = tick;
                held[i] = true;
                keys.remove(i);
                if (tick - lootTick <= 1) kill[i] = lootKill;
            }
            Map<Integer, Integer> lost = taken.get(i), took = map();
            if (lost != null && kill[i] != null) lost.forEach((id, q) -> add(took, id, take(gain, id, q)));
            if (!took.isEmpty()) entry(tid, "key", took, kill[i], false, null);
            if (take(loss, KEYS[i], 1) == 0) continue;
            var left = keys.remove(i);
            if (kill[i] != null && left != null && !left.isEmpty() && tick - pullTick <= 2) {
                entry(tid, "key", left, kill[i], pullBank, null);
                if (pullBank) left.forEach((id, q) -> add(expected, id, q));
            }
            kill[i] = null;
            held[i] = false;
        }
        despawn.forEach((id, q) -> {
            for (var f : floor) {
                int m = wild && (int) f[0] == id ? take(gain, id, min(q, (int) f[1])) : 0;
                if (m == 0) continue;
                f[1] = (int) f[1] - m;
                q -= m;
                entry(tid, (String) f[2], Map.of(id, m), (JsonObject) f[3], false, lay.get(id));
            }
        });
        new ArrayList<>(gain.keySet()).forEach(id -> take(loss, id, take(gain, id, loss.getOrDefault(id, 0))));
        drops(tid, "drop", loss);
        if (tick - dead <= DEATH_TICKS && !loss.isEmpty()) {
            if (deadWild) svc.death(tid, json(loss), deadAt, deadWorld);
            loss = map();
            dead = -99;
        }
        if (box && !loss.isEmpty()) {
            svc.bank(tid, new JsonArray(), json(loss));
            loss.forEach((id, q) -> add(expected, id, q));
            loss = map();
        }
        cover(out, gain);
        cover(in, loss);
        if (banking && !(gain.isEmpty() && loss.isEmpty())) {
            svc.bank(tid, json(gain), json(loss));
            gain.forEach((id, q) -> add(wout, id, q));
            loss.forEach((id, q) -> add(expected, id, q));
            gain = map();
            loss = map();
        }
        if (tick - tradeTick == 1) {
            gain = map();
            loss = map();
        }
        loss.keySet().removeAll(sold);
        for (int c : new int[]{InventoryID.INV, InventoryID.WORN}) {
            Item[] was = start.get(c), cur = carry.get(c);
            for (int i = 0; was != null && i < min(was.length, cur.length); i++) {
                int a = id(was[i]), b = id(cur[i]), q = was[i].getQuantity();
                if (a < 0 || b < 0 || a == b || q != cur[i].getQuantity()) continue;
                int n = take(loss, a, min(q, gain.getOrDefault(b, 0) - picked.getOrDefault(b, 0)));
                take(gain, b, n);
                if (n > 0) svc.use(tid, a, b, n);
            }
        }
        new ArrayList<>(loss.keySet()).forEach(a -> new ArrayList<>(gain.keySet()).forEach(b -> {
            int n = ItemVariationMapping.map(a) == ItemVariationMapping.map(b) ? take(loss, a, gain.getOrDefault(b, 0)) : 0;
            take(gain, b, n);
            if (n > 0) svc.use(tid, a, b, n);
        }));
        if (wild) {
            gain.forEach((id, q) -> add(wait, id, lay.containsKey(id) || !svc.gated(id) ? 0 : q));
            gain.keySet().removeAll(wait.keySet());
            tiles(gain, lay).forEach((at, m) -> svc.entry(tid, "gain", json(m), null, false, at));
        }
        lay.keySet().removeAll(gain.keySet());
        loss.forEach((id, q) -> svc.use(tid, id, 0, q));
        floor.removeIf(f -> (int) f[1] == 0 || now.getAsLong() - (long) f[4] > LOOT_MS);
    }

    /** The player's items that appeared on the ground this tick as the inventory lost them, taken out of {@code from}:
     *  one {@code src} frame per tile. */
    private void drops(String tid, String src, Map<Integer, Integer> from) {
        var gone = map();
        spawn.forEach((id, q) -> add(gone, id, take(from, id, min(q, drop.getOrDefault(id, 0)))));
        tiles(gone, spawnAt).forEach((at, m) -> svc.drop(tid, src, json(m), at));
    }

    /** {@code items} by the tile each lay on, {@code null} for none. */
    private static Map<WorldPoint, Map<Integer, Integer>> tiles(Map<Integer, Integer> items, Map<Integer, WorldPoint> at) {
        Map<WorldPoint, Map<Integer, Integer>> out = new LinkedHashMap<>();
        items.forEach((id, q) -> add(out.computeIfAbsent(at.get(id), k -> map()), id, q));
        return out;
    }

    /** Key or floor loot of kill {@code k}, sent unless it is a teammate's. */
    private void entry(String tid, String src, Map<Integer, Integer> m, JsonObject k, boolean bank, WorldPoint at) {
        if (k != MATE) svc.entry(tid, src, json(m), k, bank, at);
    }

    private void loot(Collection<ItemStack> items, String src, JsonObject k) {
        if (counting() == null || !wild()) return;
        for (var s : items) floor.add(new Object[]{canon.applyAsInt(s.getId()), s.getQuantity(), src, k, now.getAsLong()});
    }

    private void bank(Map<Integer, Integer> now) {
        String tid = counting();
        if (tid == null) return;
        if (bank != null) {
            Map<Integer, Integer> i = map(), o = map();
            diff(bank, now, i, o);
            cover(expected, i);
            cover(wout, o);
            if (!i.isEmpty() || !o.isEmpty()) {
                svc.bank(tid, json(o), json(i));
                bankTick = tick;
            }
            i.forEach((id, q) -> add(in, id, q));
            o.forEach((id, q) -> add(out, id, q));
        }
        bank = now;
    }

    /** {@code i} into {@code m} when it is the player's own; whether it is. */
    private boolean own(TileItem i, Map<Integer, Integer> m) {
        boolean self = i.getOwnership() == TileItem.OWNERSHIP_SELF;
        if (self) add(m, canon.applyAsInt(i.getId()), i.getQuantity());
        return self;
    }

    private static Item[] items(ItemContainer c) {
        return c == null ? new Item[0] : c.getItems();
    }

    /** A slot's item as its canonical id; -1 for an empty slot. */
    private int id(Item i) {
        return i.getId() < 0 || i.getQuantity() < 1 ? -1 : canon.applyAsInt(i.getId());
    }

    private Map<Integer, Integer> count(Item[] items) {
        var m = map();
        for (Item i : items) if (id(i) >= 0) add(m, id(i), i.getQuantity());
        return m;
    }

    private static Map<Integer, Integer> map() {
        return new LinkedHashMap<>();
    }

    static <K> void add(Map<K, Integer> m, K id, int q) {
        if (q != 0) m.merge(id, q, Integer::sum);
    }

    /** What {@code by} and {@code m} share, out of both. */
    private static void cover(Map<Integer, Integer> by, Map<Integer, Integer> m) {
        new ArrayList<>(by.keySet()).forEach(id -> take(by, id, take(m, id, by.get(id))));
    }

    /** Up to {@code q} of {@code id} out of {@code m}; how many were there. */
    static <K> int take(Map<K, Integer> m, K id, int q) {
        int n = min(q, m.getOrDefault(id, 0));
        if (n <= 0) return 0;
        if (m.merge(id, -n, Integer::sum) == 0) m.remove(id);
        return n;
    }

    private static void diff(Map<Integer, Integer> was, Map<Integer, Integer> now, Map<Integer, Integer> up, Map<Integer, Integer> down) {
        now.forEach((id, q) -> add(up, id, max(0, q - was.getOrDefault(id, 0))));
        was.forEach((id, q) -> add(down, id, max(0, q - now.getOrDefault(id, 0))));
    }

    private static JsonArray json(Map<Integer, Integer> m) {
        var a = new JsonArray();
        m.forEach((id, q) -> {
            var p = new JsonArray();
            p.add(id);
            p.add(q);
            a.add(p);
        });
        return a;
    }

    /** The player's charged pick-ups of their own gate drops, by item. */
    public Map<Integer, Integer> marked() {
        return svc.marked();
    }
}
