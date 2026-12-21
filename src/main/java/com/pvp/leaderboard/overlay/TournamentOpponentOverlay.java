package com.pvp.leaderboard.overlay;

import java.awt.*;
import java.util.function.*;
import net.runelite.api.Player;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.outline.*;

/** A gold outline around the open game's opponent while they are in the scene. */
public class TournamentOpponentOverlay extends Overlay {
    static final Color OUTLINE = new Color(0xffd700);
    private static final int OUTLINE_WIDTH = 2;

    private final ModelOutlineRenderer renderer;
    private final Supplier<Player> opponent;

    public TournamentOpponentOverlay(ModelOutlineRenderer renderer, Supplier<Player> opponent) {
        this.renderer = renderer;
        this.opponent = opponent;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_SCENE);
        setPriority(Overlay.PRIORITY_LOW);
    }

    public Dimension render(Graphics2D graphics) {
        try {
            Player p = opponent.get();
            if (p != null) renderer.drawOutline(p, OUTLINE_WIDTH, OUTLINE, 0);
        }
        catch (RuntimeException ignored) {
        }
        return null;
    }
}
