package com.pvp.leaderboard.ui.events;

import com.google.gson.*;
import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.text.DateFormat;
import java.text.ParseException;
import java.util.*;
import java.util.List;
import java.util.function.*;
import javax.swing.*;
import javax.swing.text.DateFormatter;
import javax.swing.text.DefaultFormatterFactory;
import net.runelite.client.util.*;

/** The Host form: the event type, then its settings (a tournament's kit, one of the kit list's sets, edited in the kit
 *  view; From Scratch's Allow mid-event joins, ticked), the start in the PC's local time, max players, Private event and
 *  the host's channel. */
class HostForm extends JPanel {
    private final TourneySvc svc;
    private final BiFunction<Integer, Integer, AsyncBufferedImage> icons;
    private final JComboBox<String> kind = new JComboBox<>(new String[]{"Tournament", "From Scratch"}),
        format = new JComboBox<>(new String[]{"Swiss", "Knockout"}), rounds = new JComboBox<>(), sets = new JComboBox<>(),
        check = new JComboBox<>(new String[]{"On", "Off"});
    private final JSpinner prize = spinner(0, 0, 100000, 1), team = spinner(1, 1, 8, 1),
        length = spinner(2, 1, 168, 1), max = spinner(512, 1, 512, 1), start = startField();
    private final JCheckBox priv = Ui.font(new JCheckBox("Private event"), Font.PLAIN, EventsPanel.LINE_PT),
        mid = Ui.font(new JCheckBox("Allow mid-event joins", true), Font.PLAIN, EventsPanel.LINE_PT);
    private final JPanel grid = new JPanel(new GridBagLayout()), col = Ui.column();
    private final JLabel status = EventsPanel.text("", Color.WHITE);
    private final JButton edit = EventsPanel.button("Edit kit", this::openKit),
        create = EventsPanel.button("Create", this::create);
    private final StreamRow channel;
    /** The kit to send, and the set picked for it; null until the kit list arrives. */
    private KitDraft kit, base;
    private KitView view;

    HostForm(TourneySvc svc, Runnable back) {
        this(svc, back, (id, n) -> null);
    }

    HostForm(TourneySvc svc, Runnable back, BiFunction<Integer, Integer, AsyncBufferedImage> icons) {
        super(new BorderLayout());
        this.svc = svc;
        this.icons = icons;
        channel = new StreamRow(svc, null);
        kind.setSelectedIndex(1);
        kind.addActionListener(e -> fields());
        sets.addActionListener(e -> pick());
        sets.setMaximumRowCount(12);
        format.addActionListener(e -> rounds());
        rounds();
        col.add(EventsPanel.header("Host an event"));
        col.add(Ui.left(grid));
        col.add(Ui.left(priv));
        col.add(channel);
        col.add(EventsPanel.row(create, EventsPanel.button("Back", back)));
        col.add(status);
        add(col, BorderLayout.NORTH);
        changed();
        fields();
    }

    /** The fields of the kind picked. */
    private void fields() {
        grid.removeAll();
        above("Event Type", kind);
        if (kind.getSelectedIndex() == 0) {
            add("Format", format);
            add("Rounds", rounds);
            add("Prize pool (M gp)", prize);
            put(EventsPanel.text("Winners: Auto, up to 10% of players", Color.WHITE));
            above("Kit", sets);
            put(edit);
            add("Kit check", check);
        }
        else {
            add("Players per team", team);
            add("Length (hours)", length);
            put(mid);
        }
        above("Start (Your local time)", start);
        add("Max players", max);
        kitChanged();
        Ui.pin(grid);
        grid.revalidate();
        grid.repaint();
    }

    /** Swiss: Auto or 1-11; Knockout: 4-11, 11 first. */
    private void rounds() {
        boolean ko = format.getSelectedIndex() == 1;
        rounds.setModel(new DefaultComboBoxModel<>(ko ? numbers(null, 4, 11) : numbers("Auto", 1, 11)));
        rounds.setSelectedIndex(ko ? 7 : 0);
    }

