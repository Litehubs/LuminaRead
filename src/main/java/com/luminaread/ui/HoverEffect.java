package com.luminaread.ui;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.event.HierarchyEvent;

final class HoverEffect {
    private static final long DURATION_NANOS = 140_000_000;

    private final JComponent owner;
    private final Timer timer = new Timer(16, event -> tick());
    private boolean hovered;
    private float strength;
    private float from;
    private long started;

    HoverEffect(JComponent owner) {
        this.owner = owner;
        owner.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !owner.isShowing()) {
                hovered = false;
                strength = 0;
                timer.stop();
            }
        });
    }

    void setHovered(boolean value) {
        if (value == hovered) return;
        hovered = value;
        if (owner.isShowing() && MotionSurface.animationsEnabled(owner) && strength != target()) {
            from = strength;
            started = System.nanoTime();
            timer.restart();
        } else {
            timer.stop();
            strength = target();
        }
        owner.repaint();
    }

    float strength() {
        if (owner.isPaintingForPrint()) return 0;
        return MotionSurface.animationsEnabled(owner) ? strength : target();
    }

    private int target() {
        return hovered ? 1 : 0;
    }

    private void tick() {
        float progress = Math.min(1, (System.nanoTime() - started) / (float) DURATION_NANOS);
        if (progress >= 1 || !owner.isShowing() || !MotionSurface.animationsEnabled(owner)) {
            strength = target();
            timer.stop();
        } else {
            float remaining = 1 - progress;
            strength = from + (target() - from) * (1 - remaining * remaining);
        }
        owner.repaint();
    }
}
