package com.luminaread.service;

import com.luminaread.model.Book;
import com.luminaread.model.Bookmark;
import com.luminaread.model.Highlight;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LibraryCollectionsTest {
    @TempDir Path home;

    @Test void collectionsSurviveRestartAndTravelWithTheBackup() throws Exception {
        var library = new LibraryStorageService(home);
        var book = addBook(library, "Salt");
        var study = library.createCollectionForBook("Учёба", book.getId());
        var later = library.createCollection("На потом");
        library.setBookCollections(book.getId(), Set.of(study.id(), later.id()));
        library.renameCollection(later.id(), "Для отдыха");
        library.toggleFavorite(book.getId());

        var reopened = new LibraryStorageService(home);
        assertEquals(List.of("Учёба", "Для отдыха"), reopened.getCollections().stream().map(c -> c.name()).toList());
        assertEquals(List.of(book.getId()), reopened.getFilteredBooks("FAVORITES", "salt", "TITLE", later.id())
                .stream().map(Book::getId).toList());
        assertThrows(IllegalArgumentException.class, () -> library.createCollection("  УЧЁБА  "));

        Path archive = home.resolve("collections.zip");
        new LibraryBackup(reopened).exportTo(archive, false);
        Path destination = home.resolve("second-profile");
        var restore = new LibraryBackup(new LibraryStorageService(destination));
        restore.stageRestore(archive, restore.inspect(archive));
        var restored = new LibraryStorageService(destination);
        assertEquals(reopened.getCollections(), restored.getCollections());

        reopened.removeCollection(study.id());
        assertEquals(1, reopened.getAllBooks().size());
        reopened.removeBook(reopened.getAllBooks().get(0), false);
        assertTrue(new LibraryStorageService(home).getCollections().get(0).bookIds().isEmpty());
    }

    @Test void searchesNotesAndExportsOnlyTheSelectedResults() throws Exception {
        var library = new LibraryStorageService(home);
        var first = addBook(library, "The first book");
        var second = addBook(library, "The second book");
        var collection = library.createCollectionForBook("На потом", first.getId());
        var quote = new Highlight(first.getId(), first.getTitle(), 0, "Chapter", "First quote", "Ёж в саду", null);
        quote.setTextRange(4, 15);
        var other = new Highlight(second.getId(), second.getTitle(), 0, "Chapter", "Second quote", "Ёж в саду", null);
        var bookmark = new Bookmark(first.getId(), first.getTitle(), 0, "Chapter", 0, 0, "Метка", "Про ежа");
        library.addHighlight(quote);
        library.addHighlight(other);
        library.addBookmark(bookmark);

        assertEquals(2, library.findNotes("ёж", null).highlights().size());
        var filtered = library.findNotes("  еж  ", collection.id());
        assertEquals(List.of(quote), filtered.highlights());
        assertEquals(List.of(bookmark), filtered.bookmarks());
        assertTrue(library.findNotes("[.*]", null).highlights().isEmpty());
        Path output = home.resolve("selection.md");
        library.exportNotes(output.toFile(), filtered);
        String text = Files.readString(output);
        assertTrue(text.contains("First quote"));
        assertTrue(text.contains("Метка"));
        assertFalse(text.contains("Second quote"));
    }

    @Test void aFailedSaveLeavesMembershipAndBookIntact() throws Exception {
        class FailingLibrary extends LibraryStorageService {
            boolean fail;
            FailingLibrary(Path profile) { super(profile); }
            @Override public synchronized void saveState() {
                if (fail) throw new UncheckedIOException(new IOException("Simulated write failure"));
                super.saveState();
            }
        }
        var library = new FailingLibrary(home);
        var book = addBook(library, "Book");
        var collection = library.createCollectionForBook("На потом", book.getId());
        library.fail = true;
        assertThrows(UncheckedIOException.class, () -> library.setBookCollections(book.getId(), Set.of()));
        assertThrows(UncheckedIOException.class, () -> library.removeBook(book, false));
        assertEquals(List.of(book), library.getAllBooks());
        assertEquals(List.of(collection), library.getCollections());
        assertEquals(List.of(collection), new LibraryStorageService(home).getCollections());
    }

    private Book addBook(LibraryStorageService library, String title) throws Exception {
        Path file = Files.writeString(home.resolve(title + ".txt"), "Title: " + title + "\n\nA chapter.");
        return library.importBookFile(file.toFile(), false);
    }
}
