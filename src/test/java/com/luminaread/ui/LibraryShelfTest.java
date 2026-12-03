package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.service.LibraryStorageService;
import org.junit.jupiter.api.Test;

import javax.accessibility.AccessibleState;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LibraryShelfTest {
    @Test void shelfFiltersStayReadableAndFitBesideTheSidebar() throws Exception {
        var library = new LibraryStorageService();
        SwingUtilities.invokeAndWait(() -> {
            var shelf = new LibraryPanel(library, book -> {}, () -> {});
            var search = children(shelf).filter(JTextField.class::isInstance)
                    .map(JTextField.class::cast).findFirst().orElseThrow();
            var label = children(shelf).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                    .filter(candidate -> candidate.getLabelFor() == search).findFirst().orElseThrow();
            var filters = children(shelf).filter(JComboBox.class::isInstance)
                    .map(component -> (JComboBox<?>) component).toList();
            assertEquals(2, filters.size());
            var all = buttons(shelf, "Все книги").get(0);
            var favorites = buttons(shelf, "Избранное").get(0);
            assertTrue(all.getAccessibleContext().getAccessibleStateSet().contains(AccessibleState.CHECKED));
            favorites.doClick(0);
            assertFalse(all.getAccessibleContext().getAccessibleStateSet().contains(AccessibleState.CHECKED));

            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                shelf.applyTheme(theme);
                shelf.setSize(730, 610);
                layout(shelf);
                assertTrue(UiColors.contrast(label.getForeground(), theme.getBackdrop()) >= 4.5, theme.getId());
                assertTrue(UiColors.contrast(search.getForeground(), search.getBackground()) >= 4.5, theme.getId());
                assertSame(favorites, buttons(shelf, "Избранное").get(0));
                assertTrue(favorites.getAccessibleContext().getAccessibleStateSet().contains(AccessibleState.CHECKED));
                assertTrue(UiColors.contrast(favorites.getForeground(), favorites.getBackground()) >= 4.5, theme.getId());
                assertFits(shelf, label);
                assertFits(shelf, search);
                assertFits(shelf, buttons(shelf, "Коллекции…").get(0));
                for (JComboBox<?> combo : filters) {
                    assertFits(shelf, combo);
                    assertTrue(UiColors.contrast(combo.getForeground(), combo.getBackground()) >= 4.5, theme.getId());
                    assertPopupContrast(combo, theme.getId());
                }
            }
        });
    }

    @Test void browsingAndSearchingReachTheWholeShelfWithBoundedCards() throws Exception {
        List<Book> books = IntStream.range(0, 3000)
                .mapToObj(i -> new Book("Book " + i, "Author", "book-" + i, "TXT")).toList();
        var library = new LibraryStorageService() {
            @Override public List<Book> getFilteredBooks(String filter, String query, String sort, String collectionId) {
                return books.stream().filter(book -> book.getTitle().contains(query)).toList();
            }
        };
        var opened = new AtomicReference<Book>();
        SwingUtilities.invokeAndWait(() -> {
            var shelf = new LibraryPanel(library, opened::set, () -> {});
            var reads = buttons(shelf, "Читать");
            int perPage = reads.size();
            assertTrue(perPage > 1 && perPage < 50);
            assertEquals("Читать: «Book 0»", reads.get(0).getAccessibleContext().getAccessibleName());
            buttons(shelf, "Дальше").get(0).doClick(0);
            buttons(shelf, "Читать").get(0).doClick(0);
            assertSame(books.get(perPage), opened.get());

            Book last = books.get(2999);
            shelf.focusBook(last.getId());
            var lastPage = buttons(shelf, "Читать");
            lastPage.get(lastPage.size() - 1).doClick(0);
            assertSame(last, opened.get());

            var search = children(shelf).filter(JTextField.class::isInstance)
                    .map(JTextField.class::cast).findFirst().orElseThrow();
            search.setText("Book 1755");
            assertEquals(1, buttons(shelf, "Читать").size());
            buttons(shelf, "Читать").get(0).doClick(0);
            assertSame(books.get(1755), opened.get());
            search.setText("absent");
            assertTrue(buttons(shelf, "Читать").isEmpty());
            search.setText("");
            assertEquals(perPage, buttons(shelf, "Читать").size());
            assertFalse(buttons(shelf, "Назад").get(0).isEnabled());
        });
    }

    private static List<JButton> buttons(Container root, String name) {
        return children(root).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> name.equals(button.getText())).toList();
    }

    private static Stream<Component> children(Container root) {
        return Stream.of(root.getComponents()).flatMap(child -> child instanceof Container nested
                ? Stream.concat(Stream.of(child), children(nested)) : Stream.of(child));
    }

    private static <T> void assertPopupContrast(JComboBox<T> combo, String themeId) {
        var list = new JList<T>();
        T item = combo.getItemAt(0);
        for (boolean selected : List.of(false, true)) {
            Component entry = combo.getRenderer().getListCellRendererComponent(list, item, 0, selected, false);
            assertTrue(UiColors.contrast(entry.getForeground(), entry.getBackground()) >= 4.5, themeId);
        }
    }

    private static void assertFits(Container shelf, Component control) {
        var bounds = SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), shelf);
        assertTrue(bounds.width >= control.getPreferredSize().width, () -> "Narrow control: " + control.getName());
        assertTrue(shelf.getBounds().contains(bounds), () -> "Clipped control: " + control.getName());
        assertTrue(control.getParent().getBounds().getSize().height >= control.getY() + control.getHeight());
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) layout(container);
        }
    }
}
