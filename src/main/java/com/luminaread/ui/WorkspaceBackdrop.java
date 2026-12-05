package com.luminaread.ui;

import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;

final class WorkspaceBackdrop extends JPanel {
    private static final long GLOW_NANOS = 760_000_000;
    private static final int PATTERN_SIZE = 370;

    private final Timer timer = new Timer(33, event -> tick());
    private ThemePalette theme = ThemePalette.byId(null);
    private boolean reading;
    private boolean animationsEnabled;
    private long started;

    WorkspaceBackdrop(CardLayout cards) {
        super(cards);
    }

    void applyTheme(ThemePalette palette) {
        theme = palette;
        setBackground(theme.getBackground());
        repaint();
    }

    void setAnimationsEnabled(boolean enabled) {
        animationsEnabled = enabled;
        if (!enabled) stopGlow();
    }

    void showView(boolean reading, boolean changed) {
        this.reading = reading;
        if (reading || !changed || !animationsEnabled || !isShowing()) {
            stopGlow();
        } else {
            started = System.nanoTime();
            timer.restart();
        }
        repaint();
    }

    private void tick() {
        if (!isShowing() || System.nanoTime() - started >= GLOW_NANOS) timer.stop();
        repaintPattern();
    }

    private void stopGlow() {
        if (!timer.isRunning()) return;
        timer.stop();
        repaintPattern();
    }

    private void repaintPattern() {
        repaint(Math.max(0, getWidth() - PATTERN_SIZE), Math.max(0, getHeight() - PATTERN_SIZE),
                PATTERN_SIZE, PATTERN_SIZE);
    }

    @Override public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (reading || getWidth() == 0 || getHeight() == 0) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            boolean coast = NeonCoast.matches(theme);
            if (coast) {
                NeonCoast.paintSky(g, theme, getWidth(), getHeight());
            } else {
                g.setPaint(new GradientPaint(0, 0, theme.getBackground(), getWidth(), getHeight(), theme.getBackdrop()));
                g.fillRect(0, 0, getWidth(), getHeight());
            }
            g.translate(getWidth() - PATTERN_SIZE, getHeight() - PATTERN_SIZE);
            paintPattern(g, coast);
        } finally {
            g.dispose();
        }
    }

    private void paintPattern(Graphics2D g, boolean coast) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (coast) {
            NeonCoast.paintReflections(g, PATTERN_SIZE);
        } else {
            g.setColor(ink(theme.backdropLineAlpha()));
            g.setStroke(new BasicStroke(1f));
            for (int ring = 0; ring < 6; ring++) {
                int width = 196 + ring * 31;
                int height = 130 + ring * 25;
                g.draw(new Arc2D.Float(389 - width, 383 - height, width * 2, height * 2, 88, 103, Arc2D.OPEN));
            }
        }
        if (timer.isRunning() && !isPaintingForPrint()) {
            double progress = Math.min(1, (System.nanoTime() - started) / (double) GLOW_NANOS);
            float x = 225 + 95 * (float) progress;
            int peak = coast ? theme.backdropGlowAlpha() / 2 : theme.backdropGlowAlpha();
            int strength = (int) (Math.sin(progress * Math.PI) * peak);
            g.setPaint(new RadialGradientPaint(x, 270, 110, new float[]{0, 1},
                    new Color[]{ink(strength), ink(0)}));
            g.fillOval((int) x - 110, 160, 220, 220);
        }
    }

    private Color ink(int alpha) {
        Color accent = theme.getAccent();
        return new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), alpha);
    }
}
