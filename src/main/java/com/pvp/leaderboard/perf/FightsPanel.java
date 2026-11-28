package com.pvp.leaderboard.perf;

import com.google.gson.JsonObject;
import com.pvp.leaderboard.config.*;
import com.pvp.leaderboard.game.*;
import com.pvp.leaderboard.ui.*;
import com.pvp.leaderboard.util.*;
import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.swing.*;
import javax.swing.Timer;
import net.runelite.client.config.*;

/** The Performance tab: every stored fight, merged and filtered in memory, as cards 50 at a time (Individual fights)
 *  or as the Overall stats box; and the sync. A new fight adds one card; a filter change rebuilds once, after a short
 *  wait. The filter controls show and hide behind one button and apply either way; that choice is kept in RuneLite's
 *  settings. No Kill Fights and Custom View sit under them, always shown; turning Custom View on opens its editor in
 *  the view's place. On a screen of another scale the whole tab is laid out again. */
public class FightsPanel extends JPanel
{
    static final String INDIVIDUAL = "individual fights", EST = "100% est.", MMR = "MMR Change";
    static final int PAGE = 50;
    private static final String SYNCED = "  Synced";
    /** The settings key holding whether the filter controls are shown; absent means hidden. */
    private static final String GROUP = FightMonitor.CONFIG_GROUP, FILTERS = "perfFilters";
    // SYNC: private static final String CAPTION = "Allowed once per day, don't click unless there are missing matches locally";
    static final String[] LABELS = {"Off-pray", "Expected damage", "Damage", "Magic luck", "Offensive prayer",
        "HP healed", "Hits on robes", "KO chances", "Ghost barrages", "Special Attacks"};
    static final String[] SHORT = {"OP", "eD", "D", "M", "P", "HP", "rH", "KO", "GB", "SA"};
    /** Each row's description on hover, the ten rows in order, then MMR Change. */
    static final String[] TIPS = {
        "Off-pray: attacks made while the defender was not praying against that attack's style. Shown as off-prayer attacks / all attacks (%).",
        "Expected damage: the average damage the attacks should have dealt, from each one's accuracy and max hit with both players' gear and prayers (the opponent's levels and prayers are assumed). In brackets: your ghost barrages' part, then the difference from the other side.",
        "Damage: the damage dealt. Yours: your own hits on the opponent, with their poison, venom and burn. The opponent's: every hit on you in this fight. In brackets: the difference from the other side.",
        "Magic luck: magic attacks that did not splash / all magic attacks. The % compares those hits with the number expected from each cast's accuracy: over 100% is lucky, under 100% unlucky.",
        "Offensive prayer: your attacks made with that style's offensive prayer on (Piety, Ultimate Strength or Zeal; Rigour, Deadeye or Eagle Eye; Augury, Mystic Vigour or Mystic Might) / all your attacks. The opponent's prayers cannot be seen, so theirs shows 100% est.",
        "HP healed: every rise in your hitpoints during the fight, from food, potions, spells or anything else. Only yours can be seen.",
        "Hits on robes: melee and ranged attacks taken while wearing a body or legs with no ranged defence / all melee and ranged attacks taken. Lower is better.",
        "KO chances: attacks that could have ended the fight, then the chance the target should have died from them: each one's chance to land and roll at least the hitpoints left, combined.",
        "Ghost barrages: your barrages that gave magic experience without the spell's animation showing, with their expected damage in brackets. Only yours can be seen.",
        "Special Attacks: special attacks made while the defender was not praying against them / all special attacks. In brackets: the expected damage lost to prayer, then the melee and ranged specials on a defender in robes / all specials (some weapons count robes the other way).",
        "MMR Change: your rating change from this fight, once the leaderboard has recorded it."};
    /** Whether the player is in combat with a player: no row description shows then. */
    private static volatile BooleanSupplier combat = () -> false;
    /** Per row: 1 when the higher value is better, -1 when the lower is, 0 when the row is not compared by one number
     *  (Off-pray and Special Attacks have their own rules, {@link #offPray} and {@link #specialsTones}). */
    private static final int[] BETTER = {0, 1, 1, 1, 0, 0, -1, 1, 0, 0};
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.ROOT);
    /** The width a card's lines fit in: the side panel's 225 px less its padding and the card's. */
    static final int WIDTH = 190;
    /** The least space between a value and its row's label. */
    private static final int GAP = 3;
    /** The side panel's width with its scrollbar, where a filter's label and control share a row only if both fit. */
    private static final int PANEL = 205;

    private final FightStore store;
    private final ConfigManager config;
    // SYNC: private final Grab grab;
    private final JPanel bar, view = new JPanel(new BorderLayout()), cards = Ui.column(), list = Ui.column(), box = Ui.column(),
        filters = Ui.column();
    private final JButton more = new JButton("Show 50 more"), toggle = new JButton("Show filters");
    // SYNC: private final JButton grabButton = new JButton("Sync from PvP Leaderboard");
    // SYNC: private final JLabel caption = text("", Font.PLAIN, Ui.MUTED), grabLine = text("", Font.PLAIN, null);
    private final JComboBox<String> names = new JComboBox<>(), styles = new JComboBox<>(), rank = new JComboBox<>(),
        recent = new JComboBox<>(FightFilter.RECENT), show = new JComboBox<>(FightFilter.SHOW);
    private final JCheckBox partials = new JCheckBox("No Kill Fights", true), custom = new JCheckBox("Custom View");
    /** The player search: its commands ({@link FightQuery}) and the name its other words make; empty at every start. */
    private final JTextField search = new JTextField();
    /** The settings keys holding whether Custom View is on and Overall stats' period. */
    private static final String CUSTOM = "perfCustomView", PERIOD = "perfPeriod";
    /** Overall stats' periods, each rolling back from now (All Time: none). */
    static final String[] PERIODS = {"Today", "Week", "Month", "Year", "All Time"};
    private static final long[] PERIOD_SECONDS = {86_400L, 7 * 86_400L, 30 * 86_400L, 365 * 86_400L, 0};
    private final JPanel periods = new JPanel(new GridBagLayout()), overall = Ui.column();
    /** The period Overall stats counts, in seconds back from now (0: all time). */
    private long period;
    private final FightFilter filter = new FightFilter();
    Timer debounce;
    private List<FightLog.Fight> merged = new ArrayList<>(), shown = new ArrayList<>();
    private OverallStats totals = new OverallStats();
    /** Each shown fight as the totals counted it: its result, change and both sides' values at the time. */
    private final Map<FightLog.Fight, FightLog.Fight> counted = new IdentityHashMap<>();
    /** The Played as names, by canonical name, A-Z. */
    private final TreeMap<String, String> known = new TreeMap<>();
    private boolean quiet, boxShown, boxStale;
    private int built, limit = PAGE;

    // SYNC: public FightsPanel(FightStore store, Grab grab, ConfigManager config)
    public FightsPanel(FightStore store, ConfigManager config)
    {
        super(new BorderLayout(0, 6));
        this.store = store;
        this.config = config;
        // SYNC: this.grab = grab;
        bar = Ui.bucketBar("perf-views", "perf-view", 1, 2, new String[]{"Individual fights", "Overall stats"}, this::show);
        JPanel top = Ui.column();
        top.add(Ui.left(bar));
        toggle.setName("perf-filters");
        toggle.setFont(Ui.smallFont());
        toggle.setMargin(new Insets(2, 2, 2, 2));
        toggle.setFocusPainted(false);
        toggle.addActionListener(e -> toggled());
        top.add(Ui.left(Ui.pin(toggle)));
        // SYNC: grabButton.setName("perf-grab");
        // SYNC: grabButton.setMargin(new Insets(2, 2, 2, 2));
        // SYNC: grabButton.addActionListener(e -> grab.click());
        // SYNC: caption.setName("perf-grab-caption");
        // SYNC: Ui.wrap(caption, CAPTION);
        // SYNC: grabLine.setName("perf-grab-line");
        // SYNC: top.add(Ui.left(Ui.pin(grabButton)));
        // SYNC: top.add(Ui.left(caption));
        // SYNC: top.add(Ui.left(grabLine));
        names.setName("perf-as");
        styles.setName("perf-style");
        styles.addItem("All styles");
        for (StreakBucket b : StreakBucket.values()) styles.addItem(b.label);
        rank.setName("perf-rank");
        rank.addItem("Any");
        for (int i = 0; i < 7; i++) rank.addItem(FightFilter.TIERS[i]);
        show.setName("perf-show");
        partials.setName("perf-partials");
        partials.setForeground(Color.WHITE);
        custom.setName("perf-custom");
        custom.setForeground(Color.WHITE);
        for (JCheckBox box : new JCheckBox[]{partials, custom})
        {
            box.setFont(Ui.smallFont());
            box.setIconTextGap(1);
            box.setMargin(new Insets(2, 0, 2, 0));
        }
        custom.setToolTipText("Choose the rows to show. Also in config settings under Performance custom view.");
        custom.addItemListener(e ->
        {
            if (quiet) return;
            if (custom.isSelected()) edit();
            else if (editor != null) close();
            else
            {
                PerfLook.custom = false;
                config.setConfiguration(GROUP, CUSTOM, "false");
                redraw();
            }
        });
        recent.setName("perf-recent");
        recent.setEditable(true);
        for (ItemSelectable c : new ItemSelectable[]{names, styles, rank, show, partials}) c.addItemListener(e -> filtered());
        recent.addActionListener(e -> recent());
        filters.add(field("Played as", names));
        filters.add(field("Style", styles));
        filters.add(field("Minimum opponent rank", rank));
        filters.add(field("Show", show));
        filters.add(field("Most recent fights", recent));
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        checks.setOpaque(false);
        checks.add(partials);
        checks.add(Box.createHorizontalStrut(2));
        checks.add(custom);
        top.add(Ui.left(filters));
        top.add(Ui.left(Ui.pin(checks)));
        search.setName("perf-search");
        search.setFont(Ui.smallFont());
        search.putClientProperty("JTextField.placeholderText", "Search players");
        search.setToolTipText("<html>Click a fight to show only that player; click again to show all<br>Click FAQ to see all search"
            + " commands you can use</html>");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener()
        {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e)
            {
                filtered();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e)
            {
                filtered();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e)
            {
                filtered();
            }
        });
        top.add(Box.createVerticalStrut(4));
        top.add(Ui.left(Ui.pin(search)));
        filters("true".equals(config.getConfiguration(GROUP, FILTERS)));
        add(top, BorderLayout.NORTH);
        add(view, BorderLayout.CENTER);
        list.setName("perf-fights");
        box.setName("perf-overall");
        Ui.cardStyle(box);
        more.setName("perf-more");
        more.addActionListener(e -> page(limit += PAGE));
        cards.add(Ui.left(list));
        cards.add(Ui.left(more));
        box.setBackground(PerfLook.CARD);
        box.setBorder(outlined());
        for (int i = 0; i < PERIODS.length; i++)
        {
            String label = PERIODS[i];
            JButton b = new JButton(label);
            b.setName("perf-period");
            b.setFont(Ui.smallFont());
            b.setMargin(new Insets(2, 0, 2, 0));
            b.setFocusPainted(false);
            b.addActionListener(e -> period(label, true));
            GridBagConstraints at = new GridBagConstraints();
            at.gridx = i;
            at.weightx = 1;
            at.fill = GridBagConstraints.HORIZONTAL;
            at.insets = new Insets(0, i == 0 ? 0 : 2, 0, 0);
            periods.add(b, at);
        }
        periods.setOpaque(false);
        overall.setOpaque(false);
        overall.add(Ui.left(Ui.pin(periods)));
        overall.add(Box.createVerticalStrut(4));
        overall.add(Ui.left(box));
        readSettings();
        String chosen = config.getConfiguration(GROUP, PERIOD);
        period(chosen == null ? PERIODS[4] : chosen, false);
        store.setListener(f -> SwingUtilities.invokeLater(() -> changed(f)));
        addPropertyChangeListener("graphicsConfiguration", e -> SwingUtilities.invokeLater(this::relayout));
        // SYNC: grab.setListener(() -> SwingUtilities.invokeLater(this::grabLine));
        // SYNC: addHierarchyListener(e -> {
            // SYNC: if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) grab.opened();
        // SYNC: });
        show(INDIVIDUAL);
        refresh();
    }

    /** Every container in the tab laid out again, at the text widths of the screen it is on now. */
    private void relayout()
    {
        invalidateAll(this);
        revalidate();
        repaint();
    }

    private static void invalidateAll(Container c)
    {
        c.invalidate();
        for (Component k : c.getComponents()) if (k instanceof Container) invalidateAll((Container) k);
    }

    /** Custom View's editor, shown in the view's place; null while closed. */
    private CustomViewEditor editor;
    /** The editor with the Row names choice above it, and the choice. */
    private JComponent editing;
    private JComboBox<PvPLeaderboardConfig.RowNames> rowNames;

    /** The editor in the view's place, its rows ticked as the saved view: the newest fight's card, else a fixed
     *  sample's, every row shown (a dash for a style not known), with Overall stats' wins, losses and ties for it. */
    private void edit()
    {
        FightLog.Fight f = merged.isEmpty() ? FightStore.parse(CustomViewEditor.SAMPLE) : merged.get(0);
        StreakBucket b = StreakBucket.forKey(f.style);
        OverallStats o = new OverallStats();
        o.add(f, 1);
        JComponent c = card(f.result, when(f.endSec) + (f.marks.contains("s") ? SYNCED : ""), f.world > 0 ? "W" + f.world
            : null, b == null ? "-" : b.label, or(f.self), or(f.rank), f.opponent, or(f.oppRank), f.mine, f.theirs,
            mmr(f.change));
        editor = new CustomViewEditor((JComponent) c.getComponent(0), lined(vs(text("Wins: " + count(o.wins), Font.PLAIN,
            Color.WHITE), text("Losses: " + count(o.losses), Font.PLAIN, Color.WHITE), text("Ties: " + count(o.ties),
            Font.PLAIN, Color.WHITE))), PerfLook.rows, this::confirm, () -> custom.setSelected(false));
        rowNames = new JComboBox<>(PvPLeaderboardConfig.RowNames.values());
        rowNames.setName("perf-row-names");
        rowNames.setSelectedItem(shownNames());
        editing = Ui.column();
        editing.add(field("Row names", rowNames));
        editing.add(editor);
        show(boxShown ? "overall stats" : INDIVIDUAL);
    }

    /** The editor's ticks kept where the config page reads them (each one that changed), Custom View on, and the view
     *  again with those rows. */
    private void confirm(boolean[] ticks)
    {
        for (int r = 0; r < ticks.length; r++)
        {
            if (ticks[r] != PerfLook.rows[r]) config.setConfiguration(GROUP, PerfLook.ROW_KEYS[r], String.valueOf(ticks[r]));
        }
        PerfLook.rows = ticks;
        PvPLeaderboardConfig.RowNames n = (PvPLeaderboardConfig.RowNames) rowNames.getSelectedItem();
        if (n != shownNames()) config.setConfiguration(GROUP, "perfRowNames", n.name());
        PerfLook.shortNames = n == PvPLeaderboardConfig.RowNames.OFF;
        PerfLook.noNames = n == PvPLeaderboardConfig.RowNames.NONE;
        PerfLook.custom = true;
        config.setConfiguration(GROUP, CUSTOM, "true");
        close();
        redraw();
    }

    /** The side panel's Row names as the cards show them now. */
    private static PvPLeaderboardConfig.RowNames shownNames()
    {
        return PerfLook.noNames ? PvPLeaderboardConfig.RowNames.NONE
            : PerfLook.shortNames ? PvPLeaderboardConfig.RowNames.OFF : PvPLeaderboardConfig.RowNames.DYNAMIC;
    }

    /** The editor gone, the view chosen back in its place. */
    private void close()
    {
        editor = null;
        show(boxShown ? "overall stats" : INDIVIDUAL);
    }

    /** The button: the filter controls the other way, the choice kept in RuneLite's settings. */
    private void toggled()
    {
        boolean shown = !filters.isVisible();
        config.setConfiguration(GROUP, FILTERS, String.valueOf(shown));
        filters(shown);
    }

    /** The filter controls shown or hidden, the button reading the other way; the filters apply either way. */
    private void filters(boolean shown)
    {
        filters.setVisible(shown);
        toggle.setText(shown ? "Hide filters" : "Show filters");
        revalidate();
        repaint();
    }

    /** A filter's label and its control: on one row when both fit at their preferred widths, the control taking the
     *  rest; else the label on its own line above the control. */
    private static JComponent field(String label, JComponent control)
    {
        JPanel p = new JPanel(new Field())
        {
            @Override
            public Dimension getMaximumSize()
            {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        p.add(text(label, Font.PLAIN, null));
        p.add(control);
        return Ui.left(p);
    }

    /** Everything again from the store. */
    public void refresh()
    {
        merged = FightMerge.merge(store.local(), store.grabbed());
        names();
        apply();
        // SYNC: grabLine();
    }

    /** A store change: a new fight adds one card and its name if new; a fight's own change counts, draws, adds or
     *  removes that fight alone; anything else rebuilds. */
    private void changed(FightLog.Fight f)
    {
        int at = f == null ? -1 : index(merged, f);
        if (f == null || at < 0 && store.grabbed().stream().anyMatch(g -> FightMerge.same(f, g)))
        {
            refresh();
            return;
        }
        if (at >= 0)
        {
            updated(f);
            return;
        }
        merged.add(0, f);
        name(f);
        if (!filter.keeps(f)) return;
        if (shown.isEmpty()) list.removeAll();
        shown.add(0, f);
        count(f);
        list.add(cardFor(f), 0);
        built++;
        if (filter.recent > 0 && shown.size() > filter.recent) uncount(shown.remove(shown.size() - 1));
        while (built > Math.min(limit, shown.size())) list.remove(--built);
        more.setVisible(shown.size() > built);
        box();
        list.revalidate();
        list.repaint();
    }

    /** A stored fight changed: shown and still kept, counted again and its card redrawn; no longer kept, it leaves;
     *  newly kept, it joins; else nothing. */
    private void updated(FightLog.Fight f)
    {
        int i = index(shown, f);
        boolean keep = filter.keeps(f);
        if (i >= 0 && keep)
        {
            uncount(f);
            count(f);
            if (i < built)
            {
                list.remove(i);
                list.add(cardFor(f), i);
            }
        }
        else if (i >= 0) leave(i);
        else if (keep) join(f);
        else return;
        more.setVisible(shown.size() > built);
        box();
        list.revalidate();
        list.repaint();
    }

    /** {@code f} goes in at its place by end, unless Most recent N keeps only newer fights; a list then over N lets its
     *  oldest go. */
    private void join(FightLog.Fight f)
    {
        int p = place(f);
        if (filter.recent > 0 && p >= filter.recent) return;
        if (shown.isEmpty()) list.removeAll();
        shown.add(p, f);
        count(f);
        if (p <= built && p < limit)
        {
            list.add(cardFor(f), p);
            built++;
        }
        if (filter.recent > 0 && shown.size() > filter.recent)
        {
            int last = shown.size() - 1;
            uncount(shown.remove(last));
            if (last < built) list.remove(--built);
        }
        while (built > Math.min(limit, shown.size())) list.remove(--built);
    }

    /** The shown fight at {@code i} goes; with Most recent N the next kept fight comes in at the end. */
    private void leave(int i)
    {
        uncount(shown.remove(i));
        if (i < built)
        {
            list.remove(i);
            built--;
        }
        FightLog.Fight next = filter.recent > 0 ? nextKept() : null;
        if (next != null)
        {
            shown.add(next);
            count(next);
        }
        if (shown.isEmpty()) note();
        while (built < Math.min(limit, shown.size())) list.add(cardFor(shown.get(built++)));
    }

    /** {@code f}'s index among the shown fights: after each shown fight that comes before it in the merged list. */
    private int place(FightLog.Fight f)
    {
        Set<FightLog.Fight> in = Collections.newSetFromMap(new IdentityHashMap<>());
        in.addAll(shown);
        int p = 0;
        for (FightLog.Fight g : merged)
        {
            if (g == f) break;
            if (in.contains(g)) p++;
        }
        return p;
    }

    /** The first kept fight after the last shown one in the merged list; null for none. */
    private FightLog.Fight nextKept()
    {
        for (int k = shown.isEmpty() ? 0 : index(merged, shown.get(shown.size() - 1)) + 1; k < merged.size(); k++)
        {
            if (filter.keeps(merged.get(k))) return merged.get(k);
        }
        return null;
    }

    /** {@code f} into the totals as it is now, remembered as counted. */
    private void count(FightLog.Fight f)
    {
        if (period > 0 && f.endSec < filter.now.getAsLong() - period) return;
        FightLog.Fight c = new FightLog.Fight(f.endSec, f.opponent, f.result, f.world, f.mine.clone(), f.theirs.clone());
        c.change = f.change;
        counted.put(f, c);
        totals.add(c, 1);
    }

    /** {@code f} out of the totals, as it was counted. */
    private void uncount(FightLog.Fight f)
    {
        FightLog.Fight c = counted.remove(f);
        if (c != null) totals.add(c, -1);
    }

    private static int index(List<FightLog.Fight> fights, FightLog.Fight f)
    {
        for (int i = 0; i < fights.size(); i++) if (fights.get(i) == f) return i;
        return -1;
    }

    /** The Played as names: every name in the store, A-Z. */
    private void names()
    {
        known.clear();
        for (FightLog.Fight f : merged) if (!f.self.isEmpty()) known.putIfAbsent(NameUtils.canonicalKey(f.self), f.self);
        Object chosen = names.getSelectedItem();
        quiet = true;
        names.removeAllItems();
        names.addItem("All names");
        known.values().forEach(names::addItem);
        names.setSelectedItem(known.containsValue(chosen) ? chosen : "All names");
        quiet = false;
    }

    /** A new fight's name into Played as at its place, when it is not there yet; the choice stays. */
    private void name(FightLog.Fight f)
    {
        String key = f.self.isEmpty() ? null : NameUtils.canonicalKey(f.self);
        if (key == null || known.containsKey(key)) return;
        known.put(key, f.self);
        quiet = true;
        names.insertItemAt(f.self, known.headMap(key).size() + 1);
        quiet = false;
    }

    /** A filter changed: one rebuild after a short wait. */
    private void filtered()
    {
        if (quiet) return;
        if (debounce == null)
        {
            debounce = new Timer(0, e -> apply());
            debounce.setRepeats(false);
        }
        debounce.setInitialDelay(45 + merged.size() * 3 / 100);
        debounce.restart();
    }

    /** Most recent fights: a choice or a typed entry; one refused shows the last valid choice again. */
    private void recent()
    {
        if (quiet) return;
        if (filter.recent(String.valueOf(recent.getSelectedItem()))) filtered();
        quiet = true;
        recent.setSelectedItem(filter.recentText());
        quiet = false;
    }

    /** The filters on the merged list: both views from scratch. */
    private void apply()
    {
        filter.self = names.getSelectedIndex() > 0 ? (String) names.getSelectedItem() : null;
        filter.style = styles.getSelectedIndex() > 0 ? StreakBucket.values()[styles.getSelectedIndex() - 1].bucketKey : null;
        filter.min = rank.getSelectedIndex() - 1;
        filter.result = FightFilter.RESULTS[show.getSelectedIndex()];
        filter.partials = partials.isSelected();
        FightQuery q = FightQuery.of(search.getText());
        filter.search = q.name;
        filter.query = q.test;
        shown = filter.apply(merged);
        totals = new OverallStats();
        counted.clear();
        for (FightLog.Fight f : shown) count(f);
        list.removeAll();
        built = 0;
        if (shown.isEmpty()) note();
        page(limit = PAGE);
        box();
    }

    /** The list's note in place of every card: nothing stored, or nothing the filters keep. */
    private void note()
    {
        list.removeAll();
        built = 0;
        list.add(Ui.label("perf-note", merged.isEmpty() ? "No fights tracked yet" : "No fights match the filters",
            Font.ITALIC, Ui.smallFont().getSize2D(), Ui.MUTED));
    }

    /** The cards up to {@code to}, after those built. */
    private void page(int to)
    {
        while (built < Math.min(to, shown.size())) list.add(cardFor(shown.get(built++)));
        more.setVisible(shown.size() > built);
        list.revalidate();
        list.repaint();
    }

    private void show(String key)
    {
        tabs(bar, key, 4);
        boxShown = !INDIVIDUAL.equals(key);
        view.removeAll();
        view.add(editor != null ? editing : boxShown ? overall : cards, BorderLayout.NORTH);
        if (boxShown && boxStale) box();
        view.revalidate();
        view.repaint();
    }

    /** The Overall stats box from the running totals: its heading, the name played as and "Opponents" once, the wins,
     *  losses and ties, your net MMR Change, then the ten rows as on a card, in the card's colours. Drawn only while its
     *  view shows; otherwise marked to be drawn when it next shows. */
    private void box()
    {
        boxStale = !boxShown;
        if (boxStale) return;
        box.removeAll();
        box.add(vs(text("Overall stats", Font.BOLD, Color.WHITE), null,
            text(count(totals.fights) + (totals.fights == 1 ? " fight" : " fights"), Font.PLAIN, Color.WHITE)));
        if (PerfLook.shows(PerfLook.NAMES))
        {
            box.add(lined(vs(text(filter.self == null ? "All names" : filter.self, Font.BOLD, Color.WHITE), null,
                text("Opponents", Font.BOLD, Color.WHITE))));
        }
        if (PerfLook.shows(PerfLook.RECORD))
        {
            box.add(lined(vs(text("Wins: " + count(totals.wins), Font.PLAIN, Color.WHITE),
                text("Losses: " + count(totals.losses), Font.PLAIN, Color.WHITE),
                text("Ties: " + count(totals.ties), Font.PLAIN, Color.WHITE))));
        }
        if (PerfLook.shows(PerfLook.MMR)) box.add(mmrRow(totals.mmr()));
        String[] mine = totals.mine(), theirs = totals.theirs(), a = totals.compared(0), b = totals.compared(1);
        double[] ea = totals.expected(0), eb = totals.expected(1);
        for (int i = 0; i < LABELS.length; i++)
        {
            if (!PerfLook.stat(i)) continue;
            JLabel left, right;
            if (i == 1 || i == 2)
            {
                double x = i == 1 ? ea[0] : totals.damage(0), y = i == 1 ? eb[0] : totals.damage(1);
                Color[] tone = tones(i, OverallStats.num(x), OverallStats.num(y));
                left = delta(x, i == 1 ? ea[1] : 0, y, tone[0]);
                right = delta(y, i == 1 ? eb[1] : 0, x, tone[1]);
            }
            else
            {
                Color[] tone = tones(i, a[i], b[i]);
                left = text(mine[i], Font.PLAIN, white(tone[0]));
                right = text(theirs[i], Font.PLAIN, white(tone[1]));
            }
            box.add(lined(vs(left, rowLabel(i, left, right), right)));
        }
        box.revalidate();
        box.repaint();
    }

    /** The settings this tab draws with: Colorblind Mode, Row names, Custom View and its rows. */
    private void readSettings()
    {
        PerfLook.colorblind = flag("colorblindMode", false);
        PerfLook.shortNames = "OFF".equals(config.getConfiguration(GROUP, "perfRowNames"));
        PerfLook.noNames = "NONE".equals(config.getConfiguration(GROUP, "perfRowNames"));
        boolean[] rows = new boolean[PerfLook.ROW_KEYS.length];
        for (int i = 0; i < rows.length; i++) rows[i] = flag(PerfLook.ROW_KEYS[i], PerfLook.ROW_DEFAULTS[i]);
        PerfLook.rows = rows;
        PerfLook.custom = flag(CUSTOM, false);
        quiet = true;
        custom.setSelected(PerfLook.custom || editor != null);
        quiet = false;
    }

    /** A setting this tab draws with changed: every built card and the box again. */
    public void settingsChanged()
    {
        readSettings();
        redraw();
    }

    /** Every built card and the box drawn again, with the fights and filters as they are. */
    private void redraw()
    {
        list.removeAll();
        built = 0;
        if (shown.isEmpty()) note();
        page(limit);
        box();
    }

    private boolean flag(String key, boolean def)
    {
        String v = config.getConfiguration(GROUP, key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    /** Overall stats' period: {@code label} chosen (All Time when unknown), kept in the settings when {@code save}, and
     *  the shown fights counted again. */
    private void period(String label, boolean save)
    {
        int k = Arrays.asList(PERIODS).indexOf(label);
        if (k < 0) k = PERIODS.length - 1;
        period = PERIOD_SECONDS[k];
        if (save) config.setConfiguration(GROUP, PERIOD, PERIODS[k]);
        tabs(periods, PERIODS[k], 2);
        totals = new OverallStats();
        counted.clear();
        for (FightLog.Fight f : shown) count(f);
        box();
    }

    /** {@code bar}'s buttons as the side panel's tabs: white text, the one reading {@code active} underlined in green,
     *  {@code side} px of space each side of the text. */
    static void tabs(Container bar, String active, int side)
    {
        for (Component c : bar.getComponents())
        {
            if (!(c instanceof JButton)) continue;
            JButton b = (JButton) c;
            boolean on = b.getText().equalsIgnoreCase(active);
            b.setForeground(Color.WHITE);
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0,
                on ? Ui.ACCENT : Ui.DIVIDER), BorderFactory.createEmptyBorder(2, side, 0, side)));
        }
    }

    /** {@code row} under a thin line: every row of a card or the box but the first. */
    private static JComponent lined(JComponent row)
    {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, PerfLook.LINE),
            BorderFactory.createEmptyBorder(1, 0, 0, 0)));
        p.add(row);
        return Ui.left(p);
    }

    private static Color white(Color c)
    {
        return c == null ? Color.WHITE : c;
    }

    /** Expected damage or Damage on one side, as a label: {@code v} (that side's ghost barrage part, {@code ghost},
     *  already in it and shown after it in its colour when there is one), then the difference from the other side's
     *  {@code other}; "-" when {@code v} is not known. */
    static JLabel delta(double v, double ghost, double other, Color tone)
    {
        String[] p = deltaParts(v, ghost, other);
        Color c = white(tone);
        if (p == null) return text("-", Font.PLAIN, Color.WHITE);
        if (p[1] == null) return text(p[0] + p[2], Font.PLAIN, c);
        JLabel l = text("", Font.PLAIN, c);
        // HTML last: a label parses its HTML again on every font or colour change
        l.setText("<html>" + run(c, p[0]) + run(PerfLook.ghost(), p[1]) + run(c, p[2]) + "</html>");
        return l;
    }

    /** {@code s} in {@code c} as HTML; nothing for "". */
    private static String run(Color c, String s)
    {
        return s.isEmpty() ? "" : "<font color='" + PerfLook.hex(c) + "'>" + s + "</font>";
    }

    /** {@link #delta}'s parts: the value as shown, the ghost barrage part ("(+21)") or null, and the difference from
     *  the other side's value as shown ("(-30)", "(0)"; "" when that is not known); null when {@code v} is not known. */
    static String[] deltaParts(double v, double ghost, double other)
    {
        if (Double.isNaN(v)) return null;
        String shown = OverallStats.num(v);
        String g = ghost > 0 && !"0".equals(OverallStats.num(ghost)) ? "(+" + OverallStats.num(ghost) + ")" : null;
        if (Double.isNaN(other)) return new String[]{shown, g, ""};
        double d = Double.parseDouble(shown) - Double.parseDouble(OverallStats.num(other));
        String ds = d > 1e-9 ? "(+" + OverallStats.num(d) + ")" : d < -1e-9 ? "(-" + OverallStats.num(-d) + ")" : "(0)";
        return new String[]{shown, g, ds};
    }

    /** A stored side's ghost barrage part: the last part of "count/part" (yours) or the synced part alone (theirs);
     *  0 for none. */
    static double ghostPart(String raw)
    {
        if (raw == null || raw.isEmpty() || "-".equals(raw)) return 0;
        try
        {
            double v = Double.parseDouble(raw.substring(raw.lastIndexOf('/') + 1));
            return v > 0 ? v : 0;
        }
        catch (NumberFormatException e)
        {
            return 0;
        }
    }

    /** A stored single number; NaN when it does not read. */
    static double number(String raw)
    {
        try
        {
            return raw == null ? Double.NaN : Double.parseDouble(raw);
        }
        catch (NumberFormatException e)
        {
            return Double.NaN;
        }
    }

    private static String count(int n)
    {
        return String.format(Locale.US, "%,d", n);
    }

    // SYNC: private void grabLine()
    // SYNC: {
        // SYNC: String t = Objects.toString(grab.text(), "");
        // SYNC: grabButton.setEnabled(grab.ready());
        // SYNC: Ui.wrap(grabLine, t);
        // SYNC: grabLine.setVisible(!t.isEmpty());
    // SYNC: }

    /** {@code f}'s card; a click on it shows only its opponent's fights (typed into the search), or every fight again
     *  when a search is in place. */
    private JComponent cardFor(FightLog.Fight f)
    {
        JComponent c = card(f);
        MouseAdapter click = new MouseAdapter()
        {
            @Override
            public void mouseClicked(MouseEvent e)
            {
                search.setText(search.getText().trim().isEmpty() ? f.opponent : "");
            }
        };
        clickable(c, click);
        return c;
    }

    /** {@code c} and everything in it answer {@code l}, with the hand cursor. */
    private static void clickable(Component c, MouseListener l)
    {
        c.addMouseListener(l);
        c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) clickable(k, l);
    }

    private static JComponent card(FightLog.Fight f)
    {
        StreakBucket b = StreakBucket.forKey(f.style);
        return card(f.result, when(f.endSec) + (f.marks.contains("s") ? SYNCED : ""), f.world > 0 ? "W" + f.world : null,
            b == null ? null : b.label, or(f.self), or(f.rank), f.opponent, or(f.oppRank), f.mine, f.theirs, mmr(f.change));
    }

    private static String or(String s)
    {
        return s == null || s.isEmpty() ? null : s;
    }

    /** A rating change as shown: as {@link #change(double)} shows it ("+7.93", "-9.71", "0.00"), "-" when not known. */
    static String mmr(String change)
    {
        return change(number(change));
    }

    /** A rating change's colour: green for a gain, red for a loss, none for "0.0" or "-". */
    static Color gain(String mmr)
    {
        return mmr.startsWith("+") ? PerfLook.better() : mmr.length() > 1 && mmr.startsWith("-") ? PerfLook.worse() : null;
    }

    /** A match row's rating change in the new system as {@link #change(double)} shows it; "-" for none. */
    public static String change(JsonObject m)
    {
        return change(JsonLenient.optDouble(m, "v3_change", Double.NaN));
    }

    /** A rating change as the popup and the match history show it: "+7.93", "-9.71", "0.00"; "-" for none (NaN). */
    public static String change(double v)
    {
        if (Double.isNaN(v)) return "-";
        double r = Math.round(v * 100) / 100.0;
        return r == 0 ? "0.00" : String.format(Locale.ROOT, "%+.2f", r);
    }

    /** A side's stored value {@code i}; "-" past its values (a fight saved before special attacks has nine). */
    static String at(String[] side, int i)
    {
        return i < side.length ? side[i] : "-";
    }

    static String when(long sec)
    {
        return WHEN.format(Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault()));
    }

    /** One fight: its date, world (when known) and result ("No kill" for a partial fight) on the top line, each
     *  player's rank above their name in the rank's colour (yours left, theirs right; a name not known is left blank)
     *  with the style between them, the ten rows, then your rating change ({@code mmr}, no row for null). */
    static JComponent card(String result, String date, String world, String style, String myName, String myRank,
        String theirName, String theirRank, String[] mine, String[] theirs, String mmr)
    {
        JPanel c = Ui.column();
        Ui.cardStyle(c);
        c.setName("perf-card");
        String res = result.toLowerCase(Locale.ROOT);
        c.setBackground(PerfLook.CARD);
        c.setBorder(outlined());
        String r = "partial".equals(res) ? "No kill" : res.isEmpty() ? "" : Character.toUpperCase(res.charAt(0)) + res.substring(1);
        c.add(vs(text(date, Font.PLAIN, Color.WHITE), world == null ? null : text(world, Font.PLAIN, Color.WHITE),
            text(r, Font.BOLD, PerfLook.result(res))));
        if ((myRank != null || theirRank != null || style != null) && PerfLook.shows(PerfLook.RANKS))
        {
            c.add(lined(vs(text(myRank, Font.PLAIN, tint(myRank)),
                style == null ? null : text(style, Font.PLAIN, Color.WHITE), text(theirRank, Font.PLAIN, tint(theirRank)))));
        }
        JLabel them = text(theirName, Font.BOLD, tint(theirRank));
        them.setName("perf-opponent");
        if (PerfLook.shows(PerfLook.NAMES)) c.add(lined(vs(text(myName, Font.BOLD, tint(myRank)), null, them)));
        for (int i = 0; i < LABELS.length; i++)
        {
            if (!PerfLook.stat(i)) continue;
            JLabel left, right;
            if (i == 1 || i == 2)
            {
                double gm = i == 1 ? ghostPart(mine[8]) : 0, gt = i == 1 ? ghostPart(theirs[8]) : 0;
                double x = number(mine[i]) + gm, y = number(theirs[i]) + gt;
                Color[] tone = tones(i, OverallStats.num(x), OverallStats.num(y));
                left = delta(x, gm, y, tone[0]);
                right = delta(y, gt, x, tone[1]);
            }
            else
            {
                String m = at(mine, i), t = at(theirs, i);
                Color[] tone = tones(i, m, t);
                left = text(shown(i, m), Font.PLAIN, white(tone[0]));
                right = text(shownTheirs(i, t), Font.PLAIN, white(tone[1]));
            }
            c.add(lined(vs(left, rowLabel(i, left, right), right)));
        }
        if (mmr != null && PerfLook.shows(PerfLook.MMR)) c.add(mmrRow(mmr));
        JPanel spaced = new JPanel(new BorderLayout());
        spaced.setOpaque(false);
        spaced.setBorder(BorderFactory.createEmptyBorder(0, 0, GAP_BETWEEN, 0));
        spaced.add(Ui.pin(c));
        return Ui.pin(Ui.left(spaced));
    }

    /** The space under each card, so each one's outline stands apart. */
    private static final int GAP_BETWEEN = 4;

    /** A card's and the box's edge: a thin white outline, then the card's padding inside it. */
    private static javax.swing.border.Border outlined()
    {
        return BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Color.WHITE),
            BorderFactory.createEmptyBorder(4, 6, 6, 6));
    }

    /** Row {@code i}'s name between {@code left} and {@code right}: in full when the three fit one line, else short
     *  with the full name on hover; chosen again each time its line is laid out. With Row names Off no name, and the
     *  full name on hover over the two values. */
    private static JLabel rowLabel(int i, JLabel left, JLabel right)
    {
        RowName name = new RowName(LABELS[i], SHORT[i], tip(i));
        name.fit(WIDTH - left.getPreferredSize().width - right.getPreferredSize().width - 2 * GAP);
        hover(tip(i), left, right);
        return name;
    }

    /** With Row names Off, {@code tip} on hover over a row's two values. */
    private static void hover(String tip, JLabel left, JLabel right)
    {
        if (!PerfLook.noNames) return;
        left.setToolTipText(tip);
        right.setToolTipText(tip);
    }

    /** Description {@code i} wrapped to the side panel's text width (130 of HTML's px, about 170 px on screen). */
    static String tip(int i)
    {
        return "<html><body style='width:130px'>" + TIPS[i] + "</body></html>";
    }

    /** Whether the player is in combat with a player, read when a row description would show. */
    public static void combat(BooleanSupplier inCombat)
    {
        combat = inCombat;
    }

    /** A label whose hover never shows while the player is in combat with a player. */
    static class Tip extends JLabel
    {
        @Override
        public String getToolTipText(MouseEvent e)
        {
            return combat.getAsBoolean() ? null : super.getToolTipText(e);
        }
    }

    /** The MMR Change row: {@code mmr} in its colour, the row's name (none with Row names Off), "-" for the opponent. */
    private static JComponent mmrRow(String mmr)
    {
        JLabel left = text(mmr, Font.PLAIN, white(gain(mmr))), right = text("-", Font.PLAIN, Color.WHITE);
        JLabel name = text(PerfLook.noNames ? "" : MMR, Font.PLAIN, Color.WHITE);
        if (!PerfLook.noNames) name.setToolTipText(tip(10));
        hover(tip(10), left, right);
        return lined(vs(left, name, right));
    }

    /** A row's name: in full when {@code room} px hold it, else short with the full name on hover; short only with
     *  Row names Shortened, none with Row names Off. */
    private static final class RowName extends Tip
    {
        private final String full, brief, tip;
        private final boolean always = PerfLook.shortNames, none = PerfLook.noNames;

        RowName(String full, String brief, String tip)
        {
            this.full = full;
            this.brief = brief;
            this.tip = tip;
            setFont(getFont().deriveFont(Font.PLAIN, Ui.smallFont().getSize2D()));
            setForeground(Color.WHITE);
        }

        void fit(int room)
        {
            Insets in = getInsets();
            boolean whole = !always && !none && getFontMetrics(getFont()).stringWidth(full) + in.left + in.right <= room;
            String t = none ? "" : whole ? full : brief, hover = none ? null : tip;
            if (!t.equals(getText())) setText(t);
            if (!Objects.equals(hover, getToolTipText())) setToolTipText(hover);
        }
    }

    private static JLabel text(String s, int style, Color fg)
    {
        JLabel l = Ui.font(new Tip(), style, Ui.smallFont().getSize2D());
        l.setText(s == null ? "" : s);
        if (fg != null) l.setForeground(fg);
        return l;
    }

    private static Color tint(String rank)
    {
        return rank == null ? null : RankUtils.getRankColor(rank);
    }

    /** {@code left}, {@code mid} and {@code right} on one line when they fit the card; else {@code mid} above the other
     *  two, which share a line when they fit and take one each when not. */
    private static JComponent vs(JLabel left, JLabel mid, JLabel right)
    {
        int l = left.getPreferredSize().width, r = right.getPreferredSize().width;
        int m = mid == null ? 0 : mid.getPreferredSize().width;
        if (l + m + r + 2 * GAP <= WIDTH) return line(left, mid, right);
        JPanel lines = Ui.column();
        lines.setOpaque(false);
        if (mid != null) lines.add(line(null, mid, null));
        if (l + r + GAP <= WIDTH)
        {
            lines.add(line(left, null, right));
        }
        else
        {
            lines.add(line(left, null, null));
            lines.add(line(null, null, right));
        }
        return Ui.left(lines);
    }

    private static JPanel line(JLabel left, JLabel mid, JLabel right)
    {
        JPanel p = new JPanel(new Line());
        p.setOpaque(false);
        p.add(left == null ? new JLabel() : left);
        p.add(mid == null ? new JLabel() : mid);
        if (right != null) right.setHorizontalAlignment(SwingConstants.RIGHT);
        p.add(right == null ? new JLabel() : right);
        return Ui.left(p);
    }

    /** One line of three labels: the first at the left edge, the last at the right edge, the middle one centred or
     *  moved just enough to clear a long value beside it; a row's name fitted to the room between them. */
    private static final class Line implements LayoutManager
    {
        @Override
        public void addLayoutComponent(String name, Component c)
        {
        }

        @Override
        public void removeLayoutComponent(Component c)
        {
        }

        @Override
        public Dimension preferredLayoutSize(Container p)
        {
            int w = 2 * GAP, h = 0;
            for (Component c : p.getComponents())
            {
                Dimension d = c.getPreferredSize();
                w += d.width;
                h = Math.max(h, d.height);
            }
            return new Dimension(w, h);
        }

        @Override
        public Dimension minimumLayoutSize(Container p)
        {
            return preferredLayoutSize(p);
        }

        @Override
        public void layoutContainer(Container p)
        {
            int w = p.getWidth(), h = p.getHeight();
            Component left = p.getComponent(0), mid = p.getComponent(1), right = p.getComponent(2);
            int l = left.getPreferredSize().width, r = right.getPreferredSize().width;
            if (mid instanceof RowName) ((RowName) mid).fit(w - l - r - 2 * GAP);
            int m = mid.getPreferredSize().width;
            left.setBounds(0, 0, l, h);
            right.setBounds(w - r, 0, r, h);
            mid.setBounds(Math.max(l + GAP, Math.min((w - m) / 2, w - r - GAP - m)), 0, m, h);
        }
    }

    /** A filter's row: the label at its own width and the control taking the rest, or, when the two do not fit side
     *  by side, the label above the control. */
    private static final class Field implements LayoutManager
    {
        @Override
        public void addLayoutComponent(String name, Component c)
        {
        }

        @Override
        public void removeLayoutComponent(Component c)
        {
        }

        /** Decided at the panel's narrowest width, never the row's current one, so a layout pass cannot flip it. */
        private static boolean stacked(Container p)
        {
            return p.getComponent(0).getPreferredSize().width + 6 + p.getComponent(1).getPreferredSize().width > PANEL;
        }

        @Override
        public Dimension preferredLayoutSize(Container p)
        {
            Dimension l = p.getComponent(0).getPreferredSize(), c = p.getComponent(1).getPreferredSize();
            return stacked(p) ? new Dimension(Math.min(PANEL, Math.max(l.width, c.width)), l.height + 2 + c.height)
                : new Dimension(l.width + 6 + c.width, Math.max(l.height, c.height));
        }

        @Override
        public Dimension minimumLayoutSize(Container p)
        {
            return preferredLayoutSize(p);
        }

        @Override
        public void layoutContainer(Container p)
        {
            Component label = p.getComponent(0), control = p.getComponent(1);
            Dimension l = label.getPreferredSize(), c = control.getPreferredSize();
            int w = p.getWidth(), h = Math.max(l.height, c.height);
            if (stacked(p))
            {
                label.setBounds(0, 0, l.width, l.height);
                control.setBounds(0, l.height + 2, w, c.height);
            }
            else
            {
                label.setBounds(0, (h - l.height) / 2, l.width, l.height);
                control.setBounds(l.width + 6, (h - c.height) / 2, w - l.width - 6, c.height);
            }
        }
    }

    /** Row {@code i}'s two value colours: green for the better side, red for the worse; none when the row is not
     *  compared, the two are equal or either cannot be read. Off-pray: {@link #offPray}. */
    static Color[] tones(int i, String mine, String theirs)
    {
        if (i == 0) return offPray(mine, theirs);
        if (i == 9) return specialsTones(mine, theirs);
        double a = score(i, mine), b = score(i, theirs);
        if (BETTER[i] == 0 || Double.isNaN(a) || Double.isNaN(b) || a == b) return new Color[2];
        return (a > b) == (BETTER[i] > 0) ? new Color[]{PerfLook.better(), PerfLook.worse()}
            : new Color[]{PerfLook.worse(), PerfLook.better()};
    }

    /** Off-pray's two colours from each side's hits and its % as shown: the better colour for the side ahead on at
     *  least one and behind on neither, the worse for the other; the mixed one on both otherwise; none when either cannot
     *  be read. */
    private static Color[] offPray(String mine, String theirs)
    {
        int[] a = hits(mine), b = hits(theirs);
        if (a == null || b == null) return new Color[2];
        int h = Integer.compare(a[0], b[0]), p = Integer.compare(percent(a), percent(b));
        if (h >= 0 && p >= 0 && h + p > 0) return new Color[]{PerfLook.better(), PerfLook.worse()};
        if (h <= 0 && p <= 0 && h + p < 0) return new Color[]{PerfLook.worse(), PerfLook.better()};
        return new Color[]{PerfLook.mixed(), PerfLook.mixed()};
    }

    /** Special Attacks' two colours over three parts, the share off prayer (higher better), lost (lower better) and the
     *  share on robes (higher better): the better colour for the side ahead on more parts and the worse for the other,
     *  the mixed one on both when even; none when either side made no specials or cannot be read. */
    private static Color[] specialsTones(String mine, String theirs)
    {
        long[] a = specialsParts(mine), b = specialsParts(theirs);
        if (a == null || b == null || a[1] == 0 || b[1] == 0) return new Color[2];
        long w = Long.signum(a[0] * b[1] - b[0] * a[1]) + Long.signum(b[2] - a[2]) + Long.signum(a[3] * b[1] - b[3] * a[1]);
        return w > 0 ? new Color[]{PerfLook.better(), PerfLook.worse()} : w < 0 ? new Color[]{PerfLook.worse(),
            PerfLook.better()} : new Color[]{PerfLook.mixed(), PerfLook.mixed()};
    }

    /** A special attacks value, "off/total/lost/robes", as its four whole numbers; null when it does not read. */
    static long[] specialsParts(String raw)
    {
        String[] p = FightMerge.number(raw) ? raw.split("/", -1) : new String[0];
        if (p.length != 4) return null;
        long[] v = new long[4];
        try
        {
            for (int i = 0; i < 4; i++) v[i] = Long.parseLong(p[i]);
        }
        catch (NumberFormatException e)
        {
            return null;
        }
        return v;
    }

    /** An off-pray value, "hits/attacks", as its two whole numbers; null when it does not read. */
    private static int[] hits(String raw)
    {
        String[] p = FightMerge.number(raw) ? raw.split("/", -1) : new String[0];
        try
        {
            return p.length == 2 ? new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1])} : null;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    /** An off-pray value's % as shown: its hits over its attacks, whole, rounded half up; 0 with no attacks. */
    private static int percent(int[] v)
    {
        return v[1] > 0 ? (int) Math.round(v[0] * 100.0 / v[1]) : 0;
    }

    /** Row {@code i}'s value as compared: expected damage and damage as numbers, magic hits as the luck % shown,
     *  hits on robes as a share, KO chances as their total %; NaN when it cannot be read. */
    static double score(int i, String raw)
    {
        String[] p = raw == null ? new String[0] : raw.split("/");
        try
        {
            if ((i == 1 || i == 2) && p.length == 1) return Double.parseDouble(p[0]);
            if (i == 3 && p.length == 3 && Double.parseDouble(p[2]) > 0)
            {
                return Math.round(Integer.parseInt(p[0]) / Double.parseDouble(p[2]) * 100);
            }
            if (i == 6 && p.length == 2 && Double.parseDouble(p[1]) > 0)
            {
                return Double.parseDouble(p[0]) / Double.parseDouble(p[1]);
            }
            if (i == 7 && p.length == 2) return Double.parseDouble(p[1]);
        }
        catch (NumberFormatException e)
        {
            return Double.NaN;
        }
        return Double.NaN;
    }

    /** The opponent's stored value as shown: as {@link #shown}, the offensive prayer the client cannot see as the
     *  estimate. */
    static String shownTheirs(int i, String raw)
    {
        return i == 4 && "-".equals(raw) ? EST : shown(i, raw);
    }

    /** A stored value as shown: off-pray with its % ("0/0" with no attacks), magic hits with their luck, KO chances and
     *  ghost barrages with their total, special attacks as "off/total (-lost)(robes/total)" ("0/0" with none). */
    static String shown(int i, String raw)
    {
        if (i == 0)
        {
            int[] v = hits(raw);
            return v == null || v[1] == 0 ? raw : raw + " (" + percent(v) + "%)";
        }
        if (i == 9)
        {
            long[] v = specialsParts(raw);
            return v == null ? raw : v[1] == 0 ? "0/0"
                : v[0] + "/" + v[1] + " (" + (v[2] > 0 ? "-" + v[2] : "0") + ")(" + v[3] + "/" + v[1] + ")";
        }
        String[] p = raw.split("/");
        try
        {
            if (i == 3 && p.length == 3)
            {
                double expected = Double.parseDouble(p[2]);
                return p[0] + "/" + p[1] + (expected > 0 ? " (" + Math.round(Integer.parseInt(p[0]) / expected * 100) + "%)" : "");
            }
            if (i == 7 && p.length == 2) return p[0] + " (" + p[1] + "%)";
            if (i == 8 && p.length == 2) return p[0] + " (" + p[1] + ")";
        }
        catch (NumberFormatException e)
        {
            return raw;
        }
        return raw;
    }
}
