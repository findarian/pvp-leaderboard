package com.pvp.leaderboard.ui;

import lombok.*;
import com.google.gson.*;
import com.pvp.leaderboard.*;
import com.pvp.leaderboard.lobby.*;
import com.pvp.leaderboard.service.PvpApi;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.util.*;
import java.awt.*;
import java.awt.font.*;
import java.math.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import net.runelite.client.util.*;
import java.util.List;
import javax.swing.Timer;
import static com.pvp.leaderboard.util.JsonLenient.*;
import static com.pvp.leaderboard.ui.TournamentInfoCard.*;
import static com.pvp.leaderboard.ui.Ui.*;
import static java.awt.Font.*;
import static java.awt.BorderLayout.*;
import static java.lang.Math.*;
import static java.util.Collections.*;
import static com.pvp.leaderboard.util.NameUtils.*;
import static com.pvp.leaderboard.util.TimeText.*;

public class TourneyPanel extends JPanel implements TournamentEventListener
{
    public static final String CARD_LIST = "tournaments-list";
    public static final String CARD_ACTIVE = "tournaments-active";
    /** The in-panel Rules page. */
    public static final String CARD_RULES = "tournaments-rules";
    /** Shown in place of the tab's view while the player is not logged into the game. */
    public static final String CARD_LOGIN = "tournaments-logged-out";
    /** The finished events, newest first, and one event's final standings. */
    public static final String CARD_PAST = "tournaments-past";
    public static final String CARD_PAST_STANDINGS = "tournaments-past-standings";
    private static final String CARD_GO = "tournaments-go";
    /** Shown in place of the list after an EVENT_BANNED refusal. */
    private static final String CARD_BANNED = "tournaments-banned";
    static final String BOARD_FAILED = "Could not load the standings.";
    static final float HEADER_PT = 16f;
    /** A total below 0. */
    static final Color NEGATIVE = new Color(0xFF3B3B);
    static final float BODY_PT = 15f;

    final TourneySvc service;
    private final Supplier<String> regionSupplier;
    private Consumer<String> regionSaver = r -> { };
    /** The sign-up regions: the codes saved and sent, and their labels, in the dropdown's order. */
    private static final String[] REGION_CODES = {"NA-E", "NA-W", "EU", "BR", "OCE", "Other"};
    private static final String[] REGION_LABELS = {"NA East", "NA West", "EU", "Brazil", "OCE", "Other"};
    private final JComboBox<String> regionBox = new JComboBox<>(REGION_LABELS);
    private volatile Supplier<String> selfNameSupplier = () -> null;
    private volatile BooleanSupplier inCombatProvider = () -> false;
    private volatile Consumer<String> linkOpener = TourneyPanel::browse;
    /** Whether the player is logged into the game; unwired = logged in. */
    private volatile BooleanSupplier gameLoggedIn = () -> true;
    /** The world the player is in, 0 when not logged in; unwired = unknown (the match view shows). */
    @Setter private volatile IntSupplier worldCheck = () -> -1;
    /** The player's own match count per event bucket; unwired = unknown. */
    private volatile Function<String, Integer> matchCounts = bucket -> null;
    /** Opens a player's page in Player Lookup; unwired = nothing. */
    @Setter private volatile Consumer<String> onOpenProfile;
    /** The opponent card's rank by name; unwired = no rank. */
    @Setter private volatile Function<String, CompletableFuture<String>> rankLookup;
    /** The finished events for Past events; unwired = cannot load. */
    @Setter private volatile IntFunction<CompletableFuture<JsonObject>> historyLoader;
    /** One finished event's standings; unwired = cannot load. */
    @Setter private volatile Function<String, CompletableFuture<JsonObject>> standingsLoader;
    /** Draws an item's image on a label; unwired = none. */
    @Setter volatile GearCard.Icons icons = (l, id, qty, stackable) -> { };
    /** The event whose Register was pressed and not yet answered. */
    private String pendingReg;
    /** Events whose registration was refused for their minimum, until the next connect. */
    private final Set<String> gamesRefused = new HashSet<>();
    private final LongSupplier nowMs;
    /** The viewer's zone for the list card's times (injected for tests). */
    private final ZoneId zone;

    private final CardLayout cards = new CardLayout();
    /** One card per page: as tall as the page on show, not the tallest page; as wide as the widest. */
    private final JPanel cardHost = new JPanel(cards)
    {
        public Dimension getPreferredSize()
        {
            var all = super.getPreferredSize();
            for (var card : getComponents())
            {
                if (!card.isVisible()) continue;
                Insets in = getInsets();
                return new Dimension(all.width, card.getPreferredSize().height + in.top + in.bottom);
            }
            return all;
        }
    };
    private final JLabel banner = new JLabel(" ");
    /** Whether a banner is up; it is hidden while the Rules page shows. */
    private boolean bannerShown;
    private String bannerText = " ";
    /** The match view is replaced by the line saying where to go. */
    private boolean away;
    private final JPanel listBody = column();
    private final JLabel listStatus = new JLabel("Loading…", SwingConstants.LEFT);
    private final JLabel activeHeader = new JLabel(" ");
    private final JLabel activeEta = new JLabel(" ");
    private final JLabel activeMatch = new JLabel(" ");
    private final JLabel activeWhere = new JLabel(" ");
    private final JLabel activeStatus = new JLabel(" ");
    private final JPanel opponentSlot = new JPanel(new BorderLayout());
    /** The name the card shows, canonical; {@code null} while there is no card. */
    private String cardKey;
    /** The card's rank index, -1 while unknown. */
    private int opponentRankIdx = -1;
    private final JLabel roundEndBox = new JLabel(" ");
    private final BoardPanel boardPanel = new BoardPanel();
    /** A live list of more rows than this is drawn again only when its view opens, at another round or status. */
    static final int LIVE_ROWS = 40;
    /** The event, status and round of the live list's rows; {@code null} until its view's next rows. */
    private String drawnFor;
    /** The live list's rows as drawn. */
    private List<StandingsRow> shownRows;
    /** Layouts of the page a board's fit may still ask for, for its current rows. */
    private int refits;
    private final JButton withdrawBtn = tabButton("Withdraw");
    /** The running event's own Rules; enabled once its list entry is known. */
    private final JButton rulesBtn = tabButton("Rules", "tournaments-active-rules", this::openRulesForActive);
    /** The final standings' way back to the list. */
    private final JButton backBtn = tabButton("Back", "tournaments-active-back", this::clearActive);
    /** The open match's "My opponent didn't show up", and the line in its place once the report is recorded. */
    private final JButton noShowBtn = font(tabButton("My opponent didn't show up", "tournaments-no-show", this::noShow), BOLD, 14f);
    private final JLabel noShowNote = label("tournaments-no-show-note", " ", PLAIN, BODY_PT, AMBER);
    /** The series whose no-show report was recorded, and when it counts (epoch s). */
    private String noShowSid;
    private long noShowAt;
    /** The series whose reported opponent says they are here. */
    private String oppHereSid;
    /** The opponent's report that the player is absent, and I'm here until it is recorded. */
    private final JLabel hereNote = label("tournaments-here-note", " ", PLAIN, BODY_PT, AMBER);
    private final JButton hereBtn = tabButton("I'm here", "tournaments-here", this::here);
    /** The series the player was reported absent in, when that counts (epoch s), and whether I'm here was recorded. */
    private String hereSid;
    private long hereAt;
    private boolean hereSent;
    /** The list's heading: "Players Registered" over a watched event before its start, else "Live leaderboard". */
    private final JLabel boardTitle = label("tournaments-board-title", "Live leaderboard", BOLD, HEADER_PT, null);
    /** The event whose page View full standings opens. */
    private String fullId;
    /** The final standings' way to the event's page. */
    private final JButton fullBtn = tabButton("View full standings", "tournaments-active-full", () -> openFull(fullId));
    private JPanel activePair;
    private final Timer ticker;
    /** The open Rules page, if any, and the card to return to from it. */
    private JPanel rulesDialog;
    private String rulesBack = CARD_LIST;
    private final JPanel listGearSlot = new JPanel(new BorderLayout());
    private final JPanel activeSlot = new JPanel(new BorderLayout());
    private JComponent gearCard;
    private final JPanel pastBody = column();
    private final JLabel pastStatus = new JLabel(" ");
    private final JLabel pastTitle = new JLabel(" ");
    private final JLabel pastBoardMsg = new JLabel(" ");
    private final BoardPanel pastBoard = new BoardPanel();
    /** Counts the Past events loads, so a late answer for an earlier visit is dropped. */
    private int pastGen;

    private List<Tourney> events = emptyList();
    private List<Tourney> myRegs = emptyList();
    private List<Tourney> tfsEvents = emptyList();
    private final Runnable relist = this::changed;
    private boolean stale;
    /** When the next listed event leaves the list, in ms; 0 for none. */
    private long dropAt;
    /** The Team From Scratch event whose Standings open with the next list; {@code null} for none. */
    private String pendingView;
    /** The plugin opened a Team From Scratch event's Standings while the tab was hidden: the next sync asks for no
     *  status or list. */
    private boolean quiet;
    /** The board file read: its event, its ETag, the gap between reads (ms), the last answer's time and a read out. */
    private String polled, etag;
    private long pollMs = 15_000L, fetchedAt;
    private boolean fetching;
    /** An EVENT_BANNED refusal came: its words stand in for the list for the rest of the session. */
    private boolean banned;
    private final JLabel bannedText = label("tournaments-banned-text", "", BOLD, BODY_PT, MUTED);
    /** The event whose live standings a card's Standings opened; {@code null} otherwise. */
    private Tourney view;
    private String activeId, activeName;
    private int round, rounds, myRank;
    private MatchSeries series;
    /** Local wall-clock ms at which the current round ends (server ETA at receipt), 0 = none. */
    private long roundEndMs;
    private long breakUntilS;
    /** Epoch seconds at which the kit window closes, 0 = none. */
    private long gearUntilS;
    /** A bye this round; {@code noShowWin}: the bye is a win because the opponent did not show up. */
    private boolean bye, noShowWin;
    /** The match is over and the next round has not opened. */
    private boolean waitNext;
    private long respondByMs;
    private int extendCount;
    private long combatSentMs;
    private boolean showing;
    private String subscribedId;
    private String currentCard = CARD_LIST;

