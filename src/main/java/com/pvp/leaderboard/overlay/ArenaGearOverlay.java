package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.function.*;
import net.runelite.api.Client;
import net.runelite.api.events.*;
import net.runelite.api.widgets.*;
import net.runelite.client.eventbus.*;
import net.runelite.client.game.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.tooltip.*;
import net.runelite.client.util.*;
import static com.pvp.leaderboard.game.ArenaWidgets.*;
import static com.pvp.leaderboard.util.JsonLenient.*;

/** On the Unranked Duel screen against the event's opponent, while the kit is unread or does not match: each Confirm
 *  greyed out, with a tooltip. The spellbook drop-down outlined until it shows the kit's spellbook, and the extra items
 *  outlined, there and at the Supplies chest. Only while the event runs with its Kit check On; nothing else changes. */
public final class ArenaGearOverlay extends Overlay {
    static final Color COVER = new Color(0x96505050, true), BOOK = new Color(0xE6FFD700, true);
    static final String TIP = "Your kit does not match the event's kit. See the Events panel.";

    private final Client client;
    private final TooltipManager tooltips;
    private final KitReader reader;
    private final TourneySvc svc;
    private final Supplier<GearDiff> check;
    /** Each greyed text's own colour. */
    private final Map<Widget, Integer> colours = new IdentityHashMap<>();
    private boolean greyed;

    public ArenaGearOverlay(Client client, TooltipManager tooltips, KitReader reader, TourneySvc svc, Supplier<GearDiff> check) {
        this.client = client;
        this.tooltips = tooltips;
        this.reader = reader;
        this.svc = svc;
        this.check = check;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
    }

    public Dimension render(Graphics2D g) {
        GearSet set = svc.checkedKit();
        boolean live = set != null && svc.running(svc.registered());
        var m = svc.match();
        String o = reader.duelOpponent();
        boolean against = live && m != null && o != null && MatchWatch.key(o).equals(MatchWatch.key(optString(m, "opponent")));
        GearDiff d = check.get();
        grey(against && (d == null || !d.ok));
        if (!live) return null;
        if (greyed) cover(g);
        int duel = against ? reader.duelPanel() : -1, chest = reader.chestPanel();
        boolean ownChest = chest >= 0 && GearSet.BUILDS.get(chest).equals(set.build);
        if (set.spellbook != null) {
            if (duel >= 0 && !set.spellbook.equals(reader.duelBook())) outline(g, bookBox(DUEL_PANELS[duel]), BOOK);
            if (ownChest && !set.spellbook.equals(reader.chestBook())) outline(g, bookBox(SUPPLIES_PANELS[chest]), BOOK);
        }
        var own = duel >= 0 && GearSet.BUILDS.get(duel).equals(set.build) ? DUEL_PANELS[duel] : ownChest ? SUPPLIES_PANELS[chest] : null;
        if (d != null && own != null) extras(g, own, d.extra, set);
        return null;
    }

    /** While greyed, each Confirm's menu option reads grey; no entry is added, removed or moved. */
    @Subscribe
    public void onMenuEntryAdded(MenuEntryAdded e) {
        var entry = e.getMenuEntry();
        int p = entry.getParam1();
        String option = entry.getOption();
        if (greyed && option != null && Arrays.stream(DUEL_CONFIRMS).anyMatch(id -> id == p)
            && "confirm".equalsIgnoreCase(Text.removeTags(option).trim()))
            entry.setOption(ColorUtil.wrapWithColorTag("Confirm", Color.GRAY));
    }

    /** Each Confirm's text grey, or its own colour again. */
    private void grey(boolean on) {
        greyed = on;
        if (!on && colours.isEmpty()) return;
        for (int id : DUEL_CONFIRMS) colour(client.getWidget(id), on, 2);
        if (!on) colours.clear();
    }

    private void colour(Widget w, boolean on, int depth) {
        if (w == null) return;
        String text = w.getText();
        if (text != null && !text.isBlank()) {
            if (on) {
                colours.putIfAbsent(w, w.getTextColor());
                if (w.getTextColor() != 0x808080) w.setTextColor(0x808080);
            }
            else if (colours.containsKey(w)) w.setTextColor(colours.get(w));
        }
        if (depth > 0) for (var kids : KitReader.kids(w)) if (kids != null) for (var k : kids) colour(k, on, depth - 1);
    }

    /** A grey cover over each Confirm, and the tooltip over the one under the mouse. */
    private void cover(Graphics2D g) {
        var mouse = client.getMouseCanvasPosition();
        g.setColor(COVER);
        for (int id : DUEL_CONFIRMS) {
            Widget w = client.getWidget(id);
            Rectangle b = w == null || w.isHidden() ? null : w.getBounds();
            if (b == null) continue;
            g.fill(b);
            if (mouse != null && b.contains(mouse.getX(), mouse.getY())) tooltips.add(new Tooltip(TIP));
        }
    }

    /** The panel's spellbook drop-down as shown: the first shown of its display, box and menu. */
    private Rectangle bookBox(ArenaWidgets.KitPanel p) {
        for (int id : new int[]{p.bookDisplay, p.bookBox, p.bookMenu}) {
            Widget w = client.getWidget(id);
            Rectangle b = w == null || w.isHidden() ? null : w.getBounds();
            if (b != null && !b.isEmpty()) return b;
        }
        return null;
    }

    /** Panel {@code p}'s extra items outlined: every copy of an item the kit does not list, the last ones of a surplus. */
    private void extras(Graphics2D g, ArenaWidgets.KitPanel p, List<GearDiff.Row> extra, GearSet set) {
        List<Widget> held = new ArrayList<>();
        for (int id : p.slots) held.add(KitReader.itemWidget(client.getWidget(id), 3));
        for (var s : KitReader.slotsOf(client.getWidget(p.inventory))) held.add(KitReader.itemWidget(s, 2));
        for (var r : extra) {
            Set<Integer> ids = new HashSet<>(List.of(ItemVariationMapping.map(r.itemId)));
            for (var i : set.items) if (i.id == r.itemId) for (int a : i.ids()) ids.add(ItemVariationMapping.map(a));
            int left = r.need == 0 ? r.have : r.overBy();
            for (int i = held.size() - 1; i >= 0 && left > 0; i--) {
                Widget w = held.get(i);
                if (w == null || !ids.contains(ItemVariationMapping.map(w.getItemId()))) continue;
                outline(g, w.getBounds(), TfsGateOverlay.RED);
                left -= Math.max(1, w.getItemQuantity());
            }
        }
    }

    /** A 2 px outline of {@code c} just inside {@code r}. */
    private static void outline(Graphics2D g, Rectangle r, Color c) {
        if (r == null) return;
        g.setColor(c);
        g.fillRect(r.x, r.y, r.width, 2);
        g.fillRect(r.x, r.y + r.height - 2, r.width, 2);
        g.fillRect(r.x, r.y, 2, r.height);
        g.fillRect(r.x + r.width - 2, r.y, 2, r.height);
    }
}
