package com.luminaread.ui;

import com.luminaread.parser.PdfTextLayer;
import com.luminaread.service.PdfOcrCache;
import com.luminaread.service.PdfSource;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfViewerTest {
    @Test
    void pageTurnKeysWorkFromTheFocusedSheet(@TempDir Path temp) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var requests = new ArrayList<Integer>();
            var viewer = new PdfViewer(requests::add, new PdfOcrCache(temp.resolve("ocr")));
            viewer.open(Path.of("navigation-test.pdf"), 5, 2);
            try {
                var sheet = find(viewer, JLabel.class, "Страница PDF");
                for (int key : new int[]{KeyEvent.VK_LEFT, KeyEvent.VK_PAGE_UP, KeyEvent.VK_RIGHT,
                        KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_SPACE}) {
                    var binding = sheet.getInputMap().get(KeyStroke.getKeyStroke(key, 0));
                    var action = sheet.getActionMap().get(binding);
                    assertNotNull(action, "No focused sheet binding for " + KeyEvent.getKeyText(key));
                    action.actionPerformed(new ActionEvent(sheet, ActionEvent.ACTION_PERFORMED, ""));
                }
                assertEquals(List.of(1, 1, 3, 3, 3), requests);
            } finally {
                viewer.close();
            }
        });
    }

    @Test
    void speechReadsTheCurrentPdfPageFromEmbeddedTextOrOcrCache(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("mixed.pdf");
        try (var document = new PDDocument()) {
            var textPage = new PDPage();
            document.addPage(textPage);
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            try (var stream = new PDPageContentStream(document, textPage)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                stream.newLineAtOffset(30, 700);
                stream.showText("First page text");
                stream.endText();
            }
            document.save(file.toFile());
        }
        var cache = new PdfOcrCache(temp.resolve("ocr"));
        cache.open(PdfSource.open(file).fingerprint(), 3)
                .save(1, new PdfTextLayer.Page("Recognized second page", List.of()));

        var canceled = new CompletableFuture<PdfTextTools.SpeechText>();
        var embedded = new CompletableFuture<PdfTextTools.SpeechText>();
        var cached = new CompletableFuture<PdfTextTools.SpeechText>();
        var blank = new CompletableFuture<PdfTextTools.SpeechText>();
        PdfViewer[] viewer = new PdfViewer[1];
        SwingUtilities.invokeAndWait(() -> {
            viewer[0] = new PdfViewer(page -> {}, cache);
            viewer[0].open(file, 3, 0);
            viewer[0].readSpeechText(canceled::complete);
            assertTrue(viewer[0].cancelSpeechText());
            viewer[0].readSpeechText(embedded::complete);
        });
        try {
            assertEquals("First page text", embedded.get(10, TimeUnit.SECONDS).text().strip());
            assertFalse(canceled.isDone());
            SwingUtilities.invokeAndWait(() -> {
                viewer[0].showPage(1);
                viewer[0].readSpeechText(cached::complete);
                viewer[0].showPage(2);
                viewer[0].readSpeechText(blank::complete);
            });
            assertEquals("Recognized second page", cached.get(10, TimeUnit.SECONDS).text());
            var noText = blank.get(10, TimeUnit.SECONDS);
            assertTrue(noText.text().isEmpty());
            assertTrue(noText.status().contains("запустите распознавание"));
        } finally {
            SwingUtilities.invokeAndWait(viewer[0]::close);
        }
    }

    @Test
    void pageFieldValidatesAndFollowsNavigation(@TempDir Path temp) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var requests = new ArrayList<Integer>();
            var viewer = new PdfViewer(requests::add, new PdfOcrCache(temp.resolve("ocr")));
            viewer.open(Path.of("navigation-test.pdf"), 5000, 7);
            try {
                var field = find(viewer, JTextField.class, "Номер страницы PDF");
                var total = find(viewer, JLabel.class, "Всего страниц PDF");
                var go = find(viewer, JButton.class, "Перейти к странице PDF");
                var thumbnails = find(viewer, JList.class, "Миниатюры PDF");
                assertEquals("8", field.getText());
                assertEquals("/ 5000", total.getText());
                assertEquals(7, thumbnails.getSelectedIndex());

                for (String invalid : List.of("", "0", "5001", "3,5", "99999999999")) {
                    field.setText(invalid);
                    field.postActionEvent();
                    assertEquals("Введите номер страницы от 1 до 5000",
                            field.getAccessibleContext().getAccessibleDescription());
                    assertTrue(requests.isEmpty());
                    assertEquals(7, thumbnails.getSelectedIndex());
                }

                var escape = field.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
                field.getActionMap().get(escape).actionPerformed(new ActionEvent(field, 0, ""));
                assertEquals("8", field.getText());
                assertEquals(field.getToolTipText(), field.getAccessibleContext().getAccessibleDescription());

                field.setText(" 5000 ");
                field.postActionEvent();
                viewer.showPage(requests.get(0));
                assertEquals("5000", field.getText());
                assertEquals(4999, thumbnails.getSelectedIndex());
                field.postActionEvent();
                assertEquals(List.of(4999), requests);

                field.setText("1");
                go.doClick(0);
                viewer.showPage(requests.get(1));
                assertEquals(List.of(4999, 0), requests);
                assertEquals("1", field.getText());
                assertEquals(0, thumbnails.getSelectedIndex());
            } finally {
                viewer.close();
            }
        });
    }

    @Test
    void zoomKeepsTheVisiblePageCenterAndFitModesClearUnneededScrollbars(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("page.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage(new PDRectangle(480, 720)));
            document.save(file.toFile());
        }

        var rendered = new CountDownLatch(1);
        PdfViewer[] viewer = new PdfViewer[1];
        SwingUtilities.invokeAndWait(() -> {
            viewer[0] = new PdfViewer(page -> {}, new PdfOcrCache(temp.resolve("ocr")));
            viewer[0].setSize(720, 520);
            viewer[0].doLayout();
            var sheet = find(viewer[0], JLabel.class, "Страница PDF");
            sheet.addPropertyChangeListener("icon", event -> {
                if (event.getNewValue() instanceof PdfPageIcon) rendered.countDown();
            });
            viewer[0].open(file, 1, 0);
        });

        try {
            assertTrue(rendered.await(20, TimeUnit.SECONDS), "PDF page was not rendered");
            SwingUtilities.invokeAndWait(() -> {
                var sheet = find(viewer[0], JLabel.class, "Страница PDF");
                var viewport = (JViewport) sheet.getParent().getParent();
                var scroll = (JScrollPane) viewport.getParent();
                JComboBox<?> zoom = find(viewer[0], JComboBox.class, "Масштаб PDF");
                assertFalse(scroll.getHorizontalScrollBar().isVisible());
                assertFalse(scroll.getVerticalScrollBar().isVisible());
                assertEquals(0.5, centerX(sheet, viewport), 0.01);
                assertEquals(0.5, centerY(sheet, viewport), 0.01);

                selectZoom(zoom, "200%");
                assertTrue(scroll.getHorizontalScrollBar().isVisible());
                assertTrue(scroll.getVerticalScrollBar().isVisible());
                assertEquals(0.5, centerX(sheet, viewport), 0.01);
                assertEquals(0.5, centerY(sheet, viewport), 0.01);

                viewport.setViewPosition(new Point(120, 420));
                double x = centerX(sheet, viewport);
                double y = centerY(sheet, viewport);
                selectZoom(zoom, "150%");
                assertEquals(x, centerX(sheet, viewport), 0.01);
                assertEquals(y, centerY(sheet, viewport), 0.01);

                selectZoom(zoom, "По ширине");
                assertFalse(scroll.getHorizontalScrollBar().isVisible());
                assertTrue(scroll.getVerticalScrollBar().isVisible());
                int fittedWidth = sheet.getIcon().getIconWidth();
                selectZoom(zoom, "По странице");
                assertFalse(scroll.getHorizontalScrollBar().isVisible());
                assertFalse(scroll.getVerticalScrollBar().isVisible());
                selectZoom(zoom, "По ширине");
                assertEquals(fittedWidth, sheet.getIcon().getIconWidth());
            });
        } finally {
            SwingUtilities.invokeAndWait(viewer[0]::close);
        }
    }

    @Test
    void jumpingToAShortSheetKeepsItCurrentWhenScrollingOrZooming(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("wide.pdf");
        try (var document = new PDDocument()) {
            for (int page = 0; page < 10; page++) document.addPage(new PDPage(new PDRectangle(1600, 200)));
            document.save(file.toFile());
        }

        var laidOut = new CountDownLatch(1);
        var requests = new ArrayList<Integer>();
        PdfViewer[] viewer = new PdfViewer[1];
        SwingUtilities.invokeAndWait(() -> {
            viewer[0] = new PdfViewer(requests::add, new PdfOcrCache(temp.resolve("ocr")));
            viewer[0].setSize(700, 500);
            viewer[0].doLayout();
            viewer[0].open(file, 10, 4);
            find(viewer[0], JCheckBox.class, "Вертикальная прокрутка").doClick(0);
            viewer[0].doLayout();
            var strip = find(viewer[0], JScrollPane.class, "Область непрерывного просмотра PDF");
            strip.getViewport().addChangeListener(event -> {
                if (strip.getViewport().getViewSize().height > 700) laidOut.countDown();
            });
        });

        try {
            assertTrue(laidOut.await(20, TimeUnit.SECONDS), "Continuous PDF was not laid out");
            SwingUtilities.invokeAndWait(() -> {
                var strip = find(viewer[0], JScrollPane.class, "Область непрерывного просмотра PDF");
                var field = find(viewer[0], JTextField.class, "Номер страницы PDF");
                var zoom = find(viewer[0], JComboBox.class, "Масштаб PDF");
                int y = strip.getVerticalScrollBar().getValue();
                assertTrue(y > 0);
                strip.getVerticalScrollBar().setValue(y + 1);
                assertEquals("5", field.getText());
                selectZoom(zoom, "150%");
                assertEquals("5", field.getText());
                assertTrue(requests.isEmpty());
                field.postActionEvent();
                strip.getVerticalScrollBar().setValue(0);
                assertEquals(List.of(0), requests);
                assertEquals("1", field.getText());
            });
        } finally {
            SwingUtilities.invokeAndWait(viewer[0]::close);
        }
    }

    private static double centerX(JLabel sheet, JViewport viewport) {
        return (viewport.getViewRect().getCenterX() - sheet.getX()) / sheet.getWidth();
    }

    private static double centerY(JLabel sheet, JViewport viewport) {
        return (viewport.getViewRect().getCenterY() - sheet.getY()) / sheet.getHeight();
    }

    private static void selectZoom(JComboBox<?> control, String label) {
        for (int index = 0; index < control.getItemCount(); index++) {
            if (label.equals(control.getItemAt(index).toString())) {
                control.setSelectedIndex(index);
                return;
            }
        }
        throw new AssertionError("Missing zoom mode " + label);
    }

    private static <T extends JComponent> T find(Container parent, Class<T> type, String name) {
        for (var child : parent.getComponents()) {
            if (type.isInstance(child)) {
                T control = type.cast(child);
                if (name.equals(control.getAccessibleContext().getAccessibleName())) return control;
            }
            if (child instanceof Container group) {
                T match = find(group, type, name);
                if (match != null) return match;
            }
        }
        return null;
    }
}
