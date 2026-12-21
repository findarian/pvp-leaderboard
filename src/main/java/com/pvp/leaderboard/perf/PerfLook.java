package com.pvp.leaderboard.perf;

import java.awt.*;

/** The Performance tab's and the performance box's look: the better and the worse side's colours, Off-pray's mixed
 *  state and the ghost barrage part, in the default palette or Colorblind Mode's; the card, the in-game box's fill, its
 *  row lines and row names; and the Performance tab's view choices read from the settings (Custom View, its rows, Row names
 *  Shortened or Off). */
final class PerfLook {
    static final Color CARD = new Color(0x1b1b1b), LINE = new Color(0x454545), BOX_LINE = new Color(255, 255, 255, 56),
        ROW_NAME = new Color(255, 255, 255, 85);
    private static final Color[] BETTER = {new Color(0x00ff00), new Color(0x56b4e9)};
    private static final Color[] WORSE = {new Color(0xff0000), new Color(0xe69f00)};
    private static final Color[] MIXED = {new Color(0xffff00), Color.WHITE};
    private static final Color[] GHOST = {new Color(0xc080ff), Color.WHITE};
    private static final Color[] TIE = {new Color(0xffff00), new Color(0xf0e442)};
    /** Custom View's rows in its settings' order: style, names, wins/losses/ties, the eleven stats (Damage over time
     *  after Damage). */
    static final String[] ROW_KEYS = {"perfCvRanks", "perfCvNames", "perfCvRecord", "perfCvOffPray",
        "perfCvExpectedDamage", "perfCvDamage", "perfCvDamageOverTime", "perfCvMagicLuck", "perfCvOffensivePrayer",
        "perfCvHpHealed", "perfCvRobeHits", "perfCvKoChances", "perfCvGhostBarrages", "perfCvSpecialAttacks"};
    static final boolean[] ROW_DEFAULTS = {false, false, false, true, true, true, false, false, false, false, false, true,
        false, true};
    static final int RANKS = 0, NAMES = 1, RECORD = 2;

    static volatile boolean colorblind, custom, shortNames, noNames;
    static volatile boolean[] rows = ROW_DEFAULTS.clone();

    private PerfLook() {
    }

    /** The in-game box's fill: the card's grey at {@code percent} opacity, 0 clear to 100 solid. */
    static Color box(int percent) {
        return new Color(27, 27, 27, (Math.max(0, Math.min(100, percent)) * 255 + 50) / 100);
    }

    private static int palette() {
        return colorblind ? 1 : 0;
    }

    static Color better() {
        return BETTER[palette()];
    }

    static Color worse() {
        return WORSE[palette()];
    }

    static Color mixed() {
        return MIXED[palette()];
    }

    static Color ghost() {
        return GHOST[palette()];
    }

    /** A fight's result word: a win in the better side's colour, a loss in the worse side's, a tie in yellow; any other
     *  result (a fight with no kill) white. */
    static Color result(String res) {
        return "win".equals(res) ? better() : "loss".equals(res) || "died".equals(res) ? worse() : "tie".equals(res) ? TIE[palette()]
            : Color.WHITE;
    }

    /** Custom View row {@code r} (by {@link #ROW_KEYS}): always shown outside Custom View, else when ticked. */
    static boolean shows(int r) {
        return !custom || rows[r];
    }

    /** Stat row {@code i} (0-10) is shown. */
    static boolean stat(int i) {
        return shows(row(i));
    }

    /** Stat {@code i}'s place in {@link #ROW_KEYS}. */
    static int row(int i) {
        return i == 10 ? 6 : i < 3 ? 3 + i : 4 + i;
    }

    /** {@code c} as an HTML colour. */
    static String hex(Color c) {
        return String.format("#%06x", c.getRGB() & 0xffffff);
    }
}
