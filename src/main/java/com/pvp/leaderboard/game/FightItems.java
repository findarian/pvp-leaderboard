package com.pvp.leaderboard.game;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import net.runelite.api.*;
import net.runelite.api.gameval.InventoryID;

/** The worn items, the inventory and the rune pouch's runes: an item id and a count per slot. */
public final class FightItems
{
    public final int tick;
    /** Both the worn items and the inventory were sent by the game. */
    public final boolean whole;
    private final JsonObject json = new JsonObject();

    private FightItems(int tick, boolean whole)
    {
        this.tick = tick;
        this.whole = whole;
    }

    /** Read on the client thread, stamped {@code tick}; null when the read fails. An empty slot is -1, 0, and so is
     *  every slot of a container the game has not sent; the pouch is read only while the inventory holds one. */
    public static FightItems read(Client client, int tick)
    {
        try
        {
            ItemContainer w = client.getItemContainer(InventoryID.WORN), c = client.getItemContainer(InventoryID.INV);
            FightItems f = new FightItems(tick, w != null && c != null);
            JsonArray inv = slots(c, 28), pouch = new JsonArray();
            boolean carried = false;
            for (int s = 0; s < 56; s += 2) carried |= GearKit.POUCH_IDS.contains(inv.get(s).getAsInt());
            EnumComposition e = carried ? client.getEnum(GearWatcher.POUCH_ENUM) : null;
            for (int k = 0; e != null && k < 6; k++)
            {
                int type = client.getVarbitValue(GearWatcher.POUCH_TYPES[k]), qty = client.getVarbitValue(GearWatcher.POUCH_COUNTS[k]);
                int rune = type > 0 && qty > 0 ? e.getIntValue(type) : 0;
                if (rune > 0)
                {
                    pouch.add(rune);
                    pouch.add(qty);
                }
            }
            f.json.add("worn", slots(w, 14));
            f.json.add("inv", inv);
            f.json.add("pouch", pouch);
            return f;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static JsonArray slots(ItemContainer c, int n)
    {
        JsonArray a = new JsonArray();
        for (int s = 0; s < n; s++)
        {
            Item i = c == null ? null : c.getItem(s);
            boolean held = i != null && i.getId() > 0 && i.getQuantity() > 0;
            a.add(held ? i.getId() : -1);
            a.add(held ? i.getQuantity() : 0);
        }
        return a;
    }

    /** Whichever of {@code a} and {@code b} was read first; the other when one is null. */
    public static FightItems first(FightItems a, FightItems b)
    {
        return a == null || b != null && b.tick < a.tick ? b : a;
    }

    /** {@code {"worn": [...], "inv": [...], "pouch": [...]}}. */
    public JsonObject json()
    {
        return json;
    }
}
