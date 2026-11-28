package com.pvp.leaderboard.perf;

import com.pvp.leaderboard.config.PvPLeaderboardConfig;
import com.pvp.leaderboard.overlay.Footer;
import java.awt.*;
import java.util.List;
import java.util.function.LongSupplier;
import javax.inject.*;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.components.*;
import net.runelite.client.ui.overlay.components.TextComponent;

/** Each live fight in a box of its own below the kill streak box, on the cards' very dark grey at Background opacity,
 *  above the game's interfaces: both names (You and Opponent with Hide usernames), then the chosen rows with the values
 *  and colours of the fight's card, a thin line above each; by the box's own Row names, a row's full name where it fits
 *  the box, else (or with Shortened or Box size Compact) its short one, and none with Off. Text size: RuneScape Small,
 *  RuneScape or RuneScape Small at twice its size; Compact: a 1 px frame, no gap between rows, 2 px beside a name. */
@Singleton
public class FightBoxOverlay extends OverlayPanel
{
    static final int MAX = 10, WIDTH = 183, BORDER = 2, GAP = 3;
    /** The widest a row is at Medium and at Large, as {@link #WIDTH} is at Small. */
    static final int MEDIUM_WIDTH = 244, LARGE_WIDTH = 300;
    private static final Font LARGE = FontManager.getRunescapeSmallFont().deriveFont(32f);
    private static final Rectangle FRAME = new Rectangle(BORDER, BORDER, BORDER, BORDER), THIN = new Rectangle(1, 1, 1, 1);
    private static final Point SPACED = new Point(0, 1), FLUSH = new Point(0, 0);
    private final Client client;
    private final PvPLeaderboardConfig config;
    private final PerfTracker tracker;
    private final LongSupplier nowMs;
    private final PanelComponent[] boxes = new PanelComponent[MAX];
    final Footer footer = new Footer();

    @Inject
    public FightBoxOverlay(Client client, PvPLeaderboardConfig config, PerfTracker tracker)
    {
        this(client, config, tracker, System::currentTimeMillis);
    }

    FightBoxOverlay(Client client, PvPLeaderboardConfig config, PerfTracker tracker, LongSupplier nowMs)
    {
        this.client = client;
        this.config = config;
        this.tracker = tracker;
        this.nowMs = nowMs;
        setPosition(OverlayPosition.TOP_LEFT);
        setPriority(Overlay.PRIORITY_LOW);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
        setResizable(false);
        panelComponent.setBorder(new Rectangle());
        panelComponent.setGap(new Point(0, 2));
        panelComponent.setBackgroundColor(null);
        for (int i = 0; i < MAX; i++) boxes[i] = new PanelComponent();
    }

    /** Snaps into a corner only while it has no spot of its own, so a dropped box stays where it was dropped. */
    @Override
    public boolean isSnappable()
    {
        return getPreferredLocation() == null;
    }

