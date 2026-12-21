package com.pvp.leaderboard.tournament;

import java.util.*;
import net.runelite.api.*;
import net.runelite.client.game.*;

/** An arena item: its id, the arena's quantity, and from the game's item data its name, the worn slot it takes (null
 *  when it is not worn), whether it stacks and whether it takes both hands. */
public final class ArenaItem {
    /** The equipment slots of {@link GearItem#SLOTS}, in that order. */
    private static final List<Integer> EQUIPMENT = List.of(0, 1, 2, 3, 4, 5, 7, 9, 10, 12, 13);

    public final int id, qty;
    public final String name, slot;
    public final boolean stackable, twoHanded;

    public ArenaItem(int id, int qty, String name, String slot, boolean stackable, boolean twoHanded) {
        this.id = id;
        this.qty = qty;
        this.name = name;
        this.slot = slot;
        this.stackable = stackable;
        this.twoHanded = twoHanded;
    }

    /** Item {@code id} with the arena's {@code qty}, from its composition {@code c} and stats {@code s} (null for none);
     *  null without a composition. */
    public static ArenaItem of(int id, int qty, ItemComposition c, ItemStats s) {
        if (c == null) return null;
        var e = s == null || !s.isEquipable() ? null : s.getEquipment();
        int k = e == null ? -1 : EQUIPMENT.indexOf(e.getSlot());
        return new ArenaItem(id, qty, c.getName(), k < 0 ? null : GearItem.SLOTS.get(k), c.isStackable(), e != null && e.isTwoHanded());
    }
}
