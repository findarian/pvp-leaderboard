package com.pvp.leaderboard;

import com.google.inject.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.overlay.*;
import com.pvp.leaderboard.perf.*;
import java.awt.*;
import java.awt.image.*;
import java.util.concurrent.*;
import javax.inject.Inject;
import javax.swing.border.*;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.client.callback.*;
import net.runelite.client.config.*;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;
import net.runelite.client.input.*;
import net.runelite.client.plugins.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.util.*;
import java.awt.event.MouseEvent;
import static javax.swing.SwingUtilities.*;

@Slf4j
@PluginDescriptor(
	name = "PvP Leaderboard",
	internalName = "pvp-leaderboard"
)
public class PvPLeaderboardPlugin extends Plugin {
	private static final BufferedImage PANEL_ICON = ImageUtil.loadImageResource(PvPLeaderboardPlugin.class, "panel-icon.png");

	@Inject
	private Client client;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private FightBoxOverlay fightBoxOverlay;

	@Inject
	private ConfigManager configManager;

	@Inject
	private MouseManager mouseManager;

	@Inject
	private ClientThread clientThread;

	@Inject
	private FightMonitor fightMonitor;

	@Inject
	private PerfTracker perfTracker;

	@Inject
	private FightStore fightStore;

	@Inject
	private ScheduledExecutorService executor;

	private FightsPanel perfPanel;
	private NavigationButton navButton;

	/** Ticks until the logged-in character is read after a login; -1 when none is due. */
	private int loginWait = -1;
	/** The character the fight history was last shown for in this login session; null after a logout. */
	private String shownFor;

	/** The Performance Box's Alt buttons, ahead of RuneLite's drag, so a press on one never moves the box. */
	private final MouseAdapter boxMouse = new MouseAdapter() {
		public MouseEvent mousePressed(MouseEvent e) {
			var m = client.getMouseCanvasPosition();
			AltButton.press(e, m.getX(), m.getY(), (k, v) -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, k, v),
				fightBoxOverlay.button);
			return e;
		}
	};

	/** Logged in, or a region load inside the game. */
	private static boolean inGame(GameState s) {
		return s == GameState.LOGGED_IN || s == GameState.LOADING;
	}

	protected void startUp() throws Exception {
		clientThread.invokeLater(() -> {
			if (inGame(client.getGameState())) fightMonitor.turnedOn();
		});

		perfPanel = new FightsPanel(fightStore, configManager);
		FightsPanel.combat(fightMonitor::isInCombat);
		var panel = new PluginPanel() {
		};
		panel.setLayout(new BorderLayout());
		panel.setBorder(new EmptyBorder(10, 10, 10, 10));
		panel.add(perfPanel, BorderLayout.CENTER);
		navButton = NavigationButton.builder()
			.tooltip("PvP Leaderboard")
			.icon(PANEL_ICON)
			.priority(5)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		mouseManager.registerMouseListener(0, boxMouse);

		setOnce("fightBoxOneDone", "fightBoxMax", "1");
		// Once per profile: a stored Text size of Small becomes Medium, and the Box size Compact.
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxLookDone") == null
			&& "SMALL".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxTextSize")))
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxTextSize", "MEDIUM");
		setOnce("fightBoxLookDone", "fightBoxSize", "COMPACT");
		// Once per profile: the old default rows, Special Attacks on with KO chances off, become KO chances on.
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxRowsDone") == null) {
			if ("true".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxSpecialAttacks"))
				&& "false".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxKoChances"))) {
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxSpecialAttacks", "false");
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxKoChances", "true");
			}
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxRowsDone", "true");
		}
		overlayManager.add(fightBoxOverlay);
		retireVisualSwitch();

		// Each finished fight's stats go to the Performance tracker; the stored fights are read once off the client
		// thread.
		fightMonitor.setPerfSink(perfTracker);
		executor.execute(fightStore::load);
	}

	protected void shutDown() throws Exception {
		mouseManager.unregisterMouseListener(boxMouse);
		overlayManager.remove(fightBoxOverlay);
		clientToolbar.removeNavigation(navButton);
		fightMonitor.setPerfSink(null);
		fightStore.setListener(null);
		perfTracker.reset();
		loginWait = -1;
		shownFor = null;
	}

	/** Sets {@code key} to {@code value} once per profile, recorded by {@code marker}; a later choice is kept. */
	private void setOnce(String marker, String key, String value) {
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, marker) == null) {
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, value);
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, marker, "true");
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event) {
		try {
			if (event == null || !FightMonitor.CONFIG_GROUP.equals(event.getGroup()) || event.getKey() == null) return;
			// The fight history draws with these: its cards again.
			String key = event.getKey();
			if (("colorblindMode".equals(key) || "perfRowNames".equals(key) || key.startsWith("perfCv")) && perfPanel != null)
				invokeLater(perfPanel::settingsChanged);
		}
		catch (Exception e) {
			log.error("Uncaught exception in onConfigChanged", e);
		}
	}

	/** RuneLite's settings profile changed: the fights are read again. */
	@Subscribe
	public void onProfileChanged(ProfileChanged event) {
		fightStore.reload();
		retireVisualSwitch();
	}

	/** A settings profile that still has the removed "Turn off all visual settings" ticked: the Performance Box set off,
	 *  the switch cleared. */
	private void retireVisualSwitch() {
		if (!"true".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "turnOffVisuals"))) return;
		configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "showFightBox", false);
		configManager.unsetConfiguration(FightMonitor.CONFIG_GROUP, "turnOffVisuals");
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged stateChange) {
		try {
			switch (stateChange.getGameState()) {
				case LOGGED_IN:
					// The player's name reads a few ticks after LOGGED_IN.
					loginWait = 10;
					break;
				case LOGIN_SCREEN:
					// Open fights are kept as Partial in All fights.
					perfTracker.reset();
					// Fully clear fight state on logout
					fightMonitor.resetFight();
					loginWait = -1;
					shownFor = null;
					break;
				default:
			}
		}
		catch (Exception e) {
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick) {
		try {
			// The tracker settles the last tick's hits first, so a fight that ends this tick has them.
			perfTracker.onTick();
			fightMonitor.handleTick(tick);
			if (loginWait > 0 && --loginWait == 0) {
				loginWait = -1;
				// The fight history once more, now the character is known: once per character per login session.
				var me = client.getLocalPlayer();
				String self = me == null ? null : me.getName();
				if (self != null && !self.trim().isEmpty() && !self.equals(shownFor)) {
					shownFor = self;
					invokeLater(perfPanel::refresh);
				}
			}
		}
		catch (Exception e) {
		}
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied hitsplatApplied) {
		fightMonitor.handleHit(hitsplatApplied);
		perfTracker.onHit(hitsplatApplied);
	}

	@Subscribe
	public void onAnimationChanged(AnimationChanged animationChanged) {
		perfTracker.onAnimation(animationChanged);
	}

	@Subscribe
	public void onStatChanged(StatChanged statChanged) {
		perfTracker.onStat(statChanged);
	}

	@Subscribe
	public void onFakeXpDrop(FakeXpDrop fakeXpDrop) {
		perfTracker.onFakeXp(fakeXpDrop);
	}

	@Subscribe
	public void onActorDeath(ActorDeath actorDeath) {
		fightMonitor.handleDeath(actorDeath);
	}

	@Provides
	PvPLeaderboardConfig provideConfig(ConfigManager configManager) {
		return configManager.getConfig(PvPLeaderboardConfig.class);
	}
}
