package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.*;
import javax.swing.border.LineBorder;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TitleChapterBrowserTest {
    @Test
    void selectedChapterHasThemedKeyboardFocusAndOpensOnEnter() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JList<String> list = new JList<>(new String[]{"Глава 1", "Глава 2"});
            list.setSelectedIndex(1);
            List<Integer> opened = new ArrayList<>();
            var browser = new TitleChapterBrowser(list, new JLabel("Глав: 2"), null, opened::add,
                    new JButton("Скачать"), new JLabel(), () -> {});
            JRootPane root = new JRootPane();
            root.setContentPane(browser);
            assertEquals("Главы", list.getAccessibleContext().getAccessibleName());

            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                browser.applyTheme(theme);
                JLabel row = (JLabel) list.getCellRenderer().getListCellRendererComponent(
                        list, "Глава 2", 1, true, true);
                assertTrue(UiColors.contrast(row.getForeground(), row.getBackground()) >= 4.5);
                LineBorder outline = assertInstanceOf(LineBorder.class, row.getBorder());
                assertTrue(UiColors.contrast(outline.getLineColor(), row.getBackground()) >= 3);

                FocusCue.setKeyboard(root, false);
                list.getCellRenderer().getListCellRendererComponent(list, "Глава 2", 1, true, true);
                assertFalse(row.getBorder() instanceof LineBorder);
                FocusCue.setKeyboard(root, true);
            }

            Object enter = list.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
            assertNotNull(enter);
            list.getActionMap().get(enter).actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, "Enter"));
            assertEquals(List.of(1), opened);
        });
    }

    @Test
    void doubleClickOpensOnlyTheChapterUnderThePointer() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JList<String> list = new JList<>(new String[]{"Первая", "Вторая"});
            list.setSize(200, 200);
            List<Integer> opened = new ArrayList<>();
            new TitleChapterBrowser(list, new JLabel(), null, opened::add,
                    new JButton("Скачать"), new JLabel(), () -> {});

            doubleClick(list, 150, MouseEvent.BUTTON1);
            doubleClick(list, 48, MouseEvent.BUTTON3);
            doubleClick(list, 48, MouseEvent.BUTTON1);

            assertEquals(List.of(1), opened);
        });
    }

    private static void doubleClick(JList<?> list, int y, int button) {
        list.dispatchEvent(new MouseEvent(list, MouseEvent.MOUSE_CLICKED,
                0, 0, 10, y, 2, false, button));
    }
}
