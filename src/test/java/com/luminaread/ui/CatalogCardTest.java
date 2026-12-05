package com.luminaread.ui;

import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class CatalogCardTest {
    @Test void catalogThemeChangesKeepCoversAndReadableControls() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var source = new JComboBox<>(new String[]{"Все источники", "MangaDex"});
            var category = new JComboBox<>(new String[]{"Популярное", "История", "На устройстве"});
            var filters = CatalogExploreView.filters(category, source, new JButton("Очистить историю"), 2);
            var results = new JPanel();
            AtomicBoolean opened = new AtomicBoolean();
            var icon = new ImageIcon(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB));
            JPanel card = CatalogCard.create("Название", "Источник", "Описание", 20, "Открыть",
                    ThemePalette.byId(null), cover -> cover.setCover(icon), () -> opened.set(true), null, null);
            results.add(card);
            var query = new JTextField();
            var search = new JButton("Поиск");
            var status = new JLabel("Готово");
            var view = new CatalogExploreView("Манга", new JButton("Войти"), filters, query, search,
                    new FavoriteUpdates(false, language -> java.util.List.of()), results, status);
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                view.applyTheme(theme);
                assertSame(card, results.getComponent(0));
                assertSame(icon, find(card, CoverLabel.class).getIcon());
                assertEquals(theme.getCardBackground(), card.getBackground());
                assertReadable(query.getForeground(), query.getBackground());
                assertReadable(search.getForeground(), search.getBackground());
                assertReadable(status.getForeground(), theme.getBackground());
                Color badge = findLabel(card, "Источник").getForeground();
                assertReadable(badge, card.getBackground());
                assertReadable(badge, paintArrivalBackground((BookCard) card));
                JTextArea description = find(card, JTextArea.class);
                assertReadable(description.getSelectedTextColor(), description.getSelectionColor());
                Component selected = source.getRenderer().getListCellRendererComponent(
                        new JList<>(), "MangaDex", 1, true, true);
                assertReadable(selected.getForeground(), selected.getBackground());
            }
            JButton onDevice = MangaDetailsRaceTest.Probe.findButton(filters, "На устройстве");
            assertNotNull(onDevice);
            onDevice.doClick(0);
            assertEquals("На устройстве", category.getSelectedItem());
            assertFalse(onDevice.isEnabled());
            category.setSelectedIndex(0);
            assertTrue(onDevice.isEnabled());

            JButton open = find(card, JButton.class);
            assertEquals("Открыть — Название", open.getAccessibleContext().getAccessibleName());
            open.doClick();
            assertTrue(opened.get());
        });
    }

    @Test void opensSelectedItemAndPassesCoverToLoader() throws Exception {
        AtomicBoolean opened = new AtomicBoolean();
        JLabel[] cover = new JLabel[1];
        SwingUtilities.invokeAndWait(() -> {
            JPanel card = CatalogCard.create("Title", "Source", "A long description", 6,
                    "Open", ThemePalette.byId(null), label -> cover[0] = label, () -> opened.set(true), null, null);
            assertNotNull(cover[0]);
            assertEquals("A long...", find(card, JTextArea.class).getText());
            find(card, JButton.class).doClick();
        });
        assertTrue(opened.get());
    }

    @Test void catalogMetadataIsDisplayedAsPlainText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String markup = "<html><b>Remote title</b>";
            JPanel card = CatalogCard.create(markup, "Source", "", 6, "Open",
                    ThemePalette.byId(null), label -> {}, () -> {}, null, null);
            JLabel title = findLabel(card, markup);
            assertNotNull(title);
            assertNull(title.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey));
        });
    }

    @Test void removingSavedEntryPersistsItAndRestoresListOnDiskFailure() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var history = new java.util.LinkedHashMap<String, String>();
            history.put("first", "First");
            history.put("second", "Second");
            var saved = new java.util.LinkedHashMap<String, String>();
            var refreshed = new AtomicBoolean();
            JPanel card = CatalogCard.create("First", "Source", "", 6, "Open",
                    ThemePalette.byId(null), label -> {}, () -> {}, "Убрать из истории", () ->
                            CatalogListControls.edit(new JPanel(), history, () -> history.remove("first"),
                                    () -> saved.putAll(history), () -> refreshed.set(true)));

            JButton remove = MangaDetailsRaceTest.Probe.findButton(card, "Убрать из истории");
            assertNotNull(remove);
            remove.doClick();
            assertEquals(java.util.Map.of("second", "Second"), history);
            assertEquals(history, saved);
            assertTrue(refreshed.get());

            CatalogListControls.edit(card, history, history::clear, () -> {
                throw new java.io.UncheckedIOException(new java.io.IOException("simulated write failure"));
            }, () -> fail("A failed save must not refresh the list"));
            assertEquals(saved, history);
        });
    }

    private static JLabel findLabel(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JLabel label && text.equals(label.getText())) return label;
            if (child instanceof Container nested) {
                JLabel match = findLabel(nested, text);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void assertReadable(Color foreground, Color background) {
        assertTrue(UiColors.contrast(foreground, background) >= 4.5,
                () -> "Insufficient contrast: " + foreground + " on " + background);
    }

    private static Color paintArrivalBackground(BookCard card) {
        card.setSize(180, 100);
        card.setArrival(1);
        BufferedImage image = new BufferedImage(180, 100, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            card.paint(graphics);
            return new Color(image.getRGB(24, 4));
        } finally {
            graphics.dispose();
            card.setArrival(0);
        }
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = find(nested, type);
                if (found != null) return found;
            }
        }
        return null;
    }
}