    @Override
    public Dimension render(Graphics2D g)
    {
        try
        {
            panelComponent.getChildren().clear();
            Player me = client.getLocalPlayer();
            String self = me == null ? null : me.getName();
            if (!config.showFightBox() || self == null) return null;
            List<FightLog.Fight> fights = tracker.live(Math.max(1, Math.min(MAX, config.fightBoxMax())));
            if (fights.isEmpty()) return null;
            boolean[] on = {config.fightBoxOffPray(), config.fightBoxExpectedDamage(), config.fightBoxDamage(),
                config.fightBoxMagicLuck(), config.fightBoxOffensivePrayer(), config.fightBoxHpHealed(),
                config.fightBoxRobeHits(), config.fightBoxKoChances(), config.fightBoxGhostBarrages(),
                config.fightBoxSpecialAttacks()};
            boolean hide = config.fightBoxHideUsernames();
            String you = hide ? "You" : self;
            PvPLeaderboardConfig.TextSize size = config.fightBoxTextSize();
            boolean large = size == PvPLeaderboardConfig.TextSize.LARGE, medium = size == PvPLeaderboardConfig.TextSize.MEDIUM;
            boolean compact = config.fightBoxSize() == PvPLeaderboardConfig.BoxSize.COMPACT;
            int gap = compact ? 2 : GAP;
            g.setFont(large ? LARGE : medium ? FontManager.getRunescapeFont() : FontManager.getRunescapeSmallFont());
            FontMetrics fm = g.getFontMetrics();
            boolean foot = footer.shown(nowMs.getAsLong(), config.alwaysShowPvpLeaderboard());
            int w = foot ? fm.stringWidth(Footer.TEXT) : 0;
            PvPLeaderboardConfig.RowNames names = config.fightBoxRowNames();
            boolean none = names == PvPLeaderboardConfig.RowNames.NONE, brief = compact || names == PvPLeaderboardConfig.RowNames.OFF;
            for (FightLog.Fight f : fights)
            {
                w = Math.max(w, fm.stringWidth(you) + gap + fm.stringWidth(hide ? "Opponent" : f.opponent));
                for (int i = 0; i < on.length; i++)
                {
                    if (on[i]) w = Math.max(w, wide(fm, sides(f, i), none ? "" : compact ? FightsPanel.SHORT[i] : FightsPanel.LABELS[i], gap));
                }
            }
            w = Math.min(large ? LARGE_WIDTH : medium ? MEDIUM_WIDTH : WIDTH, w);
            PanelComponent box = null;
            for (int k = 0; k < fights.size(); k++)
            {
                FightLog.Fight f = fights.get(k);
                box = boxes[k];
                box.getChildren().clear();
                box.setBackgroundColor(PerfLook.box(config.fightBoxOpacity()));
                box.setBorder(compact ? THIN : FRAME);
                box.setGap(compact ? FLUSH : SPACED);
                box.getChildren().add(new Row(you, "", hide ? "Opponent" : f.opponent, new Color[2]).spaced(gap, compact));
                for (int i = 0; i < on.length; i++)
                {
                    if (!on[i]) continue;
                    Side[] s = sides(f, i);
                    String label = none ? "" : !brief && wide(fm, s, FightsPanel.LABELS[i], gap) <= w ? FightsPanel.LABELS[i]
                        : FightsPanel.SHORT[i];
                    box.getChildren().add(new Row(s[0], label, s[1]).spaced(gap, compact));
                }
                panelComponent.getChildren().add(box);
            }
            if (foot) box.getChildren().add(LineComponent.builder().left(Footer.TEXT).build());
            panelComponent.setPreferredSize(new Dimension(w + 2 * (compact ? 1 : BORDER) + 1, 0));
            return super.render(g);
        }
        catch (Exception e)
        {
            panelComponent.getChildren().clear();
            return null;
        }
    }

    /** A row's width with {@code label}: both sides as shown, the label and the gaps between them. */
    private static int wide(FontMetrics fm, Side[] s, String label, int gap)
    {
        return s[0].width(fm) + fm.stringWidth(label) + s[1].width(fm) + 2 * gap;
    }

    /** Row {@code i} of {@code f}, each side as shown in its parts and colours: Expected damage with that side's ghost
     *  barrage part and the difference from the other side, Damage with the difference, the rest as on the card. */
    static Side[] sides(FightLog.Fight f, int i)
    {
        if (i == 1 || i == 2)
        {
            double gm = i == 1 ? FightsPanel.ghostPart(f.mine[8]) : 0, gt = i == 1 ? FightsPanel.ghostPart(f.theirs[8]) : 0;
            double x = FightsPanel.number(f.mine[i]) + gm, y = FightsPanel.number(f.theirs[i]) + gt;
            Color[] tone = FightsPanel.tones(i, OverallStats.num(x), OverallStats.num(y));
            return new Side[]{Side.of(FightsPanel.deltaParts(x, gm, y), tone[0]),
                Side.of(FightsPanel.deltaParts(y, gt, x), tone[1])};
        }
        String m = FightsPanel.at(f.mine, i), t = FightsPanel.at(f.theirs, i);
        Color[] tone = FightsPanel.tones(i, m, t);
        return new Side[]{new Side(new String[]{FightsPanel.shown(i, m)}, new Color[]{white(tone[0])}),
            new Side(new String[]{FightsPanel.shownTheirs(i, t)}, new Color[]{white(tone[1])})};
    }

    private static Color white(Color c)
    {
        return c == null ? Color.WHITE : c;
    }

    /** One side of a row: its text in parts, each in its colour. */
    static final class Side
    {
        final String[] parts;
        final Color[] colors;

        Side(String[] parts, Color[] colors)
        {
            this.parts = parts;
            this.colors = colors;
        }

