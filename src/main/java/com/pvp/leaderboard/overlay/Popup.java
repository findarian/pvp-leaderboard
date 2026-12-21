package com.pvp.leaderboard.overlay;

import java.awt.*;
import net.runelite.api.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.*;
import org.slf4j.*;
import static java.awt.RenderingHints.*;
import static java.lang.Math.*;

/**
 * A pop-up frame in the OSRS Collection Log's look: the palette, the frame with its title separator centred at the
 * top of the client (in fixed mode, of the game view), and a render that never lets a throwable reach RuneLite's
 * overlay renderer. Each pop-up paints its own body.
 */
abstract class Popup extends Overlay {
    static final Color FRAME_FILL = new Color(0x4d4639);
    static final Color OUTER_OUTLINE = new Color(0x120f0a);
    static final Color FRAME_BEVEL = new Color(0x746952);
    static final Color TITLE_LINE = new Color(0x1c1810);
    static final Color LINE_HI = new Color(0x6e634d);
    static final Color TITLE_FG = new Color(0xff981f);
    static final Color BODY_FG = Color.WHITE;
    static final Color BUTTON_FILL = new Color(0x3a342a);

    private final Client client;
    private final Logger log;
    private final String name;
    private final int width;
    private final int top;

    /** {@code log} and {@code name} are the pop-up's own, for its render warning. */
    Popup(Client client, Logger log, String name, int width, int top) {
        this.client = client;
        this.log = log;
        this.name = name;
        this.width = width;
        this.top = top;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
        setPriority(Overlay.PRIORITY_HIGH);
    }

    public Dimension render(Graphics2D g) {
        try {
            return draw(g);
        }
        catch (Throwable t) {
            log.warn("[{}] render threw - swallowing", name, t);
            return null;
        }
    }

    /** This frame of the pop-up, or {@code null} when it shows nothing. */
    abstract Dimension draw(Graphics2D g);

    /** The pop-up's title and body, inside the frame whose top-left is ({@code x}, {@code y}). */
    abstract void paintBody(Graphics2D g, int x, int y);

    /** Paints the frame, {@code height} tall with a {@code titleBarHeight} title bar, at {@code alpha}, centred at the
     *  top of the client (in fixed mode, of the game view), then the body; restores the graphics state it changes.
     *  {@code null} without a canvas. */
    Dimension paint(Graphics2D g, float alpha, int height, int titleBarHeight) {
        var canvas = client.getRealDimensions();
        if (canvas == null) return null;
        int x = client.isResized() ? max(0, (canvas.width - width) / 2)
            : client.getViewportXOffset() + max(0, (client.getViewportWidth() - width) / 2);

        var prevComposite = g.getComposite();
        Stroke prevStroke = g.getStroke();
        Font prevFont = g.getFont();
        Object prevAA = g.getRenderingHint(KEY_ANTIALIASING);
        Object prevTAA = g.getRenderingHint(KEY_TEXT_ANTIALIASING);
        try {
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
            g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_OFF);
            g.setColor(FRAME_FILL);
            g.fillRect(x, top, width, height);
            g.setStroke(new BasicStroke(1f));
            g.setColor(FRAME_BEVEL);
            g.drawRect(x + 1, top + 1, width - 3, height - 3);
            g.setColor(OUTER_OUTLINE);
            g.drawRect(x, top, width - 1, height - 1);

            int sepY = top + titleBarHeight;
            g.setColor(TITLE_LINE);
            g.drawLine(x + 2, sepY, x + width - 3, sepY);
            g.setColor(LINE_HI);
            g.drawLine(x + 2, sepY + 1, x + width - 3, sepY + 1);

            paintBody(g, x, top);
        }
        finally {
            g.setComposite(prevComposite);
            g.setStroke(prevStroke);
            g.setFont(prevFont);
            if (prevAA != null) g.setRenderingHint(KEY_ANTIALIASING, prevAA);
            if (prevTAA != null) g.setRenderingHint(KEY_TEXT_ANTIALIASING, prevTAA);
        }
        return new Dimension(width, height);
    }

    /** A {@code w} x {@code h} button at ({@code x}, {@code y}): the frame's bevel and outline, {@code label} centred
     *  in RuneScape bold; its bounds. */
    static Rectangle button(Graphics2D g, int x, int y, int w, int h, String label) {
        g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_OFF);
        g.setColor(BUTTON_FILL);
        g.fillRect(x, y, w, h);
        g.setColor(FRAME_BEVEL);
        g.drawRect(x, y, w - 1, h - 1);
        g.setColor(OUTER_OUTLINE);
        g.drawRect(x - 1, y - 1, w + 1, h + 1);
        g.setFont(FontManager.getRunescapeBoldFont());
        var fm = g.getFontMetrics();
        g.setColor(TITLE_FG);
        g.drawString(label, x + (w - fm.stringWidth(label)) / 2, y + (h + fm.getAscent()) / 2 - 2);
        return new Rectangle(x, y, w, h);
    }
}
