package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SidebarPanelTest {
    @Test
    void clearingHoverLeavesOnlyTheSelectedSectionHighlight() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var sidebar = new SidebarPanel(section -> {});
            sidebar.addSection("LIBRARY", "Моя библиотека", SidebarIcon.LIBRARY);
            sidebar.addSection("SETTINGS", "Настройки и загрузки", SidebarIcon.SETTINGS);
            sidebar.applyTheme(ThemePalette.byId("DAY_PAPER"));
            sidebar.setSize(sidebar.getPreferredSize());
            layout(sidebar);
            sidebar.addNotify();
            try {
                var buttons = new ArrayList<JButton>();
                collectButtons(sidebar, buttons);
                JButton library = buttons.get(0);
                JButton settings = buttons.get(1);
                var hovered = (HoverTracker.Target) library;
                int idle = rowFill(library);
                hovered.setHovered(true);
                assertNotEquals(idle, rowFill(library));

                sidebar.select("SETTINGS");
                hovered.clearHover();
                assertEquals(idle, rowFill(library));
                assertNotEquals(idle, rowFill(settings));
                assertTrue(settings.isSelected());
            } finally {
                sidebar.removeNotify();
            }
        });
    }

    @Test
    void themeChangesKeepTheSameNavigationButtonsAndKeyboardActions() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var opened = new ArrayList<String>();
            var sidebar = new SidebarPanel(opened::add);
            sidebar.addSection("LIBRARY", "Моя библиотека", SidebarIcon.LIBRARY);
            sidebar.addSection("SETTINGS", "Настройки и загрузки", SidebarIcon.SETTINGS);
            sidebar.select("LIBRARY");
            sidebar.applyTheme(ThemePalette.byId("DAY_PAPER"));

            var buttons = new ArrayList<JButton>();
            collectButtons(sidebar, buttons);
            JButton library = buttons.get(0);
            JButton settings = buttons.get(1);
            assertTrue(library.isSelected());
            assertTrue(settings.isFocusable());
            pressSpace(settings, false);
            pressSpace(settings, true);
            assertEquals(List.of("SETTINGS"), opened);

            sidebar.select("SETTINGS");
            sidebar.applyTheme(ThemePalette.byId("NORD_TWILIGHT"));
            sidebar.setSize(sidebar.getPreferredSize());
            layout(sidebar);
            buttons.clear();
            collectButtons(sidebar, buttons);
            assertSame(settings, buttons.get(1));
            assertFalse(library.isSelected());
            assertTrue(settings.isSelected());
            assertEquals("Текущий раздел", settings.getAccessibleContext().getAccessibleDescription());
            assertEquals(-1, settings.getFont().canDisplayUpTo(settings.getText()));
            assertTrue(settings.getWidth() >= settings.getPreferredSize().width);
        });
    }

    private static void pressSpace(JButton button, boolean release) {
        var binding = button.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, release));
        assertNotNull(binding);
        var action = button.getActionMap().get(binding);
        assertNotNull(action);
        action.actionPerformed(new ActionEvent(button, ActionEvent.ACTION_PERFORMED, "space"));
    }

    private static void collectButtons(Container root, List<JButton> buttons) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton button) buttons.add(button);
            else if (child instanceof Container container) collectButtons(container, buttons);
        }
    }

    private static int rowFill(JButton button) {
        var image = new BufferedImage(button.getWidth(), button.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            button.paint(graphics);
            return image.getRGB(8, button.getHeight() / 2);
        } finally {
            graphics.dispose();
        }
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) layout(container);
        }
    }
}
