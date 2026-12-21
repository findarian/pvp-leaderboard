package com.pvp.leaderboard.ui;

import java.awt.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.border.*;
import static javax.swing.BorderFactory.*;

/** Small Swing helpers shared by the side panel's views. */
public final class Ui {
    private Ui() {
    }

    /** {@code c} aligned left in a BoxLayout column. */
    public static <T extends JComponent> T left(T c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    /** {@code c} with its font derived to {@code style} and {@code pt}. */
    public static <T extends JComponent> T font(T c, int style, float pt) {
        c.setFont(c.getFont().deriveFont(style, pt));
        return c;
    }

    /** {@code c} as wide as its parent allows and at most {@code h} high. */
    public static <T extends JComponent> T maxH(T c, int h) {
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, h));
        return c;
    }

    public static Border pad(int top, int left, int bottom, int right) {
        return createEmptyBorder(top, left, bottom, right);
    }

    /** The bucket buttons' labels in bar order; a label's key is its lower case. */
    public static final String[] BUCKETS = {"Overall", "NH", "Veng", "Multi", "DMM", "Tournament"};
    /** {@link #BUCKETS}' keys, in the same order. */
    private static final String[] BUCKET_KEYS = {"overall", "nh", "veng", "multi", "dmm", "tournament"};

    /** The Look-and-Feel label font one point smaller, never under 10 pt. */
    public static Font smallFont() {
        Font f = UIManager.getFont("Label.font");
        if (f == null) f = new Font("SansSerif", Font.PLAIN, 12);
        return f.deriveFont(Font.PLAIN, Math.max(10f, f.getSize2D() - 1f));
    }

    /** A bucket button's key: its bucket's for a {@link #BUCKETS} label, else the label in lower case. */
    public static String bucketKey(String label) {
        int i = java.util.Arrays.asList(BUCKETS).indexOf(label);
        return i >= 0 ? BUCKET_KEYS[i] : label.toLowerCase();
    }

    /** A {@code rows} x {@code cols} grid of bucket buttons named {@code btn};
     *  a click hands the button's key ({@link #bucketKey}) to {@code pick}. */
    public static JPanel bucketBar(String name, String btn, int rows, int cols, String[] labels, Consumer<String> pick) {
        var bar = new JPanel(new GridLayout(rows, cols, 2, 2));
        bar.setName(name);
        Font small = smallFont();
        for (String l : labels) {
            var b = new JButton(l);
            b.setName(btn);
            b.setFont(small);
            b.setMargin(new Insets(2, 2, 2, 2));
            b.setFocusPainted(false);
            String key = bucketKey(l);
            b.addActionListener(e -> pick.accept(key));
            bar.add(b);
        }
        return bar;
    }

    // ---- The shared palette and the helpers below.

    /** Muted grey text. */
    public static final Color MUTED = new Color(0x9a9a9a);
    /** A card's background and the divider under it. */
    public static final Color CARD_BG = new Color(0x2b2b2b);
    public static final Color DIVIDER = Color.DARK_GRAY;
    /** The active tab's underline. */
    public static final Color ACCENT = new Color(0x2e7d32);

    /** A panel that stacks its children top-down. */
    public static JPanel column() {
        var p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }

    /** {@code s} with {@code &}, {@code <} and {@code >} as HTML entities; {@code ""} for null. */
    static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** A label named {@code name} (unnamed for null) showing {@code text} at {@code style} / {@code pt}, in {@code fg}
     *  (the look and feel's colour for null). */
    public static JLabel label(String name, String text, int style, float pt, Color fg) {
        JLabel l = font(new JLabel(text), style, pt);
        if (name != null) l.setName(name);
        if (fg != null) l.setForeground(fg);
        return l;
    }

    /** The side panel's text width, in pixels. */
    static final int TEXT_WIDTH = 170;

    /** {@code l}'s text: {@code text} as {@code <html>} lines wrapped to the side panel's text width at its font. */
    public static void wrap(JLabel l, String... text) {
        wrap(l, TEXT_WIDTH, text);
    }

    /** {@code l}'s text: {@code text} as {@code <html>} lines wrapped to {@code widthPx} at its font. */
    public static void wrap(JLabel l, int widthPx, String... text) {
        l.setText(wrapHtml(l.getFont(), widthPx, text));
    }

    /** Plain text as {@code <html>} lines joined by {@code <br>}, each no wider than {@code widthPx} at {@code font},
     *  measured as a label lays it out; a word wider than that sits on its own line. Paragraphs start on a new line. */
    static String wrapHtml(Font font, int widthPx, String... paragraphs) {
        var measurer = new JLabel();
        measurer.setFont(font);
        int budget = widthPx - 4;
        var out = new StringBuilder();
        for (String paragraph : paragraphs) {
            if (out.length() > 0) out.append("<br>");
            var line = new StringBuilder();
            for (String word : escape(paragraph == null ? "" : paragraph).split(" ")) {
                if (word.isEmpty()) continue;
                String candidate = line.length() == 0 ? word : line + " " + word;
                if (line.length() > 0 && width(measurer, unescape(candidate)) > budget) {
                    out.append(line).append("<br>");
                    line.setLength(0);
                    line.append(word);
                }
                else {
                    line.setLength(0);
                    line.append(candidate);
                }
            }
            out.append(line);
        }
        return "<html>" + out + "</html>";
    }

    private static int width(JLabel measurer, String text) {
        measurer.setText(text);
        return measurer.getPreferredSize().width;
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** A card's look: the card background, a divider under 4 / 6 / 6 / 6 padding, aligned left. */
    public static void cardStyle(JComponent c) {
        c.setBackground(CARD_BG);
        c.setOpaque(true);
        c.setBorder(createCompoundBorder(new MatteBorder(0, 0, 1, 0, DIVIDER), pad(4, 6, 6, 6)));
        left(c);
    }

    /** {@code c} as wide as its column allows and no taller than it prefers now. */
    public static <T extends JComponent> T pin(T c) {
        return maxH(c, c.getPreferredSize().height);
    }
}
