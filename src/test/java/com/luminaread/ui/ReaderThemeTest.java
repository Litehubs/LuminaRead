package com.luminaread.ui;

import com.luminaread.service.PdfOcrCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JRootPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.LineBorder;
import java.awt.Color;
import java.awt.Container;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReaderThemeTest {
    @Test
    void pdfControlsAndThumbnailFocusFollowTheActivePalette(@TempDir Path temp) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var viewer = new PdfViewer(page -> {}, new PdfOcrCache(temp.resolve("ocr")));
            var root = new JRootPane();
            root.getContentPane().add(viewer);
            viewer.open(Path.of("theme-test.pdf"), 1, 0);
            viewer.setThumbnailsVisible(true);
            try {
                var pageNumber = find(viewer, JTextField.class, "Номер страницы PDF");
                var pageTotal = find(viewer, JLabel.class, "Всего страниц PDF");
                JComboBox<?> zoom = find(viewer, JComboBox.class, "Масштаб PDF");
                JList<?> thumbnails = find(viewer, JList.class, "Миниатюры PDF");
                assertNotNull(pageNumber);
                assertNotNull(pageTotal);
                assertNotNull(zoom);
                assertNotNull(thumbnails);
                for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                    viewer.applyTheme(theme);
                    assertReadable(theme, pageNumber.getForeground(), pageNumber.getBackground());
                    assertReadable(theme, pageTotal.getForeground(), pageTotal.getParent().getParent().getBackground());
                    assertZoomContrast(zoom, theme);
                    assertThumbnailFocus(root, thumbnails, theme);
                }
            } finally {
                viewer.close();
            }
        });
    }

    private static <T> void assertZoomContrast(JComboBox<T> zoom, ThemePalette theme) {
        assertReadable(theme, zoom.getForeground(), zoom.getBackground());
        var popup = new JList<T>();
        for (int index = 0; index < zoom.getItemCount(); index++) {
            for (boolean selected : new boolean[]{false, true}) {
                var row = zoom.getRenderer().getListCellRendererComponent(popup, zoom.getItemAt(index),
                        index, selected, selected);
                assertReadable(theme, row.getForeground(), row.getBackground());
            }
        }
    }

    private static <T> void assertThumbnailFocus(JRootPane root, JList<T> list, ThemePalette theme) {
        T page = list.getModel().getElementAt(0);
        for (boolean selected : new boolean[]{false, true}) {
            FocusCue.setKeyboard(root, true);
            var row = (JLabel) list.getCellRenderer().getListCellRendererComponent(list, page, 0, selected, true);
            assertReadable(theme, row.getForeground(), row.getBackground());
            var outline = assertInstanceOf(LineBorder.class, row.getBorder());
            assertEquals(row.getForeground(), outline.getLineColor());
            FocusCue.setKeyboard(root, false);
            row = (JLabel) list.getCellRenderer().getListCellRendererComponent(list, page, 0, selected, true);
            assertFalse(row.getBorder() instanceof LineBorder, theme.getId());
        }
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

    private static void assertReadable(ThemePalette theme, Color foreground, Color background) {
        assertTrue(UiColors.contrast(foreground, background) >= 4.5,
                () -> theme.getId() + " contrast for " + foreground + " on " + background);
    }
}
