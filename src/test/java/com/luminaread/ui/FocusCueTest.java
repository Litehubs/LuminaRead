package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JRootPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FocusCueTest {
    @Test
    void pointerInputHidesTheOutlineWithoutMovingFocusAndKeyboardRestoresIt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var window = new JRootPane();
            var button = new JButton("Скачать книги") {
                @Override public boolean isFocusOwner() { return true; }
            };
            window.getContentPane().add(button);
            assertTrue(FocusCue.visible(button));

            FocusCue.setKeyboard(window, false);
            assertFalse(FocusCue.visible(button));
            assertTrue(button.isFocusOwner());
            assertTrue(button.isFocusable());

            FocusCue.setKeyboard(window, true);
            assertTrue(FocusCue.visible(button));
            button.setEnabled(false);
            assertFalse(FocusCue.visible(button));
            button.setEnabled(true);
            button.setVisible(false);
            assertFalse(FocusCue.visible(button));
            button.setVisible(true);
            assertTrue(FocusCue.visible(button));
        });
    }

    @Test
    void searchFieldPaintsAnExtraBorderForKeyboardFocusInEveryTheme() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = new JRootPane();
            var field = new JTextField("Поиск") {
                @Override public boolean isFocusOwner() { return true; }
            };
            root.getContentPane().add(field);
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                ModernUiFactory.styleTextField(field, theme);
                FocusCue.setKeyboard(root, true);
                assertEquals(theme.getTextPrimary(), innerBorder(field));
                FocusCue.setKeyboard(root, false);
                assertEquals(theme.getCardBackground(), innerBorder(field));
            }
        });
    }

    private static Color innerBorder(JTextField field) {
        var image = new BufferedImage(120, 34, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(field.getBackground());
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            field.getBorder().paintBorder(field, graphics, 0, 0, image.getWidth(), image.getHeight());
            return new Color(image.getRGB(60, 1));
        } finally {
            graphics.dispose();
        }
    }
}
