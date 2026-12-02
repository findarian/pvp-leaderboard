package com.pvp.leaderboard;

import com.google.inject.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.lobby.*;
import com.pvp.leaderboard.overlay.*;
import com.pvp.leaderboard.perf.*;
import com.pvp.leaderboard.service.*;
import com.pvp.leaderboard.service.socket.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.awt.image.*;
import java.util.*;
import java.util.concurrent.*;
import javax.inject.*;
import javax.swing.*;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.client.callback.*;
import net.runelite.client.chat.*;
import net.runelite.client.config.*;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;
import net.runelite.client.game.*;
import net.runelite.client.input.*;
import net.runelite.client.plugins.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.util.*;
import javax.inject.Inject;
import javax.swing.Timer;
import java.awt.event.MouseEvent;
import java.util.List;
import net.runelite.http.api.worlds.WorldType;
import static javax.swing.SwingUtilities.*;

@Slf4j
@PluginDescriptor(
	name = "PvP Leaderboard",
	internalName = "pvp-leaderboard",
	legacyDataDirectory = "pvp-leaderboard.id"
)
public class PvPLeaderboardPlugin extends Plugin
{
	private static final BufferedImage PANEL_ICON = ImageUtil.loadImageResource(PvPLeaderboardPlugin.class, "panel-icon.png");

	@Inject
	private Client client;

	@Inject
	private PvPLeaderboardConfig config;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private RankOverlay rankOverlay;

	@Inject
	private PluginDisableWarningOverlay warnOverlay;

	@Inject
	private WinStreakOverlay winStreakOverlay;

	@Inject
	private FightBoxOverlay fightBoxOverlay;

	@Inject
	private TfsValueOverlay tfsBox;

	@Inject
	private WorldService worldService;

	@Inject
	private WinStreakTracker winStreakTracker;

	@Inject
	private ConfigManager configManager;

	@Inject
	private MouseManager mouseManager;

	@Inject
	private EventBus eventBus;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ScenePlayers scenePlayers;

	@Inject
	private PvpApi pvpApi;

	@Inject
	private IdentitySvc identitySvc;

	@Inject
	private MenuHandler menuHandler;

	@Inject
	private FightMonitor fightMonitor;

	@Inject
	private MemberFeed memberFeed;

	@Inject
	private SocketMgr socketMgr;

	@Inject
	private ProfileGate profileGate;

	@Inject
	private LobbyPrefs lobbyPrefs;

	@Inject
	private TourneySvc tourneySvc;

	@Inject
	private OppTracker oppTracker;

	@Inject
	private WorldReport worldReport;

	private volatile int world;

	@Inject
	private TournamentOpponentOverlay oppOverlay;


	/** Flips to the Tournament bucket when a round opens (config-gated);
	 *  the switch back is the next ordinary fight. */
	private final BucketSwitch bucketSwitch =
		new BucketSwitch(() -> config.autoSwitchTournamentBucket(), this::pinBucket);

	@Inject
	private ItemManager itemManager;

	@Inject
	private KitStore kitStore;

	@Inject
	private KitReader kitReader;

	@Inject
	private GearWatcher gearWatcher;

	@Inject
	private GearSearch gearSearch;

	@Inject
	private ArenaGearOverlay gearOverlay;

	@Inject
	private PerfTracker perfTracker;

	@Inject
	private FightLog fightLog;

	@Inject
	private FightStore fightStore;

	// SYNC: @Inject
	// SYNC: private Grab grab;

	@Inject
	private ScheduledExecutorService executor;

	private FightsPanel perfPanel;

	@Inject
	private ChatMessageManager chatMessageManager;

	/** The tournament box and what it says: each round's pairing and the start reminders. */
	private TourneyPopup tourneyPopup;
	private TourneyAlerts alerts;
	private TfsWatch tfsWatch;
	private TfsGateOverlay tfsGate;
	/** The player's last own hit, which holds the tournament box beside a fight with a player. */
	private final HitClock hits = new HitClock(() -> System.nanoTime() / 1_000_000L);

	/** The pop-ups' buttons: the ban warning's OK, the tournament box's, then the rank labels' Alt lines. */
	private final MouseAdapter popupMouse = new MouseAdapter()
	{
		public MouseEvent mousePressed(MouseEvent e)
		{
			var r = warnOverlay.mouse.mousePressed(e);
			r = r.isConsumed() ? r : tourneyPopup.press(r);
			if (!r.isConsumed()) rankOverlay.press(r);
			return r;
		}
	};

