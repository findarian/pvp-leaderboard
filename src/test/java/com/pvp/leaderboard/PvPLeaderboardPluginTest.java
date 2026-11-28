package com.pvp.leaderboard;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;
import net.runelite.client.plugins.Plugin;

public class PvPLeaderboardPluginTest
{

    public static void main(String[] args) throws Exception
	{
		loadPlugins(PvPLeaderboardPlugin.class);
		RuneLite.main(withDeveloperMode(args));
	}

    @SafeVarargs
    private static void loadPlugins(Class<? extends Plugin>... plugins)
    {
        ExternalPluginManager.loadBuiltin(plugins);
    }

    static String[] withDeveloperMode(String[] args)
    {
        for (String arg : args)
        {
            if ("--developer-mode".equals(arg))
            {
                return args;
            }
        }
        String[] withMode = new String[args.length + 1];
        withMode[0] = "--developer-mode";
        System.arraycopy(args, 0, withMode, 1, args.length);
        return withMode;
    }
}

