package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Point;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class BookCardTest {
    @Test
    void showsAndClearsHoverImmediatelyWhenMotionIsOff() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var surface = new MotionSurface();
            surface.setLayout(null);
            surface.setSize(40, 40);
            surface.setAnimationsEnabled(true);
            var card = new BookCard(0, Color.WHITE);
            card.setBackground(Color.BLACK);
            card.setBounds(0, 0, 40, 40);
            surface.add(card);
            surface.addNotify();
            try {
                card.setHovered(true);
                assertEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
                surface.setAnimationsEnabled(false);
                assertNotEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
                card.setHovered(false);
                assertEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
            } finally {
                surface.removeNotify();
            }
        });
    }

    @Test
    void clearsHoverImmediatelyOnInvalidationAndDoesNotRestoreItOnShow() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var surface = new MotionSurface();
            surface.setLayout(null);
            surface.setSize(40, 40);
            var card = new BookCard(0, Color.WHITE);
            card.setBackground(Color.BLACK);
            card.setBounds(0, 0, 40, 40);
            surface.add(card);
            surface.addNotify();
            try {
                card.setHovered(true);
                assertNotEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
                surface.setAnimationsEnabled(true);
                card.clearHover();
                assertEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));

                surface.setAnimationsEnabled(false);
                card.setHovered(true);
                assertNotEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
                surface.setVisible(false);
                card.setHovered(true);
                surface.setVisible(true);
                assertEquals(Color.BLACK.getRGB(), paint(card).getRGB(20, 20));
            } finally {
                surface.removeNotify();
            }
        });
    }

    @Test
    void hitsTheCardUnderAChildAndChangesTargetWhenTheViewportScrolls() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = new JPanel(null);
            root.setSize(150, 100);
            var viewport = new JViewport();
            viewport.setBounds(0, 0, 130, 80);
            root.add(viewport);
            var contents = new JPanel(null);
            contents.setPreferredSize(new java.awt.Dimension(130, 180));
            viewport.setView(contents);
            var first = new BookCard(0, Color.WHITE);
            var second = new BookCard(0, Color.WHITE);
            first.setBounds(0, 0, 130, 70);
            second.setBounds(0, 90, 130, 70);
            contents.add(first);
            contents.add(second);
            first.add(new JLabel("Заголовок"), BorderLayout.CENTER);
            first.doLayout();
            viewport.doLayout();

            var pointer = new Point(40, 30);
            assertSame(first, HoverTracker.targetAt(root, pointer));
            assertNull(HoverTracker.targetAt(root, new Point(40, 95)));
            viewport.setViewPosition(new Point(0, 90));
            assertSame(second, HoverTracker.targetAt(root, pointer));
        });
    }

    private static BufferedImage paint(BookCard card) {
        var image = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            card.paint(graphics);
            return image;
        } finally {
            graphics.dispose();
        }
    }
}
