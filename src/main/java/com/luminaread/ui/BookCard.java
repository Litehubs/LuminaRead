package com.luminaread.ui;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

class BookCard extends JPanel implements HoverTracker.Target {
    private static final int CORNER = 12;

    private Color hoverColor;
    private Color cardBorder;
    private final HoverEffect hover = new HoverEffect(this);
    private float arrival;

    BookCard(int gap, Color hoverColor) {
        super(new BorderLayout(gap, 0));
        this.hoverColor = hoverColor;
    }

    void setHoverColor(Color color) {
        hoverColor = color;
        repaint();
    }

    void setCardBorder(Color border) {
        cardBorder = border;
        setOpaque(false);
        repaint();
    }

    @Override public void setHovered(boolean hovered) {
        hover.setHovered(hovered);
    }

    @Override public void clearHover() {
        hover.clear();
    }

    void setArrival(float strength) {
        arrival = strength;
        if (isShowing()) repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (cardBorder != null) {
            Graphics2D background = (Graphics2D) graphics.create();
            try {
                background.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                background.setColor(getBackground());
                background.fillRoundRect(0, 0, getWidth(), getHeight(), CORNER, CORNER);
                background.setColor(cardBorder);
                background.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, CORNER, CORNER);
            } finally {
                background.dispose();
            }
        }
        if (isPaintingForPrint()) return;
        int alpha = Math.round(Math.max(31 * hover.strength(), 32 * arrival));
        if (alpha == 0) return;
        graphics.setColor(new Color(hoverColor.getRed(), hoverColor.getGreen(), hoverColor.getBlue(), alpha));
        graphics.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, CORNER - 2, CORNER - 2);
    }

}