    /** The tab on the service's clock, the server's. */
    public TourneyPanel(TourneySvc service, Supplier<String> regionSupplier)
    {
        this(service, regionSupplier, service::nowMs, ZoneId.systemDefault());
    }

    /** {@code zone} is the viewer's zone for the list card's times — the
     *  computer's own zone in game, a fixed one in tests. */
    public TourneyPanel(TourneySvc service, Supplier<String> regionSupplier, LongSupplier nowMs, ZoneId zone)
    {
        this.service = service;
        this.regionSupplier = regionSupplier;
        this.nowMs = nowMs;
        this.zone = zone;
        setLayout(new BorderLayout());
        setBorder(pad(4, 4, 4, 4));
        banner.setName("tournaments-banner");
        bold(banner, BODY_PT).setForeground(AMBER);
        banner.setVisible(false);
        add(banner, NORTH);
        cardHost.add(buildList(), CARD_LIST);
        cardHost.add(buildActive(), CARD_ACTIVE);
        cardHost.add(buildLogin(), CARD_LOGIN);
        cardHost.add(buildPast(), CARD_PAST);
        cardHost.add(buildPastStandingsCard(), CARD_PAST_STANDINGS);
        cardHost.add(new JPanel(), CARD_GO);
        JPanel off = column();
        off.setName(CARD_BANNED);
        off.add(bannedText);
        cardHost.add(off, CARD_BANNED);
        add(cardHost, CENTER);
        boardPanel.onRefit = () -> refit(boardPanel);
        pastBoard.onRefit = () -> refit(pastBoard);
        showCard(CARD_LIST);
        this.service.addListener(this);
        service.tfs.changed.add(relist);
        ticker = new Timer(1000, e -> onTick());
        ticker.start();
    }

    // ---------------------------------------------------------------- wiring
    /** Where a region picked in the dropdown is saved. */
    public void setRegionSaver(Consumer<String> saver)
    {
        regionSaver = saver;
    }

    public void setSelf(Supplier<String> selfName)
    {
        selfNameSupplier = selfName;
    }

    /** {@code FightMonitor::isInCombat} — drives the automatic in-combat signal. */
    public void setInCombatProvider(BooleanSupplier provider)
    {
        inCombatProvider = provider;
    }

    /** Test seam for the Rules link (defaults to RuneLite's browser opener). */
    public void setOpener(Consumer<String> opener)
    {
        linkOpener = opener == null ? TourneyPanel::browse : opener;
    }

    /** The player's own match count for an event bucket ({@code "nh"}, ...),
     *  {@code null} when unknown. */
    public void setMatchCountProvider(Function<String, Integer> provider)
    {
        matchCounts = provider;
        renderList();
    }

    /** The count source changed: the cards re-evaluate locally. */
    public void onCounts()
    {
        renderList();
    }

    /** Whether the player is logged into the game; unwired = logged in. */
    public void setGameCheck(BooleanSupplier provider)
    {
        gameLoggedIn = provider;
        refreshLogin();
    }

    /** The game's login state changed: the logged-out notice or the tab's own view. */
    public void refreshLogin()
    {
        showCard(currentCard);
    }

    /** The player's count in the event's bucket; {@code null} when unknown. */
    private Integer countFor(Tourney t)
    {
        Integer count = matchCounts.apply(t.category.trim());
        return count == null || count < 0 ? null : count;
    }

    private static void browse(String url)
    {
        try
        {
            LinkBrowser.browse(url);
        }
        catch (Throwable t)
        {
        }
    }

    /** The dashboard calls this when the sub-tab is shown / hidden: a shown
     *  panel re-syncs (status + list), subscribes to the active event's
     *  standings and draws the next ones; a hidden one unsubscribes and drops
     *  the Rules page. */
    public void setShowing(boolean visible)
    {
        showing = visible;
        if (visible)
        {
            drawnFor = null;
            if (stale)
            {
                stale = false;
                renderList();
            }
            sync();
        }
        else
        {
            unsubscribe();
            if (CARD_RULES.equals(currentCard)) closeRules();
        }
    }

    /** status + list (neither after a quiet opening) + the standings subscription — or, while the socket is
     *  down (plugin start, the login window), "Connecting…" and nothing
     *  sent: {@code SocketMgr.send} drops frames without a socket,
     *  and {@link #onConnected()} runs this again once it is up. */
    private void sync()
    {
        if (!service.isConnected())
        {
            setWrapped(listStatus, "Connecting…");
            return;
        }
        if (!quiet)
        {
            service.status();
            service.list();
        }
        quiet = false;
        resubscribe();
    }

    /** The transport's connect hook: a showing tab re-asks for
     *  everything it may have missed and draws the next standings; a hidden
     *  one waits for its next show. */
    public void onConnected()
    {
        pendingReg = null;
        drawnFor = null;
        if (!gamesRefused.isEmpty())
        {
            gamesRefused.clear();
            renderList();
        }
        if (showing) sync();
    }

    /** Team From Scratch event {@code id}'s Standings: now when the list has it, else with the next list, asked for
     *  while the tab shows; with its team frame held, from its board file instead, and opened while hidden, quietly. */
    public void openStandings(String id)
    {
        pendingView = id;
        boolean held = service.tfs.team(id) != null;
        quiet = held && !showing;
        openPending();
        if (pendingView != null && showing && !held) service.list();
        poll();
    }

    private void openPending()
    {
        for (var t : tfsEvents)
        {
            if (t.tournamentId.equals(pendingView))
            {
                pendingView = null;
                openView(t);
            }
        }
    }

    /** The list of events, asked for again while the tab is on show; a running event's own view stays. */
    public void showList()
    {
        if (activeId == null) clearActive();
        if (showing) service.list();
    }

    /** A Team From Scratch event's "Starts in m:ss" until its play time; after it, and for any other event,
     *  {@link #when}. */
    String whenText(Tourney t)
    {
        String s = TfsSvc.startsIn(service.tfs.team(t.tournamentId), nowMs.getAsLong());
        return s != null ? s : when(t, zone, nowMs.getAsLong());
    }

    public String currentCard()
    {
        return currentCard;
    }

    public void shutdown()
    {
        ticker.stop();
        unsubscribe();
        service.removeListener(this);
        service.tfs.changed.remove(relist);
    }

    // ---------------------------------------------------------------- cards
    private JPanel buildList()
    {
        var card = new JPanel(new BorderLayout());
        card.setName(CARD_LIST);
        JPanel top = column();
        top.add(label("tournaments-region-title", "Your region", BOLD, HEADER_PT, null));
        top.add(vgap(4));
        regionBox.setName("tournaments-region");
        regionBox.setSelectedIndex(max(0, regionAt(regionSupplier.get())));
        regionBox.addActionListener(e -> pickRegion());
        top.add(left(maxH(plain(regionBox, BODY_PT), 40)));
        top.add(vgap(10));
        top.add(label(null, "Events", BOLD, HEADER_PT, null));
        listStatus.setName("tournaments-list-status");
        plain(listStatus, BODY_PT).setForeground(MUTED);
        top.add(listStatus);
        top.add(vgap(6));
        top.add(tabButton("Refresh", "tournaments-refresh", this::sync));
        top.add(vgap(4));
        top.add(tabButton("Past events", "tournaments-past", this::openPast));
        top.add(vgap(6));
        listGearSlot.setName("tournaments-list-gear-slot");
        listGearSlot.setOpaque(false);
        top.add(left(listGearSlot));
        card.add(top, NORTH);
        listBody.setName("tournaments-list-body");
        card.add(scroll(listBody), CENTER);
        return card;
    }

    /** "Set up events" and "Please log into the game to set up events." */
    private JPanel buildLogin()
    {
        JPanel card = column();
        card.setName(CARD_LOGIN);
        card.add(label("tournaments-logged-out-title", "Set up events", BOLD, HEADER_PT, null));
        card.add(vgap(8));
        JLabel notice = label("tournaments-logged-out-notice", "", BOLD, BODY_PT, new Color(0xcccccc));
        wrap(notice, "Please log into the game to set up events.");
        card.add(notice);
        return card;
    }

    private JPanel buildActive()
    {
        var card = new JPanel(new BorderLayout());
        card.setName(CARD_ACTIVE);
        JPanel top = column();
        for (var l : new JLabel[]{activeHeader, activeEta, activeMatch, activeWhere, activeStatus}) top.add(l);
        activeSlot.setName("tournaments-active-gear-slot");
        activeSlot.setOpaque(false);
        top.add(left(activeSlot), 2);
        opponentSlot.setName("tournament-opponent-slot");
        opponentSlot.setOpaque(false);
        opponentSlot.setBorder(pad(2, 0, 2, 0));
        top.add(left(opponentSlot), 3);
        activeHeader.setName("tournaments-active-header");
        bold(activeHeader, HEADER_PT);
        activeEta.setName("tournaments-active-eta");
        bold(activeEta, HEADER_PT).setForeground(GREEN);
        activeMatch.setName("tournaments-active-match");
        bold(activeMatch, HEADER_PT);
        activeWhere.setName("tournaments-active-where");
        plain(activeWhere, BODY_PT);
        activeStatus.setName("tournaments-active-status");
        plain(activeStatus, BODY_PT).setForeground(MUTED);
        top.add(hereNote);
        top.add(hereBtn);
        top.add(noShowBtn);
        top.add(noShowNote);
        syncNoShow();

        roundEndBox.setName("tournaments-round-end");
        roundEndBox.setOpaque(true);
        roundEndBox.setBackground(new Color(0x3a2d0a));
        roundEndBox.setBorder(pad(6, 6, 6, 6));
        roundEndBox.setForeground(AMBER);
        plain(roundEndBox, BODY_PT);
        roundEndBox.setVisible(false);
        top.add(roundEndBox);

        JPanel buttons = column();
        buttons.setBorder(pad(6, 0, 0, 0));
        rulesBtn.setEnabled(false);
        rulesBtn.setMargin(TournamentInfoCard.SLIM_MARGIN);
        var rulesRow = new JPanel(new BorderLayout());
        rulesRow.setOpaque(false);
        rulesRow.add(rulesBtn, BorderLayout.CENTER);
        activePair = pin(left(rulesRow));
        buttons.add(activePair);
        buttons.add(backBtn);
        buttons.add(vgap(4));
        withdrawBtn.setName("tournaments-active-withdraw");
        withdrawBtn.setBackground(RED);
        withdrawBtn.setForeground(RED_FG);
        withdrawBtn.addActionListener(e -> { if (activeId != null) service.withdraw(activeId); });
        buttons.add(withdrawBtn);
        buttons.add(fullBtn);
        buttons(true);
        top.add(buttons);

        boardTitle.setBorder(pad(8, 0, 2, 0));
        top.add(boardTitle);
        card.add(top, NORTH);

        boardPanel.setName("tournaments-standings");
        card.add(scroll(boardPanel), CENTER);
        return card;
    }

