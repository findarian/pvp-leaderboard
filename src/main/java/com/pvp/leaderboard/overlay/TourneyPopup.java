package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.Deque;
import java.util.List;
import java.util.function.*;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.client.config.*;
import net.runelite.client.ui.*;
import static java.awt.RenderingHints.*;

/**
 * The tournament box centred at the top of the game view: a round's pairing, a start reminder or an alert, one at a time,
 * its first line the title. The frame is 80% opaque and the text solid. A box waits while the player is in combat; each
 * time it starts to show it reads its lines (a reminder with none is dropped) and its time starts. Dismiss, at the bottom
 * right, closes any box. A pairing shows for 20 s and closes for good when combat starts while it shows, or on
 * {@link #challenged()}. An alert shows for 20 s; its I'm here, at the bottom left, runs once and closes it. A reminder
 * follows its settings, and its Don't show this again, left of Dismiss, turns them off. A reminder offered with Register
 * has it at the bottom left: one press runs it once, drops the button and starts the time again; the answer then gives
 * the box its new lines, or closes it. A held box has no time limit and no Dismiss, and shows its lines as they read
 * now, while it has any; its one button, at the bottom left, closes it and runs its action. A box queued while a held
 * box is the last one goes ahead of it. A line that starts with {@code TfsWatch.RED} is drawn in red, without it.
 */
@Slf4j
public final class TourneyPopup extends Popup implements TourneyAlerts.Boxes
{
    static final int W = 330, PAD = 8, TOP = 22, BTN_H = 22;
    static final String DONT = "Don't show this again", DISMISS = "Dismiss", REGISTER = "Register", HERE = "I'm here";
    static final Color RED_FG = new Color(0xFF3B3B);

    /** The seconds a pairing or an alert shows. */
    static final int FIXED_S = 20;

    /** A pairing, a reminder or an alert and where its lines come from; a reminder's event, its Register while not
     *  pressed, and whether it was pressed; an alert's I'm here, or a held box's button and its label; once shown, when
     *  it showed, its lines, wrapped, and its size. */
    static final class Box
    {
        final boolean pairing;
        final String event;
        final Supplier<String[]> source;
        Runnable register, here;
        boolean pressed, alert, held;
        long since;
        String label = HERE;
        String[] lines;
        List<String> title, body;
        int titleH, h;

        Box(boolean pairing, String event, Runnable register, Supplier<String[]> source)
        {
            this.pairing = pairing;
            this.event = event;
            this.register = register;
            this.source = source;
        }
    }

    private final Deque<Box> queue = new ArrayDeque<>();
    private final PvPLeaderboardConfig config;
    private final ConfigManager configManager;
    private final BooleanSupplier inCombat;
    private final LongSupplier now;
    /** The box on screen and its buttons, from the last frame; {@code null} while none shows. */
    volatile Box shown;
    volatile Rectangle dontAt, dismissAt, registerAt, hereAt;

    public TourneyPopup(Client client, PvPLeaderboardConfig config, ConfigManager configManager, BooleanSupplier inCombat, LongSupplier now)
    {
        super(client, log, "TourneyPopup", W, TOP);
        this.config = config;
        this.configManager = configManager;
        this.inCombat = inCombat;
        this.now = now;
    }

    /** Queues a box: a round's pairing ({@code pairing}), none while "Turn off all visual settings" is ticked, or a
     *  start reminder. */
    @Override
    public synchronized void show(boolean pairing, String... lines)
    {
        if (pairing && config.turnOffVisuals()) return;
        add(new Box(pairing, null, null, () -> lines));
    }

    /** Queues a reminder for {@code tournamentId}, with Register when {@code register} is given. */
    @Override
    public synchronized void remind(String tournamentId, Runnable register, Supplier<String[]> lines)
    {
        add(new Box(false, tournamentId, register, lines));
    }

    /** The box whose Register was pressed for {@code tournamentId} gives way to one with {@code lines}, its time from
     *  when it shows; {@code null} closes it. */
    @Override
    public synchronized void answer(String tournamentId, Supplier<String[]> lines)
    {
        Deque<Box> next = new ArrayDeque<>();
        boolean found = false;
        for (Box b : queue)
        {
            if (!found && b.pressed && tournamentId.equals(b.event))
            {
                found = true;
                if (b == shown) hide();
                if (lines != null) next.add(new Box(false, null, null, lines));
            }
            else next.add(b);
        }
        queue.clear();
        queue.addAll(next);
    }