	/** The boxes' Alt buttons, ahead of RuneLite's drag, so a press on one never moves its box. */
	private final MouseAdapter boxMouse = new MouseAdapter()
	{
		public MouseEvent mousePressed(MouseEvent e)
		{
			var m = client.getMouseCanvasPosition();
			AltButton.press(e, m.getX(), m.getY(), (k, v) -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, k, v),
				winStreakOverlay.button, fightBoxOverlay.button);
			return e;
		}
	};

	private GearTracker gearTracker;
	private GearReporter gearReporter;
	private Timer gearTicker;

	private Dashboard dashPanel;
	private NavigationButton navButton;
	private int selfRankWait = -1;

	/** Gates the once-per-session half of the delayed init below. The
	 *  same countdown is armed by LOGGED_IN and by HOPPING/LOADING,
	 *  and LOADING fires on every map region load — see
	 *  {@link InitTracker} for why re-running the profile
	 *  fetch on those is both pointless and expensive. */
	private final InitTracker initTracker = new InitTracker();

	/** Set true when RuneLite fires {@link ClientShutdown}: {@link #onClientShutdown} has then submitted any
	 *  freeze-log, so a {@link #shutDown()} after it submits nothing more. Volatile: ClientShutdown and
	 *  shutDown() can run on different threads. */
	private volatile boolean shutdownSeen = false;

	public String getClientUniqueId()
	{
		return identitySvc.getClientUniqueId();
	}

	/** True the moment {@link GameState#LOGGED_IN} fires, i.e. eagerly —
	 *  before the 10-tick name-resolve delay that gates {@code
	 *  profileGate.onLogin()}. The Events tab uses this to distinguish
	 *  "truly logged out (Please log into the game)" from "logged in
	 *  but the player name + match counts haven't resolved yet
	 *  (Loading\u2026)" so the brief startup window doesn't flash a
	 *  misleading "log in" prompt to a user who already did. */
	public boolean isInGame()
	{
		if (client == null) return false;
		try
		{
			return client.getGameState() == GameState.LOGGED_IN;
		}
		catch (Exception e)
		{
			return false;
		}
	}

	/** The world the player is in, 0 when not in one. */
	public int loggedInWorld()
	{
		return world;
	}

	/** Logged in, or a region load inside the game. */
	private static boolean inGame(GameState s)
	{
		return s == GameState.LOGGED_IN || s == GameState.LOADING;
	}

	/** Client thread: logged in = the client's world; a region load keeps it; anything else (hopping, the login
	 *  screen, a lost connection) = 0. */
	private void trackWorld(GameState s)
	{
		int was = world;
		if (s == GameState.LOGGED_IN) world = client.getWorld();
		else if (s != GameState.LOADING) world = 0;
		int now = world;
		if (now != was) invokeLater(() -> worldReport.onWorld(now));
	}

	// Accessor for Dashboard to get local player name for debug logs
	public String getLocalName()
	{
		if (client == null)
			return null;

		try
		{
			var localPlayer = client.getLocalPlayer();
			if (localPlayer == null)
				return null;
			return localPlayer.getName();
		}
		catch (Exception e)
		{
			return null;
		}
	}

	protected void startUp() throws Exception
	{
		// The id is loaded before the tournament service subscribes to the
		// socket; the socket itself opens on LOGGED_IN below.
		identitySvc.load(this::getPluginDirectory);
		eventBus.register(scenePlayers);
		clientThread.invokeLater(() ->
		{
			scenePlayers.seed(client);
			trackWorld(client.getGameState());
			if (inGame(client.getGameState())) fightMonitor.turnedOn(client.getTickCount());
			else fightMonitor.offGame();
		});
		// The tournament transport subscribes to its pushes and the reconnect
		// re-sync. The session tracker feeds the bucket pin + the opponent
		// outline; the auto-switch listener flips the bucket when a round opens.
		tourneySvc.start();
		tourneySvc.addListener(oppTracker);
		tourneySvc.addListener(worldReport);
		tourneySvc.addListener(bucketSwitch);
		// Wire the match-count gate's identity suppliers BEFORE the
		// dashboard ctor so the first listener fire (still empty counts)
		// triggers the panel's "Loading your match count…" state. The
		// suppliers resolve at refresh time, not now, so it's fine that
		// the local player isn't loaded yet.
		profileGate.configure(this::getLocalName);
		dashPanel = new Dashboard(this, pvpApi, profileGate, lobbyPrefs);
		// The Events tab; the in-combat probe drives tournament/in_combat.
		dashPanel.setTournamentService(tourneySvc);
		dashPanel.setTournamentInCombatProvider(fightMonitor::isInCombat);

		navButton = NavigationButton.builder()
			.tooltip("PvP Leaderboard")
			.icon(PANEL_ICON)
			.priority(5)
			.panel(dashPanel)
			.build();
		clientToolbar.addNavigation(navButton);

		// Register overlay. Guice injects every @Inject field (none is
		// @Nullable) or the plugin does not load, so none is null here.
		overlayManager.add(rankOverlay);

		// LMS plugin-disable ban warning popup. Its mouse adapter is
		// registered so its OK button is clickable; the dismiss callback
		// clears the persisted pending-warning marker so it shows exactly
		// once per offense (the overlay logs and swallows anything the
		// callback throws). Not config-gated; it waits out a fight, as the
		// tournament box does.
		overlayManager.add(warnOverlay);
		warnOverlay.setOnDismiss(() -> configManager.unsetConfiguration(
			FightMonitor.CONFIG_GROUP, FightMonitor.LMS_WARN_KEY));
		warnOverlay.setBusy(this::busy);
		// The tournament box: never shown in combat; every pairing and reminder is also a chat line, the reminders timed by
		// the server's clock. A reminder's Register signs up as the Events tab does and opens the side panel on Events.
		tourneyPopup = new TourneyPopup(client, config, configManager, this::busy, System::currentTimeMillis);
		overlayManager.add(tourneyPopup);
		alerts = new TourneyAlerts(tourneySvc, tourneyPopup, this::chat, tourneySvc::nowMs, this::registerFromBox);
		tourneySvc.addListener(alerts);
		// Team From Scratch: the running event's gate box, notices and price files; out of combat the side panel opens on
		// Events at an event the player is in, on a Team From Scratch event's Standings; its gains go to the +GP text and
		// its boards are the site's board files.
		tfsWatch = tourneySvc.tfsWatch(client, itemManager::canonicalize, tourneyPopup::hold, tourneyPopup::notice, u -> pvpApi.getShard(u, false),
			this::busy, t -> invokeLater(() ->
			{
				dashPanel.showStandings(t);
				openTourneys();
			}), this::odd);
		tourneySvc.gains(rankOverlay::showGp);
		tourneySvc.boards(pvpApi::board);
		eventBus.register(tfsWatch);
		// The red boxes on the inventory's items and the Equipment tab while the gate asks for a deposit.
		tfsGate = new TfsGateOverlay(client, tfsWatch);
		overlayManager.add(tfsGate);
		mouseManager.registerMouseListener(popupMouse);
		mouseManager.registerMouseListener(0, boxMouse);

		// The outline around the current tournament opponent: the tracker
		// answers the canonical keys of every name the opponent is logged in
		// with while tournament/opponent_highlight is in force and null otherwise.
		oppOverlay.setOpponentKeysSupplier(oppTracker::getHighlightedOpponentKeys);
		overlayManager.add(oppOverlay);
		fightMonitor.setCombatSink(this::onOwnHit);
		// While the player is in a RUNNING tournament the fight auto-switch
		// lands on the Tournament bucket instead of the fight's style; once
		// they leave the bracket the next fight switches back like every bucket.
		fightMonitor.setTournamentBucketPin(() -> config.autoSwitchTournamentBucket() && oppTracker.isPlaying());
		// The open tournament match, for the forfeits.
		fightMonitor.setTourneyMatch(oppTracker::getActiveSeries);

		// The movable kill-streak box. Config-gated inside the
		// overlay. Each fight feeds the streak tracker, then the side panel's
		// streak line; the panel exists from here on and is never nulled.
		setOnce("killStreakBoxOnDone", "showKillStreakBox", "true");
		setOnce("fightBoxOneDone", "fightBoxMax", "1");
		// Once per profile: a stored Text size of Small becomes Medium, and the Box size Compact.
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxLookDone") == null
			&& "SMALL".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxTextSize")))
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxTextSize", "MEDIUM");
		setOnce("fightBoxLookDone", "fightBoxSize", "COMPACT");
		// Once per profile: the old default rows, Special Attacks on with KO chances off, become KO chances on.
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxRowsDone") == null)
		{
			if ("true".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxSpecialAttacks"))
				&& "false".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxKoChances")))
			{
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxSpecialAttacks", "false");
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxKoChances", "true");
			}
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxRowsDone", "true");
		}
		overlayManager.add(winStreakOverlay);
		overlayManager.add(fightBoxOverlay);
		overlayManager.add(tfsBox);
		retireVisualSwitch();
		dashPanel.setWinStreakTracker(winStreakTracker);
		fightMonitor.setStreakSink((bucketKey, result) ->
		{
			winStreakTracker.onFight(bucketKey, result);
			dashPanel.refreshLine(bucketKey);
		});
		// The side panel's own rating rows follow the post-fight profile refresh.
		fightMonitor.setProfileRefreshSink(dashPanel::refreshOwn);
		// Each finished fight's performance stats and damage taken ride with its result; the Performance tab lists
		// them, with the ranks read right after it.
		fightMonitor.setPerfSink(perfTracker);
		perfTracker.setHold(fightMonitor::holds);
		fightMonitor.setRankSink(fightLog::rank);
		// The stored fights, read once off the client thread; the post-fight lookup's row adds the rating change.
		executor.execute(fightStore::load);
		fightMonitor.setRowSink(fightLog::row);
		// A death without a killer goes out as one socket frame.
		fightMonitor.setSocket(socketMgr::send);
		// SYNC: grab.setName(this::getLocalName);

		// Init menu handler with RankOverlay
		menuHandler.init(dashPanel, navButton);

		// Init fight monitor with RankOverlay for MMR notifications
		fightMonitor.init(rankOverlay);

		// If player is already logged in (plugin was toggled off/on), resume the session's work
		if (client.getGameState() == GameState.LOGGED_IN && client.getLocalPlayer() != null)
		{
			String self = client.getLocalPlayer().getName();
			// Resume the rank-overlay membership feed (names-only snapshot +
			// delta). Self-gates on enableWhitelistRanks(); independent of
			// showRankToOthers (that only governs whether OTHERS see us).
			memberFeed.onLogin();
			// Resume the socket too, as the active in-game name.
			connectSocket(self);
			// Player is logged in already (plugin toggled off/on while
			// in-game) — kick the gate so the dashboard shows real
			// counts from the get-go instead of "Not yet refreshed".
			profileGate.onLogin();
			// If the plugin was just re-enabled after a mid-fight disable
			// offense, the pending-warning marker is set — surface it now.
			maybeWarn();
			// Same for a pending freeze-log MMR delta: replay it as the
			// normal -XX.XX MMR overlay now the session is back.
			fightMonitor.showLmsMmr();
		}

		startCheck();
		// SYNC: perfPanel = new FightsPanel(fightStore, grab, configManager);
		perfPanel = new FightsPanel(fightStore, configManager);
		FightsPanel.combat(fightMonitor::isInCombat);
		rankOverlay.setBusy(this::busy);
		rankOverlay.setWrite((k, v) -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, k, v));
		dashPanel.setPerformanceView(perfPanel);
	}

	protected void shutDown() throws Exception
	{
		// FIRST, before any teardown: the plugin turned off mid-fight in an
		// LMS arena is a plugin_disabled freeze-log. Not waited for: the
		// submit runs on RuneLite's shared OkHttpClient and finishes on its
		// own. A client exit was already submitted by onClientShutdown.
		if (!shutdownSeen)
		{
			try
			{
				fightMonitor.handleFreeze("plugin_disabled");
			}
			catch (Exception e)
			{
			}
		}

		stopCheck();
		menuHandler.shutdown();
		overlayManager.remove(rankOverlay);
		eventBus.unregister(scenePlayers);
		clientThread.invokeLater(scenePlayers::clear);
		mouseManager.unregisterMouseListener(popupMouse);
		mouseManager.unregisterMouseListener(boxMouse);
		overlayManager.remove(warnOverlay);
		warnOverlay.clear();
		overlayManager.remove(tourneyPopup);
		if (tourneyPopup != null) tourneyPopup.clear();
		tourneySvc.removeListener(alerts);
		eventBus.unregister(tfsWatch);
		overlayManager.remove(tfsGate);
		// Drop the opponent outline, forget the tournament
		// session (bucket pin + highlight) and stop the sub-tab's ticker.
		overlayManager.remove(oppOverlay);
		fightMonitor.setCombatSink(null);
		oppTracker.clear();
		// Null only when a start-up threw before the panel existed (RuneLite
		// then stops the plugin too).
		if (dashPanel != null) dashPanel.shutdown();
		clientToolbar.removeNavigation(navButton);
		memberFeed.onLogout();
		overlayManager.remove(winStreakOverlay);
		overlayManager.remove(fightBoxOverlay);
		overlayManager.remove(tfsBox);
		winStreakOverlay.clear();
		fightMonitor.setStreakSink(null);
		fightMonitor.setProfileRefreshSink(null);
		fightMonitor.setPerfSink(null);
		perfTracker.setHold(null);
		fightMonitor.setRankSink(null);
		fightMonitor.setRowSink(null);
		fightMonitor.setSocket(null);
		// SYNC: grab.stop();
		fightStore.setListener(null);
		perfTracker.reset();
		fightMonitor.cancelPending();
		winStreakTracker.clear();
		// Hard-close the socket and forbid future reconnects — the
		// plugin is going away. SocketMgr.shutdown() is
		// idempotent + safe to call without ever having connected.
		socketMgr.shutdown();
		// Cancel the gate's hourly auto-refresh + clear cached counts
		// so a re-toggle of the plugin starts fresh.
		profileGate.onLogout();
	}

	/** RuneLite fires this when the whole client is closing, and never calls
	 *  {@link #shutDown()} after it. A client exit mid-fight in an LMS arena is
	 *  a {@code logout} freeze-log; RuneLite waits for its submit before
	 *  exiting. */
	@Subscribe
	public void onClientShutdown(ClientShutdown event)
	{
		shutdownSeen = true;
		try
		{
			var freezeLog = fightMonitor.handleFreeze("logout");
			if (freezeLog != null) event.waitFor(freezeLog);
		}
		catch (Exception e)
		{
		}
	}

	/** Sets {@code key} to {@code value} once per profile, recorded by {@code marker}; a later choice is kept. */
	private void setOnce(String marker, String key, String value)
	{
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, marker) == null)
		{
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, value);
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, marker, "true");
		}
	}

	/** Show the LMS plugin-disable ban warning if the persisted marker is
	 *  set. The marker is cleared only when the popup is dismissed (OK
	 *  click or the 10 s window elapses), so it shows exactly once per
	 *  offense even across client restarts. */
	private void maybeWarn()
	{
		try
		{
			String pending = configManager.getConfiguration(
				FightMonitor.CONFIG_GROUP,
				FightMonitor.LMS_WARN_KEY);
			if ("true".equals(pending))
			{
				warnOverlay.showWarning();
			}
		}
		catch (Exception e)
		{
		}
	}

	/** The auto-switch's action — pins the side panel + overlay
	 *  to the Tournament bucket when a round opens with an opponent. The
	 *  switch back happens at the next ordinary fight through
	 *  {@link FightMonitor}, like every bucket. Already on Tournament,
	 *  RuneLite's setConfiguration stores nothing and fires no ConfigChanged. */
	private void pinBucket()
	{
		try
		{
			configManager.setConfiguration("PvPLeaderboard", "rankBucket", PvPLeaderboardConfig.RankBucket.TOURNAMENT.name());
		}
		catch (Exception e)
		{
		}
	}

	/** In a fight with a player, or the player's own hit in the last 10 seconds. */
	private boolean busy()
	{
		return fightMonitor.isInCombat() || hits.recent();
	}

	/** RuneLite's world list has {@code w} as a PvP, high-risk, Deadman or seasonal world. */
	private boolean odd(int w)
	{
		var list = worldService.getWorlds();
		var x = list == null ? null : list.findWorld(w);
		return x != null && !Collections.disjoint(x.getTypes(), EnumSet.of(WorldType.PVP, WorldType.HIGH_RISK, WorldType.DEADMAN, WorldType.SEASONAL));
	}

	private void onOwnHit(String playerName, int world)
	{
		if (!oppTracker.isAwaiting()) return;
		invokeLater(() -> oppTracker.onCombatWith(playerName, world));
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		try
		{
			if (event == null || !"PvPLeaderboard".equals(event.getGroup()) || event.getKey() == null) return;
			switch (event.getKey())
			{
				case "enablePvpLookupMenu":
					menuHandler.refreshMenu();
					break;
				// Ensure self rank refreshes when bucket changes
				case "rankBucket":
					rankOverlay.scheduleSelf();
					break;
				// "Show your rank to others" toggled: the show_rank flag is
				// sent on connect, so reconnect the socket to re-send it
				// promptly instead of waiting for the next natural reconnect.
				case "showRankToOthers":
					socketMgr.reconnectNow();
					break;
				// "Display other players ranks" toggled: start/stop the
				// membership feed sync (it self-gates, but stop releases the
				// 10-min poll immediately when disabled).
				case "enableWhitelistRanks":
					if (config.enableWhitelistRanks()) memberFeed.onLogin();
					else memberFeed.onLogout();
					break;
				// The Performance tab draws with these: its cards and box again.
				case "colorblindMode":
				case "perfRowNames":
					if (perfPanel != null) invokeLater(perfPanel::settingsChanged);
					break;
				default:
					if (event.getKey().startsWith("perfCv") && perfPanel != null)
					{
						invokeLater(perfPanel::settingsChanged);
					}
			}
		}
		catch (Exception e)
		{
			log.error("Uncaught exception in onConfigChanged", e);
		}
	}

	/** RuneLite's settings profile changed: the fights are read again. */
	@Subscribe
	public void onProfileChanged(ProfileChanged event)
	{
		fightStore.reload();
		retireVisualSwitch();
	}

	/** The ten visuals "Turn off all visual settings" covered before it was removed. */
	private static final String[] VISUALS = {"showOwnRank", "enableWhitelistRanks", "showMmrChangeNotification",
		"showKillStreakBox", "killStreakBoxInFfaPortal", "showFightBox", "showTournamentReminders", "enablePvpLookupMenu",
		"showTfsGpBox", "showTfsGpText"};

	/** A settings profile that still has the removed switch ticked: each visual it covered set off, the switch
	 *  cleared. */
	private void retireVisualSwitch()
	{
		if (!"true".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "turnOffVisuals"))) return;
		for (String k : VISUALS) configManager.setConfiguration(FightMonitor.CONFIG_GROUP, k, false);
		configManager.unsetConfiguration(FightMonitor.CONFIG_GROUP, "turnOffVisuals");
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		menuHandler.onMenuClick(event);
		fightMonitor.handleOption(event);
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged stateChange)
	{
		try
		{
			trackWorld(stateChange.getGameState());
			if (!inGame(stateChange.getGameState())) fightMonitor.offGame();
			switch (stateChange.getGameState())
			{
				case LOGGED_IN:
					// Use tick-based scheduling: wait 10 ticks (approx 6.0s) for player to fully load
					// This handles the delay between LOGGED_IN state and player actually being ready
					selfRankWait = 10;
					// Refresh the Events tab's login notice at once; the gate
					// listener itself only fires after profileGate.onLogin()
					// (called once the name resolves).
					dashPanel.syncLogins();
					// Open the socket now if the local-player name is
					// already resolved (the UUID is available from
					// startUp() via identitySvc). LOGGED_IN can fire a few
					// ticks before client.getLocalPlayer() populates; a
					// socket opened without a {@code &name=} parameter would
					// have to close and reopen at the 10-tick Init-complete
					// branch below, so an unresolved name defers the connect
					// to that branch.
					//
					// startUp() already connects if the player was logged in
					// before the plugin toggled on, so the "plugin reload
					// mid-session" path still gets the socket up without
					// waiting for a LOGGED_IN event.
					String selfName = getLocalName();
					if (selfName != null && !selfName.trim().isEmpty()) connectSocket(selfName);
					// Surface a pending LMS plugin-disable ban warning now
					// that the viewport is available again (offense happened
					// on a prior session that was disabled mid-fight).
					maybeWarn();
					// Replay the freeze-log MMR loss as the normal
					// -XX.XX MMR overlay: a freeze-log submitted at last
					// logout couldn't poll for its delta, so we deferred the
					// notification to this login.
					fightMonitor.showLmsMmr();
					break;
				case LOGIN_SCREEN:
					// LMS freeze-log detection MUST run before resetFight
					// wipes the active fights: a logout / connection-lost
					// mid-fight inside an LMS arena is submitted as a
					// freeze-log (reason=logout).
					fightMonitor.handleFreeze("logout");
					// Open fights are kept as Partial in All fights.
					perfTracker.reset();
					// Fully clear fight state on logout
					fightMonitor.resetFight();
					kitStore.clearSession();
					// GameState dropped to LOGIN_SCREEN: the Events tab's
					// login notice flips back without waiting for
					// profileGate.onLogout() to broadcast.
					dashPanel.syncLogins();
					memberFeed.onLogout();
					// Close the socket (CLOSE_GOING_AWAY: intentional
					// logout, no reconnect).
					socketMgr.disconnect();
					// Stop the hourly auto-refresh + clear cached counts so
					// the next login (potentially a different character)
					// doesn't see stale stats.
					profileGate.onLogout();
					// End the init session — this is the boundary a world
					// hop deliberately doesn't cross, so logging back in
					// re-runs the full init while hopping doesn't.
					initTracker.onLogout();
					// Forget the tournament session (bucket pin +
					// opponent outline); tournament/status re-syncs it on the
					// next login.
					oppTracker.clear();
					// The tournament box's queue goes; the next login asks for the event list again.
					tourneyPopup.clear();
					alerts.loggedOut();
					break;
				// A lost connection during a tournament match's fight is its forfeit.
				case CONNECTION_LOST:
					fightMonitor.handleQuit();
					break;
				case HOPPING:
				case LOADING:
					rankOverlay.onWorldHop();
					// Schedule self rank overlay refresh only - don't refresh panel
					selfRankWait = 8;
			}
		}
		catch (Exception e)
		{
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		try
		{
			// The tracker settles the last tick's hits first, so a fight that ends this tick has them.
			perfTracker.onTick();
			// Delegate logic to FightMonitor
			fightMonitor.handleTick(tick);
			alerts.tick();

			// Handle pending init after login (tick-based delay for player to be ready)
			if (selfRankWait > 0 && --selfRankWait == 0)
			{
				selfRankWait = -1;
				String self = getLocalName();
				if (self != null && !self.trim().isEmpty())
				{
					// Everything from here to the fullInit branch is
					// safe to repeat: the socket connect no-ops on an
					// unchanged (uuid, name) tuple, and the overlay's
					// self-rank genuinely does need re-fetching after
					// onWorldHop() cleared it.
					boolean fullInit = initTracker.shouldInit(self);

					// Re-issue connect(uuid, name) now that the
					// local player name has resolved. SocketMgr
					// no-ops if the (uuid, name) tuple matches the
					// current connection; otherwise it tears down
					// and reopens with the correct name in the
					// query string.
					connectSocket(self);

					// Schedule self rank refresh for overlay. Outside
					// the fullInit guard on purpose — a world hop
					// runs onWorldHop(), so the
					// overlay has nothing to draw until this reruns.
					rankOverlay.scheduleSelf();

					// Everything below re-fetches data that can't
					// change within a session, so it runs on a
					// genuine login only — not on the region loads
					// and world hops that arm the same countdown.
					if (fullInit)
					{
						// Load dashboard data
						dashPanel.loadIfIdle(self);
						// The Performance tab once more, now the character is known.
						invokeLater(perfPanel::refresh);
						// SYNC: grab.loggedIn();
						// The open Events tab asks for its events at once.
						dashPanel.loginReady();

						// Start the rank-overlay membership feed (idempotent;
						// self-gates on enableWhitelistRanks()).
						memberFeed.onLogin();

						// Kick the match-count gate now that the local
						// player name resolves. We delay this 10 ticks
						// instead of firing on LOGGED_IN directly so
						// the name supplier (client.getLocalPlayer().
						// getName()) has actually populated — firing
						// at LOGGED_IN would bail with the empty-name
						// branch.
						profileGate.onLogin();
					}
				}
			}
		}
		catch (Exception e)
		{
		}
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied hitsplatApplied)
	{
		hits.onHit(hitsplatApplied);
		fightMonitor.handleHit(hitsplatApplied);
		perfTracker.onHit(hitsplatApplied);
	}

	@Subscribe
	public void onAnimationChanged(AnimationChanged animationChanged)
	{
		perfTracker.onAnimation(animationChanged);
	}

	@Subscribe
	public void onStatChanged(StatChanged statChanged)
	{
		perfTracker.onStat(statChanged);
	}

	@Subscribe
	public void onFakeXpDrop(FakeXpDrop fakeXpDrop)
	{
		perfTracker.onFakeXp(fakeXpDrop);
	}

	@Subscribe
	public void onActorDeath(ActorDeath actorDeath)
	{
		fightMonitor.handleDeath(actorDeath);
	}

	@Subscribe
	public void onPlayerDespawned(PlayerDespawned playerDespawned)
	{
		fightMonitor.handleDespawn(playerDespawned.getPlayer());
	}

	@Provides
	PvPLeaderboardConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PvPLeaderboardConfig.class);
	}

	private void startCheck()
	{
		var tracker = new GearTracker(tourneySvc::status);
		var reporter = new GearReporter(tourneySvc, tracker,
			new KitRouter(kitStore, kitReader, gearWatcher, this::loggedInWorld),
			new GearMatcher(ItemVariationMapping::map, gearWatcher::isRune), fightMonitor::isInCombat,
			System::currentTimeMillis, () -> ThreadLocalRandom.current().nextDouble());
		gearTracker = tracker;
		gearReporter = reporter;
		tourneySvc.addListener(tracker);
		tourneySvc.addListener(reporter);
		gearWatcher.setActive(() ->
		{
			var e = tracker.current();
			return e != null && !e.arena;
		});
		kitReader.setActive(() ->
		{
			var e = tracker.current();
			return e != null && e.arena;
		});
		gearSearch.setMissing(this::missingGear);
		gearSearch.setWindow(() ->
		{
			var e = tracker.current();
			return e != null && e.running;
		});
		gearParts().forEach(eventBus::register);
		gearOverlay.setView(reporter::view);
		overlayManager.add(gearOverlay);
		var card = new GearCard(this::applyIcon, new GearCard.Actions()
		{
			public void findItem(int itemId, List<Integer> altIds, String name)
			{
				gearSearch.onItemClicked(itemId, altIds, name);
			}

			public void showMissing(List<Integer> itemIds)
			{
				gearSearch.showMissing(itemIds);
			}

			public void openPanel()
			{
				openTourneys();
			}
		}, () -> config.gearAutoOpenPanel());
		// The card's countdown reads the server's clock; the reporter's send timers keep the PC's.
		reporter.addViewListener(v -> card.render(new GearReporter.View(v.event, v.kit, v.diff, v.inCombat, v.atArena, tourneySvc.nowMs())));
		dashPanel.setTournamentGearCard(card);
		// A Swing Timer repeats by default.
		gearTicker = new Timer(1000, e -> reporter.tick());
		gearTicker.start();
	}

	/** The kit check's event subscribers, registered and unregistered in this order. */
	private List<Object> gearParts()
	{
		return List.of(kitReader, gearWatcher, gearSearch, gearOverlay);
	}

	private void stopCheck()
	{
		if (gearTicker != null) gearTicker.stop();
		gearTicker = null;
		// Both null after a start-up that threw first: removing null is a no-op.
		tourneySvc.removeListener(gearReporter);
		tourneySvc.removeListener(gearTracker);
		gearParts().forEach(eventBus::unregister);
		overlayManager.remove(gearOverlay);
		gearOverlay.setView(null);
		kitReader.setActive(null);
		gearWatcher.setActive(null);
		gearSearch.setMissing(null);
		// Null only when a start-up threw before the panel existed.
		if (dashPanel != null) dashPanel.setTournamentGearCard(null);
		kitStore.clearSession();
		gearReporter = null;
		gearTracker = null;
	}

	private Collection<Integer> missingGear()
	{
		var reporter = gearReporter;
		if (reporter == null) return Collections.emptyList();
		var v = reporter.view();
		return v.event != null && !v.event.arena ? v.missingIds() : Collections.<Integer>emptyList();
	}

	public void applyIcon(JLabel label, int itemId, int qty, boolean stackable)
	{
		try
		{
			var image = itemManager.getImage(itemId, qty, stackable);
			if (image != null) image.addTo(label);
		}
		catch (RuntimeException e)
		{
		}
	}

	/** The duel screen opening closes the round's pairing box. */
	@Subscribe
	public void onWidgetLoaded(WidgetLoaded e)
	{
		if (e.getGroupId() == ArenaWidgets.DUEL_GROUP) tourneyPopup.challenged();
	}

	/** {@code text} as a game message in the chatbox. */
	private void chat(String text)
	{
		chatMessageManager.queue(QueuedMessage.builder().type(ChatMessageType.GAMEMESSAGE).runeLiteFormattedMessage(text).build());
	}

	/** Opens (or keeps) the socket as {@code name}, once the client UUID is known. */
	private void connectSocket(String name)
	{
		String uuid = getClientUniqueId();
		if (uuid != null) socketMgr.connect(uuid, name);
	}

	/** The gear card's action; the card exists only after start-up set the
	 *  button and the panel, which are never nulled. */
	private void openTourneys()
	{
		try
		{
			clientToolbar.openPanel(navButton);
		}
		catch (RuntimeException | AssertionError e)
		{
		}
		dashPanel.showTourneys();
	}

	/** The tournament box's Register: the Events tab's sign-up for {@code t}, then the side panel on Events. */
	private void registerFromBox(Tourney t)
	{
		dashPanel.register(t);
		openTourneys();
	}
}