    /** The finished events, newest first, each opening its final standings. */
    private JPanel buildPast()
    {
        var card = new JPanel(new BorderLayout());
        card.setName(CARD_PAST);
        JPanel top = column();
        top.add(label(null, "Past events", BOLD, HEADER_PT, null));
        pastStatus.setName("tournaments-past-status");
        plain(pastStatus, BODY_PT).setForeground(MUTED);
        top.add(pastStatus);
        top.add(vgap(6));
        top.add(tabButton("Back", "tournaments-past-back", () -> showCard(CARD_LIST)));
        top.add(vgap(6));
        card.add(top, NORTH);
        pastBody.setName("tournaments-past-list");
        card.add(scroll(pastBody), CENTER);
        return card;
    }

    /** One finished event's final standings, drawn like the live leaderboard. */
    private JPanel buildPastStandingsCard()
    {
        var card = new JPanel(new BorderLayout());
        card.setName(CARD_PAST_STANDINGS);
        JPanel top = column();
        top.add(label("tournaments-past-standings-title", "Final standings", BOLD, HEADER_PT, null));
        pastTitle.setName("tournaments-past-standings-event");
        plain(pastTitle, BODY_PT);
        top.add(pastTitle);
        pastBoardMsg.setName("tournaments-past-standings-status");
        plain(pastBoardMsg, BODY_PT).setForeground(MUTED);
        top.add(pastBoardMsg);
        top.add(vgap(6));
        top.add(tabButton("Back", "tournaments-past-standings-back", () -> showCard(CARD_PAST)));
        top.add(vgap(4));
        top.add(tabButton("View full standings", "tournaments-past-standings-full", () -> openFull(fullId)));
        top.add(vgap(6));
        card.add(top, NORTH);
        pastBoard.setName("tournaments-past-standings-body");
        card.add(scroll(pastBoard), CENTER);
        return card;
    }

    /** The in-panel Rules page: the title, then <b>Back</b> and <b>Open on the site</b>, then the
     *  sections in wire order as a bold heading + the lines as wrapped <b>plain text</b> (a
     *  {@link JTextArea}, so nothing in the rules is ever interpreted as HTML), in a scroll pane. */
    static JPanel rulesPage(String eventName, TourneyRules rules, Runnable onBack, Runnable onOpenSite)
    {
        var page = new JPanel(new BorderLayout());
        page.setName("tournament-rules-dialog");
        JPanel top = column();
        JLabel title = label("tournament-rules-title", "", BOLD, HEADER_PT, null);
        title.setText(wrapEscaped(title.getFont(), TEXT_WIDTH,
            escape(eventName == null ? "" : eventName) + " · Rules"));
        top.add(title);
        top.add(label(null, "Version " + rules.version + " · " + rules.sections.size() + (rules.sections.size() == 1 ? " section" : " sections"),
            PLAIN, 14f, MUTED));
        top.add(vgap(6));
        top.add(tabButton("Back", "tournament-rules-back", onBack));
        top.add(vgap(4));
        top.add(tabButton("Open on the site", "tournament-rules-open-site", onOpenSite));
        top.add(vgap(6));
        page.add(top, NORTH);

        JPanel body = column();
        body.setBorder(pad(2, 2, 2, 2));
        int i = 0;
        for (var s : rules.sections)
        {
            if (!s.heading.isEmpty())
            {
                JLabel heading = label("tournament-rules-heading-" + i, s.heading, BOLD, HEADER_PT, null);
                heading.setBorder(pad(i == 0 ? 0 : 8, 0, 2, 0));
                body.add(heading);
            }
            if (!s.lines.isEmpty())
            {
                var lines = new JTextArea(String.join("\n", s.lines));
                lines.setName("tournament-rules-lines-" + i);
                lines.setEditable(false);
                lines.setFocusable(false);
                lines.setLineWrap(true);
                lines.setWrapStyleWord(true);
                lines.setOpaque(false);
                lines.setForeground(INFO);
                plain(lines, BODY_PT);
                lines.setBorder(pad(0, 0, 0, 0));
                body.add(left(lines));
            }
            i++;
        }
        body.add(Box.createVerticalGlue());
        var sp = scroll(body);
        sp.getVerticalScrollBar().setUnitIncrement(12);
        page.add(sp, CENTER);
        return page;
    }

    /** The tab's bold button — shared with the cards, the Rules page and the
     *  kit card — at the side panel's button size and as wide as its column. */
    static JButton tabButton(String label)
    {
        JButton b = bold(new JButton(label), BUTTON_PT);
        b.setMargin(new Insets(6, 8, 6, 8));
        b.setFocusPainted(false);
        return pin(b);
    }

    /** {@link #tabButton(String)} named {@code name}, running {@code action} when pressed. */
    static JButton tabButton(String label, String name, Runnable action)
    {
        JButton b = tabButton(label);
        b.setName(name);
        b.addActionListener(e -> action.run());
        return b;
    }

    /** A line at its label's font, wrapped to the tab's text width; blank
     *  keeps the line's height. */
    static void setWrapped(JLabel label, String plain)
    {
        String text = plain == null || plain.trim().isEmpty()
            ? " " : wrapHtml(label.getFont(), TEXT_WIDTH, plain);
        if (!text.equals(label.getText())) label.setText(text);
    }

    private void showCard(String name)
    {
        currentCard = name;
        if (!CARD_RULES.equals(name)) dropRules();
        away = CARD_ACTIVE.equals(name) && offMatchWorld();
        cards.show(cardHost, !gameLoggedIn.getAsBoolean() ? CARD_LOGIN : away ? CARD_GO : banned && CARD_LIST.equals(name) ? CARD_BANNED : name);
        syncBanner();
        placeCard();
    }

    /** A match is open on a known world, its round has not ended and the player is not in that world. */
    private boolean offMatchWorld()
    {
        int want = series == null ? 0 : series.worldNumber();
        int here = worldCheck.getAsInt();
        boolean ended = roundEndBox.isVisible() || roundEndMs > 0 && nowMs.getAsLong() >= roundEndMs;
        return want > 0 && here >= 0 && here != want && !ended;
    }

    public void setGearCard(JComponent card)
    {
        if (gearCard != null && gearCard.getParent() != null) gearCard.getParent().remove(gearCard);
        gearCard = card;
        placeCard();
    }

    private void placeCard()
    {
        if (gearCard == null) return;
        JPanel slot = activeId != null ? activeSlot : listGearSlot;
        if (gearCard.getParent() == slot) return;
        if (gearCard.getParent() != null) gearCard.getParent().remove(gearCard);
        slot.add(gearCard, CENTER);
        listGearSlot.revalidate();
        activeSlot.revalidate();
        repaint();
    }

    private void showBanner(String text)
    {
        bannerText = wrapEscaped(banner.getFont(), TEXT_WIDTH, text);
        bannerShown = true;
        syncBanner();
        revalidate();
        repaint();
    }

    /** The banner shows while one is up, except on the Rules page; off the match's world it says where to go. */
    private void syncBanner()
    {
        String go = away && series != null ? "Go to " + series.worldLabel() + " and your opponent will be highlighted" : null;
        banner.setText(go == null ? bannerText : wrapEscaped(banner.getFont(), TEXT_WIDTH, go));
        banner.setVisible((go != null || bannerShown) && !CARD_RULES.equals(currentCard));
    }

    /** A Team From Scratch change: the list drawn again while the tab shows, else at its next show. */
    private void changed()
    {
        if (showing) renderList();
        else stale = true;
    }

    // ---------------------------------------------------------------- list rendering
    /** Every event not gone, the soonest start first; while the player is in a running event, that one only. */
    private void renderList()
    {
        List<Tourney> all = new ArrayList<>(events);
        all.addAll(tfsEvents);
        all.sort(Comparator.comparingLong(t -> t.startsAt > 0 ? t.startsAt : Long.MAX_VALUE));
        String in = activeId != null ? activeId : service.tfs.active();
        if (in != null) all.removeIf(t -> !in.equals(t.tournamentId));
        long now = nowMs.getAsLong() / 1000L;
        all.removeIf(t -> gone(t, now));
        dropAt = all.stream().mapToLong(this::endOf).filter(e -> e > 0).map(e -> (e + 300L) * 1000L).min().orElse(0L);
        fill(listBody, listStatus, "No open events right now.", all, this::eventCard);
    }

    /** {@code t}'s end in seconds: the list's, else its held Team From Scratch frame's; 0 without one. */
    private long endOf(Tourney t)
    {
        return t.endsAt > 0 ? t.endsAt : optLong(service.tfs.team(t.tournamentId), "ends_at", 0L);
    }