    /** Queues an alert, with I'm here when {@code here} is given. */
    @Override
    public synchronized void alert(Runnable here, String... lines)
    {
        Box b = new Box(false, null, null, () -> lines);
        b.alert = true;
        b.here = here;
        add(b);
    }

    /** Queues an alert whose lines are read when it starts to show; none then, or at a later frame, drops it. */
    public synchronized void notice(Supplier<String[]> lines)
    {
        Box b = new Box(false, null, null, lines);
        b.alert = true;
        add(b);
    }

    /** {@code b} joins the queue, ahead of a held box at its end. */
    private void add(Box b)
    {
        Box last = queue.peekLast();
        boolean held = last != null && last.held;
        if (held) queue.pollLast();
        queue.add(b);
        if (held) queue.add(last);
    }

    /** Queues a box with no time limit and no Dismiss, shown while {@code lines} has lines, whose {@code button} closes
     *  it and runs {@code press}. */
    public synchronized void hold(Supplier<String[]> lines, String button, Runnable press)
    {
        Box b = new Box(false, null, null, lines);
        b.alert = b.held = true;
        b.here = press;
        b.label = button;
        queue.add(b);
    }

    /** Drops every pairing, on screen or waiting. */
    public synchronized void challenged()
    {
        queue.removeIf(b -> b.pairing);
        Box b = shown;
        if (b != null && b.pairing) hide();
    }

    /** Drops every box. */
    public synchronized void clear()
    {
        queue.clear();
        hide();
    }

    private void hide()
    {
        shown = null;
        dontAt = dismissAt = registerAt = hereAt = null;
    }

    /** The first box that may show and whose time has not run out: a pairing or an alert 20 s, a reminder while its
     *  setting is on, its 1-30 s. The boxes before it are dropped. */
    private synchronized Box head(long t)
    {
        for (Box b; (b = queue.peek()) != null; queue.poll())
        {
            boolean fixed = b.pairing || b.alert;
            int s = fixed ? FIXED_S : Math.max(1, Math.min(30, config.reminderPopupSeconds()));
            if (b.held ? b.source.get() != null : (fixed || config.showTournamentReminders()) && (b.since == 0 || t - b.since < s * 1000L)) return b;
        }
        return null;
    }

    /** {@code b} leaves the queue. */
    private synchronized void drop(Box b)
    {
        queue.remove(b);
    }

    @Override
    Dimension draw(Graphics2D g)
    {
        long t = now.getAsLong();
        Box b = head(t);
        if (b != null && inCombat.getAsBoolean())
        {
            if (b.pairing && b.since != 0) drop(b);
            b.since = 0;
            b = null;
        }
        if (b != null && b.since == 0 && !start(b, t)) b = null;
        else if (b != null && b.alert && b.source.get() == null)
        {
            drop(b);
            b = null;
        }
        if (b == null)
        {
            hide();
            return null;
        }
        String[] l = b.held ? b.source.get() : null;
        if (l != null && l != b.lines)
        {
            b.lines = l;
            b.title = null;
        }
        if (b.title == null) layout(b, g);
        shown = b;
        return paint(g, 0.8f, null, b.h, b.titleH);
    }

    /** The box starts to show at {@code t} with its lines read now; without any it is dropped. */
    private synchronized boolean start(Box b, long t)
    {
        String[] l = b.source.get();
        if (l == null)
        {
            queue.remove(b);
            return false;
        }
        b.lines = l;
        b.title = null;
        b.since = t;
        return true;
    }

    /** A press on Register runs it; one on I'm here or a held box's button closes the box and runs it; one on Don't
     *  show this again or Dismiss closes the box. Each is consumed; any other press passes through. */
    public MouseEvent press(MouseEvent e)
    {
        Rectangle reg = registerAt, here = hereAt, dont = dontAt, dismiss = dismissAt;
        if (reg != null && reg.contains(e.getPoint()))
        {
            Runnable r = takeRegister();
            if (r != null)
            {
                r.run();
                e.consume();
            }
            return e;
        }
        if (here != null && here.contains(e.getPoint()))
        {
            Box b = close();
            if (b != null && b.here != null)
            {
                b.here.run();
                e.consume();
            }
            return e;
        }
        boolean off = dont != null && dont.contains(e.getPoint());
        if (off || dismiss != null && dismiss.contains(e.getPoint()))
        {
            Box b = close();
            if (off && b != null) configManager.setConfiguration("PvPLeaderboard", "showTournamentReminders", false);
            e.consume();
        }
        return e;
    }

