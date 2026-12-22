package com.pvp.leaderboard.ui.events;

import com.pvp.leaderboard.tournament.*;
import com.pvp.leaderboard.ui.*;
import java.awt.*;
import javax.swing.*;

/** The player's Twitch or Kick channel, filled in with the one remembered: in the Host form ({@code eid} null) and on an
 *  event's page, where Save sends it too. */
class StreamRow extends JPanel {
    private final TourneySvc svc;
    private final JComboBox<String> site = Ui.font(new JComboBox<>(new String[]{"Twitch", "Kick"}), Font.PLAIN, EventsPanel.LINE_PT);
    private final JTextField field = EventsPanel.field("Channel name");
    private final JLabel note = EventsPanel.text("", Color.WHITE);

    StreamRow(TourneySvc svc, String eid) {
        this.svc = svc;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        Ui.left(this);
        Runnable save = () -> {
            if (!keep()) return;
            if (eid == null) say("Saved.");
            else svc.sendStream(eid);
        };
        field.addActionListener(e -> save.run());
        field.addCaretListener(e -> say(""));
        add(EventsPanel.text(eid == null ? "Your channel (optional)" : "Your channel", Color.WHITE));
        add(EventsPanel.row(field));
        add(EventsPanel.row(site, EventsPanel.button("Save", save)));
        add(note);
        fill(svc.stream());
        say("");
    }

    /** Remembers the channel typed, none for an empty name; false, and a line saying so, when it is not one. */
    boolean keep() {
        String text = field.getText();
        var s = Stream.typed(site.getSelectedIndex() == 1 ? "kick" : "twitch", text);
        boolean ok = s != null || text.trim().isEmpty();
        if (ok) {
            svc.stream(s);
            fill(s);
        }
        say(ok ? "" : "Not a channel name.");
        return ok;
    }

    private void fill(Stream s) {
        if (s == null) return;
        site.setSelectedIndex("kick".equals(s.site) ? 1 : 0);
        field.setText(s.name);
    }

    private void say(String s) {
        Ui.wrap(note, s);
        note.setVisible(!s.isEmpty());
    }

    /** A redraw that puts the row back at once leaves the keyboard in the field. */
    public void removeNotify() {
        if (field.isFocusOwner()) SwingUtilities.invokeLater(field::requestFocusInWindow);
        super.removeNotify();
    }
}
