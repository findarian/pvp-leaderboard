package com.pvp.leaderboard.ui.events;

import com.pvp.leaderboard.ui.*;
import java.awt.*;
import javax.swing.*;
import javax.swing.border.*;
import net.runelite.client.ui.*;
import static javax.swing.BorderFactory.*;

/** The side panel: Performance and Events at the top, the view picked below them. */
public class MainPanel extends PluginPanel {
    private final JPanel bar;
    private final JComponent performance;
    private final EventsPanel events;
    private JComponent showing;

    public MainPanel(JComponent performance, EventsPanel events) {
        this.performance = performance;
        this.events = events;
        setLayout(new BorderLayout(0, 6));
        setBorder(new EmptyBorder(10, 10, 10, 10));
        bar = tabs();
        add(bar, BorderLayout.NORTH);
        events.cancel = () -> view(false);
        view(false);
    }

    /** Performance and Events: a row 40 px tall of two equal cells 4 px apart, their text bold at 16 pt. */
    private JPanel tabs() {
        var row = Ui.maxH(new JPanel(new GridLayout(1, 2, 4, 0)), 40);
        row.setName("main-views");
        for (String label : new String[]{"Performance", "Events"}) {
            var b = Ui.font(new JButton(label), Font.BOLD, 16f);
            b.setName("main-view");
            b.setMargin(new Insets(2, 4, 2, 4));
            b.setFocusPainted(false);
            b.addActionListener(e -> view("Events".equals(label)));
            row.add(b);
        }
        row.setPreferredSize(new Dimension(row.getPreferredSize().width, 40));
        return row;
    }

    /** RuneLite opened the side panel on this plugin. */
    public void onActivate() {
        events.active(true);
    }

    /** The side panel closed, or opened on another plugin. */
    public void onDeactivate() {
        events.active(false);
    }

    /** Shows Events ({@code events}) or Performance. */
    public void view(boolean events) {
        if (showing != null) remove(showing);
        showing = events ? this.events : performance;
        add(showing, BorderLayout.CENTER);
        for (var c : bar.getComponents()) {
            JButton b = (JButton) c;
            boolean on = b.getText().equals(events ? "Events" : "Performance");
            b.setForeground(Color.WHITE);
            b.setBorder(createCompoundBorder(createMatteBorder(0, 0, 3, 0, on ? Ui.ACCENT : Ui.DIVIDER), createEmptyBorder(2, 4, 0, 4)));
        }
        if (events) this.events.opened();
        else this.events.left();
        revalidate();
        repaint();
    }
}
