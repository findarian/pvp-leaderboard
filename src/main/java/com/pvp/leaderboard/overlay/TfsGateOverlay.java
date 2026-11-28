package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.gameval.*;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.*;

/** While Team From Scratch's gate asks for a deposit: a red box around each item of the inventory on screen, the one
 *  beside the bank too, and around the Equipment tab's stone while anything is worn. After the start: a red box around
 *  each of the player's own gate drops picked up that is still charged, in both inventories, out of combat. */
public final class TfsGateOverlay extends Overlay
{
    static final int[] ITEMS = {InterfaceID.Inventory.ITEMS, InterfaceID.Bankside.ITEMS},
        STONES = {InterfaceID.Toplevel.STONE4, InterfaceID.ToplevelOsrsStretch.STONE4, InterfaceID.ToplevelPreEoc.STONE4};
    private final Client client;
    private final TfsWatch watch;

    public TfsGateOverlay(Client client, TfsWatch watch)
    {
        this.client = client;
        this.watch = watch;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
    }

    @Override
    public Dimension render(Graphics2D g)
    {
        boolean all = watch.depositing();
        Map<Integer, Integer> marked = watch.marked();
        if (!all && marked.isEmpty()) return null;
        for (int id : ITEMS)
        {
            Map<Integer, Integer> left = new HashMap<>(marked);
            for (Widget slot : KitReader.slotsOf(client.getWidget(id)))
            {
                Widget w = KitReader.itemWidget(slot, 0);
                if (all || w != null && left.merge(w.getItemId(), -1, Integer::sum) >= 0) box(g, w);
            }
        }
        var worn = client.getItemContainer(InventoryID.WORN);
        if (all && worn != null && worn.count() > 0)
        {
            for (int id : STONES) box(g, client.getWidget(id));
        }
        return null;
    }

    /** {@code w}'s outline, when it is on screen. */
    private static void box(Graphics2D g, Widget w)
    {
        if (w != null && !w.isHidden()) ArenaGearOverlay.outline(g, w.getBounds(), ArenaGearOverlay.EXTRA_OUTLINE);
    }
}
