package com.pvp.leaderboard.game;

import lombok.*;
import com.pvp.leaderboard.tournament.*;
import java.util.*;
import java.util.function.*;
import javax.inject.*;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.api.widgets.*;
import net.runelite.api.gameval.InterfaceID;
import static com.pvp.leaderboard.game.ArenaWidgets.*;

/** Reads the player's own arena kits from the Unranked Duel screen, the Supplies chest and the rune pouch picker into
 *  the {@link KitStore}; the build picked on the duel screen, the opponent its title names, and the kit panel each
 *  screen shows with its spellbook. Runs on the client thread. */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class KitReader {
    private final Client client;
    private final KitStore store;

    private volatile String selected;
    private volatile BooleanSupplier active = () -> false;

    private final Map<Integer, ItemComposition> items = new HashMap<>();
    private String lastOwnBuild, opponent, duelBook, chestBook;
    private int duelPanel = -1, chestPanel = -1;

    /** The build picked on the duel screen; null while it is closed. */
    public String selectedBuild() {
        return selected;
    }

    /** The opponent the open duel screen names; null while it is closed. */
    public String duelOpponent() {
        return opponent;
    }

    /** The build index of the own kit panel the duel screen shows; -1 for none. */
    public int duelPanel() {
        return duelPanel;
    }

    /** The spellbook that panel shows. */
    public String duelBook() {
        return duelBook;
    }

    /** The build index of the kit panel the Supplies chest shows; -1 for none. */
    public int chestPanel() {
        return chestPanel;
    }

    /** The spellbook that panel shows. */
    public String chestBook() {
        return chestBook;
    }

    public void setActive(BooleanSupplier active) {
        this.active = active == null ? () -> false : active;
    }

    public void onWidgetClosed(WidgetClosed e) {
        if (e.getGroupId() != DUEL_GROUP) return;
        selected = opponent = null;
        duelPanel = -1;
    }

    public void tick() {
        if (!GearKit.safe(active)) {
            selected = opponent = null;
            duelPanel = chestPanel = -1;
            return;
        }
        try {
            observeSigs();
        }
        catch (RuntimeException e) {
        }
        try {
            readSupplies();
        }
        catch (RuntimeException e) {
        }
        try {
            readDuel();
        }
        catch (RuntimeException e) {
        }
        try {
            readPicker();
        }
        catch (RuntimeException e) {
        }
    }

    private void observeSigs() {
        for (int b = 0; b < GearSet.BUILDS.size(); b++) {
            if (!loadoutSynced(client, b)) continue;
            store.observe(GearSet.BUILDS.get(b), loadoutHash(client, b), client.getVarpValue(POUCH_VARPS[b]));
        }
    }

    private static boolean loadoutSynced(Client client, int buildIndex) {
        for (int varbit : LOADOUT_VARBITS[buildIndex]) {
            if (client.getVarbitValue(varbit) != 0) return true;
        }
        return false;
    }

    private void readSupplies() {
        chestPanel = -1;
        if (!visible(client.getWidget(SUPPLIES_ROOT))) return;
        int panel = visiblePanel(SUPPLIES_PANELS);
        if (panel < 0) return;
        var kit = readPanel(SUPPLIES_PANELS[panel], panel);
        store.put(kit);
        lastOwnBuild = kit.build;
        chestBook = kit.spellbook;
        chestPanel = panel;
    }

    private void readDuel() {
        duelPanel = -1;
        if (!visible(client.getWidget(DUEL_ROOT))) {
            selected = opponent = null;
            return;
        }
        String o = findText(client.getWidget(InterfaceID.PvpArenaUnrankedduel.TITLE), 3, KitReader::opponentFromTitle);
        if (o != null) opponent = o;
        int panel = visiblePanel(DUEL_PANELS);
        String s = panel >= 0 ? GearSet.BUILDS.get(panel) : findText(client.getWidget(InterfaceID.PvpArenaUnrankedduel.TAB_MYEQUIPMENT), 3, GearSet::buildFromText);
        if (s != null) selected = s;
        if (panel >= 0) {
            var kit = readPanel(DUEL_PANELS[panel], panel);
            store.put(kit);
            lastOwnBuild = s;
            duelBook = kit.spellbook;
            duelPanel = panel;
        }
    }

    /** The name after "Unranked duel:" in the duel screen's title; null for none. */
    private static String opponentFromTitle(String title) {
        String t = title.replaceAll("<[^>]*>", "").trim(), lead = "unranked duel:";
        String name = t.toLowerCase(Locale.ROOT).startsWith(lead) ? t.substring(lead.length()).trim() : "";
        return name.isEmpty() ? null : name;
    }

    private void readPicker() {
        if (!visible(client.getWidget(InterfaceID.PvpArenaRunepouch.UNIVERSE))) return;
        String build = lastOwnBuild;
        int b = GearSet.BUILDS.indexOf(build);
        if (b < 0) return;
        List<GearItem> runes = new ArrayList<>();
        for (var child : slotsOf(client.getWidget(InterfaceID.PvpArenaRunepouch.RUNES))) {
            int[] it = firstItem(child, 2);
            if (it != null) runes.add(item(it[0], it[1], null));
        }
        store.putPouch(build, runes, client.getVarpValue(POUCH_VARPS[b]));
    }

    private GearKit readPanel(ArenaWidgets.KitPanel p, int buildIndex) {
        String spellbook = spellbookOf(p);
        if (spellbook == null) {
            int v = client.getVarbitValue(LOADOUT_VARBITS[buildIndex][39]);
            spellbook = v > 0 ? GearSet.bookOfVarbit(v) : null;
        }
        return new GearKit(GearSet.BUILDS.get(buildIndex), spellbook, wornOf(p), carriedOf(p), null, false,
            loadoutHash(client, buildIndex), 0L, false);
    }

    private List<GearItem> wornOf(ArenaWidgets.KitPanel p) {
        List<GearItem> worn = new ArrayList<>();
        for (int k = 0; k < p.slots.length; k++) {
            int[] it = firstItem(client.getWidget(p.slots[k]), 3);
            if (it != null) worn.add(item(it[0], it[1], GearItem.SLOTS.get(k)));
        }
        return worn;
    }

    private List<GearItem> carriedOf(ArenaWidgets.KitPanel p) {
        List<GearItem> carried = new ArrayList<>();
        for (var slot : slotsOf(client.getWidget(p.inventory))) {
            int[] it = firstItem(slot, 2);
            if (it != null) carried.add(item(it[0], it[1], null));
        }
        return carried;
    }

    private String spellbookOf(ArenaWidgets.KitPanel p) {
        for (int id : new int[]{p.bookMenu, p.bookDisplay, p.bookBox}) {
            String s = findText(client.getWidget(id), 3, GearSet::bookOfText);
            if (s != null) return s;
        }
        return null;
    }

    /** A kit item from its definition, its name without tags. */
    private GearItem item(int id, int qty, String slot) {
        var c = items.computeIfAbsent(id, client::getItemDefinition);
        String name = c == null || c.getName() == null ? "Item " + id : c.getName().replaceAll("<[^>]*>", "");
        return new GearItem(id, qty, name, slot, c != null && c.isStackable(), c != null && c.getNote() != -1);
    }

    private int visiblePanel(ArenaWidgets.KitPanel[] panels) {
        for (int i = 0; i < panels.length; i++) {
            if (visible(client.getWidget(panels[i].equipment))) return i;
        }
        return -1;
    }

    static long loadoutHash(Client client, int buildIndex) {
        long h = 0xcbf29ce484222325L;
        for (int varbit : LOADOUT_VARBITS[buildIndex]) {
            h ^= client.getVarbitValue(varbit);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static boolean visible(Widget w) {
        return w != null && !w.isHidden();
    }

    /** {@code w}'s dynamic, static and nested children, in that order. */
    public static Widget[][] kids(Widget w) {
        return new Widget[][]{w.getDynamicChildren(), w.getStaticChildren(), w.getNestedChildren()};
    }

    private static int[] firstItem(Widget w, int depth) {
        Widget hit = itemWidget(w, depth);
        return hit == null ? null : new int[]{hit.getItemId(), Math.max(1, hit.getItemQuantity())};
    }

    /** The first shown widget of {@code w} and its children, {@code depth} levels down, that holds an item; null for none. */
    public static Widget itemWidget(Widget w, int depth) {
        if (w == null || w.isHidden()) return null;
        int id = w.getItemId();
        if (id > 0 && id != BLANK_ID) return w;
        if (depth <= 0) return null;
        for (var kids : kids(w)) {
            if (kids == null) continue;
            for (var k : kids) {
                Widget hit = itemWidget(k, depth - 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    public static Widget[] slotsOf(Widget container) {
        if (container == null) return new Widget[0];
        for (var kids : kids(container)) {
            if (kids != null && kids.length > 0) return kids;
        }
        return new Widget[0];
    }

    private static String findText(Widget w, int depth, Function<String, String> parse) {
        if (w == null) return null;
        String own = w.getText();
        if (own != null && !own.trim().isEmpty()) {
            String parsed = parse.apply(own);
            if (parsed != null) return parsed;
        }
        if (depth <= 0) return null;
        for (var kids : kids(w)) {
            if (kids == null) continue;
            for (var k : kids) {
                String hit = findText(k, depth - 1, parse);
                if (hit != null) return hit;
            }
        }
        return null;
    }
}
