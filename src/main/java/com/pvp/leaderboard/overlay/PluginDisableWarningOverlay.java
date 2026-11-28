package com.pvp.leaderboard.overlay;

import lombok.*;
import java.awt.*;
import java.awt.event.*;
import java.util.function.*;
import javax.inject.*;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.client.ui.*;
import net.runelite.client.input.MouseAdapter;
import static java.awt.RenderingHints.*;

/**
 * In-game warning popup shown after the player disabled the plugin
 * mid-fight in an LMS arena (a {@code plugin_disabled} freeze-log).
 *
 * <p>Painted in the OSRS Collection-Log palette of {@link Popup}, at the
 * tournament box's size and layout, with two differences from a toast:
 * <ul>
 *   <li>It carries an explicit <b>OK</b> button the user must click to
 *       acknowledge — it does not silently fade away like a
 *       toast. (It still self-dismisses after the 10 s
 *       window as a safety net so it can never wedge on screen.)</li>
 *   <li>It is <b>not</b> config-gated. It waits while the player is in
 *       combat; its 10 s start when it shows.</li>
 * </ul>
 *
 * <p>The plugin calls {@link #showWarning()} on the next
 * {@code LOGGED_IN} after the pending-warning config marker is found,
 * registers {@link #mouse} with RuneLite's mouse manager so the OK click is
 * caught, and passes a {@link #setOnDismiss dismiss callback} that
 * clears the config marker. Dismissal (OK click OR 10 s elapse) fires
 * that callback exactly once.
 *
 * <p><b>Threading:</b> {@link #showWarning()} is callable from any
 * thread; render runs on the RuneLite game thread; the mouse callback
 * runs on the AWT thread. Active-state fields are {@code volatile}.
 */
@Slf4j
@Singleton
public final class PluginDisableWarningOverlay extends Popup
{
    /** Total on-screen window (safety self-dismiss). */
    static final long VISIBLE_MS = 10_000L;

    /** The title, then the warning. */
    static final String[] LINES = {"Warning", "Turning off a plugin mid fight will result in you being banned from the plugin. Do not do it again."};

    /** When it started to show; -1 while it waits to show, 0 while it is not up. */
    private volatile long shownSince;
    /** OK-button screen bounds from the last paint; consulted by the
     *  mouse handler. Null when not showing / not yet painted. */
    private volatile Rectangle okBounds;
    /** Fired once on dismissal (OK click or timeout) — clears the
     *  config marker. */
    @Setter private volatile Runnable onDismiss;
    /** True in a fight: it waits. */
    @Setter private volatile BooleanSupplier busy = () -> false;
    /** Its lines laid out as the tournament box lays out its own, at its first frame. */
    private TourneyPopup.Box box;

    @Inject
    public PluginDisableWarningOverlay(Client client)
    {
        super(client, log, "PluginDisableWarningOverlay", TourneyPopup.W, TourneyPopup.TOP);
    }

    /** Show the warning out of combat. Safe from any thread; a re-show while one is
     *  already visible simply restarts the 10 s window. */
    public void showWarning()
    {
        okBounds = null;
        shownSince = -1L;
    }

    /** Drop active state without firing the dismiss callback. Called on
     *  plugin shutdown. Idempotent. */
    public void clear()
    {
        shownSince = 0L;
        okBounds = null;
    }

    boolean isShowing()
    {
        return shownSince != 0L;
    }

    /** Dismiss (OK click or timeout): drop state + fire the callback
     *  exactly once. */
    void dismiss()
    {
        boolean wasShowing = isShowing();
        clear();
        Runnable cb = onDismiss;
        if (wasShowing && cb != null)
        {
            try
            {
                cb.run();
            }
            catch (Exception e)
            {
            }
        }
    }

    @Override
    Dimension draw(Graphics2D g)
    {
        long start = shownSince;
        if (start == 0L)
        {
            return null;
        }
        if (busy.getAsBoolean())
        {
            shownSince = -1L;
            okBounds = null;
            return null;
        }
        long now = System.currentTimeMillis();
        if (start < 0) shownSince = start = now;
        long elapsed = now - start;
        if (elapsed >= VISIBLE_MS)
        {
            // Safety self-dismiss so the popup can never wedge on screen.
            dismiss();
            return null;
        }
        if (box == null)
        {
            box = new TourneyPopup.Box(false, null, null, null);
            box.lines = LINES;
            TourneyPopup.layout(box, g);
        }
        return paint(g, fade(elapsed, VISIBLE_MS), null, box.h, box.titleH);
    }

    /** The title, the warning's lines and OK at the bottom right, as the tournament box draws its own. */
    @Override
    void paintBody(Graphics2D g, int x, int y, String text)
    {
        g.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
        g.setRenderingHint(KEY_TEXT_ANTIALIASING, VALUE_TEXT_ANTIALIAS_ON);
        TourneyPopup.lines(g, box.title, FontManager.getRunescapeBoldFont(), TITLE_FG, x, y + TourneyPopup.PAD / 2);
        TourneyPopup.lines(g, box.body, FontManager.getRunescapeFont(), BODY_FG, x, y + box.titleH + TourneyPopup.PAD / 2);
        int w = g.getFontMetrics(FontManager.getRunescapeBoldFont()).stringWidth("OK") + 2 * TourneyPopup.PAD;
        // Record the screen-space bounds so the mouse handler can hit-test.
        okBounds = button(g, x + TourneyPopup.W - TourneyPopup.PAD - w, y + box.h - TourneyPopup.PAD - TourneyPopup.BTN_H, w,
            TourneyPopup.BTN_H, "OK");
    }

    /** Registered with RuneLite's mouse manager: a press on the OK button
     *  (while showing) dismisses and is consumed; every other event passes
     *  through unchanged ({@link MouseAdapter} returns it). */
    public final MouseAdapter mouse = new MouseAdapter()
    {
        @Override
        public MouseEvent mousePressed(MouseEvent e)
        {
            Rectangle r;
            if (isShowing() && (r = okBounds) != null && r.contains(e.getX(), e.getY()))
            {
                dismiss();
                e.consume();
            }
            return e;
        }
    };
}
