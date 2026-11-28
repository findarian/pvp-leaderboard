package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.ui.*;
import java.awt.*;
import javax.swing.*;

/** The FAQ's "How to search performance" view: every search command with an example, in groups. */
public final class SearchHelp
{
    /** "#" a group's heading; "command" TAB "what it does" an example; else a plain line. */
    static final String[] LINES = {
        "#How to search the Performance tab",
        "Type in the Search players box on the Performance tab. Capitals do not matter. Separate terms with spaces; a fight must match all of them.",
        "#Names",
        "toyco\topponents whose name contains toyco",
        "name win\tsearches only names, here names containing win",
        "Click a fight to show only that player; click again to show all.",
        "#Results",
        "win\tonly wins",
        "loss\tonly losses",
        "doubleko or double ko\tonly double KOs",
        "win loss\twins and losses",
        "#Worlds",
        "W302\tonly fights on world 302",
        "W302 W330\teither world",
        "#Your stats",
        "Put >, <, >=, <= or = before a number and a short name:",
        "op Off-pray, ed Expected damage, d Damage, m Magic luck, p Offensive prayer, hp HP healed, rh Hits on robes, ko KO chances, gb Ghost barrages, sa Special Attacks, mmr MMR change",
        ">100ed\texpected damage over 100",
        "<50d\tdamage under 50",
        ">=3ko\t3 or more KO chances",
        ">10%ko\tKO chance over 10%",
        ">5op\tmore than 5 off-pray hits",
        ">50%op\toff-pray over 50%",
        ">5/10op\tmore than 5 off-pray hits and more than 10 attacks",
        ">+100ed\tmore than 100 expected damage above your opponent",
        ">-100ed\tless than 100 expected damage below your opponent, or above",
        ">0.1mmr\tgained more than 0.1 MMR",
        "<0mmr\tlost MMR",
        "#Special attacks",
        ">2sa\tmore than 2 specials off-prayer",
        ">50%sa\tover half your specials off-prayer",
        ">2/3sa\tmore than 2 specials off-prayer and more than 3 specials",
        "<-20sa\tspecials lost more than 20 expected damage into protection prayers",
        ">1sa4\tmore than 1 special on robes",
        "#Every number on a row",
        "Add the number's place on the row after the short name, counting from the left:",
        "op: 1 off-pray hits, 2 attacks, 3 %",
        "ed: 1 expected damage, 2 ghost barrage part, 3 difference from your opponent",
        "d: 1 damage, 2 difference from your opponent",
        "m: 1 magic hits, 2 attempts, 3 luck %",
        "p: 1 attacks with offensive prayer, 2 attacks",
        "rh: 1 hits on robes, 2 melee and ranged attacks",
        "ko: 1 KO chances, 2 total KO %",
        "gb: 1 ghost barrages, 2 their expected damage",
        "sa: 1 specials off-prayer, 2 specials, 3 lost, 4 specials on robes",
        ">20ed2\tghost barrage part over 20",
        "<-50ed3\tmore than 50 expected damage below your opponent",
        ">10op2\tmore than 10 attacks",
        "#Your opponent's stats",
        "Put opp in front:",
        "opp>50%op\tyour opponent's off-pray over 50%",
        "opp>100ed\tyour opponent's expected damage over 100",
        "#Your opponent's rank",
        ">steel\tMithril and up",
        ">=steel1\tSteel 1 and up",
        "<rune\tbelow Rune",
        "=dragon\tany Dragon",
        "#Mix them",
        "win W302 >100ed >=rune\twins on world 302 with over 100 expected damage against Rune and up",
        ">50%op opp<30%op\tyou over 50% off-pray, your opponent under 30%",
        "The MMR change on each fight now shows two decimals, as above your head."};

    private SearchHelp()
    {
    }

    /** Each heading in bold white with 8 px above it, each example's command in bold white with what it does in grey
     *  under it, each plain line in grey, 4 px apart; every line wrapped to the side panel. */
    public static JComponent view()
    {
        JPanel p = Ui.column();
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
        JLabel l = Ui.label(null, "", style, Ui.smallFont().getSize2D(), fg);
        Ui.wrap(l, text);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }
}
