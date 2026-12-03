package com.luminaread.ui;

import org.junit.jupiter.api.Test;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class MangaPageViewTest {
    @Test void errorLabelRetriesAndLoadedPageNavigates() throws Exception {
        AtomicInteger retry = new AtomicInteger(), left = new AtomicInteger(), right = new AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
            MangaPageView page = new MangaPageView(1, 120, MangaPanel.ALIGN_CENTER, 0, 8, true,
                    left::incrementAndGet, right::incrementAndGet, ignored -> retry.incrementAndGet());
            page.setSize(120, 200);
            ThemePalette theme = ThemePalette.byId(null);
            page.setError("Ошибка", theme);
            JLabel message = (JLabel) page.getComponent(0);
            click(message, 30);
            assertEquals(1, retry.get(), "Clicking the visible error text must trigger retry");
            page.setError("Ошибка повторной загрузки", theme);
            JButton retryButton = (JButton) page.getComponent(1);
            assertTrue(retryButton.isFocusable());
            assertEquals("Повторить загрузку страницы 1", retryButton.getAccessibleContext().getAccessibleName());
            pressSpace(retryButton, false);
            pressSpace(retryButton, true);
            assertEquals(2, retry.get(), "Space activates the retry button");
            page.setImage(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB), 120, MangaPanel.ALIGN_CENTER, 0, 8);
            assertFalse(message.isVisible());
            assertFalse(retryButton.isVisible());
            assertEquals(248, page.getPreferredSize().height);
            click(page, 10);
            click(page, 100);
            assertEquals(1, left.get());
            assertEquals(1, right.get());
        });
    }

    private static void pressSpace(JButton button, boolean released) {
        Object binding = button.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, released));
        assertNotNull(binding);
        button.getActionMap().get(binding).actionPerformed(new ActionEvent(button, ActionEvent.ACTION_PERFORMED, "Space"));
    }

    private static void click(java.awt.Component component, int x) {
        component.dispatchEvent(new MouseEvent(component, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(),
                0, x, 5, 1, false, MouseEvent.BUTTON1));
    }
}
