package com.luminaread.ui;

import javax.swing.Icon;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** Scales the source during painting to avoid allocating a second page image when zooming. */
record PdfPageIcon(BufferedImage image, int width, int height) implements Icon {
    static PdfPageIcon scaled(BufferedImage image, double factor) {
        return new PdfPageIcon(image, Math.max(1, (int) (image.getWidth() * factor)),
                Math.max(1, (int) (image.getHeight() * factor)));
    }

    static long bytes(BufferedImage image) {
        return 4L * image.getWidth() * image.getHeight();
    }

    @Override public int getIconWidth() { return width; }

    @Override public int getIconHeight() { return height; }

    @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, x, y, width, height, null);
        } finally {
            g.dispose();
        }
    }
}