    /** {@code t}'s held Team From Scratch frame says finished or cancelled, or its end and 5 minutes have passed by
     *  {@code now} (s). */
    private boolean gone(Tourney t, long now)
    {
        String s = optString(service.tfs.team(t.tournamentId), "status");
        return "finished".equals(s) || "cancelled".equals(s) || endOf(t) > 0 && now >= endOf(t) + 300L;
    }

    /** A list card's rows, each followed by a gap, and its count line ({@code empty} without rows). */
    private <T> void fill(JPanel body, JLabel status, String empty, List<T> items, Function<T, Component> row)
    {
        body.removeAll();
        setWrapped(status, items.isEmpty() ? empty : items.size() + (items.size() == 1 ? " event" : " events"));
        for (T item : items)
        {
            body.add(row.apply(item));
            body.add(vgap(6));
        }
        body.revalidate();
        body.repaint();
        revalidate();
    }

    /** One {@link TournamentInfoCard} per listed event; its time
     *  lines join the existing 1 Hz refresh. */
    private TournamentInfoCard eventCard(Tourney t)
    {
        String my = !t.isTfs() ? Tourney.statusIn(t, myRegs) : service.tfs.team(t.tournamentId) == null ? null : "registered";
        return new TournamentInfoCard(t, my, zone, nowMs, this,
            countFor(t), gamesRefused.contains(t.tournamentId));
    }

    /** "Running · round 2 of 5", "Starting" for an event still in
     *  registration once its {@code starts_at} has come, or "Starts Thu 24
     *  Sep 19:00 · in 3 days" from {@code starts_at} in the viewer's zone, or
     *  the raw status when the event carries no start epoch. */
    static String when(Tourney t, ZoneId zone, long nowMs)
    {
        if (t.isTfs() && t.isRunning()) return "Running · ends " + describe(t.endsAt, zone, nowMs);
        if (t.isRunning()) return "Running · round " + t.currentRound + " of " + t.rounds;
        if (t.isRegOpen() && t.startsAt > 0 && floorDiv(nowMs, 1000L) >= t.startsAt) return "Starting";
        if (t.startsAt > 0) return "Starts " + describe(t.startsAt, zone, nowMs);
        return t.status;
    }

    /** "Registration closes today 18:30 · in 12 min" for an open event with
     *  a {@code registration_closes_at}; {@code ""} otherwise (a running or
     *  finished event has no window to show). */
    static String closes(Tourney t, ZoneId zone, long nowMs)
    {
        if (!t.isRegOpen() || t.regClosesAt <= 0) return "";
        return "Registration closes " + describe(t.regClosesAt, zone, nowMs);
    }

    /** {@code amount} as "1.5M", "250K" or "999", with its minus sign below 0. */
    static String gp(long amount)
    {
        double a = abs((double) amount);
        String s = amount < 0 ? "-" : "";
        if (a >= 1_000_000) return s + trim(a / 1_000_000.0) + "M";
        if (a >= 1_000) return s + trim(a / 1_000.0) + "K";
        return Long.toString(amount);
    }

