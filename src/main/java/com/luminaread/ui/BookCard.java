package com.luminaread.ui;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

final class BookCard extends JPanel {
    private static final long HIGHLIGHT_NANOS = 140_000_000;

    private final Color focusColor;
    private final Color hoverColor;
    private final Timer highlightTimer = new Timer(16, event -> advanceHighlight());
    private boolean hovered;
    private boolean focused;
    private float highlight;
    private float highlightFrom;
    private long highlightStarted;
    private float arrival;

    BookCard(int gap, Color focusColor, Color hoverColor) {
        super(new BorderLayout(gap, 0));
        this.focusColor = focusColor;
        this.hoverColor = hoverColor;
    }

    void trackInteraction() {
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent event) { hover(true); }
            @Override public void mouseExited(MouseEvent event) {
                hover(contains(SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), BookCard.this)));
            }
        };
        FocusAdapter focus = new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { focus(true); }
            @Override public void focusLost(FocusEvent event) {
                Component next = event.getOppositeComponent();
                if (next == null || !SwingUtilities.isDescendingFrom(next, BookCard.this)) focus(false);
            }
        };
        listen(this, mouse, focus);
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !isShowing()) {
                hovered = false;
                focused = false;
                highlightTimer.stop();
                highlight = 0;
            }
        });
    }

    private void listen(Component component, MouseAdapter mouse, FocusAdapter focus) {
        component.addMouseListener(mouse);
        if (component.isFocusable()) component.addFocusListener(focus);
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) listen(child, mouse, focus);
        }
    }

    private void hover(boolean value) {
        if (hovered == value) return;
        hovered = value;
        updateHighlight();
    }

    private void focus(boolean value) {
        if (focused == value) return;
        focused = value;
        updateHighlight();
    }

    private float targetHighlight() {
        return hovered || focused ? 1 : 0;
    }

    private boolean canAnimate() {
        return isShowing() && !getVisibleRect().isEmpty() && MotionSurface.animationsEnabled(this);
    }

    private void updateHighlight() {
        if (canAnimate() && highlight != targetHighlight()) {
            highlightFrom = highlight;
            highlightStarted = System.nanoTime();
            highlightTimer.start();
        } else {
            highlightTimer.stop();
            highlight = targetHighlight();
        }
        repaint();
    }

    private void advanceHighlight() {
        float progress = Math.min(1, (System.nanoTime() - highlightStarted) / (float) HIGHLIGHT_NANOS);
        if (progress >= 1 || !canAnimate()) {
            highlightTimer.stop();
            highlight = targetHighlight();
        } else {
            float remaining = 1 - progress;
            highlight = highlightFrom + (targetHighlight() - highlightFrom) * (1 - remaining * remaining);
        }
        repaint();
    }

    void setArrival(float strength) {
        arrival = strength;
        if (isShowing()) repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (isPaintingForPrint()) return;
        float strength = MotionSurface.animationsEnabled(this) ? highlight : targetHighlight();
        int alpha = Math.round(Math.max(24 * strength, 32 * arrival));
        if (alpha == 0) return;
        graphics.setColor(new Color(hoverColor.getRed(), hoverColor.getGreen(), hoverColor.getBlue(), alpha));
        graphics.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 10, 10);
    }

    @Override protected void paintBorder(Graphics graphics) {
        super.paintBorder(graphics);
        if ((!hovered && !focused) || isPaintingForPrint()) return;
        Graphics2D outline = (Graphics2D) graphics.create();
        try {
            outline.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            outline.setColor(focused ? focusColor : hoverColor);
            outline.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 8, 8);
            if (focused) outline.drawRoundRect(2, 2, getWidth() - 5, getHeight() - 5, 7, 7);
        } finally {
            outline.dispose();
        }
    }
}
