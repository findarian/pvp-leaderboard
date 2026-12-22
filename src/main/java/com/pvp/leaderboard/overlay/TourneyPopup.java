package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.Deque;
import java.util.List;
import java.util.function.*;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.client.ui.*;
import static java.awt.RenderingHints.*;

/**
 * The event box centred at the top of the game view, one box at a time, its first line the title. The frame is 80%
 * opaque and the text solid. A box waits while the player is in combat; each time it starts to show it reads its lines
 * (a box with none is dropped) and its 20 s start. A pairing closes for good when combat starts while it shows, or on
 * {@link #challenged()}. A box's button, at the bottom left, closes it and runs its action; its close button, at the
 * bottom right, closes it; a reminder's "Don't show this again", left of that one, closes it and runs its own action. A
 * held box has no time limit and no close button, and shows its lines as they read now, while it has any; a box queued
 * while a held box is the last one goes ahead of it. A line that starts with {@code TfsWatch.RED} is drawn in red,
 * without it.
 */
@Slf4j
public final class TourneyPopup extends Popup implements TourneySvc.Boxes {
    static final int W = 330, PAD = 8, TOP = 22, BTN_H = 22;
    static final String DISMISS = "Dismiss", NEVER = "Don't show this again";
    public static final Color RED_FG = new Color(0xFF3B3B);

    /** The seconds a box that is not held shows. */
    static final int FIXED_S = 20;

    /** A box: where its lines come from, its button and action, its close button; once shown, when it showed, its
     *  lines, wrapped, and its size. */
    static final class Box {
        final boolean pairing, held;
        final Supplier<String[]> source;
        final String button, close;
        final Runnable press;
        /** A reminder's "Don't show this again". */
        Runnable never;
        long since;
        String[] lines;
        List<String> title, body;
        int titleH, h;

        Box(boolean pairing, boolean held, Supplier<String[]> source, String button, String close, Runnable press) {
            this.pairing = pairing;
            this.held = held;
            this.source = source;
            this.button = button;
            this.close = close;
            this.press = press;
        }
    }

    private final Deque<Box> queue = new ArrayDeque<>();
    private final BooleanSupplier inCombat;
    private final LongSupplier now;
    /** The box on screen and its buttons, from the last frame; {@code null} while none shows. */
    volatile Box shown;
    volatile Rectangle hereAt, neverAt, dismissAt;

    public TourneyPopup(Client client, BooleanSupplier inCombat, LongSupplier now) {
        super(client, log, "TourneyPopup", W, TOP);
        this.inCombat = inCombat;
        this.now = now;
    }

    public synchronized void show(boolean pairing, String... lines) {
        add(new Box(pairing, false, () -> lines, null, DISMISS, null));
    }

    public synchronized void alert(String button, String close, Runnable press, String... lines) {
        add(new Box(false, false, () -> lines, button, close, press));
    }

    public synchronized void notice(Supplier<String[]> lines) {
        add(new Box(false, false, lines, null, DISMISS, null));
    }

    public synchronized void remind(Runnable register, Runnable never, Supplier<String[]> lines) {
        Box b = new Box(false, false, lines, register == null ? null : "Register", DISMISS, register);
        b.never = never;
        add(b);
    }

    /** A box with no time limit and no close button, shown while {@code lines} has lines, whose {@code button}
     *  closes it and runs {@code press}. */
    public synchronized void hold(Supplier<String[]> lines, String button, Runnable press) {
        queue.add(new Box(false, true, lines, button, null, press));
    }

    /** {@code b} joins the queue, ahead of a held box at its end. */
    private void add(Box b) {
        Box last = queue.peekLast();
        boolean held = last != null && last.held;
        if (held) queue.pollLast();
        queue.add(b);
        if (held) queue.add(last);
    }

    /** Drops every pairing, on screen or waiting. */
    public synchronized void challenged() {
        queue.removeIf(b -> b.pairing);
        Box b = shown;
        if (b != null && b.pairing) hide();
    }

    /** Drops every box. */
    public synchronized void clear() {
        queue.clear();
        hide();
    }

    private void hide() {
        shown = null;
        hereAt = neverAt = dismissAt = null;
    }

    /** The first box that may show and whose time has not run out; the boxes before it are dropped. */
    private synchronized Box head(long t) {
        for (Box b; (b = queue.peek()) != null; queue.poll()) {
            if (b.held ? b.source.get() != null : b.since == 0 || t - b.since < FIXED_S * 1000L) return b;
        }
        return null;
    }

    private synchronized void drop(Box b) {
        queue.remove(b);
    }

    Dimension draw(Graphics2D g) {
        long t = now.getAsLong();
        Box b = head(t);
        if (b != null && inCombat.getAsBoolean()) {
            if (b.pairing && b.since != 0) drop(b);
            b.since = 0;
            b = null;
        }
        if (b != null && b.since == 0 && !start(b, t)) b = null;
        else if (b != null && !b.held && b.source.get() == null) {
            drop(b);
            b = null;
        }
        if (b == null) {
            hide();
            return null;
        }
        String[] l = b.held ? b.source.get() : null;
        if (l != null && l != b.lines) {
            b.lines = l;
            b.title = null;
        }
        if (b.title == null) layout(b, g);
        shown = b;
        return paint(g, 0.8f, b.h, b.titleH);
    }