    private static String trim(double v)
    {
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    // ---------------------------------------------------------------- past tournaments
    private void openPast()
    {
        pastBody.removeAll();
        showCard(CARD_PAST);
        var loader = historyLoader;
        load(pastStatus, "Could not load past events.", () -> loader == null ? null : loader.apply(10),
            json -> fill(pastBody, pastStatus, "No finished events yet.", Tourney.listOf(optArray(json, "tournaments")), this::pastRow));
    }

    /** One Past events load: Loading…, then {@code done} with the answer or {@code failed}; a late answer for an
     *  earlier visit is dropped. */
    private void load(JLabel status, String failed, Supplier<CompletableFuture<JsonObject>> request, Consumer<JsonObject> done)
    {
        int gen = ++pastGen;
        setWrapped(status, "Loading…");
        var answer = safeLoad(request);
        if (answer == null)
        {
            setWrapped(status, failed);
            return;
        }
        answer.whenComplete((json, ex) -> SwingUtilities.invokeLater(() ->
        {
            if (gen != pastGen) return;
            if (ex != null || json == null) setWrapped(status, failed);
            else done.accept(json);
        }));
    }

    private static <T> CompletableFuture<T> safeLoad(Supplier<CompletableFuture<T>> load)
    {
        try
        {
            return load.get();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /** A finished event's row: its name, the style and when it ended; a click opens its final standings. */
    private JPanel pastRow(Tourney t)
    {
        JPanel row = new CapPanel();
        row.setLayout(new BoxLayout(row, BoxLayout.Y_AXIS));
        row.setName("past-event-" + t.tournamentId);
        cardStyle(row);
        JLabel name = label(null, "", BOLD, HEADER_PT, Color.WHITE);
        wrap(name, t.name);
        row.add(name);
        JLabel line = label(null, "", PLAIN, BODY_PT, MUTED);
        wrap(line, pastLine(t, zone, nowMs.getAsLong()));
        row.add(line);
        row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        Runnable open = () -> openBoard(t);
        onClick(row, open);
        onClick(name, open);
        onClick(line, open);
        return row;
    }

    /** {@code "NH Main · 3 rounds · 8 players · Ended today 13:00 · 1 h ago"}. */
    static String pastLine(Tourney t, ZoneId zone, long nowMs)
    {
        List<String> parts = new ArrayList<>();
        parts.add(t.styleLabel());
        if (t.rounds > 0) parts.add(t.rounds + (t.rounds == 1 ? " round" : " rounds"));
        parts.add(t.regCount + (t.regCount == 1 ? " player" : " players"));
        if (t.endedAt > 0) parts.add("Ended " + describe(t.endedAt, zone, nowMs));
        return String.join(" · ", parts);
    }

    private void openBoard(Tourney t)
    {
        pastBoard.removeAll();
        pastBoard.rows.clear();
        fullId = t.tournamentId;
        setWrapped(pastTitle, t.name);
        showCard(CARD_PAST_STANDINGS);
        var loader = standingsLoader;
        load(pastBoardMsg, BOARD_FAILED, () -> loader == null ? null : loader.apply(t.tournamentId), json ->
        {
            var s = TourneyBoard.fromJson(json);
            if (s == null)
            {
                setWrapped(pastBoardMsg, BOARD_FAILED);
                return;
            }
            setWrapped(pastBoardMsg, " ");
            renderBoard(pastBoard, "past-standings-", s.rows, false, HEADER_PT);
        });
    }

    /** The event's page on the website. */
    private void openFull(String id)
    {
        if (id != null) linkOpener.accept(PvpConsts.SITE_URL + "/tournaments.html?id=" + id);
    }

    /** A card's Standings: the event's live standings as its players see them, until Back. */
    void openView(Tourney t)
    {
        boardView(emptyList(), true);
        view = t;
        polled = null;
        fullId = t.tournamentId;
        activeName = t.name;
        round = t.currentRound;
        rounds = t.rounds;
        setWrapped(activeHeader, header());
        renderBoardTitle();
        renderBoard(boardPanel, "standings-", emptyList(), true, HEADER_PT);
        renderEta();
        resubscribe();
    }

    /** "Name · Round r/R", the name alone before round 1. */
    private String header()
    {
        return activeName + (round > 0 ? " · Round " + round + "/" + rounds : "");
    }

    /** A watched event before round 1. */
    private boolean beforeStart()
    {
        return view != null && round < 1 && !view.isTfs();
    }

    private void renderBoardTitle()
    {
        boardTitle.setText(beforeStart() ? "Players Registered" : "Live leaderboard");
    }

    // ---------------------------------------------------------------- active rendering
    private void renderActive()
    {
        view = null;
        if (activeId == null)
        {
            showCard(CARD_LIST);
            return;
        }
        setWrapped(activeHeader, header());
        renderBoardTitle();
        if (series != null)
        {
            showOpponentCard(series);
            activeMatch.setVisible(false);
            setWrapped(activeWhere, "World · place: " + series.worldLabel() + " · " + (series.meetingPlace == null ? "?" : series.meetingPlace));
            activeWhere.setVisible(true);
            activeStatus.setVisible(true);
        }
        else
        {
            dropCard();
            activeMatch.setVisible(true);
            setWrapped(activeMatch, bye ? (noShowWin ? "Win - your opponent did not show up" : "Bye this round (counts as a win)")
                : waitNext ? "Wait until next round" : "Waiting for the next round");
            setWrapped(activeWhere, " ");
            activeWhere.setVisible(false);
            activeStatus.setVisible(false);
        }
        buttons(true);
        renderEta();
        renderStatus();
        syncNoShow();
        refreshRules();
        showCard(CARD_ACTIVE);
    }

    /** The open match's no-show button, or once its report is recorded the line saying when it counts (or that the
     *  opponent says they are here); and the opponent's report against the player with I'm here, then "Sent.". */
    private void syncNoShow()
    {
        String sid = series == null ? null : series.seriesId;
        boolean told = sid != null && sid.equals(noShowSid);
        noShowBtn.setVisible(sid != null && !told);
        noShowNote.setVisible(told);
        if (told) setWrapped(noShowNote, sid.equals(oppHereSid) ? "Your opponent says they are here."
            : "Reported." + (noShowAt > 0 ? " It counts at " + hhmm(noShowAt, zone) + " if the match has no result." : ""));
        boolean accused = sid != null && sid.equals(hereSid);
        hereNote.setVisible(accused);
        hereBtn.setVisible(accused && !hereSent);
        if (!accused) return;
        String notice = "Your opponent reported you as absent." + (hereAt > 0 ? " It counts at " + hhmm(hereAt, zone) + " unless you press I'm here." : "");
        wrap(hereNote, hereSent ? new String[]{notice, "Sent."} : new String[]{notice});
    }

    private void here()
    {
        if (activeId != null && series != null) service.here(activeId, series.seriesId);
    }

    private void noShow()
    {
        if (activeId != null && series != null) service.noShow(activeId, series.seriesId);
    }

    /** The clock line: a break's count to the next round (the later of the break's end and the kit window's), the
     *  round's time left outside the kit window, a watched event's start before round 1, else "Between rounds". */
    private void renderEta()
    {
        long now = nowMs.getAsLong();
        long kit = gearUntilS * 1000L;
        if (breakUntilS * 1000L > now)
        {
            setWrapped(activeEta, "Break: next round begins in " + mmss((max(breakUntilS * 1000L, kit) - now) / 1000L));
            return;
        }
        if (roundEndMs > 0 && kit <= now)
        {
            long left = max(0L, (roundEndMs - now) / 1000L);
            setWrapped(activeEta, mmss(left) + " est. remaining in round" + extendedText(extendCount));
            return;
        }
        setWrapped(activeEta, view != null && round < 1 ? whenText(view) : "Between rounds");
    }

    static String extendedText(int extensions)
    {
        return extensions > 0 ? " (extended ×" + extensions + ")" : "";
    }

    static String pointsText(double points)
    {
        if (Double.isNaN(points) || Double.isInfinite(points)) return "0";
        if (points == rint(points) && abs(points) < 1e15) return Long.toString((long) points);
        return BigDecimal.valueOf(points).stripTrailingZeros().toPlainString();
    }

    static String boardScore(StandingsRow r)
    {
        return r.team ? gp(r.gp) + " gp" : pointsText(r.points);
    }

    /** A row's right-hand cell: its score, or DNF for a removed player. */
    static String rightText(StandingsRow r)
    {
        return r.removed() ? "DNF" : boardScore(r);
    }

    /** "Wins - 3 Losses - 1", then ", Draws - 1" and ", Byes - 1" when the row has them. */
    static String record(StandingsRow r)
    {
        return "Wins - " + r.wins + " Losses - " + r.losses + (r.draws > 0 ? ", Draws - " + r.draws : "") + (r.byes > 0 ? ", Byes - " + r.byes : "");
    }

    private void renderStatus()
    {
        if (series == null)
        {
            setWrapped(activeStatus, " ");
            return;
        }
        boolean fighting = inCombatProvider.getAsBoolean();
        setWrapped(activeStatus, "Status: " + (fighting ? "in combat (auto)" : "waiting for the fight · hop to " + series.worldLabel()));
    }

    // ---------------------------------------------------------------- the opponent card
    /** The card for the series' opponent: rebuilt when the name changes, its rank filled in when the lookup answers. */
    private void showOpponentCard(MatchSeries s)
    {
        String name = s.hasNamedOpponent() ? s.opponentName : MatchSeries.UNKNOWN_OPPONENT;
        String key = canonicalKey(name);
        if (!key.equals(cardKey))
        {
            cardKey = key;
            opponentRankIdx = -1;
            if (s.hasNamedOpponent()) askRank(s.opponentName, key);
        }
        placeOpponentCard(s, name);
    }

    private void placeOpponentCard(MatchSeries s, String name)
    {
        var opponent = new LobbyMember(cardKey, name, stylesOf(s.category), buildsOf(s.style),
            opponentRankIdx, regionCode(s.opponentRegion));
        var card = new PlayerCard(opponent, (int) HEADER_PT, 14, this::openProfile);
        card.setName("tournament-opponent-card");
        opponentSlot.removeAll();
        opponentSlot.add(card, CENTER);
        opponentSlot.setVisible(true);
        opponentSlot.revalidate();
        opponentSlot.repaint();
    }

    private void dropCard()
    {
        opponentSlot.removeAll();
        cardKey = null;
        opponentRankIdx = -1;
        opponentSlot.setVisible(false);
        opponentSlot.revalidate();
        opponentSlot.repaint();
    }

    private void openProfile(String name)
    {
        var open = onOpenProfile;
        if (open != null && name != null) open.accept(name);
    }

    /** Asks the rank seam; the answer lands on the card while it still shows that opponent. */
    private void askRank(String name, String key)
    {
        var lookup = rankLookup;
        if (lookup == null) return;
        var answer = safeLoad(() -> lookup.apply(name));
        if (answer == null) return;
        answer.whenComplete((tier, ex) -> SwingUtilities.invokeLater(() ->
        {
            if (ex != null || tier == null || series == null || !key.equals(cardKey)) return;
            int idx = RankUtils.indexOfTier(tier);
            if (idx < 0 || idx == opponentRankIdx) return;
            opponentRankIdx = idx;
            placeOpponentCard(series, series.hasNamedOpponent() ? series.opponentName : MatchSeries.UNKNOWN_OPPONENT);
        }));
    }

    /** The event's style as the card's lit chip; none when the event names no bucket the card knows. */
    static Set<Style> stylesOf(String category)
    {
        Style style = Dashboard.bucketStyle(category);
        return style == null ? EnumSet.noneOf(Style.class) : EnumSet.of(style);
    }

    /** The event's build as the card's lit chip ({@code main} / {@code zerker} / {@code pure}, any case); Main when
     *  unset or unknown. */
    static Set<BuildType> buildsOf(String build)
    {
        for (var b : BuildType.values())
        {
            if (build != null && b.name().equalsIgnoreCase(build.trim())) return EnumSet.of(b);
        }
        return EnumSet.of(BuildType.MAIN);
    }

    /** The card's form of a region code ({@code "na-w"} to {@code "NA-W"}); an unknown one upper-cased as sent, a
     *  blank one {@code null}. */
    static String regionCode(String code)
    {
        if (code == null || code.trim().isEmpty()) return null;
        int i = regionAt(code);
        return i < 0 ? code.trim().toUpperCase(Locale.ROOT) : REGION_CODES[i];
    }

    /** The index of a region code (any case) in {@link #REGION_CODES}; -1 for none or an unknown one. */
    private static int regionAt(String code)
    {
        for (int i = 0; code != null && i < REGION_CODES.length; i++)
        {
            if (REGION_CODES[i].equalsIgnoreCase(code.trim())) return i;
        }
        return -1;
    }

    /** Saves the region picked in the dropdown, unless it is the one saved. */
    private void pickRegion()
    {
        String code = REGION_CODES[max(0, regionBox.getSelectedIndex())];
        if (!code.equalsIgnoreCase(regionSupplier.get())) regionSaver.accept(code);
    }

    /** The live leaderboard, every row. In the stage on show a running event's standings {@code push} is drawn at once
     *  at the list's size or under, unless its rows equal the drawn rows; for anything else a list of more than
     *  {@link #LIVE_ROWS} rows stays as drawn. Rows of another event, status or round, or of a view opened again, are
     *  drawn now. */
    private void renderBoard(String tournamentId, String status, int round, List<StandingsRow> rows, boolean push)
    {
        String stage = tournamentId + " " + status + " " + round;
        boolean same = !boardPanel.rows.isEmpty() && stage.equals(drawnFor), live = same && push && "running".equals(status);
        if (live ? rows.equals(shownRows) : same && boardPanel.rows.size() > LIVE_ROWS) return;
        drawnFor = stage;
        shownRows = rows;
        renderBoard(boardPanel, "standings-", rows, true, live ? boardPanel.appliedPt : HEADER_PT);
    }

    /** Every row of {@code rows}: the name white, green once the player's round is done, red and struck through with
     *  DNF for a removed player; under it a prize winner's prize and, outside the live leaderboard, the row's record;
     *  under a team its banked gp, what is on people (its gp less the banked) and its members; the rows at
     *  {@code maxPt} or under. */
    private void renderBoard(BoardPanel body, String prefix, List<StandingsRow> rows, boolean live, float maxPt)
    {
        body.removeAll();
        String self = selfNameSupplier.get();
        String selfKey = self == null ? null : canonicalKey(self);
        body.rows.clear();
        body.appliedPt = -1;
        body.picked = false;
        body.maxPt = maxPt;
        if (rows.isEmpty())
            body.add(label(null, live && beforeStart() ? "No players registered yet." : "No standings yet.", PLAIN, BODY_PT, MUTED));
        for (var r : rows)
        {
            boolean me = (selfKey != null && (selfKey.equals(canonicalKey(r.displayName))
                || r.members.stream().anyMatch(m -> selfKey.equals(canonicalKey(m)))))
                || (live && myRank > 0 && r.rank == myRank && selfKey == null);
            var line = new JPanel(new BorderLayout(BoardPanel.GAP, 0));
            line.setName(prefix + "row-" + r.rank);
            left(line).setBorder(pad(1, 4, 1, 4));
            if (me)
            {
                line.setBackground(new Color(0x1f3a2a));
                line.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(GREEN), pad(1, 4, 1, 4)));
            }
            boolean out = r.removed();
            Color fg = out ? GearCard.RED : Color.WHITE;
            var left = new JLabel(r.rank + " · " + r.displayName + (me ? " (you)" : ""));
            left.setForeground(r.roundDone && !out ? GREEN : fg);
            if (r.streamUrl != null)
            {
                left.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                left.setToolTipText(r.streamUrl);
                onClick(left, () -> linkOpener.accept(r.streamUrl));
            }
            var pts = new JLabel(rightText(r));
            pts.setForeground(r.team && r.gp < 0 ? NEGATIVE : fg);
            JLabel rank = null;
            if (r.rankLabel != null)
            {
                rank = new JLabel(r.rankLabel);
                rank.setName(prefix + "rank-" + r.rank);
                rank.setForeground(RankUtils.getRankColor(r.rankLabel));
                var east = new JPanel(new FlowLayout(FlowLayout.RIGHT, BoardPanel.GAP, 0));
                east.setOpaque(false);
                east.add(rank);
                east.add(pts);
                line.add(east, EAST);
            }
            else
                line.add(pts, EAST);
            line.add(left, CENTER);
            JLabel prize = r.prizeGp < 0 ? null : label(prefix + "prize-" + r.rank, gp(r.prizeGp) + " gp" + (r.prizeRandom ? " random draw" : ""), PLAIN, BODY_PT, AMBER);
            boolean signed = r.bank != Long.MIN_VALUE;
            long bk = signed ? r.bank : r.banked;
            String rec = !r.members.isEmpty() ? (signed || bk >= 0 ? "Banked gp " + gp(bk) + "<br>On people " + gp(signed ? r.gp - bk : max(0, r.gp - bk)) + "<br>" : "")
                + (r.gained == null ? r.roster : "") : live ? null : record(r);
            JLabel recLine = rec == null ? null : label(prefix + "record-" + r.rank, rec, PLAIN, BODY_PT, MUTED);
            JPanel foot = column();
            foot.setOpaque(false);
            for (var l : new JLabel[]{prize, recLine}) if (l != null) foot.add(l);
            line.add(foot, SOUTH);
            body.add(line);
            body.rows.add(new BoardPanel.Row(line, left, pts, rank, prize, recLine, rec, me, out, r.streamUrl != null, r.gained == null ? null : r));
        }
        body.applyPt(maxPt, 0);
        body.revalidate();
        body.repaint();
        refits = 1;
        revalidate();
    }

    /** A board's fit changed its height: the page around it is laid out once more per set of rows, the board's sizes
     *  measured afresh. */
    private void refit(BoardPanel board)
    {
        if (refits <= 0) return;
        refits--;
        SwingUtilities.invokeLater(() ->
        {
            board.invalidate();
            revalidate();
        });
    }

    /** The live leaderboard's rows, as wide as the scroll pane's viewport, all at the largest size from {@link #maxPt}
     *  down to 12 pt at which every row fits the board's width with the side panel's scroll bar showing; the size is
     *  picked at the first layout after the rows are drawn and kept until the next draw. */
    static final class BoardPanel extends RowsPanel
    {
        static final int GAP = 6;

        @AllArgsConstructor
        static final class Row
        {
            final JPanel line;
            final JLabel left;
            final JLabel right;
            /** The rank label beside the points, {@code null} when the row has none. */
            final JLabel rank;
            /** The prize line under the name, {@code null} when the row has none. */
            final JLabel prize;
            /** The record line under it and its text, {@code null} in the live leaderboard. */
            final JLabel rec;
            final String recText;
            final boolean me;
            /** A removed player: the name is struck through. */
            final boolean out;
            /** The name links to the player's stream: it is underlined. */
            final boolean link;
            /** A team row with each member's gp: its members a line each, under its figures. */
            final StandingsRow tfs;
        }

        final List<Row> rows = new ArrayList<>();
        private final RowTextFit fit = new RowTextFit();
        private float appliedPt = -1f;
        private int appliedWidth;
        /** The rows' heights added up at the applied size. */
        private int appliedHeight;
        /** Run when a fit at the laid-out width changed the rows' height. */
        Runnable onRefit = () -> { };
        /** The size is picked for the rows on show, at most {@link #maxPt}. */
        private boolean picked;
        private float maxPt = HEADER_PT;
        /** The rows' fonts by size, bold, struck through and underlined. */
        private final Map<Integer, Font> fonts = new HashMap<>();
        /** Fonts derived and sizes picked. */
        int derived, picks;

        BoardPanel()
        {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        public void doLayout()
        {
            if (!picked && getWidth() > 0 && !rows.isEmpty())
            {
                picked = true;
                picks++;
                int usable = narrow() - getInsets().left - getInsets().right;
                int before = appliedHeight;
                applyPt(fit.largestFitting((int) 12f, (int) maxPt, p -> allFit(p, usable)), usable);
                if (appliedHeight != before) onRefit.run();
            }
            super.doLayout();
        }

        /** The board's width with the side panel's scroll bar showing: less that bar's width while it is hidden. */
        private int narrow()
        {
            var side = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, SwingUtilities.getAncestorOfClass(JScrollPane.class, this));
            var bar = side == null ? null : side.getVerticalScrollBar();
            return getWidth() - (bar == null || bar.isVisible() ? 0 : bar.getPreferredSize().width);
        }

        private boolean allFit(int pt, int usable)
        {
            Font plain = font(pt, false, false, false), bold = font(pt, true, false, false);
            for (Row r : rows)
            {
                Insets in = r.line.getInsets();
                int needed = in.left + in.right + GAP + fit.textWidth(r.left.getText(), r.me ? bold : plain) + fit.textWidth(r.right.getText(), plain);
                if (r.rank != null) needed += GAP + fit.textWidth(r.rank.getText(), plain);
                if (needed > usable || r.prize != null && in.left + in.right + fit.textWidth(r.prize.getText(), plain) > usable) return false;
                Font small = font(min(pt, (int) BODY_PT), false, false, false);
                if (r.tfs != null && fit.textWidth("<html>" + members(r.tfs, small, 0) + "</html>", small) > usable - in.left - in.right) return false;
            }
            return true;
        }

        /** The rows at {@code pt}; each record line at the body size or under, wrapped to {@code usable} px (one line
         *  for 0). */
        void applyPt(float pt, int usable)
        {
            if (pt == appliedPt && usable == appliedWidth) return;
            appliedPt = pt;
            appliedWidth = usable;
            int total = 0;
            Font plain = font((int) pt, false, false, false);
            for (Row r : rows)
            {
                r.left.setFont(font((int) pt, r.me, r.out, r.link));
                for (var l : new JLabel[]{r.right, r.rank, r.prize}) if (l != null) l.setFont(plain);
                Insets in = r.line.getInsets();
                int height = max(r.left.getPreferredSize().height, r.right.getPreferredSize().height) + in.top + in.bottom
                    + (r.prize == null ? 0 : r.prize.getPreferredSize().height);
                if (r.rec != null)
                {
                    Font small = font((int) min(pt, BODY_PT), false, false, false);
                    r.rec.setFont(small);
                    int w = usable - in.left - in.right;
                    r.rec.setText(r.tfs == null ? lines(r.recText, small, w) : "<html>" + r.recText + members(r.tfs, small, w) + "</html>");
                    height += r.rec.getPreferredSize().height;
                }
                maxH(r.line, height);
                total += height;
            }
            appliedHeight = total;
        }

        /** {@code t}'s members a line each, "Alice (Rune 2) 1.2K"; one too wide for {@code width} px (0: any) at
         *  {@code f} loses the end of its name. */
        private String members(StandingsRow t, Font f, int width)
        {
            var out = new StringJoiner("<br>");
            for (int i = 0; i < t.members.size(); i++)
            {
                String n = t.members.get(i), rk = t.ranks.get(i), tail = (rk == null ? "" : " (" + rk + ")") + " " + gp(t.gained[i]), s = n + tail;
                for (int c = n.length(); width > 0 && c > 1 && fit.textWidth(s, f) > width; ) s = n.substring(0, --c) + "..." + tail;
                out.add(s);
            }
            return out.toString();
        }

        /** {@code text}'s comma-separated parts on as few lines as fit {@code width} px at {@code f}. */
        private String lines(String text, Font f, int width)
        {
            List<String> out = new ArrayList<>();
            for (String part : text.split(", "))
            {
                int last = out.size() - 1;
                if (last >= 0 && (width <= 0 || fit.textWidth("<html>" + out.get(last) + ", " + part + ",", f) <= width)) out.set(last, out.get(last) + ", " + part);
                else out.add(part);
            }
            return "<html>" + String.join(",<br>", out) + "</html>";
        }

        /** The row font at {@code pt}: bold for the player's own row, struck through for a removed player, underlined for
         *  a stream link; each derived once. */
        private Font font(int pt, boolean bold, boolean struck, boolean link)
        {
            return fonts.computeIfAbsent(pt * 8 + (bold ? 4 : 0) + (struck ? 2 : 0) + (link ? 1 : 0), k ->
            {
                derived++;
                Map<TextAttribute, Object> a = new HashMap<>();
                if (struck) a.put(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON);
                if (link) a.put(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON);
                return RowTextFit.baseFont().deriveFont(bold ? BOLD : PLAIN, (float) pt).deriveFont(a);
            });
        }

        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return 64; }
    }

