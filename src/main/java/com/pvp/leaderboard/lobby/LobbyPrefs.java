package com.pvp.leaderboard.lobby;

import java.util.*;
import java.util.logging.*;
import javax.inject.*;
import net.runelite.client.config.*;

/**
 * The saved region the Events tab shows and sends with each sign-up, and the
 * side panel's "Show streaks" switch.
 *
 * <p>Backed by RuneLite's {@link ConfigManager} — the values land in the
 * active RuneLite profile's config alongside the existing
 * {@code PvPLeaderboard.*} settings. The keys deliberately don't carry
 * {@code @ConfigItem} annotations because we don't want them to surface in
 * the RuneLite settings panel; they're hidden runtime state, not a user
 * setting.
 *
 * <p>An {@link #inMemory()} factory returns a no-op variant that keeps the
 * panel building without a real {@code ConfigManager} (unit tests). The
 * in-memory variant simulates a fresh "no preferences yet" user
 * — every getter returns its supplied default and setters write to a local
 * map that's discarded when the JVM exits.
 */
@Singleton
public class LobbyPrefs
{
    private static final Logger LOG = Logger.getLogger(LobbyPrefs.class.getName());

    /** Same group used by {@link com.pvp.leaderboard.config.PvPLeaderboardConfig}
     *  so the values share a profile namespace with the existing
     *  user-facing settings. */
    public static final String CONFIG_GROUP = "PvPLeaderboard";

    public static final String KEY_REGION = "lobbyRegion";

    /** The side panel's "Show streaks" switch. */
    public static final String KEY_STREAKS = "sidePanelShowStreaks";;

    /** {@code null} ⇒ in-memory mode. */
    private final ConfigManager configManager;
    /** Backing store for in-memory mode. {@code null} when {@link #configManager}
     *  is non-null — we always use one or the other. */
    private final Map<String, String> memoryStore;

    @Inject
    public LobbyPrefs(ConfigManager configManager)
    {
        this.configManager = configManager;
        memoryStore = null;
    }

    private LobbyPrefs()
    {
        configManager = null;
        memoryStore = new HashMap<>();
    }

    /** No-persistence variant for unit tests + null-config call sites. The
     *  returned instance behaves identically to a fresh user (every getter
     *  returns its supplied default until a setter is called); writes are
     *  scoped to the returned instance and never escape the JVM. */
    public static LobbyPrefs inMemory()
    {
        return new LobbyPrefs();
    }

    // -------------------- Side panel --------------------

    public boolean getShowStreaks()
    {
        return "true".equalsIgnoreCase(readRaw(KEY_STREAKS));
    }

    public void setShowStreaks(boolean shown)
    {
        writeRaw(KEY_STREAKS, Boolean.toString(shown));
    }

    // -------------------- Region --------------------

    public String getRegion(String defaultValue)
    {
        String raw = readRaw(KEY_REGION);
        return (raw == null || raw.isEmpty()) ? defaultValue : raw;
    }

    public void setRegion(String region)
    {
        writeRaw(KEY_REGION, region == null ? "" : region);
    }

    // -------------------- Internals --------------------

    private String readRaw(String key)
    {
        try
        {
            if (configManager != null)
            {
                return configManager.getConfiguration(CONFIG_GROUP, key);
            }
            return memoryStore.get(key);
        }
        catch (RuntimeException e)
        {
            LOG.log(Level.WARNING, "LobbyPreferences read failed for key " + key, e);
            return null;
        }
    }

    private void writeRaw(String key, String value)
    {
        try
        {
            if (configManager != null)
            {
                if (value == null)
                {
                    configManager.unsetConfiguration(CONFIG_GROUP, key);
                }
                else
                {
                    configManager.setConfiguration(CONFIG_GROUP, key, value);
                }
                return;
            }
            if (value == null)
            {
                memoryStore.remove(key);
            }
            else
            {
                memoryStore.put(key, value);
            }
        }
        catch (RuntimeException e)
        {
            LOG.log(Level.WARNING, "LobbyPreferences write failed for key " + key, e);
        }
    }
}
