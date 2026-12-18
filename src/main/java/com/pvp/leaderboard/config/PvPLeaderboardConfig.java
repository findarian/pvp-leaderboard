package com.pvp.leaderboard.config;

import lombok.*;
import net.runelite.client.config.*;

@ConfigGroup("PvPLeaderboard")
public interface PvPLeaderboardConfig extends Config {
	// ==================== Sections ====================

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
	enum RowNames {
		DYNAMIC("Dynamic"),
		OFF("Shortened"),
		NONE("Off");

		private final String label;

		public String toString() {
			return label;
		}
	}

	/** A box's text: RuneScape Small, RuneScape, or RuneScape Small at twice its size. */
	@RequiredArgsConstructor
	enum TextSize {
		SMALL("Small"),
		MEDIUM("Medium"),
		LARGE("Large");

		private final String label;

		public String toString() {
			return label;
		}
	}

	/** A box's frame: Normal, or Compact (a thinner frame, no gap between rows, shorter text). */
	@RequiredArgsConstructor
	enum BoxSize {
		NORMAL("Normal"),
		COMPACT("Compact");

		private final String label;

		public String toString() {
			return label;
		}
	}

	@ConfigItem(
		keyName = "colorblindMode",
		name = "Colorblind Mode",
		description = "Performance values in blue and orange",
		position = 1
	)
	default boolean colorblindMode() {
		return false;
	}

	// ==================== Fight Box ====================

	@ConfigSection(
		name = "Performance Box",
		description = "A movable box with each live fight's stats",
		position = 5
	)
	String fightBoxSection = "fightBox";

	@ConfigItem(
		keyName = "showFightBox",
		name = "Show performance box",
		description = "Show each live fight's stats in a movable box (Alt+drag to move it)",
		section = fightBoxSection
	)
	default boolean showFightBox() {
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
	default int fightBoxMax() {
		return 1;
	}

	@ConfigItem(
		keyName = "fightBoxHideUsernames",
		name = "Hide usernames",
		description = "Show You and Opponent in place of the names",
		section = fightBoxSection,
		position = 2
	)
	default boolean fightBoxHideUsernames() {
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
	default RowNames fightBoxRowNames() {
		return perfRowNames();
	}

	@ConfigItem(
		keyName = "fightBoxTextSize",
		name = "Text size",
		description = "Small, Medium or Large text in the box",
		section = fightBoxSection,
		position = 4
	)
	default TextSize fightBoxTextSize() {
		return TextSize.MEDIUM;
	}

	@ConfigItem(
		keyName = "fightBoxSize",
		name = "Box size",
		description = "Compact: a tighter frame and short row names",
		section = fightBoxSection,
		position = 5
	)
	default BoxSize fightBoxSize() {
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
	default int fightBoxOpacity() {
		return 61;
	}

	@ConfigItem(
		keyName = "fightBoxRowLines",
		name = "Row lines",
		description = "A thin line above each row",
		section = fightBoxSection,
		position = 7
	)
	default boolean fightBoxRowLines() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxOffPray",
		name = "Off-pray",
		description = "Attacks your target was not praying against",
		section = fightBoxSection,
		position = 8
	)
	default boolean fightBoxOffPray() {
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxExpectedDamage",
		name = "Expected damage",
		description = "Average damage of the attacks, from gear and prayers",
		section = fightBoxSection,
		position = 9
	)
	default boolean fightBoxExpectedDamage() {
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxDamage",
		name = "Damage",
		description = "Damage dealt",
		section = fightBoxSection,
		position = 10
	)
	default boolean fightBoxDamage() {
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxMagicLuck",
		name = "Magic luck",
		description = "Magic attacks that hit, against the expected number",
		section = fightBoxSection,
		position = 11
	)
	default boolean fightBoxMagicLuck() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxOffensivePrayer",
		name = "Offensive prayer",
		description = "Your attacks with the right offensive prayer on",
		section = fightBoxSection,
		position = 12
	)
	default boolean fightBoxOffensivePrayer() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxHpHealed",
		name = "HP healed",
		description = "Your hitpoints healed",
		section = fightBoxSection,
		position = 13
	)
	default boolean fightBoxHpHealed() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxRobeHits",
		name = "Hits on robes",
		description = "Melee and ranged attacks taken while wearing robes",
		section = fightBoxSection,
		position = 14
	)
	default boolean fightBoxRobeHits() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxKoChances",
		name = "KO chances",
		description = "Attacks that could have ended the fight, with the total chance",
		section = fightBoxSection,
		position = 15
	)
	default boolean fightBoxKoChances() {
		return true;
	}

	@ConfigItem(
		keyName = "fightBoxGhostBarrages",
		name = "Ghost barrages",
		description = "Your barrages cast without an animation",
		section = fightBoxSection,
		position = 16
	)
	default boolean fightBoxGhostBarrages() {
		return false;
	}

	@ConfigItem(
		keyName = "fightBoxSpecialAttacks",
		name = "Special Attacks",
		description = "Special attacks off prayer, the damage lost to prayer and those on robes",
		section = fightBoxSection,
		position = 17
	)
	default boolean fightBoxSpecialAttacks() {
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
	default RowNames perfRowNames() {
		return RowNames.DYNAMIC;
	}

	@ConfigItem(
		keyName = "perfCvRanks",
		name = "Style",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 1
	)
	default boolean perfCvRanks() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvNames",
		name = "Names",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 2
	)
	default boolean perfCvNames() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvRecord",
		name = "Wins, losses and ties",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 3
	)
	default boolean perfCvRecord() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvOffPray",
		name = "Off-pray",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 4
	)
	default boolean perfCvOffPray() {
		return true;
	}

	@ConfigItem(
		keyName = "perfCvExpectedDamage",
		name = "Expected damage",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 5
	)
	default boolean perfCvExpectedDamage() {
		return true;
	}

	@ConfigItem(
		keyName = "perfCvDamage",
		name = "Damage",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 6
	)
	default boolean perfCvDamage() {
		return true;
	}

	@ConfigItem(
		keyName = "perfCvMagicLuck",
		name = "Magic luck",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 7
	)
	default boolean perfCvMagicLuck() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvOffensivePrayer",
		name = "Offensive prayer",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 8
	)
	default boolean perfCvOffensivePrayer() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvHpHealed",
		name = "HP healed",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 9
	)
	default boolean perfCvHpHealed() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvRobeHits",
		name = "Hits on robes",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 10
	)
	default boolean perfCvRobeHits() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvKoChances",
		name = "KO chances",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 11
	)
	default boolean perfCvKoChances() {
		return true;
	}

	@ConfigItem(
		keyName = "perfCvGhostBarrages",
		name = "Ghost barrages",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 12
	)
	default boolean perfCvGhostBarrages() {
		return false;
	}

	@ConfigItem(
		keyName = "perfCvSpecialAttacks",
		name = "Special Attacks",
		description = "Show this row in Custom View",
		section = perfCustomSection,
		position = 13
	)
	default boolean perfCvSpecialAttacks() {
		return true;
	}
}