    // ---------------------------------------------------------------- actions
    /** A card's Register: remembered until the server answers, for a refusal that names it. */
    void register(Tourney t)
    {
        pendingReg = t.tournamentId;
        service.register(t.tournamentId, regionSupplier.get());
    }

    // ---------------------------------------------------------------- rules
    /** A card's Rules button: the in-panel page when the entry carries a
     *  rules block, else the event's {@code rules_url} in the browser (no
     *  block, or a junk one — {@code TourneyRules.fromJson} already read
     *  that as absent). */
    void openRules(Tourney t)
    {
        if (t == null) return;
        String url = t.rulesUrl == null ? "" : t.rulesUrl;
        if (t.rules == null)
        {
            if (!url.isEmpty()) linkOpener.accept(url);
            return;
        }
        if (rulesDialog != null) cardHost.remove(rulesDialog);
        if (!CARD_RULES.equals(currentCard)) rulesBack = currentCard;
        rulesDialog = rulesPage(t.name, t.rules, this::closeRules, () -> { if (!url.isEmpty()) linkOpener.accept(url); });
        cardHost.add(rulesDialog, CARD_RULES);
        showCard(CARD_RULES);
        revalidate();
        repaint();
    }

    /** The active footer's Rules: the active event's listed entry, so it
     *  gets the same page as its card. */
    private void openRulesForActive()
    {
        openRules(summaryFor(activeId));
    }

    /** The footer's Rules works once the running event's entry is known. */
    private void refreshRules()
    {
        rulesBtn.setEnabled(summaryFor(activeId) != null);
    }

    private void closeRules()
    {
        showCard(CARD_ACTIVE.equals(rulesBack) && activeId != null ? CARD_ACTIVE : CARD_LIST);
        revalidate();
        repaint();
    }

