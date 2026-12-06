package com.luminaread.ui;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;

/** A decorative illustration that never takes keyboard focus. */
final class SidebarArt extends JComponent {
    private static final int WIDTH = 200;
    private static final int HEIGHT = 170;
    private static final long SWEEP_NANOS = 1_200_000_000L;
    private static final BasicStroke STROKE = new BasicStroke(1, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final Shape[] PAGES = pages();
    private static final Shape ORBIT = orbit();
    private static final Shape STAR = star(114, 45, 10);
    private static final Shape SMALL_STAR = star(146, 57, 4);

    private final Timer timer = new Timer(33, event -> tick());
    private ThemePalette theme = ThemePalette.byId(null);
    private boolean animationsEnabled;
    private long startedAt;

    SidebarArt() {
        setFocusable(false);
        setPreferredSize(new Dimension(0, HEIGHT));
        setMinimumSize(new Dimension());
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
            if (isShowing()) startSweep();
            else timer.stop();
        });
        addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent event) { startSweep(); }
        });
    }

    void applyTheme(ThemePalette theme) {
        this.theme = theme;
        repaint();
    }

    void setAnimationsEnabled(boolean enabled) {
        if (animationsEnabled == enabled) return;
        animationsEnabled = enabled;
        if (enabled) startSweep();
        else {
            timer.stop();
            repaint();
        }
    }

    private void startSweep() {
        if (!animationsEnabled || !isShowing() || timer.isRunning()) return;
        startedAt = System.nanoTime();
        timer.start();
    }

    private void tick() {
        if (!isShowing() || System.nanoTime() - startedAt >= SWEEP_NANOS) timer.stop();
        repaint();
    }

    @Override public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    @Override protected void paintComponent(Graphics graphics) {
        double scale = Math.min((getWidth() - 12) / (double) WIDTH, (getHeight() - 10) / (double) HEIGHT);
        if (scale <= 0) return;
        var g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate((getWidth() - WIDTH * scale) / 2, getHeight() - HEIGHT * scale - 6);
            g.scale(scale, scale);
            paintArt(g);
        } finally {
            g.dispose();
        }
    }

    private void paintArt(Graphics2D g) {
        double sweep = timer.isRunning() && !isPaintingForPrint()
                ? Math.min(1, (System.nanoTime() - startedAt) / (double) SWEEP_NANOS) : 0;
        if (NeonCoast.matches(theme)) {
            NeonCoast.paintSidebar(g, sweep);
            return;
        }

        boolean dark = theme.isDark();
        glow(g, 106, 92, 82, dark ? 30 : 19);
        if (sweep > 0) {
            float x = 30 + 140 * (float) (0.5 - 0.5 * Math.cos(Math.PI * sweep));
            int opacity = (int) Math.round((dark ? 44 : 35) * Math.sin(Math.PI * sweep));
            glow(g, x, 96, 42, opacity);
        }

        g.setStroke(STROKE);
        g.setColor(ink(dark ? 70 : 53));
        g.draw(ORBIT);
        for (int i = 0; i < PAGES.length; i++) {
            g.setColor(ink(dark ? 110 - i * 10 : 86 - i * 8));
            g.draw(PAGES[i]);
        }

        g.setColor(ink(dark ? 155 : 121));
        g.fill(STAR);
        g.fill(new Ellipse2D.Double(65, 50, 2, 2));
        g.fill(new Ellipse2D.Double(168, 93, 3, 3));
        g.setColor(ink(dark ? 100 : 80));
        g.fill(SMALL_STAR);
        g.fill(new Ellipse2D.Double(28, 93, 3, 3));
        g.fill(new Ellipse2D.Double(130, 140, 2, 2));
    }

    private void glow(Graphics2D g, float x, float y, float radius, int opacity) {
        g.setPaint(new RadialGradientPaint(x, y, radius, new float[]{0, 1},
                new Color[]{ink(opacity), ink(0)}));
        g.fill(new Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2));
    }

    private Color ink(int opacity) {
        Color accent = theme.getAccent();
        return new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), opacity);
    }

    private static Shape[] pages() {
        Shape[] pages = new Shape[6];
        for (int i = 0; i < pages.length; i++) {
            int y = 70 + i * 7;
            var line = new Path2D.Float();
            line.moveTo(46 - i * 2, y);
            line.curveTo(69, y - 5, 88, y + 6, 100, y + 27);
            line.curveTo(112, y + 6, 131, y - 5, 154 + i * 2, y);
            pages[i] = line;
        }
        return pages;
    }

    private static Shape orbit() {
        var line = new Path2D.Float();
        line.moveTo(28, 94);
        line.curveTo(17, 107, 17, 125, 29, 136);
        line.curveTo(45, 151, 87, 154, 131, 141);
        line.moveTo(170, 94);
        line.curveTo(185, 87, 189, 74, 183, 63);
        line.curveTo(177, 52, 165, 49, 153, 49);
        return line;
    }

    private static Shape star(float x, float y, float radius) {
        var shape = new Path2D.Float();
        float inner = radius / 5;
        shape.moveTo(x, y - radius);
        shape.quadTo(x + inner, y - inner, x + radius * 0.7f, y);
        shape.quadTo(x + inner, y + inner, x, y + radius);
        shape.quadTo(x - inner, y + inner, x - radius * 0.7f, y);
        shape.quadTo(x - inner, y - inner, x, y - radius);
        shape.closePath();
        return shape;
    }
}
