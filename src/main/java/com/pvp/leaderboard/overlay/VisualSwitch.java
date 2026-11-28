package com.pvp.leaderboard.overlay;

import java.util.*;
import javax.inject.*;
import net.runelite.client.config.*;
import net.runelite.client.ui.overlay.*;

/** "Turn off all visual settings": the switch and the listed settings kept as one state, both ways; the opponent
 *  outline, which has no setting, out of the game view while it is ticked. */
@Singleton
public class VisualSwitch
{
    static final String GROUP = "PvPLeaderboard", KEY = "turnOffVisuals";
    /** The settings the switch writes; each is on by default. */
    static final String[] LISTED = {"showOwnRank", "enableWhitelistRanks", "showMmrChangeNotification", "showKillStreakBox",
        "killStreakBoxInFfaPortal", "showFightBox", "showTournamentReminders", "enablePvpLookupMenu", "showTfsGpBox", "showTfsGpText"};
    private static final String[] SWITCH = {KEY};
    private final ConfigManager config;
    private final OverlayManager overlays;
    private final Overlay[] hidden;
    /** True while the switch writes; the change events its own writes post are not rules to apply. */
    private boolean writing;

    @Inject
    public VisualSwitch(ConfigManager config, OverlayManager overlays, TournamentOpponentOverlay outline)
    {
        this.config = config;
        this.overlays = overlays;
        hidden = new Overlay[]{outline};
    }

    /** The switch is ticked. */
    public boolean on()
    {
        return "true".equals(config.getConfiguration(GROUP, KEY));
    }

    /** A setting of the plugin changed. The switch ticked with a listed setting on writes them all off, unticked with
     *  all of them off writes them all on; a listed setting turned on unticks it, the last one turned off ticks it. */
    public void changed(String key)
    {
        if (writing) return;
        boolean on = on(), any = any();
        if (KEY.equals(key))
        {
            if (on == any) write(LISTED, !on);
            show(!on);
        }
        else if (on == any && Arrays.asList(LISTED).contains(key))
        {
            write(SWITCH, !any);
            show(any);
        }
    }

    /** At start-up and on a profile change: a ticked switch writes any listed setting that is on, off; an unticked one
     *  with every listed setting off is ticked. */
    public void settle()
    {
        boolean on = on();
        if (on == any()) write(on ? LISTED : SWITCH, !on);
        show(!on());
    }

    /** Any listed setting is on (one never stored is on). */
    private boolean any()
    {
        for (String k : LISTED) if (!"false".equals(config.getConfiguration(GROUP, k))) return true;
        return false;
    }

    private void write(String[] keys, boolean value)
    {
        writing = true;
        try
        {
            for (String k : keys) config.setConfiguration(GROUP, k, String.valueOf(value));
        }
        finally
        {
            writing = false;
        }
    }

    private void show(boolean visible)
    {
        for (Overlay o : hidden)
        {
            if (visible) overlays.add(o);
            else overlays.remove(o);
        }
    }
}