    /** Removes the Rules page whenever another page shows, so the hidden page never sizes the tab. */
    private void dropRules()
    {
        if (rulesDialog == null) return;
        cardHost.remove(rulesDialog);
        rulesDialog = null;
    }

    /** The listed entry (else the registration row) for an id; {@code null} when unknown. */
    private Tourney summaryFor(String tournamentId)
    {
        if (tournamentId == null) return null;
        for (var t : events) if (tournamentId.equals(t.tournamentId)) return t;
        for (var t : myRegs) if (tournamentId.equals(t.tournamentId)) return t;
        return null;
    }

    /** Watches the running event, or the Swiss event a card's Standings opened; a Team From Scratch view reads its
     *  board file. */
    private void resubscribe()
    {
        poll();
        String id = activeId != null ? activeId : view == null || view.isTfs() ? null : view.tournamentId;
        if (!showing || id == null || id.equals(subscribedId)) return;
        unsubscribe();
        subscribedId = id;
        service.subscribe(id);
    }

    private void unsubscribe()
    {
        if (subscribedId == null) return;
        String id = subscribedId;
        subscribedId = null;
        service.unsubscribe(id);
    }

    private void onTick()
    {
        poll();
        if (dropAt > 0 && nowMs.getAsLong() >= dropAt) changed();
        if (CARD_LIST.equals(currentCard))
        {
            for (var c : listBody.getComponents()) if (c instanceof TournamentInfoCard) ((TournamentInfoCard) c).tick();
        }
        if ((activeId != null || view != null) && CARD_ACTIVE.equals(currentCard))
        {
            if (activeId != null && gameLoggedIn.getAsBoolean() && !service.isConnected())
            {
                dropped();
                return;
            }
            renderEta();
            renderStatus();
            if (roundEndBox.isVisible() && nowMs.getAsLong() > respondByMs - 1000) roundEndBox.setVisible(false);
            if (offMatchWorld() != away) showCard(CARD_ACTIVE);
        }
        signalCombat();
    }

    private void signalCombat()
    {
        if (activeId == null || series == null || !series.isOpen()) return;
        if (!inCombatProvider.getAsBoolean()) return;
        long now = nowMs.getAsLong();
        if (now >= combatSentMs && now - combatSentMs < 30_000L) return;
        combatSentMs = now;
        service.inCombat(activeId, series.seriesId);
    }

    /** The live view gives way to "Connecting…" with no banner, event or list until the status answer rebuilds it. */
    private void dropped()
    {
        bannerShown = false;
        events = myRegs = tfsEvents = emptyList();
        clearActive();
        sync();
    }

    /** The Team From Scratch event whose board file is read: one waiting to open with its team frame held, else the
     *  open view's; {@code null} for none. */
    private String boardId()
    {
        if (pendingView != null && service.tfs.team(pendingView) != null) return pendingView;
        return view != null && view.isTfs() ? view.tournamentId : null;
    }

    /** While the tab shows, {@link #boardId()}'s board file: one read at a time, at once for a newly opened view, else
     *  a poll gap after the last answer (at once on a clock gone back). */
    private void poll()
    {
        String id = boardId();
        if (!showing || id == null || fetching) return;
        long t = nowMs.getAsLong();
        if (!id.equals(polled))
        {
            polled = id;
            etag = null;
        }
        else if (t >= fetchedAt && t - fetchedAt < pollMs) return;
        fetching = true;
        service.board(id, etag).whenComplete((f, e) -> SwingUtilities.invokeLater(() -> fetched(id, f)));
    }

    /** A read's answer: a file of the event read opens its view when it waits to open, sets the ETag and the poll gap
     *  ({@code poll_s}, 5 to 120 s, 15 without a number) and is drawn; no file keeps the board. */
    private void fetched(String id, PvpApi.Feed f)
    {
        if (f != null && id.equals(optString(f.json, "tournament_id")))
        {
            if (id.equals(pendingView))
            {
                pendingView = null;
                openView(Tourney.fromJson(f.json));
            }
            polled = id;
            etag = f.etag;
            pollMs = 1000L * max(5, min(120, optLong(f.json, "poll_s", 15)));
            onStandings(TourneyBoard.fromJson(f.json));
        }
        fetchedAt = nowMs.getAsLong();
        fetching = false;
    }

    /** Test hook: one ticker beat without waiting for the Swing timer. */
    void tickForTest()
    {
        onTick();
    }

    // ---------------------------------------------------------------- listener (EDT)
    public void onTournamentList(List<Tourney> tournaments)
    {
        events = tournaments;
        renderList();
        refreshRules();
    }

    public void onTfsList(List<Tourney> tfs)
    {
        tfsEvents = tfs;
        renderList();
        openPending();
        pendingView = null;
    }

    public void onRegistered(Tourney tournament, String regStatus)
    {
        pendingReg = null;
        gamesRefused.remove(tournament.tournamentId);
        showBanner(regBanner(tournament));
        service.list();
        service.status();
    }

    /** The late-join banner: %2$d the round (%1$s, the event, is not in the words). */
    static final String LATE_BANNER = "You joined late. You play from round %2$d on 0 points and cannot win a prize.";

    /** A late join's or a re-entry's words with its round; else "Registered for X. Meet on W578 at PvP Arena entrance
     *  when round 1 opens." — the meeting line when the push carries one, else the sentence about the round's own
     *  message. */
    static String regBanner(Tourney t)
    {
        if (t.joinRound > 0 && "late".equals(t.myJoin)) return String.format(Locale.ROOT, LATE_BANNER, escape(t.name), t.joinRound);
        if (t.joinRound > 0 && "reenter".equals(t.myJoin)) return "You re-enter in round " + t.joinRound + " with your points. You cannot win a prize.";
        String head = "Registered for " + escape(t.name) + ". ";
        if (t.meetingWorld != null) return head + "Meet on " + escape(t.meetingWorld) + (t.meetingPlace == null ? "" : " at " + escape(t.meetingPlace)) + " when round 1 opens.";
        return head + "Your opponent, world and meeting place arrive here when each round opens.";
    }

    public void onWithdrawn(String tournamentId)
    {
        showBanner("You withdrew from the event.");
        if (tournamentId.equals(activeId)) clearActive();
        service.list();
        service.status();
    }

    public void onTournamentState(List<Tourney> registrations, LiveTourney state)
    {
        myRegs = registrations;
        if (state == null || !state.isRunning())
        {
            if (activeId != null) clearActive();
            renderList();
            return;
        }
        activeId = state.tournamentId;
        activeName = state.name;
        round = state.round;
        rounds = state.rounds;
        myRank = state.myRank;
        series = state.series != null && state.series.isOpen() ? state.series : null;
        if (series != null) waitNext = false;
        bye = state.bye;
        noShowWin = false;
        breakUntilS = state.breakUntil;
        if (state.gearDeadline > 0) gearUntilS = state.gearDeadline;
        roundEndMs = state.etaS >= 0 ? nowMs.getAsLong() + state.etaS * 1000L : 0L;
        renderActive();
        renderBoard(state.tournamentId, state.status, state.round, state.standings, false);
        resubscribe();
        renderList();
    }

    public void onStandings(TourneyBoard standings)
    {
        boolean watched = view != null && standings.tournamentId.equals(view.tournamentId);
        if (!watched && !standings.tournamentId.equals(activeId)) return;
        if (standings.round > 0 && standings.round != round)
        {
            round = standings.round;
            rounds = standings.rounds;
        }
        breakUntilS = standings.breakUntil;
        if (standings.gearDeadline > 0) gearUntilS = standings.gearDeadline;
        roundEndMs = standings.etaS >= 0 ? nowMs.getAsLong() + standings.etaS * 1000L : 0L;
        extendCount = max(0, standings.extended);
        setWrapped(activeHeader, header());
        renderBoardTitle();
        renderEta();
        renderBoard(standings.tournamentId, standings.status, standings.round, standings.rows, true);
        if (standings.isFinished() || "cancelled".equals(standings.status))
        {
            // the dedicated finished / cancelled pushes drive the exit; the standings just stop moving
            setWrapped(activeEta, standings.isFinished() ? "Final standings" : "Cancelled");
            if (watched) view = null;
        }
    }

    public void onMatchAssigned(MatchSeries s)
    {
        boolean same = s.tournamentId.equals(activeId);
        if (activeId == null)
        {
            activeName = s.tournamentId;
            rounds = 0;
        }
        if (!same) myRank = -1;
        if (!same || s.round > 0) round = s.round;
        activeId = s.tournamentId;
        series = s;
        bye = false;
        waitNext = false;
        breakUntilS = 0L;
        gearUntilS = 0L;
        roundEndMs = s.deadlineAt > 0 ? s.deadlineAt * 1000L : 0L;
        extendCount = 0;
        roundEndBox.setVisible(false);
        showBanner("Round " + s.round + ": you face " + escape(s.opponentName) + " on " + s.worldLabel() + " at " + escape(s.meetingPlace == null ? "the arranged spot" : s.meetingPlace));
        renderActive();
        resubscribe();
        service.status();
    }

    /** The match is over: the card, the world and place lines and the status line go until the next round opens. */
    public void onOpponentHighlightClear(String tournamentId, String seriesId)
    {
        if (series == null || !tournamentId.equals(activeId)) return;
        if (seriesId != null && !seriesId.isEmpty() && !seriesId.equals(series.seriesId)) return;
        series = null;
        waitNext = true;
        renderActive();
    }

    public void onBye(String tournamentId, int round, boolean noShow)
    {
        if (!tournamentId.equals(activeId)) return;
        series = null;
        bye = true;
        noShowWin = noShow;
        waitNext = false;
        extendCount = 0;
        // a bye is a point, never a rated game
        showBanner("Round " + round + ": " + (noShow ? "your opponent did not show up. You win" : "you have a bye — it counts as a win")
            + " (no rating change).");
        renderActive();
    }

