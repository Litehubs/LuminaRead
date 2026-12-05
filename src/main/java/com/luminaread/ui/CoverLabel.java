package com.luminaread.ui;

import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;

final class CoverLabel extends JLabel {
    private static final long FADE_NANOS = 180_000_000;

    private final Timer fade = new Timer(16, event -> advanceFade());
    private long startedAt;

    CoverLabel(String placeholder) {
        super(placeholder, CENTER);
        setOpaque(true);
    }

    void setCover(Icon cover) {
        setText(null);
        if (cover != null && canFade()) {
            setIcon(new FadingIcon(this, cover));
            startedAt = System.nanoTime();
            fade.restart();
        } else {
            fade.stop();
            setIcon(cover);
        }
    }

    void showPlaceholder(String text) {
        fade.stop();
        setIcon(null);
        setText(text);
    }

    private boolean canFade() {
        return isShowing() && MotionSurface.animationsEnabled(this) && !getVisibleRect().isEmpty();
    }

    private void advanceFade() {
        if (!canFade() || System.nanoTime() - startedAt >= FADE_NANOS) fade.stop();
        repaint();
    }

    private record FadingIcon(CoverLabel label, Icon icon) implements Icon {
        @Override public int getIconWidth() { return icon.getIconWidth(); }
        @Override public int getIconHeight() { return icon.getIconHeight(); }

        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            if (!label.fade.isRunning() || !MotionSurface.animationsEnabled(label) || label.isPaintingForPrint()) {
                icon.paintIcon(component, graphics, x, y);
                return;
            }
            double time = Math.min(1, (System.nanoTime() - label.startedAt) / (double) FADE_NANOS);
            float opacity = (float) (time * time * (3 - 2 * time));
            Graphics2D layer = (Graphics2D) graphics.create();
            try {
                layer.setComposite(AlphaComposite.SrcOver.derive(opacity));
                icon.paintIcon(component, layer, x, y);
            } finally {
                layer.dispose();
            }
        }
    }

    @Override public void removeNotify() {
        fade.stop();
        super.removeNotify();
    }
}
