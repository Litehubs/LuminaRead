package com.luminaread.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/** Original sunset artwork for the workspace and the decorative area below the sidebar navigation. */
final class NeonCoast {
    static final String THEME_ID = "NEON_COAST";

    private static final Color DUSK = new Color(0x30203F);
    private static final Color NIGHT_WATER = new Color(0x162938);
    private static final Color DEEP_WATER = new Color(0x1B3546);
    private static final Color FOAM = new Color(0x7CE6DF);
    private static final Color GOLD = new Color(0xFFD188);
    private static final Color ROSE = new Color(0xFF75AC);
    private static final Color SILHOUETTE = new Color(0x160F24);
    private static final BasicStroke ROUND_STROKE = new BasicStroke(1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    private NeonCoast() {}

    static boolean matches(ThemePalette palette) {
        return THEME_ID.equals(palette.getId());
    }

    static void paintSky(Graphics2D g, ThemePalette theme, int width, int height) {
        g.setPaint(new LinearGradientPaint(0, 0, width * .7f, height,
                new float[]{0f, .52f, .78f, 1f},
                new Color[]{theme.getBackground(), new Color(0x231832), DUSK, NIGHT_WATER}));
        g.fillRect(0, 0, width, height);
    }

    static void paintReflections(Graphics2D g, int size) {
        g.setPaint(new RadialGradientPaint(size - 74f, size - 128f, 163f, new float[]{0f, 1f},
                new Color[]{alpha(ROSE, 18), alpha(ROSE, 0)}));
        g.fillRect(0, 0, size, size);
        g.setStroke(ROUND_STROKE);
        g.setColor(alpha(GOLD, 17));
        g.draw(new Ellipse2D.Float(size - 145, size - 205, 139, 139));
        for (int line = 0; line < 6; line++) {
            int y = size - 133 + line * (line + 3);
            int x = size - 206 - line * 20;
            g.setPaint(new GradientPaint(x, y, alpha(FOAM, 0), size - 18, y, alpha(FOAM, 16)));
            g.drawLine(x, y, size, y);
        }
    }

    static void paintSidebar(Graphics2D g, double sweep) {
        var scene = new RoundRectangle2D.Float(5, 23, 190, 132, 25, 25);
        var previousClip = g.getClip();
        g.clip(scene);
        g.setPaint(new LinearGradientPaint(0, 23, 0, 113, new float[]{0f, .53f, 1f},
                new Color[]{new Color(0x211831), new Color(0x632851), new Color(0xD15D73)}));
        g.fill(scene);
        g.setPaint(new RadialGradientPaint(117, 92, 75, new float[]{0f, 1f},
                new Color[]{alpha(GOLD, 130), alpha(ROSE, 0)}));
        g.fill(scene);
        g.setPaint(new GradientPaint(0, 47, GOLD, 0, 105, ROSE));
        g.fill(new Ellipse2D.Float(88, 46, 58, 58));

        g.setColor(alpha(GOLD, 117));
        g.setStroke(ROUND_STROKE);
        g.drawLine(18, 54, 50, 54);
        g.drawLine(141, 45, 154, 45);
        g.drawLine(147, 51, 176, 51);
        g.fill(new Ellipse2D.Float(67, 45, 2, 2));
        g.fill(new Ellipse2D.Float(177, 64, 2, 2));

        var farShore = new Path2D.Float();
        farShore.moveTo(5, 101);
        farShore.curveTo(34, 88, 42, 105, 78, 99);
        farShore.curveTo(122, 102, 145, 108, 195, 91);
        farShore.lineTo(195, 155);
        farShore.lineTo(5, 155);
        farShore.closePath();
        g.setPaint(new GradientPaint(0, 94, new Color(0x4C3759), 0, 155, DEEP_WATER));
        g.fill(farShore);

        paintWater(g, sweep);
        g.setColor(SILHOUETTE);
        var headland = new Path2D.Float();
        headland.moveTo(5, 131);
        headland.curveTo(42, 123, 58, 152, 100, 155);
        headland.lineTo(5, 155);
        headland.closePath();
        g.fill(headland);
        paintPalm(g, 50, 69, 1f);
        paintPalm(g, 34, 87, .70f);
        g.setClip(previousClip);
        g.setStroke(ROUND_STROKE);
        g.setColor(alpha(ROSE, 115));
        g.draw(scene);
    }

    private static void paintWater(Graphics2D g, double sweep) {
        for (int line = 0; line < 6; line++) {
            int y = 106 + line * 7;
            int length = 11 + line * 5;
            g.setPaint(new GradientPaint(110 - length, y, alpha(ROSE, 0), 118, y, alpha(GOLD, 144 - line * 9), true));
            g.drawLine(110 - length, y, 122 + length, y);
        }
        g.setColor(alpha(FOAM, 103));
        g.drawLine(144, 121, 183, 121);
        g.drawLine(68, 127, 91, 127);
        g.drawLine(156, 142, 190, 142);
        if (sweep > 0) {
            int opacity = (int) (90 * Math.sin(sweep * Math.PI));
            float x = 56 + 110 * (float) sweep;
            g.setPaint(new RadialGradientPaint(x, 132, 28, new float[]{0f, 1f},
                    new Color[]{alpha(FOAM, opacity), alpha(FOAM, 0)}));
            g.fillRect(20, 107, 175, 45);
        }
    }

    private static void paintPalm(Graphics2D g, int x, int y, float scale) {
        var palm = (Graphics2D) g.create();
        try {
            palm.translate(x, y);
            palm.scale(scale, scale);
            var trunk = new Path2D.Float();
            trunk.moveTo(3, -1);
            trunk.curveTo(-9, 20, -9, 46, -3, 70);
            trunk.lineTo(4, 70);
            trunk.curveTo(-6, 43, -5, 22, 6, 0);
            trunk.closePath();
            palm.fill(trunk);
            frond(palm, -21, -2, -15, -15);
            frond(palm, -12, 16, -24, 4);
            frond(palm, 9, -18, 0, -20);
            frond(palm, 26, -4, 23, -15);
            frond(palm, 22, 17, 26, 3);
        } finally {
            palm.dispose();
        }
    }

    private static void frond(Graphics2D g, int endX, int endY, int bowX, int bowY) {
        var leaf = new Path2D.Float();
        leaf.moveTo(3, 3);
        leaf.quadTo(bowX, bowY, endX, endY);
        leaf.quadTo(bowX * .55f, bowY * .30f + 4, 3, 3);
        g.fill(leaf);
    }

    private static Color alpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }
}
