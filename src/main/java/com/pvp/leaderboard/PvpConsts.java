package com.pvp.leaderboard;

import java.util.*;
import net.runelite.client.RuneLiteProperties;

/**
 * The worlds and map areas the fight tracking reads, and the Events server.
 */
public final class PvpConsts {
    /** The Events server. */
    public static final String SOCKET_URL = "wss://events.pvp-leaderboard.com";

    /** The plugin's version, sent when it connects. */
    public static final String VERSION = "3.1.0";

    /** RuneLite's user agent. */
    public static final String USER_AGENT = "RuneLite/" + RuneLiteProperties.getVersion();

    /** The PvP Arena worlds. */
    public static final Set<Integer> ARENA_WORLDS = Set.of(578, 558, 570);

    /** The Deadman world: a fight there is a DMM fight. */
    public static final int DMM_WORLD = 345;

    /**
     * Template-coordinate bounding boxes (plane 0) for the two LMS
     * arena maps, each as {@code {minX, minY, maxX, maxY}}. There are
     * exactly two LMS maps; coordinates were read from Explv's Map
     * corner tiles.
     *
     * <p><b>Instance note:</b> LMS arenas are instanced (hence the
     * {@code y > 5700} template band, well outside the overworld), so
     * a caller MUST convert the local player's position through
     * {@code WorldPoint.fromLocalInstance(...)} before testing against
     * these bounds — a raw {@code getWorldLocation()} returns
     * dynamic-scene coordinates that will never match.
     */
    private static final int[][] LMS_AREAS = {
        // Map 1: corners NW 3456,6206 / NE 3646,6207 / SW 3455,6015 / SE 3647,6015
        {3455, 6015, 3647, 6207},
        // Map 2: corners 3391,5887 / 3519,5887 / 3519,5760 / 3391,5760
        {3391, 5760, 3519, 5887},
    };

    /**
     * True iff {@code world} hosts Last Man Standing (390, 559, 580). A
     * fight is kept open longer while the player is on one of these worlds
     * AND physically inside an {@link #LMS_AREAS} rectangle.
     */
    public static boolean isLmsWorld(int world) {
        return world == 390 || world == 559 || world == 580;
    }

    /**
     * True iff the template coordinate {@code (x, y)} falls inside either
     * of the {@link #LMS_AREAS} rectangles (inclusive bounds). Pure
     * integer math so it is unit-testable without a RuneLite client;
     * plane is intentionally not consulted (the y-band is unique to the
     * instanced arenas, and the arenas span a single plane).
     */
    public static boolean isInLmsArea(int x, int y) {
        return in(x, y, LMS_AREAS[0]) || in(x, y, LMS_AREAS[1]);
    }

    public static final int[] BOUNTY_AREA = {3338, 3989, 3501, 4139};

    public static boolean isBountyArea(int x, int y) {
        return in(x, y, BOUNTY_AREA);
    }

    /** {@code (x, y)} inside the inclusive rectangle {@code {minX, minY, maxX, maxY}}. */
    private static boolean in(int x, int y, int[] r) {
        return x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3];
    }
}
