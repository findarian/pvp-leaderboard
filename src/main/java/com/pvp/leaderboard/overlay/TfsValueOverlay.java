package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import javax.inject.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.components.*;

/** The movable Team From Scratch box: in a running event the player's gains and the team's figures, red below 0, with
 *  the time to the event's end at the right of its first line while "Team From Scratch countdown" is on; shown while
 *  "Team From Scratch gp box" is on. */
@Singleton
public class TfsValueOverlay extends OverlayPanel
{
    private final TourneySvc svc;
    private final PvPLeaderboardConfig config;

    @Inject
    public TfsValueOverlay(TourneySvc svc, PvPLeaderboardConfig config)
    {
        this.svc = svc;
        this.config = config;
        setPosition(OverlayPosition.TOP_CENTER);
        panelComponent.setPreferredSize(new Dimension(220, 0));
    }

    /** Snaps into a corner only while it has no spot of its own, so a dropped box stays where it was dropped. */
    public boolean isSnappable()
    {
        return getPreferredLocation() == null;
    }

    public Dimension render(Graphics2D g)
    {
        String[] l = config.showTfsGpBox() ? svc.tfs.figures() : null;
        if (l == null) return null;
        String c = config.showTfsCountdown() ? svc.tfs.clock() : null;
        for (String s : l)
        {
            panelComponent.getChildren().add(LineComponent.builder().left(s).right(c).leftColor(s.contains(": -") ? TourneyPopup.RED_FG : Color.WHITE).build());
            c = null;
        }
        var d = super.render(g);
        if (d != null && svc.tfs.blink())
        {
            g.setColor(Color.YELLOW);
            for (int i = 0; i < 2; i++) g.drawRect(i, i, d.width - 1 - 2 * i, d.height - 1 - 2 * i);
        }
        return d;
    }
}
