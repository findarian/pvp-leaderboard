package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.*;
import java.util.function.*;
import javax.inject.*;
import net.runelite.api.Client;
import net.runelite.client.ui.overlay.*;

/** The +GP text of a Team From Scratch event: each gain, the player's own or a teammate's, floats up over the player's
 *  head and fades, one after the other, while "Show +GP text" is on. */
@Singleton
public class GpTextOverlay extends Overlay {
    private static final Font FONT = new Font(Font.DIALOG, Font.BOLD, 12);
    private static final int SHOWN_MS = 3_000;

    private final Client client;
    private final PvPLeaderboardConfig config;
    /** The gains still to show, in order, by what follows the gp: nothing, or " from " and the teammate. */
    private final Map<String, Long> waiting = new LinkedHashMap<>();
    private String text;
    private long since;
    LongSupplier now = () -> System.nanoTime() / 1_000_000;

    @Inject
    public GpTextOverlay(Client client, TourneySvc svc, PvPLeaderboardConfig config) {
        this.client = client;
        this.config = config;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.UNDER_WIDGETS);
        setPriority(Overlay.PRIORITY_LOW);
        svc.tfs.gains = this::add;
    }

    /** {@code gp} gained by {@code from} ({@code null} for the player), added to a gain of theirs still to show. */
    private synchronized void add(String from, long gp) {
        if (config.showTfsGpText()) waiting.merge(from == null ? "" : " from " + from, gp, Long::sum);
    }

    public synchronized Dimension render(Graphics2D g) {
        if (text == null && waiting.isEmpty()) return null;
        long t = now.getAsLong();
        if (text == null || t - since >= SHOWN_MS) next(t);
        var me = text == null || !config.showTfsGpText() ? null : client.getLocalPlayer();
        var head = me == null ? null : me.getCanvasTextLocation(g, "", me.getLogicalHeight() + 80);
        if (head != null) draw(g, head.getX(), head.getY(), (float) (t - since) / SHOWN_MS);
        return null;
    }

    /** The next gain's text, from {@code t} on; none when there is no other. */
    private void next(long t) {
        String from = waiting.isEmpty() ? null : waiting.keySet().iterator().next();
        text = from == null ? null : String.format(Locale.ROOT, "+%,d GP%s", waiting.remove(from), from);
        since = t;
    }

    /** The outlined text, centred on {@code x}, with {@code done} (0 to 1) of its time over. */
    private void draw(Graphics2D g, int x, int y, float done) {
        g.setFont(FONT);
        x -= g.getFontMetrics().stringWidth(text) / 2;
        y -= (int) (done * 30);
        g.setColor(new Color(0, 0, 0, (int) (180 * (1 - done))));
        for (int i = 0; i < 9; i++) if (i != 4) g.drawString(text, x + i % 3 - 1, y + i / 3 - 1);
        g.setColor(new Color((int) (255 * (1 - done)) << 24 | (config.colorblindMode() ? 0xFFFFFF : 0x00C800), true));
        g.drawString(text, x, y);
    }
}
