package com.pvp.leaderboard.ui;

import lombok.*;
import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.cache.*;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.lobby.*;
import com.pvp.leaderboard.service.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.util.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.border.*;
import net.runelite.client.ui.*;
import net.runelite.client.util.*;
import javax.swing.Timer;
import static com.pvp.leaderboard.ui.Ui.*;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static javax.swing.BorderFactory.*;
import static javax.swing.SwingUtilities.*;
import static javax.swing.BoxLayout.*;

public class Dashboard extends PluginPanel
{
    private final PvPLeaderboardPlugin plugin;
    private final PvpApi pvpApi;

    // Sub-panels
    private LoginPanel loginPanel;
    private RankProgress rankProgress;
    private PerfStats perfStats;
    private WinRateChart chartPanel;

    // Header elements
    private JLabel playerLabel;
    private JButton refreshButton;
    private JButton streaksBtn;
    private JButton historyBtn;
    private JButton advancedToggle;
    private JButton tierToggle;
    private JScrollPane tierScroll;
    private JButton topToggle;
    private JScrollPane topScroll;
    private JPanel statsBox;

    // Top-level navigation: Discord | FAQ; with FAQ open Top Players | Ranks
    // and Website; Events | Player Lookup; then Performance.
    // Each tab shows one card.
    private static final String CARD_LOOKUP = "lookup";
    private static final String CARD_TOURNEY = "tournaments";
    private static final String CARD_PERF = "performance";
    private static final String CARD_HELP = "search-help";
    private static final Color BLURPLE = new Color(88, 101, 242);
    private JButton tabLookupBtn;
    private JButton tabTourneys;
    private JButton tabPerf;
    private JButton faqBtn;
    private JPanel faqBox;
    private JButton tabSearchHelp;
    private JComponent searchHelp;
    private CardLayout viewCards;
    private JPanel viewBox;
    /** The card {@link #showCard} showed last. */
    private String activeCard = CARD_LOOKUP;

    static final String OFF_TOOLTIP = "Events are turned off in the plugin settings";

    // The Tournaments card: a greyed placeholder until setTournamentService()
    // wires an available service, which swaps in the live TourneyPanel
    // and enables the tab.
    private JPanel tourneyStub;
    private TourneyPanel tourneyPanel;
    /** The live Tournaments panel's listener on the profile gate's counts. */
    private Runnable countsHook;
    /** What {@link #tourneyPanel} was last told by {@code setShowing}. */
    private boolean tourneyShown;
    /** The side panel is open on this plugin. */
    private boolean onScreen = true;
    private BooleanSupplier combatCheck;

    // State
    private String lookupId = null;
    private JsonArray allMatches = null;
    private volatile int loadGen = 0;

    private static final int PAGE_SIZE = 100;

    /** The match counts the Events tab reads ({@code ProfileGate} in production, auto
     *  refreshed every hour via {@link PvpApi}). */
    private final JoinGate joinGate;

    /** The saved region and the Show streaks choice: the Guice-provided ConfigManager-backed
     *  {@link LobbyPrefs} in production, the in-memory variant in tests. */
    private final LobbyPrefs lobbyPrefs;

    public Dashboard(PvPLeaderboardPlugin plugin, PvpApi pvpApi, JoinGate joinGate, LobbyPrefs lobbyPrefs)
    {
        this.plugin = plugin;
        this.pvpApi = pvpApi;
        this.joinGate = joinGate;
        this.lobbyPrefs = lobbyPrefs;

        setLayout(new BorderLayout());
        setBorder(pad(10, 10, 10, 10));

        JPanel mainPanel = createMain();
        wire(mainPanel);
        add(mainPanel, BorderLayout.CENTER);
    }

