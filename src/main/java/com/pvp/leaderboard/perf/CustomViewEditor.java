package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.ui.*;
import java.awt.*;
import java.util.function.*;
import javax.swing.*;
import static javax.swing.BorderFactory.*;
import static com.pvp.leaderboard.ui.Ui.*;

/** Custom View's editor: an example card with a tick box at the left of each of its rows, an unticked row drawn faded,
 *  then Confirm and Cancel. */
final class CustomViewEditor extends JPanel
{
    /** The example's fight when none is stored, as a stored line. */
    static final String SAMPLE = "1|1764000000|Player|Opponent|win|302|nh|Rune 1|Dragon 2|7.93|"
        + "12/20,233,240,5/9/6.1,18/20,32,4/10,2/31.5,1/45|10/18,200,260,1/2/1.3,-,-,0/12,1/8.2,-|";
    /** A tick box 10 px square: a white square, with a tick in it while ticked. */
    private static final Icon BOX = new Icon()
    {
        public void paintIcon(Component c, Graphics g, int x, int y)
        {
            g.setColor(Color.WHITE);
            g.drawRect(x, y, 9, 9);
            for (int d = 0; d < 2 && ((AbstractButton) c).isSelected(); d++)
            {
                g.drawLine(x + 2, y + 4 + d, x + 4, y + 6 + d);
                g.drawLine(x + 4, y + 6 + d, x + 7, y + 2 + d);
            }
        }

        public int getIconWidth()
        {
            return 10;
        }

        public int getIconHeight()
        {
            return 10;
        }
    };
    /** Each row's tick, in the order of {@link PerfLook#ROW_KEYS}. */
    final boolean[] ticks;

    /** {@code card}: a card's body, its top line, then each row in the cards' order but the record, which is
     *  {@code record}; each row ticked as in {@code saved}. The tick boxes take the card's side padding, so each row
     *  keeps a card's width. Confirm hands the ticks to {@code confirm}. */
    CustomViewEditor(JComponent card, JComponent record, boolean[] saved, Consumer<boolean[]> confirm, Runnable cancel)
    {
        super(new BorderLayout(0, 4));
        setOpaque(false);
        ticks = saved.clone();
        var rows = card.getComponents();
        card.removeAll();
        card.setBorder(createCompoundBorder(createLineBorder(Color.WHITE),
            createEmptyBorder(4, 1, 6, 1)));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.setBorder(createEmptyBorder(0, BOX.getIconWidth() + 1, 0, 0));
        top.add(rows[0]);
        card.add(left(top));
        for (int k = 0; k < ticks.length; k++)
        {
            int r = k > PerfLook.RECORD && k < PerfLook.MMR ? 3 + FightsPanel.ORDER[k - 3] : k;
            card.add(row(r, k == PerfLook.RECORD ? record : rows[k < PerfLook.RECORD ? k + 1 : k]));
        }
        card.setName("perf-example");
        add(card, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new GridLayout(1, 2, 4, 0));
        buttons.setOpaque(false);
        buttons.add(button("Confirm", () -> confirm.accept(ticks.clone())));
        buttons.add(button("Cancel", cancel));
        add(buttons);
    }

    /** Row {@code r}: its tick box, then {@code content}, drawn faded while unticked. */
    private JComponent row(int r, Component content)
    {
        JPanel shown = new JPanel(new BorderLayout())
        {
            protected void paintChildren(Graphics g)
            {
                if (!ticks[r]) ((Graphics2D) g).setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, .3f));
                super.paintChildren(g);
            }
        };
        shown.setOpaque(false);
        shown.add(content);
        var box = new JCheckBox(BOX, ticks[r]);
        box.setOpaque(false);
        box.setBorder(createEmptyBorder(0, 0, 0, 1));
        box.addItemListener(e ->
        {
            ticks[r] = box.isSelected();
            shown.repaint();
        });
        JPanel line = new JPanel(new BorderLayout());
        line.setOpaque(false);
        line.add(box, BorderLayout.WEST);
        line.add(shown);
        return left(line);
    }

    private static JButton button(String text, Runnable press)
    {
        JButton b = new JButton(text);
        b.setFont(smallFont());
        b.setMargin(new Insets(2, 2, 2, 2));
        b.setFocusPainted(false);
        b.addActionListener(e -> press.run());
        return b;
    }
}
