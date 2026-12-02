package com.pvp.leaderboard.config;

import lombok.*;
import net.runelite.client.config.*;

@ConfigGroup("PvPLeaderboard")
public interface PvPLeaderboardConfig extends Config
{
	// ==================== Sections ====================

	@ConfigSection(
		name = "Rank above your head",
		description = "Your rank above your head, and who sees ranks",
		position = 7,
		closedByDefault = true
	)
	String overlaySection = "overlay";

	@ConfigSection(
		name = "Visual Settings",
		description = "Settings for overlay appearance",
		position = 8,
		closedByDefault = true
	)
	String visualSection = "visual";

	@ConfigSection(
		name = "Notifications",
		description = "Settings for notifications",
		position = 4,
		closedByDefault = true
	)
	String notificationSection = "notifications";

	@ConfigSection(
		name = "Performance custom view",
		description = "The rows Custom View shows on the Performance tab, and how row names show",
		position = 6,
		closedByDefault = true
	)
	String perfCustomSection = "perfCustom";

	/** Row names on the Performance tab or the performance box: in full where they fit (Dynamic), always short
	 *  (Shortened, stored OFF) or none (Off, stored NONE). */
	@RequiredArgsConstructor
	enum RowNames
	{
		DYNAMIC("Dynamic"),
		OFF("Shortened"),
		NONE("Off");

		private final String label;

		public String toString()
		{
			return label;
		}
	}

	/** A box's text: RuneScape Small, RuneScape, or RuneScape Small at twice its size. */
	@RequiredArgsConstructor
	enum TextSize
	{
		SMALL("Small"),
		MEDIUM("Medium"),
		LARGE("Large");

		private final String label;

		public String toString()
		{
			return label;
		}
	}

	/** A box's frame: Normal, or Compact (a thinner frame, no gap between rows, shorter text). */
	@RequiredArgsConstructor
	enum BoxSize
	{
		NORMAL("Normal"),
		COMPACT("Compact");

		private final String label;

		public String toString()
		{
			return label;
		}
	}

	// ==================== Enums ====================

	/** {@link #toString()} is the label RuneLite's settings drop-down shows
	 *  (where it differs from the constant name). */
	@RequiredArgsConstructor
	enum RankBucket
	{
		OVERALL("Overall"),
		NH("NH"),
		VENG("Veng"),
		MULTI("Multi"),
		DMM("DMM"),
		/** The Swiss-tournament rating bucket. */
		TOURNAMENT("Tournament");

		private final String label;

		public String toString()
		{
			return label;
		}

		/** The bucket's key in the API: its lower-case name; {@code "overall"} for none. */
		public static String key(RankBucket b)
		{
			return b == null ? "overall" : b.name().toLowerCase(java.util.Locale.ROOT);
		}
	}

	/** RuneLite's settings drop-down title-cases the names: "Feet", "Head",
	 *  "Above Head". */
	enum RankPosition
	{
		FEET,
		HEAD,
		ABOVE_HEAD
	}

	// ==================== Overlay Settings ====================

	@ConfigItem(
		keyName = "showOwnRank",
		name = "Show your own rank",
		description = "Display your rank above your character",
		section = overlaySection
	)
	default boolean showOwnRank()
	{
		return true;
	}

	@ConfigItem(
		keyName = "rankBucket",
		name = "Rank Bucket",
		description = "Which rank bucket to display",
		section = overlaySection,
		position = 2
	)
	default RankBucket rankBucket()
	{
		return RankBucket.OVERALL;
	}

	@ConfigItem(
		keyName = "autoSwitchBucket",
		name = "Auto-switch Leaderboard",
		description = "Automatically switch leaderboard to match your last fight style (overrides manual selection)",
		section = overlaySection,
		position = 3
	)
	default boolean autoSwitchBucket()
	{
		return true;
	}

	@ConfigItem(
		keyName = "autoSwitchTournamentBucket",
		name = "Auto-switch to Tournament",
		description = "While you are in a running event the side panel and overlay use the Tournament bucket; it switches back at the next fight like every bucket",
		section = overlaySection,
		position = 4
	)
	default boolean autoSwitchTournamentBucket()
	{
		return true;
	}