    private JPanel createMain()
    {
        var mainPanel = new JPanel();
        mainPanel.setLayout(new BoxLayout(mainPanel, Y_AXIS));

        // The two alternative-view tabs are built up front so the FAQ rows can
        // own them (their listeners are wired below, once their views exist).
        tierToggle = makeTab("Ranks", false);
        topToggle = makeTab("Top Players", false);
        loginPanel = left(new LoginPanel(this::loadMatches));

        // 1. Navigation, always on top: Discord | FAQ; the FAQ rows (Top
        // Players | Ranks, Website); Events | Player Lookup; Performance.
        mainPanel.add(left(createLinks()));
        mainPanel.add(left(createFaq()));
        mainPanel.add(vgap(4));
        mainPanel.add(left(createNav()));
        mainPanel.add(left(createPerfRow()));
        mainPanel.add(vgap(6));

        // 3. Card-switched view container: one card per tab. It is as tall as
        // the card on show, not the tallest card.
        viewCards = new CardLayout();
        viewBox = left(new JPanel(viewCards)
        {
            @Override
            public Dimension getPreferredSize()
            {
                for (Component card : getComponents())
                {
                    if (!card.isVisible()) continue;
                    Dimension d = card.getPreferredSize();
                    Insets in = getInsets();
                    return new Dimension(d.width + in.left + in.right, d.height + in.top + in.bottom);
                }
                return super.getPreferredSize();
            }
        });
        viewBox.setName("view-container");

        // --- Stats view ---
        statsBox = left(new JPanel());
        statsBox.setLayout(new BoxLayout(statsBox, Y_AXIS));

        // The search box.
        statsBox.add(loginPanel);
        statsBox.add(vgap(16));

        playerLabel = bold(new JLabel(), 18f);
        playerLabel.setHorizontalAlignment(SwingConstants.CENTER);
        statsBox.add(maxH(playerLabel, 25));
        statsBox.add(vgap(4));

        // Refresh, then Show streaks / Hide streaks (hidden until a player is
        // searched; the streaks choice is kept in the panel's own key).
        refreshButton = colBtn("Refresh", e -> handleRefresh(), 4);
        streaksBtn = colBtn(null, e -> setStreaksShown(!rankProgress.isStreaksShown()), 24);
        streaksBtn.setName("show-streaks-toggle");

        rankProgress = left(new RankProgress());
        statsBox.add(rankProgress);
        statsBox.add(vgap(12));
        applyStreaks(lobbyPrefs.getShowStreaks());

        // Match History (below the rating rows, hidden until search).
        historyBtn = colBtn("Popout Match History", e -> {
            JDialog d = dialog(this, "Match History", 800, 500);
            var dialogPanel = new HistoryPanel();
            if (allMatches != null) {
                dialogPanel.setMatches(allMatches);
            }
            d.add(dialogPanel);
            d.setVisible(true);
        }, 12);

        // Advanced Stats toggle (hidden until search) and its section (hidden by default).
        advancedToggle = colBtn("Advanced Stats", null, 12);
        JPanel advancedBox = left(new JPanel());
        advancedBox.setLayout(new BoxLayout(advancedBox, Y_AXIS));
        advancedBox.setVisible(false);

        perfStats = left(new PerfStats());
        advancedBox.add(perfStats);
        advancedBox.add(vgap(12));

        chartPanel = new WinRateChart();
        chartPanel.setPreferredSize(new Dimension(0, 200));
        chartPanel.setMinimumSize(new Dimension(0, 200));
        chartPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 200));
        chartPanel.setBorder(createTitledBorder("Win Rate History"));
        chartPanel.setAlignmentX(LEFT_ALIGNMENT);
        advancedBox.add(chartPanel);

        statsBox.add(advancedBox);

        advancedToggle.addActionListener(e -> {
            boolean showing = advancedBox.isVisible();
            advancedToggle.setText(showing ? "Advanced Stats" : "Hide Advanced Stats");
            advancedToggle.setEnabled(false);
            invokeLater(() -> {
                advancedBox.setVisible(!showing);
                statsBox.revalidate();
                statsBox.repaint();
                advancedToggle.setEnabled(true);
            });
        });

        // --- The two alternative views (hidden by default, swapped in by the toggles) ---
        var tierPanel = new TierPanel(pvpApi);
        tierScroll = altPane(tierPanel, "Rank Tiers");
        var topPanel = new TopPlayers(pvpApi);
        topScroll = altPane(topPanel, "Top Players");

        // Player Lookup card holds the stats container plus the rank-tier and
        // top-players scroll panes. Only one is visible at a time; the Top
        // Players and Ranks tabs flip between them.
        var lookupCard = new JPanel();
        lookupCard.setLayout(new BoxLayout(lookupCard, Y_AXIS));
        lookupCard.add(statsBox);
        lookupCard.add(tierScroll);
        lookupCard.add(topScroll);

        // The Tournaments card while tournaments are off: a one-line hint.
        tourneyStub = new JPanel(new BorderLayout());
        var tphint = new JLabel(OFF_TOOLTIP, SwingConstants.CENTER);
        tphint.setFont(tphint.getFont().deriveFont(Font.ITALIC, 11f));
        tphint.setForeground(new Color(0x999999));
        tourneyStub.add(tphint, BorderLayout.CENTER);

        perfView.setName("performance-view");

        viewBox.add(lookupCard, CARD_LOOKUP);
        viewBox.add(tourneyStub, CARD_TOURNEY);
        viewBox.add(perfView, CARD_PERF);
        mainPanel.add(viewBox);

        // Ranks / Top Players behave like top-level tabs: each click reveals
        // its view inside the Player Lookup card AND becomes the single active
        // underline. The user returns to stats by clicking Player Lookup (or
        // any other nav button), exactly like switching tabs.
        tierToggle.addActionListener(e -> showAlt(tierScroll, tierToggle, tierPanel::onShown, mainPanel));
        topToggle.addActionListener(e -> showAlt(topScroll, topToggle, topPanel::onShown, mainPanel));

        // Default tab: Player Lookup.
        setActiveTab(CARD_LOOKUP);

        return mainPanel;
    }

    /** A button for the stats column: as wide as the column, 25 px high,
     *  hidden until a player is searched, followed by a {@code gap}. */
    private JButton colBtn(String text, ActionListener action, int gap)
    {
        JButton b = maxH(new JButton(text), 25);
        b.setVisible(false);
        b.addActionListener(action);
        statsBox.add(b);
        statsBox.add(vgap(gap));
        return b;
    }

    /** One of the Player Lookup card's alternative views, hidden; it never
     *  scrolls sideways: the view tracks the viewport width (Scrollable), so
     *  a right-aligned column always sits flush against the inner edge
     *  instead of being clipped off-screen. */
    private static JScrollPane altPane(JComponent view, String title)
    {
        JScrollPane pane = left(new JScrollPane(view));
        pane.setBorder(createTitledBorder(title));
        pane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        pane.setVisible(false);
        return pane;
    }

    /** Shows {@code pane} (one of the two alternative views) in the Player
     *  Lookup card in place of the stats and the other view, lights its
     *  {@code nav} button and loads it. */
    private void showAlt(JScrollPane pane, JButton nav, Runnable onShown, JPanel mainPanel)
    {
        showCard(CARD_LOOKUP);
        statsBox.setVisible(false);
        (pane == tierScroll ? topScroll : tierScroll).setVisible(false);
        pane.setVisible(true);
        setActiveNav(nav);
        onShown.run();
        mainPanel.revalidate();
        mainPanel.repaint();
    }

    /** A nav row of {@code cols} equal cells, tall enough for NAV_FONT_PT
     *  (16pt BOLD) without clipping the descenders. */
    private static JPanel navRow(String name, int cols)
    {
        JPanel row = maxH(new JPanel(new GridLayout(1, cols, 4, 0)), 40);
        row.setName(name);
        row.setPreferredSize(new Dimension(220, 40));
        return row;
    }

    /**
     * The Events | Player Lookup row. Events (the tournaments) is greyed, with
     * a short "off in settings" flash on click, until
     * {@link #setTournamentService} wires an available service.
     */
    private JPanel createNav()
    {
        JPanel nav = navRow("nav-tabs", 2);

        tabTourneys = makeTab("Events", false);
        tabTourneys.setName("tournaments-tab");
        tabTourneys.setEnabled(false);
        tabTourneys.setToolTipText(OFF_TOOLTIP);
        onClick(tabTourneys, () -> {
            if (!tabTourneys.isEnabled() && tabTourneys.getText().equals("Events")) {
                tabTourneys.setText("<html><center>Off in<br>settings</center></html>");
                Timer revertTimer = new Timer(15000, ev -> tabTourneys.setText("Events"));
                revertTimer.setRepeats(false);
                revertTimer.start();
            }
        });
        tabTourneys.addActionListener(e -> setActiveTab(CARD_TOURNEY));
        nav.add(tabTourneys);

        tabLookupBtn = makeTab("Player Lookup", false);
        tabLookupBtn.addActionListener(e -> setActiveTab(CARD_LOOKUP));
        nav.add(tabLookupBtn);

        return nav;
    }

    /** The rows FAQ shows: Top Players | Ranks, Website, How to search performance. Hidden until FAQ is pressed. */
    private JPanel createFaq()
    {
        faqBox = new JPanel();
        faqBox.setLayout(new BoxLayout(faqBox, Y_AXIS));
        faqBox.setName("nav-faq");
        JPanel ranks = navRow("nav-ranks", 2);
        topToggle.setToolTipText("Show the Top 100 players for the selected bucket");
        tierToggle.setToolTipText("Show every rank tier from Bronze 3 to 3rd Age");
        ranks.add(topToggle);
        ranks.add(tierToggle);
        JPanel site = navRow("nav-website", 1);
        site.add(linkBtn("Website", "Open the website", PvpConsts.SITE_URL));
        JPanel help = navRow("nav-search-help", 1);
        tabSearchHelp = makeTab("How to search performance", false);
        tabSearchHelp.addActionListener(e -> {
            if (searchHelp == null) viewBox.add(searchHelp = com.pvp.leaderboard.perf.SearchHelp.view(), CARD_HELP);
            setActiveTab(CARD_HELP);
            setActiveNav(tabSearchHelp);
        });
        help.add(tabSearchHelp);
        for (JPanel row : new JPanel[]{ranks, site, help})
        {
            faqBox.add(vgap(4));
            faqBox.add(left(row));
        }
        faqBox.setVisible(false);
        return faqBox;
    }

    /** The Performance row, under Events | Player Lookup. */
    private JPanel createPerfRow()
    {
        var perfBox = new JPanel();
        perfBox.setLayout(new BoxLayout(perfBox, Y_AXIS));
        perfBox.setName("nav-performance");
        JPanel row = navRow("nav-performance-row", 1);
        tabPerf = makeTab("Performance", false);
        tabPerf.addActionListener(e -> setActiveTab(CARD_PERF));
        row.add(tabPerf);
        perfBox.add(vgap(4));
        perfBox.add(left(row));
        return perfBox;
    }

    /** FAQ open: its rows show; closed: they hide. A view whose tab closing hides (Top Players, Ranks)
     *  gives way to Player Lookup. */
    private void setFaq(boolean open)
    {
        faqBox.setVisible(open);
        faqBtn.setText(open ? "Hide FAQ" : "FAQ");
        if (!open && faqViewShowing()) setActiveTab(CARD_LOOKUP);
        revalidate();
        repaint();
    }

    /** Top Players, Ranks or the search examples is the view on screen. */
    private boolean faqViewShowing()
    {
        return CARD_LOOKUP.equals(activeCard) && (topScroll.isVisible() || tierScroll.isVisible())
            || CARD_HELP.equals(activeCard);
    }

    private static JButton makeTab(String label, boolean active)
    {
        // Always BOLD — switching weight per-state changes the text width and
        // clipped longer labels ("Player Lookup" → "Player Loo...") when active.
        // Active state is indicated purely by the bottom underline below.
        JButton b = bold(new JButton(label), NAV_FONT_PT);
        b.setMargin(new Insets(2, 4, 2, 4));
        b.setFocusPainted(false);
        styleTab(b, active);
        return b;
    }

    /** Stable client-property key tests use to assert active-tab state without
     *  depending on visual styling internals. Value is a {@link Boolean}. */
    public static final String TAB_ACTIVE = "pvp.tab.active";

    /** Active-tab indicator: a 3px bottom underline in {@link Ui#ACCENT}. The
     *  inactive state uses the same height border but in the panel background
     *  colour, so flipping active/inactive doesn't shift the layout by a pixel.
     *  Critically, font weight + size never change (BOLD vs PLAIN have
     *  different metrics).
     *  Also stamps {@link #TAB_ACTIVE} for test introspection. */
    private static void styleTab(JButton b, boolean active)
    {
        Color underline = active ? ACCENT : DIVIDER;
        b.setBorder(createCompoundBorder(
            createMatteBorder(0, 0, 3, 0, underline),
            createEmptyBorder(2, 4, 0, 4)));
        b.putClientProperty(TAB_ACTIVE, Boolean.valueOf(active));
    }

    /** Single font size shared by every navigation button: the tabs and the
     *  Discord, FAQ and Website buttons.
     *
     *  <p>16pt fits "Player Lookup" in its half-width tab cell on the
     *  default 215px sidepanel with ~6px slack. */
    private static final float NAV_FONT_PT = 16f;

    /** Switch the visible top-level card only (no nav re-styling). */
    private void showCard(String key)
    {
        activeCard = key;
        viewCards.show(viewBox, key);
        viewBox.revalidate();
        syncTourneys();
    }

    /** The Show streaks switch: the rows, the button's words and the saved choice. */
    private void setStreaksShown(boolean shown)
    {
        lobbyPrefs.setShowStreaks(shown);
        applyStreaks(shown);
    }

    private void applyStreaks(boolean shown)
    {
        rankProgress.setStreaksShown(shown);
        streaksBtn.setText(shown ? "Hide streaks" : "Show streaks");
    }

    /** Tells the live Tournaments panel when it comes on screen (its tab, with the side panel open: it re-syncs
     *  and subscribes to the standings) and when it leaves (it unsubscribes). */
    private void syncTourneys()
    {
        boolean showing = tourneyPanel != null && onScreen && CARD_TOURNEY.equals(activeCard);
        if (tourneyPanel == null || showing == tourneyShown) return;
        tourneyShown = showing;
        tourneyPanel.setShowing(showing);
    }

    /** RuneLite opened the side panel on this plugin. */
    @Override
    public void onActivate()
    {
        onScreen = true;
        syncTourneys();
    }

    /** RuneLite closed the side panel, or showed another plugin's. */
    @Override
    public void onDeactivate()
    {
        onScreen = false;
        syncTourneys();
    }

    /** Single source of truth for the green active underline: stamps exactly
     *  one of the five nav tabs (Performance, Events, Player Lookup,
     *  Top Players, Ranks) active and the rest inactive — so the
     *  accent always tracks whatever the user clicked last. */
    private void setActiveNav(JButton active)
    {
        for (JButton b : new JButton[]{tabLookupBtn, tabTourneys, tabPerf, tierToggle, topToggle, tabSearchHelp})
        {
            styleTab(b, active == b);
        }
    }

    /** Switch the visible top-level card and move the active underline to the
     *  matching tab. First folds the Player Lookup card back to its stats
     *  view, so the lookup card is always on stats unless the user explicitly
     *  clicked one of the alternative views' nav buttons. */
    private void setActiveTab(String key)
    {
        tierScroll.setVisible(false);
        topScroll.setVisible(false);
        statsBox.setVisible(true);
        showCard(key);
        JButton tab = CARD_TOURNEY.equals(key) ? tabTourneys
            : CARD_PERF.equals(key) ? tabPerf
            : tabLookupBtn;
        setActiveNav(tab);
    }

    // -------------------- Tournaments wiring --------------------

    /** A service replaces the greyed placeholder with the live
     *  {@link TourneyPanel} and enables the Tournaments tab; {@code null}
     *  restores the greyed placeholder.
     *  Re-entrant: a previous live panel is shut down first. */
    public void setTournamentService(TourneySvc svc)
    {
        dropHook();
        if (tourneyPanel != null)
        {
            tourneyPanel.shutdown();
            viewBox.remove(tourneyPanel);
            tourneyPanel = null;
            tourneyShown = false;
        }
        boolean on = svc != null;
        if (on)
        {
            tourneyPanel = new TourneyPanel(svc, () -> lobbyPrefs.getRegion("na-e"));
            tourneyPanel.setRegionSaver(lobbyPrefs::setRegion);
            tourneyPanel.setSelf(plugin::getLocalName);
            tourneyPanel.setOnOpenProfile(this::openLookup);
            tourneyPanel.setRankLookup(pvpApi::getCardTier);
            tourneyPanel.setHistoryLoader(pvpApi::getTournamentHistory);
            tourneyPanel.setStandingsLoader(pvpApi::getTournamentStandings);
            tourneyPanel.setGameCheck(plugin::isInGame);
            tourneyPanel.setWorldCheck(plugin::loggedInWorld);
            tourneyPanel.setIcons(plugin::applyIcon);
            if (combatCheck != null) tourneyPanel.setInCombatProvider(combatCheck);
            tourneyPanel.setMatchCountProvider(this::ownCount);
            countsHook = tourneyPanel::onCounts;
            joinGate.addListener(countsHook);
            if (tourneyGear != null) tourneyPanel.setGearCard(tourneyGear);
            viewBox.remove(tourneyStub);
            viewBox.add(tourneyPanel, CARD_TOURNEY);
            tabTourneys.setText("Events");
        }
        else if (tourneyStub.getParent() != viewBox)
        {
            viewBox.add(tourneyStub, CARD_TOURNEY);
        }
        tabTourneys.setToolTipText(on ? null : OFF_TOOLTIP);
        tabTourneys.setEnabled(on);
        // Never leave the user on a card that just went away; otherwise re-show
        // the current card: the swap can change the visible card, and a re-wire
        // while the tab is open shows + syncs the new panel.
        if (!on && CARD_TOURNEY.equals(activeCard)) setActiveTab(CARD_LOOKUP);
        else showCard(activeCard);
        viewBox.repaint();
    }

    /** {@code FightMonitor::isInCombat} — drives the automatic
     *  {@code tournament/in_combat} signal. Kept so a panel built later
     *  (config flip) gets it too. */
    public void setTournamentInCombatProvider(BooleanSupplier provider)
    {
        combatCheck = provider;
        if (tourneyPanel != null) tourneyPanel.setInCombatProvider(provider);
    }

    /** Plugin shutdown: stops the live panel's ticker + unsubscribes. */
    public void stopTourneys()
    {
        dropHook();
        if (tourneyPanel != null) tourneyPanel.shutdown();
    }

    /** The Tournaments tab's view of the profile gate's counts: the count in
     *  the event's bucket, {@code null} when unknown. */
    private Integer ownCount(String bucket)
    {
        Style style = bucketStyle(bucket);
        if (style == null) return null;
        return joinGate.getMatchCounts().get(style);
    }

    /** {@code "nh"} → NH, {@code "veng"} → Veng, {@code "multi"} → Multi, {@code "dmm"} → DMM (any case,
     *  trimmed); anything else {@code null}. */
    static Style bucketStyle(String bucket)
    {
        try
        {
            return Style.valueOf(bucket.trim().toUpperCase(Locale.ROOT));
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private void dropHook()
    {
        if (countsHook == null) return;
        joinGate.removeListener(countsHook);
        countsHook = null;
    }

    /** Plugin shutdown: shuts down the Tournaments tab. */
    public void shutdown()
    {
        stopTourneys();
    }

    private JComponent tourneyGear;

    /** The Performance card: empty until {@link #setPerformanceView} fills it. */
    private final JPanel perfView = new JPanel(new BorderLayout());

    /** Puts {@code view} in the Performance card. */
    public void setPerformanceView(JComponent view)
    {
        perfView.removeAll();
        perfView.add(view, BorderLayout.CENTER);
        perfView.revalidate();
    }

    public void setTournamentGearCard(JComponent card)
    {
        tourneyGear = card;
        if (tourneyPanel != null) tourneyPanel.setGearCard(card);
    }

    /** The Events tab's list of events, asked for again while that tab is on show. */
    public void showEvents()
    {
        if (tourneyPanel != null) tourneyPanel.showList();
    }

    public void showTourneys()
    {
        if (tourneyPanel != null) setActiveTab(CARD_TOURNEY);
    }

    /** The Events tab's Standings view of event {@code id}. */
    public void showStandings(String id)
    {
        if (tourneyPanel != null) tourneyPanel.openStandings(id);
    }

    /** The tournament box's Register: the Events tab's own sign-up for {@code t}. */
    public void register(Tourney t)
    {
        if (tourneyPanel != null) tourneyPanel.register(t);
    }

    // --- UI Creation Helpers ---

    /** The top row: Discord (Discord blurple) and the FAQ toggle. */
    private JPanel createLinks()
    {
        JPanel row = navRow("nav-links", 2);
        JButton discord = linkBtn("Discord", "Join our Discord", "https://discord.gg/ZuWzyzbtTW");
        discord.setBackground(BLURPLE);
        discord.setForeground(Color.WHITE);
        discord.setOpaque(true);
        row.add(discord);
        faqBtn = bold(new JButton("FAQ"), NAV_FONT_PT);
        faqBtn.setMargin(new Insets(2, 6, 2, 6));
        faqBtn.setFocusPainted(false);
        faqBtn.addActionListener(e -> setFaq(!faqBox.isVisible()));
        row.add(faqBtn);
        return row;
    }

    /** A link button — uniform NAV_FONT_PT BOLD font (the parent
     *  {@link GridLayout} controls width), focus painting off to match the
     *  nav buttons. Opens {@code url} (an https constant). */
    private static JButton linkBtn(String label, String tooltip, String url)
    {
        JButton b = bold(new JButton(label), NAV_FONT_PT);
        b.setMargin(new Insets(2, 6, 2, 6));
        b.setFocusPainted(false);
        b.setToolTipText(tooltip);
        b.addActionListener(e -> LinkBrowser.browse(url));
        return b;
    }

    // --- Actions ---

    private void handleRefresh()
    {
        String id = lookupId != null && !lookupId.isEmpty()
            ? lookupId : plugin.getLocalName();
        if (id != null) loadMatches(id);
    }

    // --- Data Loading ---

    /** Forwards a {@code GameStateChanged} signal from the plugin to
     *  the Events tab so its login notice flips without
     *  waiting for the 10-tick {@link JoinGate#onLogin()}
     *  delay. */
    public void syncLogins()
    {
        if (tourneyPanel != null)
        {
            tourneyPanel.refreshLogin();
        }
    }

    /** A login: the open Events tab asks for its events at once. */
    public void loginReady()
    {
        invokeLater(() -> { if (tourneyPanel != null) tourneyPanel.onConnected(); });
    }

    /**
     * Loads match history only if NO player is currently being viewed.
     * This prevents game events from overwriting a user's active search.
     * Called on login/world hop - will not switch away from user's search.
     */
    public void loadIfIdle(String playerId)
    {
        // If user is already viewing someone (searched for a player), don't overwrite
        if (lookupId != null && !lookupId.isEmpty()) {
            return;
        }

        // No one currently viewed - load the requested player (usually self)
        loadMatches(playerId);
    }

    /**
     * Public entry point for the right-click "PvP lookup" menu (and any future
     * caller that wants to surface a specific player). Forces the Player Lookup
     * tab to the foreground BEFORE kicking off the match-history load so the
     * user actually sees the data they asked for.
     *
     * <p>Kept separate from {@link #loadMatches(String)} on purpose:
     * loadMatches is also invoked by auto-paths (login, game events,
     * refresh) where forcibly switching tabs would yank focus away from the
     * tab on screen. Right-click menu = explicit intent =
     * tab switch is desired; everything else = silent background load.
     */
    public void openLookup(String playerId)
    {
        Runnable open = () ->
        {
            setActiveTab(CARD_LOOKUP);
            loadMatches(playerId);
        };
        if (isEventDispatchThread())
        {
            open.run();
        }
        else
        {
            invokeLater(open);
        }
    }

    /**
     * Forces a full refresh of match history. Called from explicit user actions (search, refresh button).
     */
    public void loadMatches(String playerId)
    {
        final int gen = ++loadGen;
        lookupId = normalizeId(playerId);

        Runnable uiReset = () -> {
            playerLabel.setText(playerId);
            loginPanel.setPluginSearchText(playerId);
            refreshButton.setVisible(true);
            streaksBtn.setVisible(true);
            historyBtn.setVisible(false);
            advancedToggle.setVisible(false);
            resetUi();
        };
        if (isEventDispatchThread()) {
            uiReset.run();
        } else {
            invokeLater(uiReset);
        }

        try {
            String normalizedId = lookupId;
            loadStats(normalizedId, gen);

            // Your own history is read by account (the hash of the stored
            // client id) when there is one, everyone else's by name.
            boolean isSelf = isSelf(normalizedId);
            String sha = isSelf ? pvpApi.getSelfSha() : null;
            pvpApi.getMatches(sha, normalizedId, null, PAGE_SIZE, false).thenAccept(jsonResponse -> {
                if (gen != loadGen || jsonResponse == null)
                {
                    return;
                }

                JsonArray matches = optArray(jsonResponse, "matches");

                invokeLater(() -> {
                    if (gen != loadGen) return;
                    if (isSelf) seedStreaks(matches);
                    updateUi(matches);
                });
            });
        } catch (Exception ex) {
            // ignored
        }
    }

    private void updateUi(JsonArray matches) {
        chartPanel.setMatches(matches);
        allMatches = matches;

        boolean hasData = matches != null && matches.size() > 0;
        historyBtn.setVisible(hasData);
        advancedToggle.setVisible(hasData);
    }

    private void resetUi()
    {
        rankProgress.reset();
        perfStats.reset();
        chartPanel.setMatches(new JsonArray());
        allMatches = null;
    }

    private void loadStats(String playerId, int gen)
    {
        try {
            pvpApi.getProfile(playerId, false).thenAccept(stats -> {
                if (gen != loadGen || stats == null)
                {
                    return;
                }
                invokeLater(() -> {
                    if (gen != loadGen) return;
                    updateBars(stats, gen);
                    if (isShowingSelf()) syncStreaks(playerId);
                });
            });
        } catch (Exception ex) {
            // ignored
        }
    }

    @Setter private volatile WinStreakTracker winStreakTracker;

    private void seedStreaks(JsonArray matches)
    {
        WinStreakTracker tracker = winStreakTracker;
        if (tracker == null) return;
        tracker.seedHistory(matches);
        refreshLines();
    }

    private void syncStreaks(String playerId)
    {
        WinStreakTracker tracker = winStreakTracker;
        if (tracker == null) return;
        tracker.observeProfile(pvpApi.peekProfile(playerId));
        refreshLines();
    }

    private void refreshLines()
    {
        for (StreakBucket b : StreakBucket.values()) refreshLine(b.bucketKey);
    }

    /** The local player's own profile was refreshed after a fight: redraws the rating rows from the cached profile while it is shown. */
    public void refreshOwn(String playerName)
    {
        String normalized = normalizeId(playerName);
        if (normalized == null || normalized.isEmpty()) return;
        invokeLater(() ->
        {
            if (!isShowingSelf() || !normalized.equalsIgnoreCase(lookupId)) return;
            UserStats cached = pvpApi.peekProfile(playerName);
            JsonObject stats = cached == null ? null : cached.getStats();
            if (stats == null) return;
            String name = optString(stats, "player_name", playerName);
            applyAll(stats, name, loadGen);
        });
    }

    public void refreshLine(String bucketKey)
    {
        WinStreakTracker tracker = winStreakTracker;
        StreakBucket bucket = StreakBucket.forKey(bucketKey);
        if (tracker == null || bucket == null || !isShowingSelf() || !tracker.isKnown()) return;
        String key = bucket.bucketKey;
        rankProgress.updateStreak(key, tracker.current(key), tracker.plus(key), tracker.longest(key));
    }

    /** Whether the normalised {@code id} is the logged-in player's own name. */
    private boolean isSelf(String id)
    {
        String self = normalizeId(plugin.getLocalName());
        return self != null && !self.isEmpty() && self.equalsIgnoreCase(id);
    }

    private boolean isShowingSelf()
    {
        return isSelf(lookupId);
    }

    private void updateBars(JsonObject stats, int gen)
    {
        String playerName = optString(stats, "player_name", optString(stats, "player_id", null));
        if (playerName != null)
        {
            applyAll(stats, playerName, gen);
        }

        JsonObject cumulative = optObject(stats, "cumulative_stats");
        if (cumulative != null) perfStats.setTotals(cumulative);
        perfStats.setOppRanks(stats);
    }

    /** Every rating row in screen order, each from its bucket's v3 card ({@code buckets.<b>.v3}) and the bucket's
     *  streak pair. A bucket without a card reads "—" (the tournament row stays hidden). */
    private void applyAll(JsonObject stats, String playerName, int gen)
    {
        for (String b : RankProgress.BUCKET_KEYS)
        {
            JsonObject bucket = optObject(optObject(stats, "buckets"), b);
            rankProgress.updateBucket(b, optObject(bucket, "v3"), optInt(bucket, "streak", 0), optInt(bucket, "best_streak", 0));
        }
    }

    private static String normalizeId(String name) {
        return name != null ? name.trim().replaceAll("\\s+", " ").toLowerCase() : null;
    }

    /** Nested scroll panes hand the mouse wheel on: each scrolls itself while
     *  it can move that way and passes the wheel to its parent at its top
     *  (turning up) or bottom (turning down), or always without a visible
     *  bar. Covers every pane in {@code c} now and any added later. */
    private static void wire(Component c)
    {
        if (c instanceof JScrollPane)
        {
            var sp = (JScrollPane) c;
            sp.setWheelScrollingEnabled(false);
            sp.addMouseWheelListener(e -> {
                JScrollBar vbar = sp.getVerticalScrollBar();
                int turn = e.getWheelRotation();
                if (!vbar.isVisible() || turn < 0 && vbar.getValue() <= vbar.getMinimum()
                    || turn > 0 && vbar.getValue() >= vbar.getMaximum() - vbar.getVisibleAmount())
                {
                    sp.getParent().dispatchEvent(convertMouseEvent(sp, e, sp.getParent()));
                }
                else
                {
                    vbar.setValue(vbar.getValue() + e.getUnitsToScroll() * vbar.getUnitIncrement());
                }
            });
        }
        if (c instanceof Container)
        {
            var container = (Container) c;
            for (Component child : container.getComponents())
            {
                wire(child);
            }
            container.addContainerListener(new ContainerAdapter()
            {
                @Override
                public void componentAdded(ContainerEvent e)
                {
                    wire(e.getChild());
                }
            });
        }
    }
}