        /** {@link FightsPanel#deltaParts}'s parts in {@code tone}, the ghost barrage part in its own colour; no
         *  difference part when there is none. */
        static Side of(String[] p, Color tone)
        {
            Color c = white(tone);
            if (p == null) return new Side(new String[]{"-"}, new Color[]{Color.WHITE});
            if (p[1] == null) return new Side(new String[]{p[0] + p[2]}, new Color[]{c});
            return p[2].isEmpty() ? new Side(new String[]{p[0], p[1]}, new Color[]{c, PerfLook.ghost()})
                : new Side(new String[]{p[0], p[1], p[2]}, new Color[]{c, PerfLook.ghost(), c});
        }

        String text()
        {
            return String.join("", parts);
        }

        int width(FontMetrics fm)
        {
            int w = 0;
            for (String p : parts) w += fm.stringWidth(p);
            return w;
        }
    }

    /** One line: a value at each edge in its colour, the label between them in white, centred or moved just enough to
     *  clear a long value; a row too wide for one line puts its right value on a second line. */
    static final class Row implements LayoutableRenderableEntity
    {
        final String[] text;
        final Color[] color;
        final int[] x = new int[3];
        /** Each side's parts, drawn one after the other; a stat row has a thin line above it. */
        final Side left, right;
        final boolean line;
        private final Rectangle bounds = new Rectangle();
        private Point at = new Point();
        private int width, gap = GAP;
        /** The line on the row's own top pixel, for rows with no gap between them. */
        private boolean flush;

        /** The names row: no line above it. */
        Row(String left, String mid, String right, Color[] tone)
        {
            this(new Side(new String[]{left}, new Color[]{white(tone[0])}), mid,
                new Side(new String[]{right}, new Color[]{white(tone[1])}), false);
        }

        /** A stat row: a line above it, the label white. */
        Row(Side left, String mid, Side right)
        {
            this(left, mid, right, true);
        }

        private Row(Side left, String mid, Side right, boolean line)
        {
            this.left = left;
            this.right = right;
            this.line = line;
            text = new String[]{left.text(), mid, right.text()};
            color = new Color[]{left.colors[0], Color.WHITE, right.colors[0]};
        }

        /** {@code gap} px beside the label; the line on the row's own top pixel when {@code flush}. */
        Row spaced(int gap, boolean flush)
        {
            this.gap = gap;
            this.flush = flush;
            return this;
        }

        @Override
        public Dimension render(Graphics2D g)
        {
            FontMetrics fm = g.getFontMetrics();
            int l = left.width(fm), m = fm.stringWidth(text[1]), r = right.width(fm), h = fm.getHeight();
            boolean two = l + m + r + 2 * gap > width;
            x[1] = Math.max(l + gap, Math.min((width - m) / 2, (two ? width : width - r - gap) - m));
            x[2] = width - r;
            if (line)
            {
                Color was = g.getColor();
                g.setColor(PerfLook.BOX_LINE);
                int y = flush ? at.y : at.y - 1;
                g.drawLine(at.x, y, at.x + width - 1, y);
                g.setColor(was);
            }
            draw(g, fm, left, at.x, at.y + h);
            TextComponent t = new TextComponent();
            t.setText(text[1]);
            t.setColor(color[1]);
            t.setPosition(new Point(at.x + x[1], at.y + h));
            t.render(g);
            draw(g, fm, right, at.x + x[2], at.y + (two ? 2 : 1) * h);
            bounds.setBounds(at.x, at.y, width, two ? 2 * h : h);
            return bounds.getSize();
        }

        /** {@code s}'s parts one after the other from ({@code x}, {@code y}). */
        private static void draw(Graphics2D g, FontMetrics fm, Side s, int x, int y)
        {
            for (int i = 0; i < s.parts.length; i++)
            {
                TextComponent t = new TextComponent();
                t.setText(s.parts[i]);
                t.setColor(s.colors[i]);
                t.setPosition(new Point(x, y));
                t.render(g);
                x += fm.stringWidth(s.parts[i]);
            }
        }

        @Override
        public Rectangle getBounds()
        {
            return bounds;
        }

        @Override
        public void setPreferredLocation(Point p)
        {
            at = p;
        }

        @Override
        public void setPreferredSize(Dimension d)
        {
            width = d.width;
        }
    }
}
