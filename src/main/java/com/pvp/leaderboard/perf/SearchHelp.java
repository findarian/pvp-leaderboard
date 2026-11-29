package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.util.Scanner;
import javax.swing.*;
import static com.pvp.leaderboard.ui.Ui.*;

/** The FAQ's "How to search performance" view: every search command with an example, in groups. */
public final class SearchHelp
{
    /** "#" a group's heading; "command" TAB "what it does" an example; else a plain line. */
    static final String[] LINES = lines("search-help.txt");

    /** A text resource of this package, one entry a line. */
    static String[] lines(String name)
    {
        try (var in = new Scanner(SearchHelp.class.getResourceAsStream(name), "UTF-8"))
        {
            return in.useDelimiter("\\A").next().split("\r?\n");
        }
    }

    private SearchHelp()
    {
    }

    /** Each heading in bold white with 8 px above it, each example's command in bold white with what it does in grey
     *  under it, each plain line in grey, 4 px apart; every line wrapped to the side panel. */
    public static JComponent view()
    {
        JPanel p = column();
        p.setName("perf-search-help");
        for (String l : LINES)
        {
            int tab = l.indexOf('\t');
            if (p.getComponentCount() > 0) p.add(Box.createVerticalStrut(l.startsWith("#") ? 8 : 4));
            if (l.startsWith("#")) p.add(line(l.substring(1), Font.BOLD, Color.WHITE));
            else if (tab < 0) p.add(line(l, Font.PLAIN, Ui.MUTED));
            else
            {
                p.add(line(l.substring(0, tab), Font.BOLD, Color.WHITE));
                p.add(line(l.substring(tab + 1), Font.PLAIN, Ui.MUTED));
            }
        }
        return p;
    }

    private static JLabel line(String text, int style, Color fg)
    {
        JLabel l = label(null, "", style, smallFont().getSize2D(), fg);
        wrap(l, text);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }
}
