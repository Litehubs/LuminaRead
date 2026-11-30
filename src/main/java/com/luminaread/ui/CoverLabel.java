package com.luminaread.ui;

import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.Graphics;

final class CoverLabel extends JLabel {
    private static final long FADE_NANOS = 160_000_000;

    private final Timer fade = new Timer(16, event -> advanceFade());
    private long startedAt;

    CoverLabel(String placeholder) {
        super(placeholder, CENTER);
        setOpaque(true);
    }

    void setCover(Icon cover) {
        setText(null);
        setIcon(cover);
        if (canFade()) {
            startedAt = System.nanoTime();
            fade.restart();
        } else {
            fade.stop();
        }
    }

    private boolean canFade() {
        return isShowing() && MotionSurface.animationsEnabled(this) && !getVisibleRect().isEmpty();
    }

    private void advanceFade() {
        if (!canFade() || System.nanoTime() - startedAt >= FADE_NANOS) fade.stop();
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (!fade.isRunning() || !MotionSurface.animationsEnabled(this) || isPaintingForPrint()) return;

        double progress = Math.min(1, (System.nanoTime() - startedAt) / (double) FADE_NANOS);
        int opacity = (int) Math.round(255 * (1 - progress));
        Color background = getBackground();
        graphics.setColor(new Color(background.getRed(), background.getGreen(), background.getBlue(), opacity));
        graphics.fillRect(0, 0, getWidth(), getHeight());
    }

    @Override public void removeNotify() {
        fade.stop();
        super.removeNotify();
    }
}
