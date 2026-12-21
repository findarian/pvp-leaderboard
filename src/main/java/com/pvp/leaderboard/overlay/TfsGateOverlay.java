package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.gameval.*;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.*;

/** While From Scratch's gate asks for a deposit: a red box around each item of the inventory on screen, the one
 *  beside the bank too, and around the Equipment tab's stone while anything is worn. After the start: a red box around
 *  each of the player's own gate drops picked up that is still charged, in both inventories, out of combat. */
public final class TfsGateOverlay extends Overlay {
    static final int[] ITEMS = {InterfaceID.Inventory.ITEMS, InterfaceID.Bankside.ITEMS},
        STONES = {InterfaceID.Toplevel.STONE4, InterfaceID.ToplevelOsrsStretch.STONE4, InterfaceID.ToplevelPreEoc.STONE4};
    static final Color RED = new Color(0xE6FF3B3B, true);
    private final Client client;
    private final TfsWatch watch;

    public TfsGateOverlay(Client client, TfsWatch watch) {
        this.client = client;
        this.watch = watch;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
    }

    public Dimension render(Graphics2D g) {
        boolean all = watch.depositing();
        var marked = watch.marked();
        if (!all && marked.isEmpty()) return null;
        for (int id : ITEMS) {
            Map<Integer, Integer> left = new HashMap<>(marked);
            for (var w : slots(client.getWidget(id))) {
                int item = w == null || w.isHidden() ? -1 : w.getItemId();
                if (item > 0 && item != ItemID.BLANKOBJECT && (all || left.merge(item, -1, Integer::sum) >= 0)) box(g, w);
            }
        }
        var worn = client.getItemContainer(InventoryID.WORN);
        if (all && worn != null && worn.count() > 0) {
            for (int id : STONES) box(g, client.getWidget(id));
        }
        return null;
    }

    /** {@code c}'s first children that exist: dynamic, static, then nested. */
    private static Widget[] slots(Widget c) {
        if (c != null) for (var k : new Widget[][]{c.getDynamicChildren(), c.getStaticChildren(), c.getNestedChildren()}) if (k != null && k.length > 0) return k;
        return new Widget[0];
    }

    /** A 2 px outline just inside {@code w}, when it is on screen. */
    private static void box(Graphics2D g, Widget w) {
        Rectangle r = w == null || w.isHidden() ? null : w.getBounds();
        if (r == null) return;
        g.setColor(RED);
        g.fillRect(r.x, r.y, r.width, 2);
        g.fillRect(r.x, r.y + r.height - 2, r.width, 2);
        g.fillRect(r.x, r.y, 2, r.height);
        g.fillRect(r.x + r.width - 2, r.y, 2, r.height);
    }
}