    /** The Register of the box on screen, once: the button goes and the box's time starts again; {@code null} when the box
     *  or its Register is gone. */
    private synchronized Runnable takeRegister()
    {
        Box b = shown;
        if (b == null || queue.peek() != b || b.register == null) return null;
        Runnable r = b.register;
        b.register = null;
        b.pressed = true;
        b.since = now.getAsLong();
        registerAt = null;
        return r;
    }

    /** The box on screen leaves the queue; {@code null} when it already left. */
    private synchronized Box close()
    {
        Box b = shown;
        if (b == null || queue.peek() != b) return null;
        queue.poll();
        hide();
        return b;
    }

    /** The box's lines wrapped to its width, and its height: the title bar, the lines, the buttons. */
    static void layout(Box b, Graphics2D g)
    {
        FontMetrics tf = g.getFontMetrics(FontManager.getRunescapeBoldFont()), bf = g.getFontMetrics(FontManager.getRunescapeFont());
        b.title = wrap(b.lines[0], tf);
        b.body = new ArrayList<>();
        for (int i = 1; i < b.lines.length; i++) b.body.addAll(wrap(b.lines[i], bf));
        b.titleH = b.title.size() * tf.getHeight() + PAD;
        b.h = b.titleH + b.body.size() * bf.getHeight() + PAD * 5 / 2 + BTN_H;
    }

    /** {@code text} broken at spaces into lines that fit inside the box; the lines of one that starts with
     *  {@code TfsWatch.RED} each start with it, and it takes no room. */
    static List<String> wrap(String text, FontMetrics fm)
    {
        String red = text.startsWith(TfsWatch.RED) ? TfsWatch.RED : "";
        List<String> out = new ArrayList<>();
        String line = "";
        for (String w : text.substring(red.length()).split(" "))
        {
            String next = line.isEmpty() ? w : line + " " + w;
            if (!line.isEmpty() && fm.stringWidth(next) > W - 2 * PAD)
            {
                out.add(red + line);
                line = w;
            }
            else line = next;
        }
        out.add(red + line);
        return out;
    }

    /** The title, the lines and the buttons, solid over the frame: Register, I'm here or a held box's button at the
     *  bottom left when given, Dismiss at the bottom right, and on a reminder Don't show this again left of it. */
    @Override
    void paintBody(Graphics2D g, int x, int y, String text)
    {
        Box b = shown;
        g.setComposite(AlphaComposite.SrcOver);
        g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
        g.setRenderingHint(KEY_TEXT_ANTIALIASING, VALUE_TEXT_ANTIALIAS_ON);
        lines(g, b.title, FontManager.getRunescapeBoldFont(), TITLE_FG, x, y + PAD / 2);
        lines(g, b.body, FontManager.getRunescapeFont(), BODY_FG, x, y + b.titleH + PAD / 2);
        FontMetrics fm = g.getFontMetrics(FontManager.getRunescapeBoldFont());
        int by = y + b.h - PAD - BTN_H, sw = fm.stringWidth(DISMISS) + 2 * PAD, dw = fm.stringWidth(DONT) + 2 * PAD;
        dismissAt = b.held ? null : button(g, x + W - PAD - sw, by, sw, BTN_H, DISMISS);
        dontAt = b.pairing || b.alert ? null : button(g, x + W - 2 * PAD - sw - dw, by, dw, BTN_H, DONT);
        Runnable reg = b.register;
        registerAt = reg == null ? null : button(g, x + PAD, by, fm.stringWidth(REGISTER) + 2 * PAD, BTN_H, REGISTER);
        hereAt = b.here == null ? null : button(g, x + PAD, by, fm.stringWidth(b.label) + 2 * PAD, BTN_H, b.label);
    }

    /** {@code lines} centred across the box from {@code top}, at {@code f} in {@code c}; one that starts with
     *  {@code TfsWatch.RED} in {@code RED_FG}, without it. */
    static void lines(Graphics2D g, List<String> lines, Font f, Color c, int x, int top)
    {
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics();
        for (String l : lines)
        {
            boolean red = l.startsWith(TfsWatch.RED);
            if (red) l = l.substring(1);
            g.setColor(red ? RED_FG : c);
            g.drawString(l, x + (W - fm.stringWidth(l)) / 2, top + fm.getAscent());
            top += fm.getHeight();
        }
    }
}
