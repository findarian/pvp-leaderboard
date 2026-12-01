package com.pvp.leaderboard.overlay;

import javax.inject.*;
import net.runelite.client.config.*;
import net.runelite.client.ui.overlay.*;

/** "Turn off all visual settings": while it is ticked the drawings it holds are off the game view; no setting is
 *  written, so each keeps its own choice. */
@Singleton
public class VisualSwitch
{
    static final String GROUP = "PvPLeaderboard", KEY = "turnOffVisuals", KEPT = "turnOffVisualsKept";
    /** The ten settings the switch covers; written on once for a settings profile whose switch is ticked ({@link #KEPT}). */
    static final String[] LISTED = {"showOwnRank", "enableWhitelistRanks", "showMmrChangeNotification", "showKillStreakBox",
        "killStreakBoxInFfaPortal", "showFightBox", "showTournamentReminders", "enablePvpLookupMenu", "showTfsGpBox", "showTfsGpText"};
    private final ConfigManager config;
    private final OverlayManager overlays;
    private Overlay[] hidden = {};

    @Inject
    public VisualSwitch(ConfigManager config, OverlayManager overlays)
    {
        this.config = config;
        this.overlays = overlays;
    }

    /** The drawings off the game view while the switch is ticked. */
    public void hide(Overlay... drawings)
    {
        hidden = drawings;
    }

    /** The switch is ticked. */
    public boolean on()
    {
        return "true".equals(config.getConfiguration(GROUP, KEY));
    }

    /** A setting of the plugin changed: the switch's own change shows or hides the drawings. */
    public void changed(String key)
    {
        if (KEY.equals(key)) settle();
    }

    /** The drawings shown or hidden as the switch stands. */
    public void settle()
    {
        if (config.getConfiguration(GROUP, KEPT) == null)
        {
            if (on()) for (String k : LISTED) config.setConfiguration(GROUP, k, "true");
            config.setConfiguration(GROUP, KEPT, "true");
        }
        boolean visible = !on();
        for (var o : hidden)
        {
            if (visible) overlays.add(o);
            else overlays.remove(o);
        }
    }
}
