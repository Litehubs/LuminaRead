package com.luminaread.ui;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

enum SidebarIcon implements Icon {
    BRAND, CONTINUE, LIBRARY, DOWNLOAD, RANOBE, MANGA, NOTES, SETTINGS;

    private static final int SIZE = 16;
    private static final BasicStroke STROKE = new BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    @Override public int getIconWidth() { return SIZE; }

    @Override public int getIconHeight() { return SIZE; }

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
        Graphics2D icon = (Graphics2D) graphics.create(x, y, SIZE, SIZE);
        try {
            icon.setColor(component.getForeground());
            icon.setStroke(STROKE);
            icon.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            switch (this) {
                case BRAND -> {
                    path(icon, 8, 4, 5, 2.5f, 1.5f, 2.5f, 1.5f, 12, 5, 12, 8, 13.5f);
                    path(icon, 8, 4, 11, 2.5f, 14.5f, 2.5f, 14.5f, 12, 11, 12, 8, 13.5f);
                    icon.drawLine(8, 4, 8, 13);
                }
                case CONTINUE -> path(icon, 4, 14, 4, 2, 12, 2, 12, 14, 8, 11, 4, 14);
                case LIBRARY -> {
                    icon.drawRoundRect(2, 2, 3, 12, 1, 1);
                    icon.drawRoundRect(5, 2, 4, 12, 1, 1);
                    path(icon, 9, 3, 12, 2, 15, 13, 12, 14, 9, 3);
                    icon.drawLine(6, 11, 8, 11);
                }
                case DOWNLOAD -> {
                    icon.drawLine(8, 2, 8, 10);
                    path(icon, 5, 7, 8, 10, 11, 7);
                    path(icon, 2, 10, 2, 14, 14, 14, 14, 10);
                }
                case RANOBE -> {
                    icon.drawRoundRect(3, 2, 10, 12, 2, 2);
                    icon.drawLine(6, 5, 10, 5);
                    icon.drawLine(6, 8, 10, 8);
                    icon.drawLine(6, 11, 9, 11);
                }
                case MANGA -> {
                    icon.drawRoundRect(2, 2, 12, 12, 2, 2);
                    icon.drawLine(2, 8, 14, 8);
                    icon.drawLine(8, 2, 8, 8);
                    path(icon, 4, 12, 7, 10, 10, 12);
                }
                case NOTES -> {
                    path(icon, 5, 3, 3, 5, 3, 7, 5, 7);
                    path(icon, 10, 3, 8, 5, 8, 7, 10, 7);
                    icon.drawLine(3, 10, 13, 10);
                    icon.drawLine(3, 13, 11, 13);
                }
                case SETTINGS -> {
                    slider(icon, 4, 5);
                    slider(icon, 8, 11);
                    slider(icon, 12, 7);
                }
            }
        } finally {
            icon.dispose();
        }
    }

    private static void path(Graphics2D graphics, float x, float y, float... points) {
        Path2D.Float path = new Path2D.Float();
        path.moveTo(x, y);
        for (int i = 0; i < points.length; i += 2) {
            path.lineTo(points[i], points[i + 1]);
        }
        graphics.draw(path);
    }

    private static void slider(Graphics2D graphics, int y, int handle) {
        graphics.drawLine(2, y, handle - 2, y);
        graphics.drawLine(handle + 2, y, 14, y);
        graphics.drawLine(handle, y - 1, handle, y + 1);
    }
}
