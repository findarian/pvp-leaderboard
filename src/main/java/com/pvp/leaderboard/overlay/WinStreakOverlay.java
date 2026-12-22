package com.pvp.leaderboard.overlay;

import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.config.PvPLeaderboardConfig.BoxSize;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.perf.*;
import com.pvp.leaderboard.tournament.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.*;
import javax.inject.*;
import net.runelite.api.Client;
import net.runelite.api.KeyCode;
import net.runelite.api.Player;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.components.*;
import static java.lang.Math.*;

/** The movable kill streak box: the current streak in one style, then the longest and the wins and losses while their
 *  settings are on. Shown everywhere with "Always show", else inside the FFA portal, until the minutes set have passed
 *  since the last hit. */
@Singleton
public class WinStreakOverlay extends OverlayPanel {
    private static final int BORDER = 2, GAP = 1, SHADOW = 1;

    private final Client client;
    private final PvPLeaderboardConfig config;
    private final Streaks streaks;
    private final FightMonitor fightMonitor;
    private final TourneySvc svc;
    private final LongSupplier nowMs;
    public final AltButton button = new AltButton("showKillStreakBox", "Kill Streak Box");

    @Inject
    public WinStreakOverlay(Client client, PvPLeaderboardConfig config, Streaks streaks, FightMonitor fightMonitor, TourneySvc svc) {
        this(client, config, streaks, fightMonitor, svc, System::currentTimeMillis);
    }

    WinStreakOverlay(Client client, PvPLeaderboardConfig config, Streaks streaks, FightMonitor fightMonitor, TourneySvc svc,
        LongSupplier nowMs) {
        this.client = client;
        this.config = config;
        this.streaks = streaks;
        this.fightMonitor = fightMonitor;
        this.svc = svc;
        this.nowMs = nowMs;
        setPosition(OverlayPosition.TOP_LEFT);
        setPriority(Overlay.PRIORITY_LOW);
        setResizable(false);
    }

    /** None: a size stored for the box is not used. */
    public Dimension getPreferredSize() {
        return null;
    }

    /** Snaps into a corner only while it has no spot of its own, so a dropped box stays where it was dropped. */
    public boolean isSnappable() {
        return getPreferredLocation() == null;
    }

    public Dimension render(Graphics2D g) {
        try {
            Dimension d = box(g);
            if (!client.isKeyPressed(KeyCode.KC_ALT) || fightMonitor.isInCombat()) return d;
            return button.under(g, getBounds(), d, config.showKillStreakBox(), "killStreakBoxTextSize", config.killStreakBoxTextSize(),
                "killStreakBoxSize", config.killStreakBoxSize() == BoxSize.COMPACT ? BoxSize.NORMAL : BoxSize.COMPACT);
        }
        catch (Exception e) {
            return null;
        }
    }

    /** The box alone; null while it does not show. */
    private Dimension box(Graphics2D g) {
        panelComponent.getChildren().clear();
        Player me = client.getLocalPlayer();
        String self = me == null ? null : me.getName();
        if (self == null || self.isBlank() || !shows()) return null;
        boolean compact = config.killStreakBoxSize() == BoxSize.COMPACT;
        Font font = FightBoxOverlay.font(config.killStreakBoxTextSize());
        int b = compact ? 1 : BORDER, w = 0;
        for (String line : lines(self, compact)) {
            panelComponent.getChildren().add(LineComponent.builder().left(line).leftFont(font).rightFont(font).build());
            w = max(w, g.getFontMetrics(font).stringWidth(line));
        }
        panelComponent.setBorder(new Rectangle(b, b, b, b));
        panelComponent.setGap(new Point(0, compact ? 0 : GAP));
        panelComponent.setPreferredSize(new Dimension(w + 2 * b + SHADOW, 0));
        return super.render(g);
    }

    private boolean shows() {
        return (config.showKillStreakBox() || config.killStreakBoxInFfaPortal() && fightMonitor.isInsideFfaPortal())
            && (!config.killStreakBoxHideOutOfCombat()
                || nowMs.getAsLong() - fightMonitor.getLastHitMs() <= config.killStreakBoxHideAfterMinutes() * 60_000L);
    }

    /** {@code self}'s lines, in shorter words when {@code compact}. */
    private List<String> lines(String self, boolean compact) {
        var style = style(self);
        var s = streaks.of(self, style);
        List<String> out = new ArrayList<>();
        out.add(style.label + (compact ? " Streak: " : " Current Kill Streak: ") + s.current);
        if (config.killStreakBoxShowLongest()) out.add((compact ? "Longest: " : "Longest Kill Streak: ") + s.longest);
        if (config.killStreakBoxShowWinLoss()) out.add("W/L: " + s.wins + "-" + s.losses);
        return out;
    }

    /** The style shown: the one picked, or with auto-switch the running event's or the last fight's; NH for none. */
    private StreakBucket style(String self) {
        var s = !config.killStreakBoxAutoSwitch() ? config.killStreakBoxBucket()
            : svc.running(svc.registered()) ? StreakBucket.EVENT : streaks.last(self);
        return s == null ? StreakBucket.NH : s;
    }
}
