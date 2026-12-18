package com.pvp.leaderboard.overlay;

import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.function.BiConsumer;
import net.runelite.client.ui.FontManager;
import static java.awt.RenderingHints.*;
import static java.lang.Math.*;

/** A box's Alt button in the drop-down's style: "Disable <box>" while the box's setting is on, "Show <box>" while
 *  it is off; beside a drawn box, "-" and "+" for its text size and "C" for its compact form. */
public final class AltButton {
    /** A control's side, and the space between the pieces. */
    static final int S = 16, GAP = 2;
    /** The button's height and its label's padding on each side. */
    static final int BTN_H = 22, PAD = 8;
    private static final Color FILL = new Color(0x3a342a), BEVEL = new Color(0x746952), OUTLINE = new Color(0x120f0a),
        LABEL = new Color(0xff981f);
    private final String key, name;
    /** Each spot last drawn, in the canvas, with the key and the value a press on it writes (none: nothing). */
    private volatile Object[] spots = {};
    volatile long atMs;

    public AltButton(String key, String name) {
        this.key = key;
        this.name = name;
    }

    /** The button under {@code box}, above it where the clip has no room below, or alone where the box is not drawn.
     *  Right of a drawn box (left where there is no room right), one above the other: "-" and "+", writing key
     *  {@code c[0]} one step down and up from {@code c[1]}, then "C", "T" and "L", each writing the next key of c its
     *  value. The
     *  size for RuneLite, which keeps an overlay inside the window by it: the box's, so the box reaches every edge. */
    public Dimension under(Graphics2D g, Rectangle bounds, Dimension box, boolean on, Object... c) {
        if (box == null) return draw(g, bounds, 0, 0, on);
        var clip = g.getClipBounds(new Rectangle(0, 0, 1 << 15, 1 << 15));
        var k = new ArrayList<>();
        int top = 0, end = box.height, h = BTN_H;
        if (c.length > 0) {
            int ch = (c.length / 2 + 1) * (S + GAP) - GAP;
            int x = box.width + GAP + S > clip.x + clip.width ? -GAP - S : box.width + GAP;
            int y = max(clip.y, min(0, clip.y + clip.height - ch));
            control(g, bounds, x, y, "-", c[0], step(c[1], -1), k);
            control(g, bounds, x, y + S + GAP, "+", c[0], step(c[1], 1), k);
            for (int i = 2; i < c.length; i += 2)
                control(g, bounds, x, y + (i / 2 + 1) * (S + GAP), "CTL".substring(i / 2 - 1, i / 2),
                    c[i], c[i + 1], k);
            top = min(0, y);
            end = max(end, y + ch);
        }
        draw(g, bounds, 0, end + GAP + h > clip.y + clip.height ? top - GAP - h : end + GAP, on);
        k.addAll(0, Arrays.asList(spots));
        spots = k.toArray();
        return box;
    }

    /** The button at ({@code x}, {@code y}) of the graphics of the box at {@code box}, moved left as far as it must to
     *  stay inside the clip (none: where it is); its size. */
    Dimension draw(Graphics2D g, Rectangle box, int x, int y, boolean on) {
        String label = (on ? "Disable " : "Show ") + name;
        g.setFont(FontManager.getRunescapeBoldFont());
        int w = g.getFontMetrics().stringWidth(label) + 2 * PAD;
        var c = g.getClipBounds(new Rectangle(x, y, w, 0));
        var r = button(g, max(c.x, min(x, c.x + c.width - w)), y, w, BTN_H, label);
        r.translate(box.x, box.y);
        spots = new Object[]{r, key, !on};
        atMs = System.currentTimeMillis();
        return r.getSize();
    }

    /** A button: its fill, bevel and outline, and {@code label} centred in RuneScape's bold font; its bounds. */
    static Rectangle button(Graphics2D g, int x, int y, int w, int h, String label) {
        g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_OFF);
        g.setColor(FILL);
        g.fillRect(x, y, w, h);
        g.setColor(BEVEL);
        g.drawRect(x, y, w - 1, h - 1);
        g.setColor(OUTLINE);
        g.drawRect(x - 1, y - 1, w + 1, h + 1);
        g.setFont(FontManager.getRunescapeBoldFont());
        var fm = g.getFontMetrics();
        g.setColor(LABEL);
        g.drawString(label, x + (w - fm.stringWidth(label)) / 2, y + (h + fm.getAscent()) / 2 - 2);
        return new Rectangle(x, y, w, h);
    }

    /** One control, faded where a press on it writes nothing: its spot, key and value added to {@code k}. */
    private static void control(Graphics2D g, Rectangle bounds, int x, int y, String label, Object key, Object value,
        ArrayList<Object> k) {
        var was = g.getComposite();
        if (value == null) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, .4f));
        var r = button(g, x, y, S, S, label);
        g.setComposite(was);
        r.translate(bounds.x, bounds.y);
        Collections.addAll(k, r, key, value);
    }

    /** The constant {@code by} after {@code e} in its enum; none past an end. */
    private static Object step(Object e, int by) {
        var all = ((Enum<?>) e).getDeclaringClass().getEnumConstants();
        int i = ((Enum<?>) e).ordinal() + by;
        return i < 0 || i >= all.length ? null : all[i];
    }

    /** A left press, Alt held, at ({@code x}, {@code y}) on a spot of one of {@code buttons} as drawn in the last
     *  250 ms: its value written to its key, where it has one; the press used up. */
    public static void press(MouseEvent e, int x, int y, BiConsumer<String, Object> write, AltButton... buttons) {
        for (var b : buttons) {
            var s = b.spots;
            for (int i = 0; i < s.length; i += 3) {
                if (e.isAltDown() && e.getButton() == MouseEvent.BUTTON1 && ((Rectangle) s[i]).contains(x, y)
                    && System.currentTimeMillis() - b.atMs < 250) {
                    if (s[i + 2] != null) write.accept((String) s[i + 1], s[i + 2]);
                    e.consume();
                    return;
                }
            }
        }
    }
}
