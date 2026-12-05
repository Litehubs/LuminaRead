package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import com.luminaread.service.LibraryNotes;
import com.luminaread.service.LibraryStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LibraryAuditTest {
    @Test void reimportReplacesAndRemovesCoverWithTheSameBookId(@TempDir Path folder) throws Exception {
        Path book = folder.resolve("cover.fb2");
        var library = inProfile(folder, LibraryStorageService::new);
        Files.writeString(book, fb2(cover(Color.RED)));
        Book first = library.importBookFile(book.toFile(), false);
        var red = ModernUiFactory.getOrCreateBookCoverIcon(first, 40, 60);
        assertEquals(Color.RED.getRGB(), ((BufferedImage) red.getImage()).getRGB(20, 30));
        assertSame(red, ModernUiFactory.getOrCreateBookCoverIcon(first, 40, 60));

        Files.writeString(book, fb2(cover(Color.BLUE)));
        Book changed = library.importBookFile(book.toFile(), false);
        assertEquals(first.getId(), changed.getId());
        var blue = ModernUiFactory.getOrCreateBookCoverIcon(changed, 40, 60);
        assertEquals(Color.BLUE.getRGB(), ((BufferedImage) blue.getImage()).getRGB(20, 30));

        Files.writeString(book, fb2(""));
        Book noCover = library.importBookFile(book.toFile(), false);
        assertNull(noCover.getCoverImage());
        assertNotSame(blue, ModernUiFactory.getOrCreateBookCoverIcon(noCover, 40, 60));
    }

    @Test void cacheEvictsOldCoversWhileKeepingRecentlyUsedOnes() {
        var oldest = new Book("First", "Author", "/first", "TXT");
        var oldIcon = ModernUiFactory.getOrCreateBookCoverIcon(oldest, 24, 32);
        var last = oldest;
        for (int i = 0; i < 300; i++) {
            last = new Book("Book " + i, "Author", "/book" + i, "TXT");
            ModernUiFactory.getOrCreateBookCoverIcon(last, 24, 32);
        }
        var recent = ModernUiFactory.getOrCreateBookCoverIcon(last, 24, 32);
        assertSame(recent, ModernUiFactory.getOrCreateBookCoverIcon(last, 24, 32));
        assertNotSame(oldIcon, ModernUiFactory.getOrCreateBookCoverIcon(oldest, 24, 32));
    }

    @Test void notesPagesKeepLargeCollectionsReachableAndClampAfterDeletion(@TempDir Path folder) throws Exception {
        var bookmarks = new CopyOnWriteArrayList<>(IntStream.range(0, 2001)
                .mapToObj(i -> new Bookmark("book", "Book", i, "Chapter", i, 12, "Bookmark " + i, "")).toList());
        var highlights = new CopyOnWriteArrayList<>(IntStream.range(0, 2001)
                .mapToObj(i -> new Highlight("book", "Book", i, "Chapter", "Quote " + i, "Note", "#abc")).toList());
        highlights.get(2000).setTextRange(8, 12);
        var library = inProfile(folder, () -> new LibraryStorageService() {
            @Override public List<Bookmark> getBookmarks(String id) { return List.copyOf(bookmarks); }
            @Override public List<Highlight> getHighlights(String id) { return List.copyOf(highlights); }
            @Override public LibraryNotes findNotes(String query, String collectionId) { return new LibraryNotes(bookmarks, highlights); }
            @Override public void removeBookmark(String id) { bookmarks.removeIf(note -> note.getId().equals(id)); }
            @Override public void removeHighlight(String id) { highlights.removeIf(note -> note.getId().equals(id)); }
        });
        var jumped = new AtomicReference<ReadingPosition>();
        var panel = new AtomicReference<StatsAndNotesPanel>();
        SwingUtilities.invokeAndWait(() -> {
            panel.set(new StatsAndNotesPanel(library, (book, position) -> jumped.set(position)));
            var split = split(panel.get());
            assertTrue(children(split).count() < 400);
            click(split.getLeftComponent(), "Последняя");
            click(split.getRightComponent(), "Последняя");
            click(split.getLeftComponent(), "Перейти");
            assertEquals(bookmarks.get(2000).getId(), jumped.get().bookmarkId());
            assertEquals(2000, jumped.get().pageIndex());
            click(split.getRightComponent(), "Открыть");
            assertEquals(2000, jumped.get().chapterIndex());
            assertEquals(8, jumped.get().textOffset());
            click(split.getLeftComponent(), "Удалить");
            click(split.getRightComponent(), "Удалить");
        });
        library.awaitWrites();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(2000, bookmarks.size());
            assertEquals(2000, highlights.size());
            var split = split(panel.get());
            click(split.getLeftComponent(), "Перейти");
            assertEquals(1980, jumped.get().chapterIndex());
            click(split.getRightComponent(), "Открыть");
            assertEquals(1980, jumped.get().chapterIndex());
        });
    }

    @Test void noteResultsAndEmptyStatesUseTheCurrentTheme(@TempDir Path folder) throws Exception {
        var bookmark = new Bookmark("book", "Книга", 0, "Глава", 1, 0, "Отметка", "");
        var quote = new Highlight("book", "Книга", 0, "Глава", "Цитата", "Заметка", "#ffcc00");
        var notes = new LibraryNotes(List.of(bookmark), List.of(quote));
        var library = inProfile(folder, () -> new LibraryStorageService() {
            @Override public LibraryNotes findNotes(String query, String collectionId) {
                return query.isBlank() ? notes : new LibraryNotes(List.of(), List.of());
            }
        });
        SwingUtilities.invokeAndWait(() -> {
            var panel = new StatsAndNotesPanel(library, (book, position) -> {});
            var search = children(panel).filter(JTextField.class::isInstance).map(JTextField.class::cast)
                    .findFirst().orElseThrow();
            var label = children(panel).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                    .filter(candidate -> "Поиск по заметкам".equals(candidate.getText())).findFirst().orElseThrow();
            assertSame(search, label.getLabelFor());

            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                panel.applyTheme(theme);
                search.setText("");
                search.postActionEvent();
                var open = children(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                        .filter(button -> "Открыть".equals(button.getText())).findFirst().orElseThrow();
                assertTrue(open.isFocusable());
                assertEquals("Открыть цитату из книги «Книга»", open.getAccessibleContext().getAccessibleName());
                assertTrue(UiColors.contrast(open.getForeground(), open.getBackground()) >= 4.5, theme.getId());
                assertLabelContrast(panel, theme);

                search.setText("нет совпадений");
                search.postActionEvent();
                assertLabelContrast(panel, theme);
            }
        });
    }

    @Test void continuationCardsUseTheCurrentThemeAndKeepTheReadingAction() throws Exception {
        var opened = new AtomicReference<String>();
        SwingUtilities.invokeAndWait(() -> {
            var panel = new ContinueReadingPanel(opened::set, opened::set, opened::set,
                    () -> opened.set("library"));
            var entry = new ContinueReadingPanel.Entry("manga", "Манга", "Гл. 2");
            for (ThemePalette theme : ThemePalette.PRESETS.values()) {
                panel.applyTheme(theme);
                panel.refresh(List.of(), List.of(), List.of());
                for (String type : List.of("Все", "Книги", "Манга", "Ранобэ")) {
                    var filter = continuationFilter(panel, type);
                    assertTrue(filter.isFocusable());
                    assertEquals(type, filter.getAccessibleContext().getAccessibleName());
                    assertTrue(UiColors.contrast(filter.getForeground(), theme.getBackdrop()) >= 4.5, theme.getId());
                }
                assertLabelContrast(panel, theme);
                click(panel, "Открыть библиотеку");
                assertEquals("library", opened.getAndSet(null));
                panel.refresh(List.of(), List.of(entry), List.of());
                assertLabelContrast(panel, theme);
                var button = children(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                        .filter(action -> "Продолжить".equals(action.getText())).findFirst().orElseThrow();
                assertTrue(button.isFocusable());
                assertEquals("Продолжить чтение: Манга", button.getAccessibleContext().getAccessibleName());
                assertTrue(UiColors.contrast(button.getForeground(), button.getBackground()) >= 4.5, theme.getId());
                button.doClick(0);
                assertEquals(entry.id(), opened.getAndSet(null));
            }
        });
    }

    @Test void continuationPagesOlderBooksAndKeepsTheSavedPdfLocation() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var opened = new AtomicReference<String>();
            var panel = new ContinueReadingPanel(opened::set, opened::set, opened::set, () -> {});
            var books = IntStream.rangeClosed(0, 8).mapToObj(index -> {
                var book = new Book("Книга " + index, "Автор", "sample.pdf", "PDF");
                book.setLastOpenedTimestamp(index);
                return book;
            }).toList();
            Book oldest = books.get(1);
            oldest.setPdfPageView(true);
            oldest.setPdfPage(12);
            oldest.setProgressPercent(25);

            panel.refresh(books, List.of(), List.of());
            continuationFilter(panel, "Книги").doClick(0);
            assertEquals(List.of("Книга 8", "Книга 7", "Книга 6", "Книга 5", "Книга 4", "Книга 3"),
                    continuationTitles(panel));

            click(panel, "Далее");
            assertEquals(List.of("Книга 2", "Книга 1"), continuationTitles(panel));
            assertTrue(children(panel).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                    .anyMatch(label -> "Страница PDF 13 · Прочитано 25%".equals(label.getText())));
            JButton pdfAction = continuationAction(panel, "Книга 1");
            ThemePalette dark = ThemePalette.byId("AMOLED_DARK");
            panel.applyTheme(dark);
            assertSame(pdfAction, continuationAction(panel, "Книга 1"));
            assertEquals(dark.getTextPrimary(), pdfAction.getForeground());
            assertLabelContrast(panel, dark);
            click(panel, "Назад");
            assertEquals("Книга 8", continuationTitles(panel).get(0));

            panel.focusBook(oldest.getId());
            assertEquals(List.of("Книга 2", "Книга 1"), continuationTitles(panel));
            continuationAction(panel, "Книга 1").doClick(0);
            assertEquals(oldest.getId(), opened.get());
        });
    }

    @Test void continuationFiltersKeepIndependentPagesAndStayAvailableWithEmptyResults() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var openedManga = new AtomicReference<String>();
            var panel = new ContinueReadingPanel(id -> fail("Wrong book action"), openedManga::set,
                    id -> fail("Wrong ranobe action"), () -> fail("Wrong library action"));
            var books = IntStream.rangeClosed(1, 7).mapToObj(index -> {
                var book = new Book("Книга " + index, "Автор", "sample.pdf", "PDF");
                book.setLastOpenedTimestamp(index);
                return book;
            }).toList();
            var manga = IntStream.rangeClosed(1, 7)
                    .mapToObj(index -> new ContinueReadingPanel.Entry("manga-" + index, "Серия " + index, "Гл. 9"))
                    .toList();
            var allFilter = continuationFilter(panel, "Все");
            var booksFilter = continuationFilter(panel, "Книги");
            var mangaFilter = continuationFilter(panel, "Манга");
            var ranobeFilter = continuationFilter(panel, "Ранобэ");
            panel.refresh(books, manga, List.of());

            assertTrue(allFilter.isSelected());
            assertEquals(6, continuationTitles(panel).size());
            continuationAction(panel, "Серия 1");

            booksFilter.doClick(0);
            assertFalse(allFilter.isSelected());
            assertEquals(6, readingActions(panel));
            click(panel, "Далее");
            assertEquals(List.of("Книга 1"), continuationTitles(panel));

            mangaFilter.doClick(0);
            assertTrue(continuationTitles(panel).isEmpty());
            assertEquals(6, readingActions(panel));
            click(panel, "Далее");
            assertEquals(1, readingActions(panel));
            continuationAction(panel, "Серия 7").doClick(0);
            assertEquals("manga-7", openedManga.get());

            ranobeFilter.doClick(0);
            assertEquals(0, readingActions(panel));
            assertTrue(children(panel).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                    .anyMatch(label -> "В этом разделе пока нет сохранённых позиций".equals(label.getText())));
            assertSame(allFilter, continuationFilter(panel, "Все"));
            panel.refresh(books, manga, List.of());
            panel.focusBook(books.get(0).getId());
            assertTrue(ranobeFilter.isSelected());

            allFilter.doClick(0);
            assertEquals(List.of("Книга 1"), continuationTitles(panel));
            assertEquals(2, readingActions(panel));
            continuationAction(panel, "Серия 7");

            panel.refresh(books.subList(1, books.size()), manga.subList(0, 6), List.of());
            assertEquals(6, continuationTitles(panel).size());
            assertEquals(12, readingActions(panel));
        });
    }

    private static JRadioButton continuationFilter(ContinueReadingPanel panel, String text) {
        return children(panel).filter(JRadioButton.class::isInstance).map(JRadioButton.class::cast)
                .filter(filter -> text.equals(filter.getText())).findFirst().orElseThrow();
    }

    private static long readingActions(ContinueReadingPanel panel) {
        return children(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> "Продолжить".equals(button.getText())).count();
    }

    private static JButton continuationAction(ContinueReadingPanel panel, String title) {
        String accessibleName = "Продолжить чтение: " + title;
        return children(panel).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> accessibleName.equals(button.getAccessibleContext().getAccessibleName()))
                .findFirst().orElseThrow();
    }

    private static List<String> continuationTitles(ContinueReadingPanel panel) {
        return children(panel).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                .map(JLabel::getText).filter(title -> title.startsWith("Книга ")).toList();
    }

    private static void assertLabelContrast(Component root, ThemePalette theme) {
        children(root).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                .filter(label -> label.getText() != null && !label.getText().isBlank()).forEach(label -> {
                    var card = SwingUtilities.getAncestorOfClass(BookCard.class, label);
                    Color background = card == null ? theme.getBackdrop() : card.getBackground();
                    assertTrue(UiColors.contrast(label.getForeground(), background) >= 4.5,
                            () -> theme.getId() + ": " + label.getText());
                });
    }

    private static <T> T inProfile(Path folder, Supplier<T> create) {
        String previous = System.getProperty("user.home");
        System.setProperty("user.home", folder.toString());
        try {
            return create.get();
        } finally {
            System.setProperty("user.home", previous);
        }
    }

    private static JSplitPane split(StatsAndNotesPanel panel) {
        return children(panel).filter(JSplitPane.class::isInstance).map(JSplitPane.class::cast).findFirst().orElseThrow();
    }

    private static void click(Component root, String text) {
        children(root).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> text.equals(button.getText()) && button.isEnabled()).findFirst().orElseThrow().doClick(0);
    }

    private static Stream<Component> children(Component root) {
        return root instanceof Container container
                ? Stream.concat(Stream.of(root), Stream.of(container.getComponents()).flatMap(LibraryAuditTest::children))
                : Stream.of(root);
    }

    private static String cover(Color color) throws Exception {
        var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, 4, 4);
        graphics.dispose();
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return Base64.getEncoder().encodeToString(png.toByteArray());
    }

    private static String fb2(String cover) {
        String coverPage = cover.isEmpty() ? "" : "<coverpage><image l:href='#cover'/></coverpage>";
        String binary = cover.isEmpty() ? "" : "<binary id='cover' content-type='image/png'>" + cover + "</binary>";
        return """
                <FictionBook xmlns:l="http://www.w3.org/1999/xlink"><description><title-info>
                <book-title>Library audit</book-title>%s</title-info></description>
                <body><section><p>A complete chapter.</p></section></body>%s</FictionBook>
                """.formatted(coverPage, binary);
    }
}
