package com.pvp.leaderboard.ui;

import com.pvp.leaderboard.PvPLeaderboardPlugin;
import com.pvp.leaderboard.tournament.Stream;
import java.awt.*;
import java.awt.event.*;
import java.awt.font.*;
import java.util.*;
import java.util.function.*;
import javax.swing.*;
import net.runelite.client.util.*;

/** A name that opens a Twitch or Kick channel in the browser: the site's icon at its left, the name underlined. */
public final class StreamLink {
    private static final Icon TWITCH = icon("twitch.png"), KICK = icon("kick.png");
    /** The space between the icon and the name. */
    private static final int GAP = 3;
    /** What a channel's icon adds to the width of its name. */
    public static final int ICON = TWITCH.getIconWidth() + GAP;
    /** Opens an address. */
    public static Consumer<String> browse = LinkBrowser::browse;

    private StreamLink() {
    }

    private static Icon icon(String file) {
        return new ImageIcon(ImageUtil.loadImageResource(PvPLeaderboardPlugin.class, file));
    }

    /** {@code l}, which shows a name, as the link to channel {@code s}; as it is for null. */
    public static JLabel of(JLabel l, Stream s) {
        if (s == null) return l;
        l.setIcon("kick".equals(s.site) ? KICK : TWITCH);
        l.setIconTextGap(GAP);
        l.setFont(l.getFont().deriveFont(Map.of(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON)));
        l.setToolTipText(s.url());
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        l.addMouseListener(new MouseAdapter() {
            public void mouseReleased(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && l.contains(e.getPoint())) browse.accept(s.url());
            }
        });
        return l;
    }

    /** {@code before}, {@code name}, the link to {@code s} unless that is null, and {@code after} on one line, at {@code pt}
     *  or the largest size under it, down to 12, that fits {@code width} px; a name too long even then loses its end. */
    public static JComponent line(String before, String name, Stream s, String after, int style, float pt, Color fg, int width) {
        var p = Ui.left(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        p.setOpaque(false);
        var link = of(Ui.label(null, name, style, pt, fg), s);
        for (var l : new JLabel[]{Ui.label(null, before, style, pt, fg), link, Ui.label(null, after, style, pt, fg)})
            if (!l.getText().isEmpty()) p.add(l);
        while (p.getPreferredSize().width > width && --pt >= 12)
            for (var l : p.getComponents()) l.setFont(l.getFont().deriveFont(pt));
        for (int c = name.length(); c > 1 && p.getPreferredSize().width > width; ) link.setText(name.substring(0, --c) + "...");
        return Ui.pin(p);
    }
}
