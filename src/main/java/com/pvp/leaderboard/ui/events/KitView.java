package com.pvp.leaderboard.ui.events;

import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.event.*;
import net.runelite.client.util.*;
import static javax.swing.BorderFactory.*;

/** The kit view: the kit's name, its worn items laid out like the equipment tab and its 28 inventory slots, a click on
 *  a placed item removing it; Build and Spellbook; Reset, No kit and Done; "Add to" and a search over the arena items,
 *  a click on one adding it. */
final class KitView extends JPanel {
    /** The equipment tab's layout, 3 wide and 5 high; null for a cell with no slot. */
    private static final String[] DOLL = {null, "head", null, "cape", "neck", "ammo", "weapon", "body", "shield", null,
        "legs", null, "hands", "feet", "ring"};
    private static final String[] BOOKS = {"standard", "ancient", "lunar", null};
    private static final Color SLOT = new Color(0x3A3A3A);

    /** One cell of a kit's picture: its item id and count, 0 for none, and where it is, as {@link KitDraft#remove}
     *  takes it. */
    interface Cell {
        JComponent at(int id, int qty, int where);
    }

    private final TourneySvc svc;
    private final BiFunction<Integer, Integer, AsyncBufferedImage> icons;
    private final KitDraft kit, base;
    private final Runnable changed;
    private final JComboBox<String> build = new JComboBox<>(new String[]{"Max/Med", "Zerker", "1 Def Pure"}),
        book = new JComboBox<>(new String[]{"Standard", "Ancient", "Lunar", "Any"}),
        to = new JComboBox<>(new String[]{"Worn", "Inventory"});
    private final JTextField search = EventsPanel.field("Search items");
    private final JList<ArenaItem> list = new JList<>();
    private final JLabel title = EventsPanel.header("");
    private final JPanel pic = Ui.column();
    private final Map<Integer, Icon> shown = new HashMap<>();

    KitView(TourneySvc svc, BiFunction<Integer, Integer, AsyncBufferedImage> icons, KitDraft kit, KitDraft base,
            Runnable changed, Runnable done) {
        super(new BorderLayout());
        this.svc = svc;
        this.icons = icons;
        this.kit = kit;
        this.base = base;
        this.changed = changed;
        var reset = EventsPanel.button("Reset to " + base.name, () -> edit(() -> kit.set(base)));
        if (reset.getPreferredSize().width > EventsPanel.WIDTH) reset.setText("Reset kit");
        var col = Ui.column();
        col.add(title);
        col.add(pic);
        col.add(Ui.left(HostForm.line("Build", build)));
        col.add(Ui.left(HostForm.line("Spellbook", book)));
        col.add(EventsPanel.row(reset));
        col.add(EventsPanel.row(EventsPanel.button("No kit", () -> edit(kit::clear)), EventsPanel.button("Done", done)));
        col.add(Ui.left(HostForm.line("Add to", to)));
        col.add(EventsPanel.row(search));
        col.add(Ui.left(list));
        add(col, BorderLayout.NORTH);
        build.addActionListener(e -> edit(() -> kit.build = GearSet.BUILDS.get(build.getSelectedIndex())));
        book.addActionListener(e -> edit(() -> kit.book = BOOKS[book.getSelectedIndex()]));
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                find();
            }

            public void removeUpdate(DocumentEvent e) {
                find();
            }

            public void changedUpdate(DocumentEvent e) {
                find();
            }
        });
        Ui.font(list, Font.PLAIN, EventsPanel.LINE_PT);
        list.setFixedCellHeight(34);
        list.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        list.setCellRenderer(new DefaultListCellRenderer() {
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean focus) {
                var a = (ArenaItem) v;
                super.getListCellRendererComponent(l, a.name, i, false, false);
                setIcon(icon(a));
                return this;
            }
        });
        list.addMouseListener(pressed(e -> {
            int i = list.locationToIndex(e.getPoint());
            if (i >= 0) edit(() -> kit.add(list.getModel().getElementAt(i), to.getSelectedIndex() == 0, svc::arenaItem));
        }));
        changed();
    }

    /** The arena list or its items' data changed: the search and the kit drawn again. */
    void changed() {
        find();
        draw();
    }

    /** The worn items laid out like the equipment tab, then the 28 inventory slots, each cell from {@code cell}. */
    static JPanel picture(KitDraft k, Cell cell) {
        var p = Ui.column();
        var worn = new JPanel(new GridLayout(0, 3, 2, 2));
        for (String s : DOLL) {
            int at = s == null ? -1 : GearItem.SLOTS.indexOf(s);
            worn.add(at < 0 ? new JLabel() : cell.at(k.worn[at], k.wornQty[at], at));
        }
        var bag = new JPanel(new GridLayout(0, 4, 2, 2));
        for (int i = 0; i < k.inv.length; i++) bag.add(cell.at(k.inv[i], k.invQty[i], k.worn.length + i));
        for (var g : new JPanel[]{worn, bag}) {
            g.setMaximumSize(g.getPreferredSize());
            p.add(Ui.left(g));
        }
        return p;
    }

    /** Item {@code id}'s icon with {@code n} on it, and its name as its tooltip; blank for id 0. */
    static JLabel cell(BiFunction<Integer, Integer, AsyncBufferedImage> icons, TourneySvc svc, int id, int n) {
        var l = new JLabel();
        l.setPreferredSize(new Dimension(36, 32));
        if (id == 0) return l;
        var img = icons.apply(id, n);
        if (img != null) img.addTo(l);
        var a = svc.arenaItem(id);
        if (a != null) l.setToolTipText(a.name);
        return l;
    }

    private void edit(Runnable r) {
        r.run();
        changed.run();
        draw();
    }

    /** The kit's name, Build, Spellbook and picture as the kit is. */
    private void draw() {
        Ui.wrap(title, kit.label(base));
        int b = GearSet.BUILDS.indexOf(kit.build), s = Arrays.asList(BOOKS).indexOf(kit.book);
        if (build.getSelectedIndex() != b) build.setSelectedIndex(b);
        if (book.getSelectedIndex() != s) book.setSelectedIndex(s);
        pic.removeAll();
        pic.add(picture(kit, (id, n, at) -> {
            var l = cell(icons, svc, id, n);
            l.setBorder(createLineBorder(SLOT));
            if (id != 0) l.addMouseListener(pressed(e -> edit(() -> kit.remove(at))));
            return l;
        }));
        revalidate();
        repaint();
    }

    /** The arena items whose names hold the search's text, by name. */
    private void find() {
        String q = search.getText().trim().toLowerCase(Locale.ROOT);
        var m = new DefaultListModel<ArenaItem>();
        for (var a : svc.arena()) if (a.name.toLowerCase(Locale.ROOT).contains(q)) m.addElement(a);
        list.setModel(m);
    }

    private Icon icon(ArenaItem a) {
        return shown.computeIfAbsent(a.id, id -> {
            var img = icons.apply(id, a.stackable ? a.qty : 1);
            if (img == null) return null;
            img.onLoaded(list::repaint);
            return new ImageIcon(img);
        });
    }

    private static MouseAdapter pressed(Consumer<MouseEvent> r) {
        return new MouseAdapter() {
            public void mousePressed(MouseEvent e) {
                r.accept(e);
            }
        };
    }
}
