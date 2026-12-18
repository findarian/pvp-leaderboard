package com.pvp.leaderboard.config;
import lombok.*;
import java.util.*;

/**
 * The fight styles a stored fight can have: each style's label and its
 * stored key. Saved settings hold the constant names, so they stay unchanged.
 *
 * <p>{@link #toString()} returns the label so a drop-down shows "Veng" /
 * "Tournament" rather than the constant name.
 */
@RequiredArgsConstructor
public enum StreakBucket {
	NH("NH", "nh"),
	VENG("Veng", "veng"),
	MULTI("Multi", "multi"),
	DMM("DMM", "dmm"),
	/** A fight stored during a tournament. */
	EVENT("Tournament", "tournament");

	/** The style's label. */
	public final String label;
	/** The style's stored key. */
	public final String bucketKey;

	public static StreakBucket forKey(String key) {
		if (key == null) return null;
		String k = key.trim().toLowerCase(Locale.ROOT);
		for (var b : values()) {
			if (b.bucketKey.equals(k)) return b;
		}
		return null;
	}

	public String toString() {
		return label;
	}
}
