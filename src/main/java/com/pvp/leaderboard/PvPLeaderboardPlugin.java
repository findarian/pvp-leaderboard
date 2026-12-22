package com.pvp.leaderboard;

import com.google.inject.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.overlay.*;
import com.pvp.leaderboard.perf.*;
import com.pvp.leaderboard.service.*;
import com.pvp.leaderboard.service.socket.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.events.*;
import java.awt.image.*;
import java.util.*;
import java.util.concurrent.*;
import javax.inject.Inject;
import lombok.extern.slf4j.*;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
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
import net.runelite.client.ui.overlay.outline.*;
import net.runelite.client.ui.overlay.tooltip.*;
import net.runelite.client.util.*;
import java.awt.event.MouseEvent;
import net.runelite.http.api.worlds.WorldType;
import static javax.swing.SwingUtilities.*;

@Slf4j
@PluginDescriptor(
	name = "PvP Leaderboard",
	internalName = "pvp-leaderboard",
	legacyDataDirectory = "pvp-leaderboard.id"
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
	private WinStreakOverlay winStreakOverlay;

	@Inject
	private FightBoxOverlay fightBoxOverlay;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ChatMessageManager chatMessageManager;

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

	@Inject
	private PvPLeaderboardConfig config;

	@Inject
	private IdentitySvc identitySvc;

	@Inject
	private SocketMgr socketMgr;

	@Inject
	private TourneySvc tourneySvc;

	@Inject
	private TfsValueOverlay tfsBox;

	@Inject
	private GpTextOverlay gpText;

	@Inject
	private ItemManager itemManager;

	@Inject
	private WorldService worldService;

	@Inject
	private EventBus eventBus;

	@Inject
	private ModelOutlineRenderer outlineRenderer;

	@Inject
	private KitStore kitStore;

	@Inject
	private KitReader kitReader;

	@Inject
	private TooltipManager tooltipManager;

	private FightsPanel perfPanel;
	private MainPanel mainPanel;
	private EventsPanel eventsPanel;
	private NavigationButton navButton;
	private TourneyPopup tourneyPopup;
	private Reminders reminders;
	private TournamentOpponentOverlay oppOverlay;
	private MatchWatch matchWatch;
	private TfsWatch tfsWatch;
	private TfsGateOverlay tfsGate;
	private ArenaGearOverlay arenaGear;
	/** The settings that hold the ended events this install hosts with prizes to mark paid, by eid, the world region and
	 *  the player's channel. */
	private static final String UNPAID = "eventsUnpaid", REGION = "lobbyRegion", STREAM = "eventsStream";
	/** The name the socket was last given; null while none is. */
	private String connectedAs;
	/** Whether the install id was asked for: only once Events is on. */
	private boolean idAsked;

	/** Ticks until the logged-in character is read after a login; -1 when none is due. */
	private int loginWait = -1;
	/** The character the fight history was last shown for in this login session; null after a logout. */
	private String shownFor;

	private final HitClock hits = new HitClock(() -> System.nanoTime() / 1_000_000L);

	/** The two boxes' Alt buttons, ahead of RuneLite's drag, so a press on one never moves the box. */
	private final MouseAdapter boxMouse = new MouseAdapter() {
		public MouseEvent mousePressed(MouseEvent e) {
			if (tourneyPopup != null && tourneyPopup.press(e).isConsumed()) return e;
			var m = client.getMouseCanvasPosition();
			AltButton.press(e, m.getX(), m.getY(), (k, v) -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, k, v),
				winStreakOverlay.button, fightBoxOverlay.button);
			return e;
		}
	};

	/** In a fight with a player, or the player's own hit in the last 10 seconds. */
	private boolean busy() {
		return fightMonitor.isInCombat() || hits.recent();
	}

	/** The setting {@code key} is {@code v}, none for an empty one. */
	private void store(String key, String v) {
		if (v.isEmpty()) configManager.unsetConfiguration(FightMonitor.CONFIG_GROUP, key);
		else configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, v);
	}

	/** {@code text} as a game message in the chatbox. */
	private void chat(String text) {
		chatMessageManager.queue(QueuedMessage.builder().type(ChatMessageType.GAMEMESSAGE).runeLiteFormattedMessage(text).build());
	}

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
		// Events: the boxes at the top of the game view wait out combat; the open game and the kit check follow the
		// fights, the arena kits are read while the player is in an event with a kit, and the duel screen and the
		// Supplies chest mark a kit that does not match; From Scratch's watcher, its boxes and overlays.
		tourneySvc.start();
		tourneySvc.unpaidStore(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, UNPAID), v -> store(UNPAID, v));
		tourneySvc.streamStore(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, STREAM), v -> store(STREAM, v));
		tourneySvc.regionStore(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, REGION),
			v -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, REGION, v));
		tourneyPopup = new TourneyPopup(client, this::busy, System::currentTimeMillis);
		reminders = new Reminders(tourneySvc, tourneyPopup, config::showTournamentReminders,
			() -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "showTournamentReminders", false), this::chat, tourneySvc::nowMs);
		kitReader.setActive(() -> tourneySvc.checkedKit() != null);
		matchWatch = new MatchWatch(client, tourneySvc, perfTracker, kitStore, kitReader, System::currentTimeMillis);
		arenaGear = new ArenaGearOverlay(client, tooltipManager, kitReader, tourneySvc, matchWatch::check);
		eventBus.register(arenaGear);
		tfsWatch = tourneySvc.tfsWatch(tourneyPopup, client, itemManager::canonicalize, this::busy, this::openEvent, this::odd);
		eventBus.register(tfsWatch);
		tfsGate = new TfsGateOverlay(client, tfsWatch);
		oppOverlay = new TournamentOpponentOverlay(outlineRenderer, matchWatch::opponent);
		eventsPanel = new EventsPanel(tourneySvc, config::events, () -> client.getGameState() == GameState.LOGGED_IN,
			() -> configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "events", true),
			(id, n) -> itemManager.getImage(id, n, n > 1), matchWatch::check, fightMonitor::isInCombat);
		mainPanel = new MainPanel(perfPanel, eventsPanel);
		navButton = NavigationButton.builder()
			.tooltip("PvP Leaderboard")
			.icon(PANEL_ICON)
			.priority(5)
			.panel(mainPanel)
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
		// Once per profile: Off-pray, Expected damage, Damage and KO chances alone, Names and Hide usernames off, Row names Dynamic.
		if (configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxDefaultsDone") == null) {
			for (String key : new String[]{"fightBoxOffPray", "fightBoxExpectedDamage", "fightBoxDamage", "fightBoxKoChances"})
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, "true");
			for (String key : new String[]{"fightBoxMagicLuck", "fightBoxOffensivePrayer", "fightBoxHpHealed", "fightBoxRobeHits",
				"fightBoxGhostBarrages", "fightBoxSpecialAttacks", "fightBoxHideUsernames", "fightBoxNames"})
				configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, "false");
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxRowNames", "DYNAMIC");
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, "fightBoxDefaultsDone", "true");
		}
		overlayManager.add(winStreakOverlay);
		overlayManager.add(fightBoxOverlay);
		overlayManager.add(tourneyPopup);
		overlayManager.add(oppOverlay);
		overlayManager.add(tfsGate);
		overlayManager.add(tfsBox);
		overlayManager.add(gpText);
		overlayManager.add(arenaGear);
		retireVisualSwitch();

		// Each finished fight's stats go to the Performance tracker, through the open game's watch; the stored fights are
		// read once off the client thread.
		fightMonitor.setPerfSink(matchWatch);
		executor.execute(fightStore::load);
	}

	protected void shutDown() throws Exception {
		mouseManager.unregisterMouseListener(boxMouse);
		overlayManager.remove(winStreakOverlay);
		overlayManager.remove(fightBoxOverlay);
		overlayManager.remove(tourneyPopup);
		overlayManager.remove(oppOverlay);
		overlayManager.remove(tfsGate);
		overlayManager.remove(tfsBox);
		overlayManager.remove(gpText);
		overlayManager.remove(arenaGear);
		tourneyPopup.clear();
		eventBus.unregister(tfsWatch);
		eventBus.unregister(arenaGear);
		eventsPanel.close();
		tourneySvc.stop();
		socketMgr.shutdown();
		connectedAs = null;
		clientToolbar.removeNavigation(navButton);
		fightMonitor.setPerfSink(null);
		fightStore.setListener(null);
		perfTracker.reset();
		kitStore.clearSession();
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
			String key = event.getKey();
			if ("events".equals(key)) {
				if (!config.events()) {
					socketMgr.disconnect();
					connectedAs = null;
				}
				if (eventsPanel != null) invokeLater(eventsPanel::draw);
			}
			// The fight history draws with these: its cards again.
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

	/** A settings profile that still has the removed "Turn off all visual settings" ticked: each visual it covered set
	 *  off, the switch cleared. */
	private void retireVisualSwitch() {
		if (!"true".equals(configManager.getConfiguration(FightMonitor.CONFIG_GROUP, "turnOffVisuals"))) return;
		for (String key : new String[]{"showFightBox", "showKillStreakBox", "killStreakBoxInFfaPortal", "showTournamentReminders",
			"showTfsGpText"})
			configManager.setConfiguration(FightMonitor.CONFIG_GROUP, key, false);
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
					// A logout in the open game's fight forfeits it, then the socket closes.
					matchWatch.quit();
					socketMgr.disconnect();
					connectedAs = null;
					idAsked = false;
					tourneyPopup.clear();
					// Open fights are kept as Partial in All fights.
					perfTracker.reset();
					// Fully clear fight state on logout
					fightMonitor.resetFight();
					kitStore.clearSession();
					loginWait = -1;
					shownFor = null;
					break;
				case CONNECTION_LOST:
					matchWatch.quit();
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
			kitReader.tick();
			matchWatch.tick();
			eventsPanel.tick();
			reminders.tick();
			connect();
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
			tourneySvc.lookUp((id, qty) -> ArenaItem.of(id, qty, itemManager.getItemComposition(id), itemManager.getItemStats(id)));
		}
		catch (Exception e) {
		}
	}

	/** While Events is on and the player is logged in and named: the install id, read once off the client thread, then
	 *  the socket, given the name again when it changes. */
	private void connect() {
		if (!config.events() || client.getGameState() != GameState.LOGGED_IN) return;
		String id = identitySvc.getClientUniqueId();
		if (id == null) {
			if (!idAsked) executor.execute(() -> identitySvc.load(this::getPluginDirectory));
			idAsked = true;
			return;
		}
		var me = client.getLocalPlayer();
		String name = me == null ? null : me.getName();
		if (name == null || name.trim().isEmpty() || name.equals(connectedAs)) return;
		connectedAs = name;
		socketMgr.connect(id, name);
	}

	/** The side panel opens on Events at event {@code eid}. */
	private void openEvent(String eid) {
		invokeLater(() -> {
			mainPanel.view(true);
			eventsPanel.showEvent(eid);
			clientToolbar.openPanel(navButton);
		});
	}

	/** RuneLite's world list has {@code w} as a PvP, high-risk, Deadman or seasonal world. */
	private boolean odd(int w) {
		var list = worldService.getWorlds();
		var x = list == null ? null : list.findWorld(w);
		return x != null && !Collections.disjoint(x.getTypes(), EnumSet.of(WorldType.PVP, WorldType.HIGH_RISK, WorldType.DEADMAN, WorldType.SEASONAL));
	}

	/** The client is closing: a game in progress is forfeited, and the exit waits for the socket to close. */
	@Subscribe
	public void onClientShutdown(ClientShutdown event) {
		matchWatch.quit();
		event.waitFor(socketMgr.drain());
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied hitsplatApplied) {
		hits.onHit(hitsplatApplied);
		fightMonitor.handleHit(hitsplatApplied);
		perfTracker.onHit(hitsplatApplied);
		matchWatch.hit(hitsplatApplied);
	}

	@Subscribe
	public void onPlayerSpawned(PlayerSpawned e) {
		matchWatch.spawned(e.getPlayer());
	}

	@Subscribe
	public void onPlayerDespawned(PlayerDespawned e) {
		matchWatch.despawned(e.getPlayer());
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked e) {
		matchWatch.option(e);
	}

	/** The duel screen opening closes the round's pairing box. */
	@Subscribe
	public void onWidgetLoaded(WidgetLoaded e) {
		if (e.getGroupId() == InterfaceID.PVP_ARENA_UNRANKEDDUEL) tourneyPopup.challenged();
	}

	@Subscribe
	public void onWidgetClosed(WidgetClosed e) {
		kitReader.onWidgetClosed(e);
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