    public void onNoShowRecorded(String tournamentId, String seriesId, long effectiveAtS)
    {
        if (!current(tournamentId, seriesId)) return;
        noShowSid = seriesId;
        noShowAt = effectiveAtS;
        syncNoShow();
    }

    public void onNoShowReported(String tournamentId, String seriesId, long effectiveAtS)
    {
        if (!current(tournamentId, seriesId)) return;
        hereSent &= seriesId.equals(hereSid);
        hereSid = seriesId;
        hereAt = effectiveAtS;
        syncNoShow();
    }

    public void onHereRecorded(String tournamentId, String seriesId)
    {
        if (!current(tournamentId, seriesId)) return;
        hereSent = true;
        syncNoShow();
    }

    public void onOpponentHere(String tournamentId, String seriesId)
    {
        if (!current(tournamentId, seriesId)) return;
        noShowSid = oppHereSid = seriesId;
        syncNoShow();
    }

    /** The push is about the open match. */
    private boolean current(String tournamentId, String seriesId)
    {
        return series != null && tournamentId.equals(activeId) && seriesId.equals(series.seriesId);
    }

    /** {@code "You are back in <event> from round N."}; the list and the player's status then bring the event back. */
    public void onReentered(String tournamentId, int round)
    {
        Tourney t = summaryFor(tournamentId);
        showBanner("You are back in " + (t == null ? "the event" : escape(t.name)) + (round > 0 ? " from round " + round : "") + ".");
        service.list();
        service.status();
    }

    /** {@code "Your round N result was changed: <A> won."}, {@code "...: draw."} or {@code "...: no result."}. */
    public void onResultChanged(String tournamentId, int round, String result, String winnerName)
    {
        String w = winnerName.trim();
        showBanner("Your round " + round + " result was changed: "
            + ("draw".equals(result) ? "draw" : "none".equals(result) ? "no result" : (w.isEmpty() ? "?" : escape(w)) + " won") + ".");
    }

    /** Keeps the running event's kit window. */
    public void onGearCheck(String tournamentId, int round, long untilEpochS)
    {
        if (!tournamentId.equals(activeId)) return;
        gearUntilS = untilEpochS;
        renderEta();
    }

    public void onRoundEndCheck(String tournamentId, int round, String opponentName, long respondByS, String message)
    {
        if (!tournamentId.equals(activeId)) return;
        respondByMs = respondByS > 0 ? respondByS * 1000L : nowMs.getAsLong() + 30_000L;
        String sentence = message == null || message.trim().isEmpty() ? "Submit within 30 seconds or you may be removed." : message.trim();
        wrap(roundEndBox, endTitle(round, opponentName), sentence);
        roundEndBox.setVisible(true);
        showCard(CARD_ACTIVE);
        revalidate();
        repaint();
    }

    static String endTitle(int round, String opponentName)
    {
        String opponent = opponentName.trim().isEmpty() ? "your opponent" : opponentName;
        return "Round " + round + " has ended — your match vs " + opponent + " has no result yet";
    }

    public void onRemoved(String tournamentId, String status, String reason, int round)
    {
        String what;
        switch (status)
        {
            case "dq": what = "You were disqualified"; break;
            case "kicked": what = "You were removed by the organizer"; break;
            case "dnf": what = "You were marked DNF"; break;
            case "withdrawn": what = "You withdrew"; break;
            case "dropped_unpaid": what = "You were dropped from the event (buy-in not paid)"; break;
            case "dropped_gear": what = null; break;
            default: what = "You were removed";
        }
        if (what == null)
            showBanner("You were removed — your kit didn't match the required set when " + (round > 0 ? "round " + round : "the round") + " started.");
        else
            showBanner(what + (round > 0 ? " in round " + round : "") + (reason.isEmpty() ? "." : " — " + escape(reason) + "."));
        if (mine(tournamentId)) clearActive();
        service.list();
    }

    public void onCancelled(String tournamentId, String reason)
    {
        showBanner("Event cancelled" + (reason.isEmpty() ? "." : ": " + escape(reason)));
        if (mine(tournamentId)) clearActive();
        service.list();
    }

    /** The finish: the banner, and the final standings stay on screen until Back. */
    public void onFinished(String tournamentId, JsonObject winners, List<StandingsRow> standings)
    {
        showBanner("Event finished" + winnersText(winners) + placeText(standings, selfNameSupplier.get()));
        if (mine(tournamentId))
        {
            fullId = tournamentId.isEmpty() ? activeId : tournamentId;
            showFinal(standings);
        }
        service.list();
    }

    private void showFinal(List<StandingsRow> standings)
    {
        String name = activeId == null ? null : activeName;
        boardView(standings, false);
        setWrapped(activeHeader, name == null ? " " : name);
        setWrapped(activeEta, "Final standings");
    }

    /** The running event's card with its header, clock line and board only, and Back: the final and a watched event's
     *  standings. */
    private void boardView(List<StandingsRow> rows, boolean live)
    {
        reset(false);
        renderBoardTitle();
        activeMatch.setVisible(false);
        activeWhere.setVisible(false);
        activeStatus.setVisible(false);
        renderBoard(boardPanel, "standings-", rows, live, HEADER_PT);
        showCard(CARD_ACTIVE);
    }

    /** The winners clause of the finished banner — the placed winners and
     *  the random draw, mirroring the finished message's
     *  "Winners: … · Random draw: …". With an {@code amount_gp} on any winner
     *  the placed ones are numbered and each name carries its amount
     *  ("1. psyop9 - 25M gp"). {@code "."} when nobody is named. */
    static String winnersText(JsonObject winners)
    {
        List<JsonObject> top = named(winners, "top"), drawn = named(winners, "random");
        if (top.isEmpty()) return ".";
        boolean paid = false;
        for (var w : top) paid |= optWhole(w, "amount_gp") > 0;
        for (var w : drawn) paid |= optWhole(w, "amount_gp") > 0;
        List<String> placed = new ArrayList<>(), random = new ArrayList<>();
        for (var w : top) placed.add((paid ? placed.size() + 1 + ". " : "") + winner(w));
        for (var w : drawn) random.add(winner(w));
        return " — winners: " + String.join(", ", placed) + (random.isEmpty() ? "" : " · random draw: " + String.join(", ", random)) + ".";
    }

    /** The entries of a winners array with a {@code display_name}; non-objects and nameless entries are skipped. */
    private static List<JsonObject> named(JsonObject winners, String key)
    {
        List<JsonObject> out = new ArrayList<>();
        for (var e : optArray(winners, key)) if (e.isJsonObject() && e.getAsJsonObject().get("display_name") instanceof JsonPrimitive) out.add(e.getAsJsonObject());
        return out;
    }

    /** "psyop9 - 25M gp", or the name alone without a usable {@code amount_gp}. */
    private static String winner(JsonObject w)
    {
        long amount = optWhole(w, "amount_gp");
        return optString(w, "display_name") + (amount > 0 ? " - " + gp(amount) + " gp" : "");
    }

    static String placeText(List<StandingsRow> standings, String selfName)
    {
        String selfKey = canonicalKey(selfName);
        for (var r : standings)
        {
            if (r.rank <= 0) continue;
            if (selfKey.equals(canonicalKey(r.displayName)))
                return " You finished #" + r.rank + " with " + pointsText(r.points) + " point" + (r.points == 1.0 ? "" : "s") + ".";
        }
        return "";
    }

    public void onTournamentError(String code, String message, String cmd)
    {
        if ("tournament/gear_status".equals(cmd)) return;
        String pressed = null;
        if ("tournament/register".equals(cmd))
        {
            pressed = pendingReg;
            pendingReg = null;
        }
        if ("TOURNAMENT_MIN_GAMES".equals(code))
        {
            if (pressed != null)
            {
                gamesRefused.add(pressed);
                renderList();
            }
            return;
        }
        if ("EVENT_BANNED".equals(code))
        {
            banned = true;
            wrap(bannedText, message);
            showCard(currentCard);
            return;
        }
        showBanner(friendlyError(code, message));
    }

    /** The banner for an {@code error/tournament}: the server's own sentence for a state refusal and an update
     *  request. */
    static String friendlyError(String code, String message)
    {
        switch (code)
        {
            case "TOURNAMENT_FULL": return "Event full.";
            case "TOURNAMENT_REGISTRATION_CLOSED": return "Registration closed.";
            case "TOURNAMENT_PEAK_OUT_OF_RANGE": return "Your rank is outside this event's range.";
            case "TOURNAMENT_ALREADY_REGISTERED": return "You are already registered.";
            case "TOURNAMENT_NOT_REGISTERED": return "You are not registered.";
            case "TOURNAMENT_NOT_FOUND": return "Event not found.";
            case "TOURNAMENT_STATE":
            case "TOURNAMENT_PLUGIN_UPDATE_REQUIRED": return escape(message);
            default: return "Events: " + (message.isEmpty() ? code : escape(message));
        }
    }

    /** No running event, an id-less push, or this event's push. */
    private boolean mine(String tournamentId)
    {
        return activeId == null || tournamentId.isEmpty() || tournamentId.equals(activeId);
    }

    private void clearActive()
    {
        reset(true);
        boardPanel.removeAll();
        boardPanel.rows.clear();
        showCard(CARD_LIST);
        renderList();
    }

    /** Leaves the running event; {@code live} = the next view is a live one (Rules and Withdraw), else the final
     *  standings (Back). */
    private void reset(boolean live)
    {
        unsubscribe();
        activeId = null;
        view = null;
        myRank = -1;
        series = null;
        bye = false;
        waitNext = false;
        breakUntilS = 0L;
        gearUntilS = 0L;
        roundEndMs = 0L;
        extendCount = 0;
        roundEndBox.setVisible(false);
        dropCard();
        syncNoShow();
        buttons(live);
    }

    private void buttons(boolean live)
    {
        activePair.setVisible(live);
        withdrawBtn.setVisible(live);
        backBtn.setVisible(!live);
        fullBtn.setVisible(!live);
    }
}
