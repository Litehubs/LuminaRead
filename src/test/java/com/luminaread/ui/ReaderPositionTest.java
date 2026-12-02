package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.model.ReaderSettings;
import com.luminaread.service.LibraryStorageService;
import com.luminaread.service.TtsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReaderPositionTest {
    @Test
    void restoresSavedScrollAndUsesTheBookmarksOwnPosition(@TempDir Path home) throws Exception {
        Path log = home.resolve("reading-position.log");
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-Duser.home=" + home,
                "-cp", System.getProperty("java.class.path"), Probe.class.getName())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(25, TimeUnit.SECONDS), "Reader position probe did not finish");
            assertEquals(0, child.exitValue(), Files.readString(log));
        } finally {
            child.destroyForcibly();
            child.waitFor(5, TimeUnit.SECONDS);
        }
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            Path source = Path.of(System.getProperty("user.home"), "long-book.txt");
            Files.writeString(source, "Строка в книге, достаточно длинная для проверки прокрутки.\n\n".repeat(140));

            var storage = new LibraryStorageService();
            storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.SCROLL);
            Book book = storage.importBookFile(source.toFile(), false);
            var contentField = ReaderPanel.class.getDeclaredField("currentContent");
            var scrollField = ReaderPanel.class.getDeclaredField("editorScrollPane");
            contentField.setAccessible(true);
            scrollField.setAccessible(true);

            ReaderPanel[] readers = new ReaderPanel[2];
            try {
                SwingUtilities.invokeAndWait(() -> {
                    readers[0] = createReader(storage);
                    try {
                        var field = ReaderPanel.class.getDeclaredField("statusLeftLabel");
                        field.setAccessible(true);
                        var label = (javax.swing.JLabel) field.get(readers[0]);
                        label.setText("<html><b>Untrusted title</b></html>");
                        require(label.getClientProperty("html") == null, "Book titles must not enable Swing HTML");
                    } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
                    readers[0].openBook(book);
                });
                awaitLayout(readers[0], contentField, scrollField, 0);

                SwingUtilities.invokeAndWait(() -> {
                    require(!book.isFinished(), "Opening a scrolling chapter must not finish the book");
                    var bar = scroll(readers[0], scrollField).getVerticalScrollBar();
                    bar.setValue((bar.getMaximum() - bar.getVisibleAmount()) / 2);
                    readers[0].stopActiveFeatures();
                    require(book.getProgressPercent() > 45 && book.getProgressPercent() < 55,
                            "Scroll progress must follow the position within the chapter");
                    scroll(readers[0], scrollField).getVerticalScrollBar().setValue(140);
                    storage.addBookmark(new Bookmark(book.getId(), book.getTitle(),
                            0, "Глава", 0, 140, "Моя закладка", ""));
                    scroll(readers[0], scrollField).getVerticalScrollBar().setValue(420);
                    readers[0].applyTheme(ThemePalette.byId("EINK_MATTE"));
                    readers[0].disposeResources();
                });

                storage.flushProgress();
                var reopenedStorage = new LibraryStorageService();
                Book reopened = reopenedStorage.getAllBooks().get(0);
                require(reopened.getScrollOffset() == 420, "Closing lost the offset on disk");
                require(reopened.getTextOffset() > 0, "Closing lost the text anchor");
                SwingUtilities.invokeAndWait(() -> {
                    readers[1] = createReader(reopenedStorage);
                    readers[1].openBook(reopened);
                });
                awaitLayout(readers[1], contentField, scrollField, 420);

                SwingUtilities.invokeAndWait(() -> {
                    StatsAndNotesPanel notes = new StatsAndNotesPanel(reopenedStorage, (id, position) -> {
                        require(reopened.getId().equals(id), "Bookmark opened the wrong book");
                        readers[1].openBook(reopened, position);
                    });
                    JButton jump = findJump(notes);
                    require(jump != null, "Bookmark is missing");
                    jump.doClick();
                });
                awaitLayout(readers[1], contentField, scrollField, 140);
                reopenedStorage.awaitWrites();
                require(new LibraryStorageService().getBookmarks(reopened.getId()).get(0).getTextOffset() > 0,
                        "Opening a legacy bookmark must save its text anchor");
                verifyScrollWinsOverIndex(readers[1], reopenedStorage, reopened, scrollField, false);
                verifyScrollWinsOverIndex(readers[1], reopenedStorage, reopened, scrollField, true);
                verifyOpeningKeepsCheckpoint(readers[1], reopenedStorage, reopened);
            } finally {
                SwingUtilities.invokeAndWait(() -> {
                    for (ReaderPanel reader : readers) if (reader != null) reader.disposeResources();
                });
            }
        }

        private static void verifyOpeningKeepsCheckpoint(ReaderPanel reader, LibraryStorageService storage, Book book)
                throws Exception {
            int[] checkpoint = new int[3];
            SwingUtilities.invokeAndWait(() -> {
                reader.disposeResources();
                checkpoint[0] = book.getCurrentChapterIndex();
                checkpoint[1] = book.getCurrentPageInChapter();
                checkpoint[2] = book.getScrollOffset();
                book.setCurrentChapterIndex(3);
                book.setCurrentPageInChapter(4);
                storage.markOpened(book);
            });
            storage.flushProgress();
            Book saved = new LibraryStorageService().findBook(book.getId());
            require(saved.getCurrentChapterIndex() == checkpoint[0] && saved.getCurrentPageInChapter() == checkpoint[1]
                    && saved.getScrollOffset() == checkpoint[2], "Opening saved a partially changed position");
            require(saved.getLastOpenedTimestamp() == book.getLastOpenedTimestamp(), "Last-opened time was lost");
        }

        private static void verifyScrollWinsOverIndex(ReaderPanel reader, LibraryStorageService storage, Book book,
                                                       Field scrollField, boolean keyboard) throws Exception {
            var openPosition = ReaderPanel.class.getDeclaredMethod("goToPosition", ReadingPosition.class, String.class);
            openPosition.setAccessible(true);
            var anchorsField = ReaderPanel.class.getDeclaredField("anchors");
            anchorsField.setAccessible(true);
            var pageField = ReaderPanel.class.getDeclaredField("currentPageIndex");
            pageField.setAccessible(true);
            SwingUtilities.invokeAndWait(() -> {
                storage.getSettings().setReadingMode(ReaderSettings.ReadingMode.PAGED);
                storage.getSettings().setCharsPerPage(keyboard ? 2800 : 3000);
                try {
                    // This saved offset points into the first page once the new pagination is indexed.
                    openPosition.invoke(reader, new ReadingPosition(0, 1, keyboard ? 999_999 : 0, 30, null), null);
                } catch (ReflectiveOperationException ex) {
                    throw new AssertionError(ex);
                }
                layout(reader);
                var bar = scroll(reader, scrollField).getVerticalScrollBar();
                require(!((ReaderAnchors) read(anchorsField, reader)).isReady() && read(pageField, reader).equals(1),
                        "Expected an approximate position before the chapter index is ready");
                require(bar.getMaximum() - bar.getVisibleAmount() >= 100, "Fixture must be scrollable");
                if (keyboard) {
                    pressSelectToEnd((JEditorPane) scroll(reader, scrollField).getViewport().getView());
                } else {
                    bar.setValueIsAdjusting(true);
                    bar.setValue(100);
                    bar.setValueIsAdjusting(false);
                }
            });

            var ready = new boolean[1];
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> {
                    ready[0] = ((ReaderAnchors) read(anchorsField, reader)).isReady();
                    if (ready[0]) {
                        require(read(pageField, reader).equals(1), "Indexing moved the reader to the old page");
                        if (keyboard) {
                            var editor = (JEditorPane) scroll(reader, scrollField).getViewport().getView();
                            require(editor.getSelectionEnd() == editor.getDocument().getLength()
                                    && editor.getSelectionEnd() > editor.getSelectionStart(),
                                    "Indexing cleared the keyboard selection");
                        } else {
                            require(scroll(reader, scrollField).getVerticalScrollBar().getValue() == 100,
                                    "Indexing moved the viewport after manual scroll");
                        }
                        require(book.getTextOffset() > 30, "The new scroll position was not captured");
                    }
                });
                if (ready[0]) return;
                Thread.sleep(20);
            }
            throw new AssertionError("Chapter index did not finish");
        }

        private static void pressSelectToEnd(JEditorPane editor) {
            var key = new KeyEvent(editor, KeyEvent.KEY_PRESSED, System.currentTimeMillis(),
                    InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_END, KeyEvent.CHAR_UNDEFINED);
            try {
                var dispatch = editor.getClass().getDeclaredMethod("processKeyBinding",
                        KeyStroke.class, KeyEvent.class, int.class, boolean.class);
                dispatch.setAccessible(true);
                require((boolean) dispatch.invoke(editor, KeyStroke.getKeyStrokeForEvent(key), key,
                        JComponent.WHEN_FOCUSED, true), "Ctrl+Shift+End was not handled by the editor");
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        }

        private static ReaderPanel createReader(LibraryStorageService storage) {
            var reader = new ReaderPanel(storage, new TtsService(), text -> "", () -> {}, theme -> {});
            reader.setSize(960, 700);
            layout(reader);
            return reader;
        }

        private static void awaitLayout(ReaderPanel reader, Field content, Field viewport, int expected) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            int[] observedOffset = {-1};
            while (System.nanoTime() < deadline) {
                boolean[] ready = new boolean[1];
                SwingUtilities.invokeAndWait(() -> {
                    layout(reader);
                    var bar = scroll(reader, viewport).getVerticalScrollBar();
                    observedOffset[0] = bar.getValue();
                    ready[0] = read(content, reader) != null
                            && bar.getMaximum() - bar.getVisibleAmount() >= 420
                            && bar.getValue() == expected;
                });
                if (ready[0]) return;
                Thread.sleep(20);
            }
            throw new AssertionError("Reader did not reach scroll offset " + expected + ", observed " + observedOffset[0]);
        }

        private static JButton findJump(Container parent) {
            for (Component child : parent.getComponents()) {
                if (child instanceof JButton button && "Перейти".equals(button.getText())) return button;
                if (child instanceof Container container) {
                    JButton button = findJump(container);
                    if (button != null) return button;
                }
            }
            return null;
        }

        private static void layout(Container parent) {
            parent.doLayout();
            for (Component child : parent.getComponents()) {
                if (child instanceof Container container) layout(container);
            }
        }

        private static JScrollPane scroll(ReaderPanel reader, Field field) {
            return (JScrollPane) read(field, reader);
        }

        private static Object read(Field field, ReaderPanel reader) {
            try {
                return field.get(reader);
            } catch (IllegalAccessException ex) {
                throw new AssertionError(ex);
            }
        }

        private static void require(boolean condition, String message) {
            if (!condition) throw new AssertionError(message);
        }
    }
}
