package com.luminaread.service;

import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BookRelocationTest {
    @TempDir Path home;

    @Test void keepsProgressAndNotesAfterRestart() throws Exception {
        var library = new LibraryStorageService(home);
        Path original = Files.writeString(home.resolve("book.txt"), "Title: A book\n\nA saved quotation.");
        var book = library.importBookFile(original.toFile(), false);
        String id = book.getId();
        var bookmark = new Bookmark(id, book.getTitle(), 0, "Chapter", 0, 16, "Bookmark", "quotation");
        bookmark.setTextOffset(8);
        var quote = new Highlight(id, book.getTitle(), 0, "Chapter", "quotation", "A note", null);
        quote.setTextRange(8, 17);
        library.addBookmark(bookmark);
        library.addHighlight(quote);
        library.toggleFavorite(id);
        book.setTextOffset(8);
        book.setScrollOffset(16);
        book.setProgressPercent(25);
        library.saveProgress(book);
        library.flushProgress();

        Path moved = Files.move(original, home.resolve("renamed.txt"));
        assertThrows(BookFileMissingException.class, () -> library.loadBookContent(book));
        library.relocateBook(book, moved);
        assertSame(book, library.getAllBooks().get(0));

        var reopened = new LibraryStorageService(home);
        assertEquals(1, reopened.getAllBooks().size());
        var restored = reopened.getAllBooks().get(0);
        assertEquals(id, restored.getId());
        assertEquals(moved.toRealPath(), Path.of(restored.getFilePath()));
        assertEquals(8, restored.getTextOffset());
        assertEquals(16, restored.getScrollOffset());
        assertEquals(25, restored.getProgressPercent());
        assertTrue(restored.isFavorite());
        assertEquals(bookmark.getId(), reopened.getBookmarks(id).get(0).getId());
        assertEquals(8, reopened.getBookmarks(id).get(0).getTextOffset());
        assertEquals(quote.getId(), reopened.getHighlights(id).get(0).getId());
        assertEquals(17, reopened.getHighlights(id).get(0).getTextEnd());
        assertTrue(reopened.loadBookContent(restored).getChapters().get(0).getPlainText().contains("A saved quotation."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"renamed", "renamed.txt", "renamed.data"})
    void keepsMarkdownFormattingAndProgressWhenTheSuffixChanges(String replacementName) throws Exception {
        var library = new LibraryStorageService(home);
        Path original = Files.writeString(home.resolve("book.md"), "# A book\n\n> A saved quotation.");
        var book = library.importBookFile(original.toFile(), false);
        String rendered = library.loadBookContent(book).getChapters().get(0).getHtmlContent();
        assertTrue(rendered.contains("<blockquote>"));
        book.setTextOffset(8);
        library.saveProgress(book);
        library.flushProgress();

        Path moved = Files.move(original, home.resolve(replacementName));
        library.relocateBook(book, moved);

        var reopened = new LibraryStorageService(home);
        var restored = reopened.getAllBooks().get(0);
        assertEquals(book.getId(), restored.getId());
        assertEquals(moved.toRealPath(), Path.of(restored.getFilePath()));
        assertEquals("MD", restored.getFormat());
        assertEquals(8, restored.getTextOffset());
        assertEquals(rendered, reopened.loadBookContent(restored).getChapters().get(0).getHtmlContent());
    }

    @Test void rejectsAnAvailableOriginalAndUnsuitableCandidates() throws Exception {
        var library = new LibraryStorageService(home);
        Path original = Files.writeString(home.resolve("book.txt"), "A book.");
        var book = library.importBookFile(original.toFile(), false);
        String saved = book.getFilePath();
        Path other = Files.writeString(home.resolve("other.txt"), "Another book.");
        library.importBookFile(other.toFile(), false);
        Path available = Files.writeString(home.resolve("copy.txt"), "A book.");
        assertThrows(IOException.class, () -> library.relocateBook(book, available));

        Files.delete(original);
        Path wrong = Files.writeString(home.resolve("wrong.html"), "<html><body>Other edition</body></html>");
        Path anotherEdition = Files.writeString(home.resolve("different.txt"), "A different edition.");
        Path empty = Files.createFile(home.resolve("empty.txt"));
        byte[] state = Files.readAllBytes(home.resolve(".luminaread/library_state.bin"));
        for (Path candidate : new Path[]{other, wrong, anotherEdition, empty, home}) {
            assertThrows(IOException.class, () -> library.relocateBook(book, candidate), candidate.toString());
            assertEquals(saved, book.getFilePath());
        }
        assertThrows(IOException.class, () -> library.relocateBook(book, anotherEdition, true));
        assertArrayEquals(state, Files.readAllBytes(home.resolve(".luminaread/library_state.bin")));
    }

    @Test void anOldBookRequiresConfirmationAndRemembersItsFirstVerifiedFile() throws Exception {
        var library = new LibraryStorageService(home);
        Path original = Files.writeString(home.resolve("book.txt"), "A book.");
        var book = library.importBookFile(original.toFile(), false);
        book.setContentFingerprint(null);
        library.saveState();
        var reopened = new LibraryStorageService(home);
        var legacy = reopened.getAllBooks().get(0);
        Path moved = Files.move(original, home.resolve("moved.txt"));

        assertThrows(IOException.class, () -> reopened.relocateBook(legacy, moved));
        assertEquals(original.toString(), legacy.getFilePath());
        assertNull(legacy.getContentFingerprint());

        reopened.relocateBook(legacy, moved, true);
        assertEquals(moved.toRealPath().toString(), legacy.getFilePath());
        assertEquals(BookFingerprint.read(moved), new LibraryStorageService(home).getAllBooks().get(0).getContentFingerprint());
    }

    @Test void rollsBackThePathIfSavingFails() throws Exception {
        class FailingLibrary extends LibraryStorageService {
            boolean fail;
            FailingLibrary(Path profile) {
                super(profile);
            }
            @Override public synchronized void saveState() {
                if (fail) throw new UncheckedIOException(new IOException("Simulated write failure"));
                super.saveState();
            }
        }
        var library = new FailingLibrary(home);
        Path original = Files.writeString(home.resolve("book.txt"), "A book.");
        var book = library.importBookFile(original.toFile(), false);
        String saved = book.getFilePath();
        Path moved = Files.move(original, home.resolve("moved.txt"));
        Path stateFile = home.resolve(".luminaread/library_state.bin");
        byte[] state = Files.readAllBytes(stateFile);

        library.fail = true;
        assertThrows(UncheckedIOException.class, () -> library.relocateBook(book, moved));
        assertEquals(saved, book.getFilePath());
        assertArrayEquals(state, Files.readAllBytes(stateFile));
        assertTrue(Files.isRegularFile(moved));

        library.fail = false;
        library.relocateBook(book, moved);
        assertEquals(moved.toRealPath(), Path.of(new LibraryStorageService(home).getAllBooks().get(0).getFilePath()));
    }
}
