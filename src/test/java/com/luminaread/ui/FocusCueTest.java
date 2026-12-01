package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;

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
        });
    }
}
