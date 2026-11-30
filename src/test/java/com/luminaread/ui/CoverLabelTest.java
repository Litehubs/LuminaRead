package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.ImageIcon;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class CoverLabelTest {
    @Test
    void showsTheCoverImmediatelyWhenMotionIsDisabledDuringTheFade() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var surface = new MotionSurface();
            surface.setLayout(null);
            surface.setSize(32, 32);
            surface.setAnimationsEnabled(true);
            var cover = new CoverLabel("");
            cover.setBackground(Color.BLACK);
            cover.setBounds(0, 0, 32, 32);
            surface.add(cover);
            var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                graphics.setColor(Color.YELLOW);
                graphics.fillRect(0, 0, 32, 32);
            } finally {
                graphics.dispose();
            }

            var icon = new ImageIcon(image);
            surface.addNotify();
            try {
                cover.setCover(icon);
                assertNotEquals(Color.YELLOW.getRGB(), paintedColor(cover));
                surface.setAnimationsEnabled(false);
                assertEquals(Color.YELLOW.getRGB(), paintedColor(cover));
            } finally {
                surface.removeNotify();
            }
        });
    }

    private static int paintedColor(CoverLabel cover) {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            cover.paint(graphics);
            return image.getRGB(16, 16);
        } finally {
            graphics.dispose();
        }
    }
}
