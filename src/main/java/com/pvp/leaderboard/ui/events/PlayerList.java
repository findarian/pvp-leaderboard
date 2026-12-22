package com.pvp.leaderboard.ui.events;

import java.util.*;
import java.util.function.*;
import javax.swing.*;

/** A column of lines, each kept while it shows the same: {@code put} the lines in order, then {@link #flush}. Only a line
 *  that is new is made, and one that stays is never taken out. */
class PlayerList extends JPanel {
    private Map<Object, JComponent> shown = new HashMap<>();
    private Map<Object, JComponent> next = new LinkedHashMap<>();

    PlayerList() {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    }

    /** The next line: the one shown for {@code key}, which tells all that the line shows and does, or a new one. */
    void put(Object key, Supplier<? extends JComponent> make) {
        var c = shown.get(key);
        next.put(key, c == null ? make.get() : c);
    }

    /** The next line, {@code c} itself. */
    void put(JComponent c) {
        next.put(c, c);
    }

    /** Shows the lines put since the last time; the same ones again change nothing. */
    void flush() {
        shown = next;
        next = new LinkedHashMap<>();
        if (List.copyOf(shown.values()).equals(List.of(getComponents()))) return;
        var stay = new HashSet<Object>(shown.values());
        for (var c : getComponents()) if (!stay.contains(c)) remove(c);
        int i = 0;
        for (var c : shown.values()) {
            if (i >= getComponentCount() || getComponent(i) != c) {
                if (c.getParent() == this) setComponentZOrder(c, i);
                else add(c, i);
            }
            i++;
        }
        revalidate();
        repaint();
    }
}