    /** {@code label} at the left of a line as plain text on one line, on half of it or the width its text needs when
     *  that is more, and {@code c} beside it to the end of the line. */
    static JPanel line(String label, JComponent c) {
        var line = new JPanel(new BorderLayout(4, 0));
        line.setOpaque(false);
        JLabel l = Ui.font(new JLabel(label) {
            public Dimension getPreferredSize() {
                var size = super.getPreferredSize();
                size.width = Math.max((EventsPanel.WIDTH - 4) / 2, size.width);
                return size;
            }
        }, Font.PLAIN, EventsPanel.LINE_PT);
        l.setForeground(Color.WHITE);
        line.add(l, BorderLayout.WEST);
        line.add(control(c), BorderLayout.CENTER);
        return line;
    }

    /** {@code c} at the line size; a button keeps its own. */
    private static JComponent control(JComponent c) {
        return c instanceof JButton ? c : Ui.font(c, Font.PLAIN, EventsPanel.LINE_PT);
    }

    private void add(String label, JComponent c) {
        put(line(label, c));
    }

    /** {@code label} on a line of its own, and {@code c} across the line under it. */
    private void above(String label, JComponent c) {
        JLabel l = EventsPanel.text(label, Color.WHITE);
        l.setVerticalAlignment(SwingConstants.BOTTOM);
        put(l);
        put(control(c));
    }

    /** {@code c} on the next line, across it, at its own height. */
    private void put(Component c) {
        var at = new GridBagConstraints();
        at.gridx = 0;
        at.fill = GridBagConstraints.HORIZONTAL;
        at.weightx = 1;
        at.insets = new Insets(2, 0, 2, 0);
        grid.add(c, at);
    }

    /** What the server sent changed: the status, the kit list's first set once it arrives, and the kit view's arena
     *  items. */
    void changed() {
        Ui.wrap(status, svc.status());
        svc.askKits();
        if (kit == null && !svc.kits().isEmpty()) take(svc.kits().get(0));
        if (view != null) view.changed();
    }

    /** The set picked in the Kit drop-down becomes the kit. */
    private void pick() {
        for (var s : svc.kits()) if (s.name.equals(sets.getSelectedItem())) take(s);
    }

    private void take(GearSet s) {
        base = KitDraft.of(s);
        kit = base.copy();
        kitChanged();
    }

    /** The Kit drop-down's sets, then the kit when it is none of them, with the kit picked; Kit check Off and fixed with
     *  no kit, On again once there is one; whether Create waits. */
    private void kitChanged() {
        String name = kit == null ? "Loading kit" : kit.label(base);
        Set<String> names = new LinkedHashSet<>();
        for (var s : svc.kits()) names.add(s.name);
        names.add(name);
        var m = new DefaultComboBoxModel<>(names.toArray(new String[0]));
        m.setSelectedItem(name);
        sets.setModel(m);
        sets.setEnabled(kit != null);
        boolean none = kit != null && kit.empty();
        edit.setEnabled(kit != null);
        if (none) check.setSelectedIndex(1);
        else if (!check.isEnabled()) check.setSelectedIndex(0);
        check.setEnabled(!none);
        create.setEnabled(kind.getSelectedIndex() == 1 || kit != null);
    }

    private void openKit() {
        view = new KitView(svc, icons, kit, base, this::kitChanged, () -> {
            view = null;
            swap(col);
        });
        swap(view);
    }

    private void swap(JComponent c) {
        removeAll();
        add(c, BorderLayout.NORTH);
        revalidate();
        repaint();
    }