    /** The box starts to show at {@code t} with its lines read now; without any it is dropped. */
    private synchronized boolean start(Box b, long t) {
        String[] l = b.source.get();
        if (l == null) {
            queue.remove(b);
            return false;
        }
        b.lines = l;
        b.title = null;
        b.since = t;
        return true;
    }

    /** A press on one of the box's buttons closes it, runs that button's action and is consumed; any other press passes
     *  through. */
    public MouseEvent press(MouseEvent e) {
        boolean run = at(hereAt, e), never = at(neverAt, e);
        if (run || never || at(dismissAt, e)) {
            Box b = close();
            Runnable job = b == null ? null : run ? b.press : never ? b.never : null;
            if (job != null) job.run();
            e.consume();
        }
        return e;
    }

    private static boolean at(Rectangle r, MouseEvent e) {
        return r != null && r.contains(e.getPoint());
    }

    /** The box on screen leaves the queue; {@code null} when it already left. */
    private synchronized Box close() {
        Box b = shown;
        if (b == null || queue.peek() != b) return null;
        queue.poll();
        hide();
        return b;
    }

    /** The box's lines wrapped to its width, and its height: the title bar, the lines, the buttons. */
    static void layout(Box b, Graphics2D g) {
        FontMetrics tf = g.getFontMetrics(FontManager.getRunescapeBoldFont()), bf = g.getFontMetrics(FontManager.getRunescapeFont());
        b.title = wrap(b.lines[0], tf);
        b.body = new ArrayList<>();
        for (int i = 1; i < b.lines.length; i++) b.body.addAll(wrap(b.lines[i], bf));
        b.titleH = b.title.size() * tf.getHeight() + PAD;
        b.h = b.titleH + b.body.size() * bf.getHeight() + PAD * 5 / 2 + BTN_H;
    }

    /** {@code text} broken at spaces into lines that fit inside the box; the lines of one that starts with
     *  {@code TfsWatch.RED} each start with it, and it takes no room. */
    static List<String> wrap(String text, FontMetrics fm) {
        String red = text.startsWith(TfsWatch.RED) ? TfsWatch.RED : "";
        List<String> out = new ArrayList<>();
        String line = "";
        for (String w : text.substring(red.length()).split(" ")) {
            String next = line.isEmpty() ? w : line + " " + w;
            if (!line.isEmpty() && fm.stringWidth(next) > W - 2 * PAD) {
                out.add(red + line);
                line = w;
            }
            else line = next;
        }
        out.add(red + line);
        return out;
    }

    /** The title, the lines and the buttons, solid over the frame: the box's button at the bottom left, its close
     *  button at the bottom right, "Don't show this again" left of that one. */
    void paintBody(Graphics2D g, int x, int y) {
        Box b = shown;
        g.setComposite(AlphaComposite.SrcOver);
        g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
        g.setRenderingHint(KEY_TEXT_ANTIALIASING, VALUE_TEXT_ANTIALIAS_ON);
        lines(g, b.title, FontManager.getRunescapeBoldFont(), TITLE_FG, x, y + PAD / 2);
        lines(g, b.body, FontManager.getRunescapeFont(), BODY_FG, x, y + b.titleH + PAD / 2);
        var fm = g.getFontMetrics(FontManager.getRunescapeBoldFont());
        int by = y + b.h - PAD - BTN_H;
        int cw = b.close == null ? 0 : fm.stringWidth(b.close) + 2 * PAD, nw = fm.stringWidth(NEVER) + 2 * PAD;
        dismissAt = b.close == null ? null : button(g, x + W - PAD - cw, by, cw, BTN_H, b.close);
        neverAt = b.never == null ? null : button(g, x + W - 2 * PAD - cw - nw, by, nw, BTN_H, NEVER);
        hereAt = b.button == null ? null : button(g, x + PAD, by, fm.stringWidth(b.button) + 2 * PAD, BTN_H, b.button);
    }

    /** {@code lines} centred across the box from {@code top}, at {@code f} in {@code c}; one that starts with
     *  {@code TfsWatch.RED} in {@code RED_FG}, without it. */
    static void lines(Graphics2D g, List<String> lines, Font f, Color c, int x, int top) {
        g.setFont(f);
        var fm = g.getFontMetrics();
        for (String l : lines) {
            boolean red = l.startsWith(TfsWatch.RED);
            if (red) l = l.substring(1);
            g.setColor(red ? RED_FG : c);
            g.drawString(l, x + (W - fm.stringWidth(l)) / 2, top + fm.getAscent());
            top += fm.getHeight();
        }
    }
}
