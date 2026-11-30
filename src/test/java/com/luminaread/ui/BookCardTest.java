package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class BookCardTest {
    @Test
    void showsKeyboardOutlineImmediatelyAndSkipsTheBackgroundFadeWithReducedMotion() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var surface = new MotionSurface();
            surface.setLayout(null);
            surface.setSize(40, 40);
            surface.setAnimationsEnabled(true);
            var card = new BookCard(0, Color.WHITE, Color.WHITE);
            card.setBackground(Color.BLACK);
            card.setBounds(0, 0, 40, 40);
            var action = new JButton("Читать");
            card.add(action, BorderLayout.EAST);
            card.trackInteraction();
            surface.add(card);
            surface.addNotify();
            try {
                for (var listener : action.getFocusListeners()) {
                    listener.focusGained(new FocusEvent(action, FocusEvent.FOCUS_GAINED));
                }
                var start = paint(card);
                assertEquals(Color.WHITE.getRGB(), start.getRGB(20, 1));
                assertEquals(Color.BLACK.getRGB(), start.getRGB(20, 20));

                surface.setAnimationsEnabled(false);
                var reduced = paint(card);
                assertEquals(Color.WHITE.getRGB(), reduced.getRGB(20, 1));
                assertNotEquals(Color.BLACK.getRGB(), reduced.getRGB(20, 20));
            } finally {
                surface.removeNotify();
            }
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
