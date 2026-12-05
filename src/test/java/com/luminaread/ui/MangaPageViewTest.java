package com.luminaread.ui;

import org.junit.jupiter.api.Test;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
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
            page.setImage(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB));
            assertFalse(message.isVisible());
            assertFalse(retryButton.isVisible());
            assertEquals(248, page.getPreferredSize().height);
            click(page, 10);
            click(page, 100);
            assertEquals(1, left.get());
            assertEquals(1, right.get());
        });
    }

    @Test void drawsTheBottomOfTallPagesBeforeStartingTheNextAfterResize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var canvas = new MangaReaderCanvas();
            var scroll = new JScrollPane(canvas);
            var first = new MangaPageView(1, 500, MangaPanel.ALIGN_FIT_WIDTH, 0, 6, false, null, null, null);
            var second = new MangaPageView(2, 500, MangaPanel.ALIGN_FIT_WIDTH, 0, 6, false, null, null, null);
            canvas.add(first);
            canvas.add(second);
            layout(scroll, canvas, 260);

            var tall = new BufferedImage(10, 170, BufferedImage.TYPE_INT_RGB);
            var pixels = tall.createGraphics();
            try {
                pixels.setColor(Color.BLUE);
                pixels.fillRect(0, 160, 10, 10);
            } finally {
                pixels.dispose();
            }
            first.setImage(tall);
            second.setImage(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB));
            for (int width : new int[]{670, 280, 940}) {
                layout(scroll, canvas, width);
                int expectedHeight = first.getWidth() * 17 + 6;
                assertEquals(expectedHeight, first.getHeight());
                assertEquals(expectedHeight, second.getY());
                assertEquals(second.getY() + second.getHeight(), canvas.getHeight());
                assertEquals(Color.BLUE.getRGB(), pixel(canvas, first.getWidth() / 2, second.getY() - 11));
            }

            first.releaseImage();
            layout(scroll, canvas, 460);
            assertEquals(first.getWidth() * 17 + 6, second.getY(), "Unloaded pages keep their geometry");
        });
    }

    @Test void aSinglePageUsesTheViewportWidthEvenWhenItArrivesBeforeLayout() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var canvas = new MangaReaderCanvas();
            var scroll = new JScrollPane(canvas);
            var page = new MangaPageView(1, 500, MangaPanel.ALIGN_CENTER, 0, 0, true, null, null, null);
            canvas.add(page);
            page.setImage(new BufferedImage(10, 170, BufferedImage.TYPE_INT_RGB));
            layout(scroll, canvas, 280);
            assertEquals(page.getWidth() * 17, page.getHeight());
            layout(scroll, canvas, 780);
            assertEquals(500 * 17, page.getHeight());
        });
    }

    @Test void jumpingInTheScrollStartsTheVisiblePageWhileAnEarlierLoadIsStalled() throws Exception {
        var requests = new ArrayList<Integer>();
        var cancellations = new ArrayList<Integer>();
        var results = new HashMap<Integer, Consumer<BufferedImage>>();
        var viewport = new AtomicReference<JViewport>();
        var reader = new AtomicReference<MangaPageScroll>();
        SwingUtilities.invokeAndWait(() -> {
            var canvas = new MangaReaderCanvas();
            var scroll = new JScrollPane(canvas);
            viewport.set(scroll.getViewport());
            reader.set(new MangaPageScroll(scroll, 12, new MangaPageScroll.Position(0, 0),
                    (index, retry) -> new MangaPageView(index + 1, 500, MangaPanel.ALIGN_CENTER,
                            0, 0, false, retry, null, null),
                    (index, complete) -> {
                        requests.add(index);
                        results.put(index, complete);
                        return () -> cancellations.add(index);
                    }, ignored -> {}, ignored -> "Ошибка", () -> ThemePalette.byId(null)));
            layout(scroll, canvas, 500);
        });
        try {
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of(0), requests);
                var canvas = (MangaReaderCanvas) viewport.get().getView();
                viewport.get().setViewPosition(new Point(0, canvas.getComponent(6).getY()));
            });
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of(0, 6), requests);
                assertEquals(List.of(0), cancellations);
                results.get(0).accept(new BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB));
                var canvas = (MangaReaderCanvas) viewport.get().getView();
                assertFalse(((MangaPageView) canvas.getComponent(0)).hasImage());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> reader.get().close());
        }
        assertEquals(List.of(0, 6), cancellations);
    }

    private static void layout(JScrollPane scroll, MangaReaderCanvas canvas, int width) {
        scroll.setSize(width, 420);
        scroll.doLayout();
        scroll.getViewport().doLayout();
        canvas.doLayout();
    }

    private static int pixel(MangaReaderCanvas canvas, int x, int y) {
        var pixel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        var graphics = pixel.createGraphics();
        try {
            graphics.setClip(0, 0, 1, 1);
            graphics.translate(-x, -y);
            canvas.paint(graphics);
            return pixel.getRGB(0, 0);
        } finally {
            graphics.dispose();
        }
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