    private void create() {
        if (!channel.keep()) return;
        var d = new JsonObject();
        boolean tournament = kind.getSelectedIndex() == 0;
        d.addProperty("kind", tournament ? "tournament" : "scratch");
        d.addProperty("private", priv.isSelected());
        d.addProperty("start_at", Math.max(System.currentTimeMillis(), ((Date) start.getValue()).getTime()) / 1000);
        d.addProperty("max_players", (Number) max.getValue());
        if (tournament) {
            d.addProperty("format", format.getSelectedIndex() == 1 ? "knockout" : "swiss");
            d.addProperty("rounds", choice(rounds));
            d.addProperty("prize_pool_m", (Number) prize.getValue());
            var k = kit == null ? null : kit.json();
            if (k != null) d.add("kit", k);
            d.addProperty("kit_check", k != null && check.getSelectedIndex() == 0);
        }
        else {
            d.addProperty("team_size", (Number) team.getValue());
            d.addProperty("length_min", ((Number) length.getValue()).intValue() * 60);
            d.addProperty("mid_joins", mid.isSelected());
        }
        svc.create(d);
    }

    /** The number picked, 0 for "Auto". */
    private static int choice(JComboBox<String> c) {
        Object v = c.getSelectedItem();
        return v == null || "Auto".equals(v) ? 0 : Integer.parseInt((String) v);
    }

    /** {@code first} (when given), then {@code from} to {@code to}. */
    private static String[] numbers(String first, int from, int to) {
        List<String> out = new ArrayList<>();
        if (first != null) out.add(first);
        for (int i = from; i <= to; i++) out.add(String.valueOf(i));
        return out.toArray(new String[0]);
    }

    private static JSpinner spinner(int value, int min, int max, int step) {
        return new JSpinner(new SpinnerNumberModel(value, min, max, step));
    }

    /** The start: 10 minutes ahead at first, in whole minutes; its arrows change the minutes, or the part of the date
     *  the caret is in. */
    private static JSpinner startField() {
        long soon = System.currentTimeMillis() + 600_000L;
        var field = new JSpinner(new SpinnerDateModel(new Date((soon + 59_999L) / 60_000L * 60_000L), null, null, Calendar.MINUTE));
        var editor = new JSpinner.DateEditor(field, "EEE d MMM HH:mm");
        editor.getTextField().putClientProperty("JTextField.selectAllOnFocusPolicy", "never");
        editor.getTextField().setFormatterFactory(new DefaultFormatterFactory(new StartFormat(editor.getFormat())));
        field.setEditor(editor);
        return field;
    }

    /** {@code read} (a date its text gave, which shows no year) in {@code near}'s year or the one before or after it,
     *  whichever is nearest {@code near}. */
    static Date nearest(Date read, Date near) {
        Calendar c = Calendar.getInstance(), n = Calendar.getInstance();
        n.setTime(near);
        Date best = null;
        for (int year = n.get(Calendar.YEAR) - 1; year <= n.get(Calendar.YEAR) + 1; year++) {
            c.setTime(read);
            c.set(Calendar.YEAR, year);
            Date d = c.getTime();
            if (best == null || Math.abs(d.getTime() - near.getTime()) < Math.abs(best.getTime() - near.getTime())) best = d;
        }
        return best;
    }

    /** The start's text: the caret after the minutes when it is first shown, then where it was each time the text is
     *  set again; a date read from it keeps the year of the date shown. */
    private static final class StartFormat extends DateFormatter {
        private boolean placed;

        StartFormat(DateFormat format) {
            super(format);
        }

        public void install(JFormattedTextField field) {
            int at = field == null ? 0 : field.getCaretPosition();
            super.install(field);
            if (field == null) return;
            int end = field.getDocument().getLength();
            field.setCaretPosition(placed ? Math.min(at, end) : end);
            placed = true;
        }

        public Object stringToValue(String text) throws ParseException {
            Object read = super.stringToValue(text);
            Object shown = getFormattedTextField() == null ? null : getFormattedTextField().getValue();
            return read instanceof Date && shown instanceof Date ? nearest((Date) read, (Date) shown) : read;
        }
    }
}