	@ConfigItem(
		keyName = "hideRankOutOfCombat",
		name = "Hide rank when out of combat",
		description = "When enabled, your rank disappears after not being in combat",
		section = overlaySection,
		position = 4
	)
	default boolean hideRankOutOfCombat()
	{
		return true;
	}

	@ConfigItem(
		keyName = "hideRankAfterMinutes",
		name = "Hide rank after (minutes)",
		description = "Minutes out of combat before your rank disappears (1-360)",
		section = overlaySection,
		position = 5
	)
	@Range(min = 1, max = 360)
	default int hideRankAfterMinutes()
	{
		return 15;
	}

	// ==================== Visual Settings ====================

	@ConfigItem(
		keyName = "rankPosition",
		name = "Rank Position",
		description = "Where to display the rank relative to your character",
		section = visualSection
	)
	default RankPosition rankPosition()
	{
		return RankPosition.ABOVE_HEAD;
	}

	@ConfigItem(
		keyName = "rankTextSize",
		name = "Rank Text Size",
		description = "Text size for rank display",
		section = visualSection
	)
	@Range(min = 10, max = 48)
	default int rankTextSize()
	{
		return 10;
	}

	@ConfigItem(
		keyName = "rankOffsetX",
		name = "Rank Offset X",
		description = "Horizontal offset for rank display (pixels)",
		section = visualSection,
		position = 2
	)
	@Range(min = -100, max = 100)
	default int rankOffsetX()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "rankOffsetY",
		name = "Rank Offset Y",
		description = "Vertical offset for rank display (pixels)",
		section = visualSection,
		position = 3
	)
	@Range(min = -100, max = 100)
	default int rankOffsetY()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "colorblindMode",
		name = "Colorblind Mode",
		description = "Rank text in white; Performance values in blue and orange",
		position = 1
	)
	default boolean colorblindMode()
	{
		return false;
	}

	// ==================== Notifications ====================

	@ConfigItem(
		keyName = "showMmrChangeNotification",
		name = "Show MMR Change",
		description = "Display MMR gained/lost after fights (XP drop style)",
		section = notificationSection
	)
	default boolean showMmrChangeNotification()
	{
		return true;
	}

	@ConfigItem(
		keyName = "mmrOffsetX",
		name = "MMR Offset X",
		description = "Horizontal offset for MMR notification (0 = XP drop position)",
		section = notificationSection,
		position = 1
	)
	@Range(min = -500, max = 500)
	default int mmrOffsetX()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "mmrOffsetY",
		name = "MMR Offset Y",
		description = "Vertical offset for MMR notification (0 = XP drop position)",
		section = notificationSection,
		position = 2
	)
	@Range(min = -500, max = 500)
	default int mmrOffsetY()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "mmrDuration",
		name = "MMR Duration",
		description = "How long the MMR notification stays on screen (seconds)",
		section = notificationSection,
		position = 3
	)
	@Range(min = 1, max = 10)
	default int mmrDuration()
	{
		return 3;
	}

	@ConfigItem(
		keyName = "showTournamentReminders",
		name = "Show event reminders",
		description = "A box 15 and 5 minutes before each listed event starts, saying whether you are registered; it waits until you are out of combat. The chat message is always sent",
		section = notificationSection,
		position = 10
	)
	default boolean showTournamentReminders()
	{
		return true;
	}

	@ConfigItem(
		keyName = "reminderPopupSeconds",
		name = "Reminder pop-up seconds",
		description = "How long a reminder box stays on screen (1-30)",
		section = notificationSection,
		position = 11
	)
	@Range(min = 1, max = 30)
	default int reminderPopupSeconds()
	{
		return 5;
	}

	// ==================== Other Settings ====================

	@ConfigItem(
		keyName = "enablePvpLookupMenu",
		name = "Enable 'PvP lookup' right-click",
		description = "Adds the 'PvP lookup' option to player right-click menu",
		position = 0
	)
	default boolean enablePvpLookupMenu()
	{
		return true;
	}

	@ConfigSection(
		name = "Event settings",
		description = "Settings for events, including Team From Scratch.",
		position = 2,
		closedByDefault = true
	)
	String tournamentGearSection = "tournamentGear";

	@ConfigItem(
		keyName = "gearAutoOpenPanel",
		name = "Open the panel for the kit check",
		description = "When an event's kit check starts (and when the event starts) while your kit does not match, open this plugin's panel on the Events tab - once per check",
		section = tournamentGearSection
	)
	default boolean gearAutoOpenPanel()
	{
		return true;
	}

	@ConfigItem(
		keyName = "gearAutoFilterBank",
		name = "Filter the bank to missing kit items",
		description = "During an event kit check outside the PvP Arena, filter the bank to the items your kit is missing when you open it",
		section = tournamentGearSection,
		position = 1
	)
	default boolean gearAutoFilterBank()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showTfsGpBox",
		name = "Team From Scratch gp box",
		description = "Show the box with your gp and your team's gp in a Team From Scratch event",
		section = tournamentGearSection,
		position = 2
	)
	default boolean showTfsGpBox()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showTfsCountdown",
		name = "Team From Scratch countdown",
		description = "Show the time left in the event at the top right of the Team From Scratch gp box",
		section = tournamentGearSection,
		position = 3
	)
	default boolean showTfsCountdown()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showTfsGpText",
		name = "Show +GP text",
		description = "Show +GP text above your head when you or a teammate gains gp in a Team From Scratch event",
		section = tournamentGearSection,
		position = 4
	)
	default boolean showTfsGpText()
	{
		return true;
	}

	// ==================== Whitelist Settings ====================

	@ConfigItem(
		keyName = "showRankToOthers",
		name = "Show your rank to others",
		description = "When enabled, your username is shared so others can see your rank above your head",
		section = overlaySection,
		position = 0
	)
	default boolean showRankToOthers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "enableWhitelistRanks",
		name = "Display other players ranks",
		description = "Show ranks above other players who have opted in",
		section = overlaySection,
		position = 1
	)
	default boolean enableWhitelistRanks()
	{
		return true;
	}

	// ==================== Kill Streak Box ====================

	@ConfigSection(
		name = "Kill Streak Box",
		description = "A movable counter of your current kill streak in the style you are fighting in",
		position = 3
	)
	String killStreakSection = "killStreak";

	@ConfigItem(
		keyName = "showKillStreakBox",
		name = "Always show kill streak box",
		description = "Show the movable counter '<style> Current Kill Streak: N' everywhere (Alt+drag to move it). "
			+ "Off: it only appears inside the FFA portal, while the option below is on. "
			+ "'N+' means your streak is longer than the loaded match history.",
		section = killStreakSection
	)
	default boolean showKillStreakBox()
	{
		return true;
	}

	@ConfigItem(
		keyName = "killStreakBoxInFfaPortal",
		name = "Show in the FFA portal",
		description = "Show the box while you are inside the Clan Wars FFA portal, even with 'Always show' off",
		section = killStreakSection,
		position = 1
	)
	default boolean killStreakBoxInFfaPortal()
	{
		return true;
	}

	@ConfigItem(
		keyName = "killStreakBoxHideOutOfCombat",
		name = "Hide when out of combat",
		description = "When enabled, the box disappears after not being in combat",
		section = killStreakSection,
		position = 2
	)
	default boolean killStreakBoxHideOutOfCombat()
	{
		return true;
	}

	@ConfigItem(
		keyName = "killStreakBoxHideAfterMinutes",
		name = "Hide after (minutes)",
		description = "Minutes out of combat before the box disappears (1-360)",
		section = killStreakSection,
		position = 3
	)
	@Range(min = 1, max = 360)
	default int killStreakBoxHideAfterMinutes()
	{
		return 15;
	}

	@ConfigItem(
		keyName = "killStreakBoxAutoSwitch",
		name = "Auto-switch style",
		description = "Follow the style of your last fight (NH, Veng, Multi or DMM), and Tournament while you are in a running event. Off: always show the style picked below.",
		section = killStreakSection,
		position = 4
	)
	default boolean killStreakBoxAutoSwitch()
	{
		return true;
	}

	@ConfigItem(
		keyName = "killStreakBoxBucket",
		name = "Style",
		description = "The style the box shows while auto-switch is off",
		section = killStreakSection,
		position = 5
	)
	default StreakBucket killStreakBoxBucket()
	{
		return StreakBucket.NH;
	}

	@ConfigItem(
		keyName = "killStreakBoxShowLongest",
		name = "Show longest streak",
		description = "Add a line with your longest kill streak in that style",
		section = killStreakSection,
		position = 6
	)
	default boolean killStreakBoxShowLongest()
	{
		return true;
	}

	@ConfigItem(
		keyName = "killStreakBoxShowWinLoss",
		name = "Show win / loss",
		description = "Add a line with your wins and losses in that style",
		section = killStreakSection,
		position = 7
	)
	default boolean killStreakBoxShowWinLoss()
	{
		return false;
	}

	@ConfigItem(
		keyName = "killStreakBoxShowPeak",
		name = "Show peak rank in box",
		description = "Adds a Peak line to the kill streak box.",
		section = killStreakSection,
		position = 8
	)
	default boolean killStreakBoxShowPeak()
	{
		return false;
	}

	@ConfigItem(
		keyName = "killStreakBoxTextSize",
		name = "Text size",
		description = "Small, Medium or Large text in the box",
		section = killStreakSection,
		position = 9
	)
	default TextSize killStreakBoxTextSize()
	{
		return TextSize.SMALL;
	}

	@ConfigItem(
		keyName = "killStreakBoxSize",
		name = "Box size",
		description = "Compact: a tighter frame and shorter lines",
		section = killStreakSection,
		position = 10
	)
	default BoxSize killStreakBoxSize()
	{
		return BoxSize.NORMAL;
	}

	// ==================== Fight Box ====================

	@ConfigSection(
		name = "Performance Box",
		description = "A movable box with each live fight's stats, below the kill streak box",
		position = 5
	)
	String fightBoxSection = "fightBox";

	@ConfigItem(
		keyName = "showFightBox",
		name = "Show performance box",
		description = "Show each live fight's stats in a movable box (Alt+drag to move it)",
		section = fightBoxSection
	)
	default boolean showFightBox()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxMax",
		name = "Max performance boxes",
		description = "How many fights show at once, the most recent ones (1-10)",
		section = fightBoxSection,
		position = 1
	)
	@Range(min = 1, max = 10)
	default int fightBoxMax()
	{
		return 1;
	}

	@ConfigItem(
		keyName = "fightBoxHideUsernames",
		name = "Hide usernames",
		description = "Show You and Opponent in place of the names",
		section = fightBoxSection,
		position = 2
	)
	default boolean fightBoxHideUsernames()
	{
		return false;
	}

	/** Until it is stored, the Performance custom view's Row names. */
	@ConfigItem(
		keyName = "fightBoxRowNames",
		name = "Row names",
		description = "Dynamic: full row names where they fit, short ones where not. Shortened: always the short ones. Off: no row names.",
		section = fightBoxSection,
		position = 3
	)
	default RowNames fightBoxRowNames()
	{
		return perfRowNames();
	}

	@ConfigItem(
		keyName = "fightBoxTextSize",
		name = "Text size",
		description = "Small, Medium or Large text in the box",
		section = fightBoxSection,
		position = 4
	)
	default TextSize fightBoxTextSize()
	{
		return TextSize.MEDIUM;
	}

	@ConfigItem(
		keyName = "fightBoxSize",
		name = "Box size",
		description = "Compact: a tighter frame and short row names",
		section = fightBoxSection,
		position = 5
	)
	default BoxSize fightBoxSize()
	{
		return BoxSize.COMPACT;
	}

	@ConfigItem(
		keyName = "fightBoxOpacity",
		name = "Background opacity",
		description = "0% clear, 100% solid",
		section = fightBoxSection,
		position = 6
	)
	@Range(max = 100)
	@Units(Units.PERCENT)
	default int fightBoxOpacity()
	{
		return 61;
	}

	@ConfigItem(
		keyName = "fightBoxRowLines",
		name = "Row lines",
		description = "A thin line above each row",
		section = fightBoxSection,
		position = 7
	)
	default boolean fightBoxRowLines()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxOffPray",
		name = "Off-pray",
		description = "Attacks your target was not praying against",
		section = fightBoxSection,
		position = 8
	)
	default boolean fightBoxOffPray()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxExpectedDamage",
		name = "Expected damage",
		description = "Average damage of the attacks, from gear and prayers",
		section = fightBoxSection,
		position = 9
	)
	default boolean fightBoxExpectedDamage()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxDamage",
		name = "Damage",
		description = "Damage dealt",
		section = fightBoxSection,
		position = 10
	)
	default boolean fightBoxDamage()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxMagicLuck",
		name = "Magic luck",
		description = "Magic attacks that hit, against the expected number",
		section = fightBoxSection,
		position = 11
	)
	default boolean fightBoxMagicLuck()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxOffensivePrayer",
		name = "Offensive prayer",
		description = "Your attacks with the right offensive prayer on",
		section = fightBoxSection,
		position = 12
	)
	default boolean fightBoxOffensivePrayer()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxHpHealed",
		name = "HP healed",
		description = "Your hitpoints healed",
		section = fightBoxSection,
		position = 13
	)
	default boolean fightBoxHpHealed()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxRobeHits",
		name = "Hits on robes",
		description = "Melee and ranged attacks taken while wearing robes",
		section = fightBoxSection,
		position = 14
	)
	default boolean fightBoxRobeHits()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxKoChances",
		name = "KO chances",
		description = "Attacks that could have ended the fight, with the total chance",
		section = fightBoxSection,
		position = 15
	)
	default boolean fightBoxKoChances()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxGhostBarrages",
		name = "Ghost barrages",
		description = "Your barrages cast without an animation",
		section = fightBoxSection,
		position = 16
	)
	default boolean fightBoxGhostBarrages()
	{
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxSpecialAttacks",
		name = "Special Attacks",
		description = "Special attacks off prayer, the damage lost to prayer and those on robes",
		section = fightBoxSection,
		position = 17
	)
	default boolean fightBoxSpecialAttacks()
	{
		return false;
	}

	// ==================== Performance custom view ====================

	@ConfigItem(
		keyName = "perfRowNames",
		name = "Row names",
		description = "Dynamic: full row names where they fit, short ones where not. Shortened: always the short ones. Off: no row names.",
		section = perfCustomSection,
		position = 0,
		hidden = true
	)
	default RowNames perfRowNames()
	{
		return RowNames.DYNAMIC;
	}

	@ConfigItem(
		keyName = "perfCvRanks",
		name = "Ranks and style",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 1
	)
	default boolean perfCvRanks()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvNames",
		name = "Names",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 2
	)
	default boolean perfCvNames()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvRecord",
		name = "Wins, losses and ties",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 3
	)
	default boolean perfCvRecord()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvOffPray",
		name = "Off-pray",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 4
	)
	default boolean perfCvOffPray()
	{
		return true;
	}

	@ConfigItem(
		keyName = "perfCvExpectedDamage",
		name = "Expected damage",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 5
	)
	default boolean perfCvExpectedDamage()
	{
		return true;
	}

	@ConfigItem(
		keyName = "perfCvDamage",
		name = "Damage",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 6
	)
	default boolean perfCvDamage()
	{
		return true;
	}

	@ConfigItem(
		keyName = "perfCvMagicLuck",
		name = "Magic luck",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 7
	)
	default boolean perfCvMagicLuck()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvOffensivePrayer",
		name = "Offensive prayer",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 8
	)
	default boolean perfCvOffensivePrayer()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvHpHealed",
		name = "HP healed",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 9
	)
	default boolean perfCvHpHealed()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvRobeHits",
		name = "Hits on robes",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 10
	)
	default boolean perfCvRobeHits()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvKoChances",
		name = "KO chances",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 11
	)
	default boolean perfCvKoChances()
	{
		return true;
	}

	@ConfigItem(
		keyName = "perfCvGhostBarrages",
		name = "Ghost barrages",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 12
	)
	default boolean perfCvGhostBarrages()
	{
		return false;
	}

	@ConfigItem(
		keyName = "perfCvSpecialAttacks",
		name = "Special Attacks",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 13
	)
	default boolean perfCvSpecialAttacks()
	{
		return true;
	}

	@ConfigItem(
		keyName = "perfCvMmr",
		name = "MMR Change",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 14
	)
	default boolean perfCvMmr()
	{
		return false;
	}
}
